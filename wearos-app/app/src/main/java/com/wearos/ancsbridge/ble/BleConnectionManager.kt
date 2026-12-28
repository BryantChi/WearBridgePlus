package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ams.AmsClient
import com.wearos.ancsbridge.ams.AmsConstants
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.LinkedList

/**
 * Manages the BLE GATT connection to an iPhone and the ANCS subscription lifecycle.
 *
 * Flow: connect → bond → discover services → subscribe DS → subscribe NS → active
 */
@SuppressLint("MissingPermission")
class BleConnectionManager(
    private val context: Context,
    /** 留在診斷頁的紀錄。只能帶數字代碼，內容不會混進去。 */
    private val record: (DiagnosticEvent, Int?) -> Unit = { _, _ -> }
) {

    companion object {
        private const val TAG = "BleConnectionManager"
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
        private const val INITIAL_RECONNECT_DELAY_MS = 3_000L
        private const val TARGET_MTU = 512
        private const val MAX_SERVICE_DISCOVERY_RETRIES = 2
        private const val ANCS_RETRY_DELAY_MS = 2_000L
        // 藍牙規格的配對逾時是 30 秒，留一點餘裕給系統回報
        private const val BOND_TIMEOUT_MS = 60_000L
        // 配對換到另一個位址時，兩個通知幾乎同時送達，但先後不一定
        private const val BOND_MOVE_GRACE_MS = 2_000L
        // 小米 Watch 5 換位址後約 3 秒完成配對
        private const val BOND_MOVE_TIMEOUT_MS = 10_000L
        // 系統自己的連線逾時是 30 秒，超過還沒有任何回覆就是藍牙堆疊沒有回應
        private const val CONNECT_TIMEOUT_MS = 40_000L
        // 配對完成後，探索服務加上訂閱通常只要幾秒
        private const val SUBSCRIBE_TIMEOUT_MS = 20_000L
        // 連線還在，換用新位址應該馬上就接上
        private const val MOVED_LINK_TIMEOUT_MS = 10_000L
        // iPhone 就在旁邊時幾秒內會有結果；再等下去，使用者會以為按了沒反應
        private const val REACH_OUT_TIMEOUT_MS = 15_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _notificationSourceEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val notificationSourceEvents: SharedFlow<ByteArray> = _notificationSourceEvents.asSharedFlow()

    private val _dataSourceEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    val dataSourceEvents: SharedFlow<ByteArray> = _dataSourceEvents.asSharedFlow()

    private val _callStateEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16)
    val callStateEvents: SharedFlow<ByteArray> = _callStateEvents.asSharedFlow()

    /** iPhone 拒絕了一筆「讀取」請求（例如通知已不存在）；不包含接聽、清除等操作的失敗。 */
    private val _readRequestRejections = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val readRequestRejections: SharedFlow<Unit> = _readRequestRejections.asSharedFlow()
    private var lastControlPointCommand = -1

    /** 快速回覆已經送出，但 iPhone 沒有收下。 */
    private val _quickReplyFailures = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val quickReplyFailures: SharedFlow<Unit> = _quickReplyFailures.asSharedFlow()

    private var gatt: BluetoothGatt? = null

    /** Apple Media Service client (music control), sharing this GATT connection. */
    val ams = AmsClient(scope) { gatt }
    private var targetDevice: BluetoothDevice? = null
    private var reconnectJob: Job? = null
    private var reconnectDelay = INITIAL_RECONNECT_DELAY_MS
    private var autoReconnect = true
    /** The user chose Disconnect: Bluetooth coming back on must not reconnect. */
    private var userDisconnected = false
    val isUserDisconnected: Boolean get() = userDisconnected

    /** Reconnect was asked for again (app opened, Reconnect tapped) without a connect() call. */
    fun allowReconnect() {
        userDisconnected = false
    }

    /** 這次要連的 iPhone 已經完成配對。連線位址是隨機的，配對後用它查 bondState 不一定查得到。 */
    private var bondCompleted = false

    /** 配對途中，系統改對這個位址繼續配對。 */
    private var movedTo: BluetoothDevice? = null

    /** 配對時就記住位址了，但還沒收過通知，不能當成「曾經正常使用」。 */
    private var awaitingFirstSession = false

    private var connectTimeout: Job? = null

    /** 已經接通的連線。[gatt] 不等於它時，表示還在等 iPhone 回應。 */
    private var linkedGatt: BluetoothGatt? = null
    val isLinked: Boolean get() = gatt != null && gatt === linkedGatt

    /** 背景嘗試中的連線。接通以前不改變畫面，否則會一直在「正在連線」和「尚未連上」之間跳動。 */
    private var quietGatt: BluetoothGatt? = null
    val isTryingQuietly: Boolean get() = gatt != null && gatt === quietGatt

    /** 有連線，或正在進行使用者看得到的連線。背景不能插手。 */
    val isBusy: Boolean get() = gatt != null && !isTryingQuietly

    private val addressTypes = AddressTypes(context)

    /** 有沒有 iPhone 會自己連回來。剛配對完、還沒開始收通知就斷線時也算。 */
    val expectsIPhone: Boolean get() = bondCompleted || PairedIPhone.isKnown(context)

    // CCCD write queue — must serialize descriptor writes
    private val descriptorWriteQueue = LinkedList<Pair<BluetoothGattCharacteristic, BluetoothGattDescriptor>>()
    private var isWritingDescriptor = false

    private var serviceDiscoveryRetries = 0
    private var notificationSourceChar: BluetoothGattCharacteristic? = null
    private var controlPointChar: BluetoothGattCharacteristic? = null
    private var dataSourceChar: BluetoothGattCharacteristic? = null

    // Bond events come for every device the watch pairs with (earbuds...): only the iPhone's matter.
    private fun isTarget(device: BluetoothDevice) = device.address == targetDevice?.address

    /** 正在和還沒配對的 iPhone 配對。等待已配對的 iPhone 回來時不算，那段時間使用者可能在配對耳機。 */
    private val isPairing: Boolean
        get() {
            val state = _connectionState.value
            return !bondCompleted && (state is ConnectionState.Bonding ||
                state is ConnectionState.Connecting && targetDevice?.bondState != BluetoothDevice.BOND_BONDED)
        }

    /**
     * 同一支 iPhone 的配對可能完成在別的位址上：小米 Watch 5 會從隨機位址換到固定位址，
     * 還會多產生一份傳統藍牙配對，而且那一份先完成。ANCS 走 BLE，所以不能用傳統藍牙的那一份；
     * 類型沒有標明時先用著，等 BLE 的那一份完成再換過去。
     */
    private fun isSameIPhone(device: BluetoothDevice): Boolean {
        if (isTarget(device)) return true
        if (isPairing) return device.type != BluetoothDevice.DEVICE_TYPE_CLASSIC
        return _connectionState.value is ConnectionState.Bonding &&
            device.type == BluetoothDevice.DEVICE_TYPE_LE && targetDevice?.type != BluetoothDevice.DEVICE_TYPE_LE
    }

    val bondStateReceiver = BondStateReceiver(
        onBonding = { device ->
            if (isPairing && !isTarget(device) && device.type != BluetoothDevice.DEVICE_TYPE_CLASSIC) {
                Log.i(TAG, "Pairing continues as ${device.logId}")
                movedTo = device
            }
        },
        onBonded = { device ->
            if (!isSameIPhone(device)) return@BondStateReceiver
            bondCompleted = true
            movedTo = null
            // 之後都用配對清單裡的位址。連線時的隨機位址過一陣子就會換掉，用它重連會永遠等不到 iPhone
            targetDevice = device
            // 現在就記住：等到開始收通知才記的話，中途斷線就認不得這支 iPhone 了
            if (PairedIPhone.saved(context)?.address != device.address) awaitingFirstSession = true
            PairedIPhone.remember(context, device)
            reconnectJob?.cancel()
            // When the iPhone starts the pairing (no-app pairing), ANCS is visible and gets
            // subscribed before the bond completes, and iOS drops those subscriptions: no
            // notifications arrive until the next connection. Forget them so the rediscovery
            // below subscribes again on the bonded link.
            if (notificationSourceChar != null || dataSourceChar != null) {
                Log.i(TAG, "ANCS was subscribed before the bond completed: subscribing again")
                notificationSourceChar = null
                controlPointChar = null
                dataSourceChar = null
            }
            Log.i(TAG, "Bond completed as ${device.logId}")
            subscribeAfterBonding(device)
        },
        onBondFailed = { device ->
            when {
                device.address == movedTo?.address -> failPairing("failed under the new address")
                !isTarget(device) -> Unit
                isPairing -> awaitMovedPairing(device)
                else -> failPairing("refused or failed")
            }
        },
        onBondRemoved = { device ->
            PairedIPhone.forgetIfUnpaired(context)
            // 重新配對時，系統會先移除舊的配對，這時不能中斷
            if (isTarget(device) && _connectionState.value !is ConnectionState.Bonding) {
                Log.i(TAG, "Pairing removed, disconnecting")
                bondCompleted = false
                disconnect()
            }
        }
    )

    private val gattCallback = GattCallback(
        onConnected = { gatt ->
            if (gatt !== this.gatt) return@GattCallback // 已經換成別的連線了
            connectTimeout?.cancel()
            linkedGatt = gatt
            quietGatt = null
            _connectionState.value = ConnectionState.Connecting(gatt.device.displayName)

            // Request higher MTU for less fragmentation
            gatt.requestMtu(TARGET_MTU)
        },
        onDisconnected = { gatt, status ->
            Log.i(TAG, "Disconnected, status=$status")
            gatt.close()
            if (gatt !== this.gatt) return@GattCallback
            connectTimeout?.cancel()
            clearCharacteristics()
            if (!isLinked) record(DiagnosticEvent.CONNECT_FAILED, status)
            val wasQuiet = isTryingQuietly
            this.gatt = null
            if (wasQuiet) return@GattCallback // 背景會再試，畫面不變
            // 換位址途中斷線不影響配對，等結果出來再重新連線
            if (movedTo != null) awaitMovedPairing(gatt.device) else onLinkLost()
        },
        onServicesDiscoveredCallback = { gatt, status ->
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Service discovery failed: $status")
                _connectionState.value = ConnectionState.Error(context.getString(R.string.error_service_discovery))
                // Drop the link so the normal reconnect starts over, instead of
                // leaving a live link with nothing subscribed.
                gatt.disconnect()
                return@GattCallback
            }

            // 看得到 ANCS 也要先配對才能訂閱。不能靠系統在訂閱失敗時自動配對：
            // 小米 Watch 5 的藍牙堆疊只回覆籠統的失敗（status 1），不會開始配對
            if (!bondCompleted && gatt.device.bondState != BluetoothDevice.BOND_BONDED) {
                requestBond(gatt.device)
                return@GattCallback
            }

            val ancsService = gatt.getService(AncsConstants.ANCS_SERVICE_UUID)
            if (ancsService == null) {
                retryWithoutAncs(gatt)
                return@GattCallback
            }

            // ANCS service found — get characteristics
            Log.i(TAG, "ANCS service found!")
            serviceDiscoveryRetries = 0

            // If already subscribed (rediscovery for companion service), just read companion
            if (notificationSourceChar != null && dataSourceChar != null) {
                Log.i(TAG, "ANCS already subscribed, checking companion service")
                readCompanionStatus()
                return@GattCallback
            }

            notificationSourceChar = ancsService.getCharacteristic(AncsConstants.NOTIFICATION_SOURCE_UUID)
            controlPointChar = ancsService.getCharacteristic(AncsConstants.CONTROL_POINT_UUID)
            dataSourceChar = ancsService.getCharacteristic(AncsConstants.DATA_SOURCE_UUID)

            if (notificationSourceChar == null || dataSourceChar == null) {
                Log.e(TAG, "Missing ANCS characteristics")
                _connectionState.value = ConnectionState.Error(context.getString(R.string.error_ancs_incomplete))
                gatt.disconnect() // 留著連線的話，之後按「重新連線」會以為還連著而沒有動作
                return@GattCallback
            }

            // Subscribe to Data Source FIRST (Apple recommendation),
            // then Notification Source
            subscribeToCharacteristic(dataSourceChar!!)
        },
        onNotificationSourceChanged = { data ->
            _notificationSourceEvents.tryEmit(data)
        },
        onDataSourceChanged = { data ->
            _dataSourceEvents.tryEmit(data)
        },
        onDescriptorWritten = { descriptor, status ->
            isWritingDescriptor = false
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Descriptor write failed: $status for ${descriptor.characteristic.uuid}, bond=${gatt?.device?.bondState}")
                when (descriptor.characteristic.uuid) {
                    // Without these there is no ANCS session: start over.
                    AncsConstants.DATA_SOURCE_UUID, AncsConstants.NOTIFICATION_SOURCE_UUID -> gatt?.disconnect()
                    // Companion subscriptions are optional: carry on with the queue.
                    else -> processDescriptorWriteQueue()
                }
                return@GattCallback
            }

            val charUuid = descriptor.characteristic.uuid
            when (charUuid) {
                AncsConstants.DATA_SOURCE_UUID -> {
                    Log.i(TAG, "Subscribed to Data Source, now subscribing to Notification Source")
                    notificationSourceChar?.let { subscribeToCharacteristic(it) }
                }
                AncsConstants.NOTIFICATION_SOURCE_UUID -> {
                    Log.i(TAG, "Subscribed to Notification Source — ANCS session active!")
                    targetDevice?.let { PairedIPhone.remember(context, it) }
                    awaitingFirstSession = false
                    // The bonded-but-no-ANCS retry connects with autoReconnect off; a working
                    // session should reconnect on its own again.
                    if (targetDevice != null) autoReconnect = true
                    // 訂閱成功才算恢復正常。只看藍牙連上就歸零的話，看不到 ANCS 時會每隔幾秒重連，一直耗電
                    reconnectDelay = INITIAL_RECONNECT_DELAY_MS
                    // Show initial name (may be truncated BLE name)
                    val deviceName = resolveDeviceName()
                    _connectionState.value = ConnectionState.Connected(deviceName)
                    // Read the real iPhone name from GAP service
                    readGapDeviceName()
                    // Read companion status to notify iPhone app
                    readCompanionStatus()
                    // Subscribe to call state from companion app (if available)
                    scope.launch {
                        delay(500) // Small delay to avoid GATT queue congestion
                        subscribeToCallState()
                        // Then set up music control (AMS), once the reads above have settled
                        delay(1000)
                        this@BleConnectionManager.gatt?.let { g ->
                            ams.attach(g).forEach { subscribeToCharacteristic(it) }
                        }
                    }
                }
                AmsConstants.ENTITY_UPDATE_UUID -> ams.onEntityUpdateSubscribed()
            }

            // Process next queued descriptor write
            processDescriptorWriteQueue()
        },
        onCharacteristicWritten = { characteristic, status ->
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Characteristic write failed: $status for ${characteristic.uuid}")
                if (characteristic.uuid == AncsConstants.CONTROL_POINT_UUID &&
                    lastControlPointCommand != AncsConstants.COMMAND_PERFORM_NOTIFICATION_ACTION
                ) {
                    _readRequestRejections.tryEmit(Unit)
                }
                if (characteristic.uuid == AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID) _quickReplyFailures.tryEmit(Unit)
            }
            ams.onCharacteristicWritten(characteristic.uuid, status)
        },
        onMtuChanged = { mtu, status ->
            Log.i(TAG, "MTU negotiated: $mtu (status=$status)")
            // After MTU negotiation, discover services
            gatt?.discoverServices()
        },
        onCharacteristicReadCallback = { characteristic, value ->
            onCharacteristicRead(characteristic.uuid, value)
        },
        onCallStateChanged = { data ->
            _callStateEvents.tryEmit(data)
        },
        onOtherCharacteristicChanged = { uuid, data ->
            ams.onCharacteristicChanged(uuid, data)
        },
        onServicesChanged = { gatt ->
            // ANCS 不保證一直存在（例如 iPhone 重新開機後還沒解鎖）。它出現時 iPhone 會通知，不必等下一次重連
            if (notificationSourceChar == null) gatt.discoverServices()
        }
    )

    /** 要求配對；完成後由 [bondStateReceiver] 重新探索服務並訂閱。 */
    private fun requestBond(device: BluetoothDevice) {
        if (_connectionState.value is ConnectionState.Bonding) return // 已經在等結果，再要求一次會打斷它
        val isRandom = device.hasChangingAddress
        Log.i(TAG, "Not bonded yet, pairing ${device.logId} before subscribing, random=$isRandom")
        showBonding(device)
        // iPhone 已經先開始配對時，再要求一次會被拒絕，等結果就好
        if (movedTo == null && device.bondState != BluetoothDevice.BOND_BONDING && !device.createBond()) {
            failPairing("createBond rejected")
            return
        }
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(BOND_TIMEOUT_MS)
            if (_connectionState.value is ConnectionState.Bonding) failPairing("no answer")
        }
    }

    private fun showBonding(device: BluetoothDevice) {
        _connectionState.value = ConnectionState.Bonding(device.displayName)
    }

    /**
     * 原本位址的配對結束了。可能是被拒絕，也可能是系統換到另一個位址繼續，兩者收到的通知一樣，
     * 只能等等看。這段時間不能斷線，否則會打斷還在進行的配對。
     */
    private fun awaitMovedPairing(device: BluetoothDevice) {
        showBonding(device)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            if (movedTo == null) delay(BOND_MOVE_GRACE_MS)
            if (movedTo != null) delay(BOND_MOVE_TIMEOUT_MS)
            failPairing("refused or failed")
        }
    }

    /**
     * 配對完成，沿用原本的連線訂閱。位址換過也一樣：iPhone 還在同一條連線上，1.0.2 實測訂閱得到。
     * 一直沒有結果時，才用新位址另外連。
     */
    private fun subscribeAfterBonding(device: BluetoothDevice) {
        val link = gatt
        if (link == null) {
            onLinkLost()
            return
        }
        reconnectJob = scope.launch {
            delay(1000) // Small delay after bonding before service discovery
            if (gatt !== link) return@launch // 已經斷線，由平常的重新連線接手
            link.discoverServices()
            delay(SUBSCRIBE_TIMEOUT_MS)
            if (gatt !== link || _connectionState.value !is ConnectionState.Bonding) return@launch
            // 新位址也接不上時，放掉舊連線就能恢復：iPhone 會自己連回來，或由重新連線去找它
            open(device, autoConnect = false, MOVED_LINK_TIMEOUT_MS, ConnectionState.Disconnected())
        }
    }

    private fun onLinkLost() {
        _connectionState.value = ConnectionState.Disconnected()
        if (autoReconnect && targetDevice != null) scheduleReconnect()
    }

    private fun failPairing(reason: String) {
        Log.e(TAG, "Pairing failed: $reason")
        disconnect() // 會把狀態設為 Idle，所以原因要在它之後才顯示
        _connectionState.value = ConnectionState.Error(context.getString(R.string.error_pairing_failed))
    }

    /** 已配對，卻看不到 ANCS。 */
    private fun retryWithoutAncs(gatt: BluetoothGatt) {
        val device = targetDevice ?: gatt.device // 連線可能還沿用配對前的位址
        if (device.address == PairedIPhone.saved(context)?.address && !awaitingFirstSession) {
            // 曾經正常使用的 iPhone 不能放棄：可能只是還沒解鎖。保持連線等它通知；
            // 等不到就斷線重來，間隔逐次拉長
            Log.w(TAG, "ANCS not offered by the known iPhone, waiting")
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(nextReconnectDelay())
                if (this@BleConnectionManager.gatt === gatt && notificationSourceChar == null) gatt.disconnect()
            }
            return
        }
        serviceDiscoveryRetries++
        if (serviceDiscoveryRetries <= MAX_SERVICE_DISCOVERY_RETRIES) {
            Log.w(TAG, "Bonded but ANCS not found, retry $serviceDiscoveryRetries/$MAX_SERVICE_DISCOVERY_RETRIES")
            autoReconnect = false // 由下面決定何時重試，斷線時不要再另外排一次
            gatt.disconnect()
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(ANCS_RETRY_DELAY_MS)
                open(device, autoConnect = false)
            }
        } else {
            Log.e(TAG, "ANCS not found after $MAX_SERVICE_DISCOVERY_RETRIES retries — not an iPhone?")
            autoReconnect = false
            gatt.disconnect()
            gatt.close() // 立刻關閉就不會再收到斷線回呼，否則它會把下面的說明蓋掉
            this.gatt = null
            _connectionState.value = ConnectionState.Error(context.getString(R.string.error_not_an_iphone))
        }
    }

    /**
     * Connect to a BLE device (iPhone).
     */
    fun connect(device: BluetoothDevice, autoReconnect: Boolean = true) {
        if (isActive(device)) {
            Log.d(TAG, "Already connected/connecting, skipping")
            return
        }

        val target = addressTypes.forIncoming(device)
        reconnectJob?.cancel()
        this.autoReconnect = autoReconnect
        this.userDisconnected = false
        this.targetDevice = target
        this.serviceDiscoveryRetries = 0
        this.bondCompleted = false
        this.movedTo = null
        open(target, autoConnect = false) // faster initial connection
    }

    /**
     * 已配對的 iPhone 連進來了。還在等它回應的連線要換掉：連線已經存在，重新要求就會馬上接上。
     */
    fun attach(device: BluetoothDevice) {
        if (isLinked) return
        dropPending()
        connect(device, autoReconnect = false)
    }

    /**
     * 手錶主動去連已配對的 iPhone。一律用配對清單裡的位址，不會連到位址不同的陌生裝置。
     *
     * [quietly]：背景嘗試，接通以前不改變畫面。使用者看得到的連線正在進行時，維持顯示。
     * [autoConnect]：由藍牙晶片一直等到 iPhone 出現，較省電；否則馬上去找，較快。
     */
    fun reachOut(quietly: Boolean, autoConnect: Boolean = false) {
        if (isLinked) return
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter?.isEnabled != true) {
            // 使用者按了「重新連線」，要說出為什麼沒有動作
            if (!quietly) _connectionState.value = ConnectionState.Disconnected(context.getString(R.string.error_bluetooth_off))
            return
        }
        val device = addressTypes.forPaired(PairedIPhone.find(context) ?: return)
        val showsProgress = !quietly || isBusy
        record(DiagnosticEvent.REACHED_OUT, device.kindCode)
        dropPending()
        targetDevice = device
        if (showsProgress) {
            open(device, autoConnect = false, REACH_OUT_TIMEOUT_MS, ConnectionState.Disconnected())
        } else {
            clearCharacteristics()
            gatt = connectGatt(device, autoConnect)
            quietGatt = gatt
        }
    }

    /** 停止背景嘗試。已經接通，或使用者看得到的連線，都不受影響。 */
    fun stopTryingQuietly() {
        if (isTryingQuietly) dropPending()
    }

    /**
     * 放掉還沒接通的連線。先 disconnect() 再 close()，系統才會取消這次要求；
     * 只 close() 的話，小米 Watch 5 可能會留著連線編號，用完後藍牙就沒有回應。
     */
    private fun dropPending() {
        if (isLinked) return
        connectTimeout?.cancel()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    /** 已經連上或正在連這支 iPhone。配對後它的位址可能和連線時不同，兩個都要比對。 */
    private fun isActive(device: BluetoothDevice): Boolean {
        val state = _connectionState.value
        return gatt != null && (gatt?.device?.address == device.address || isTarget(device)) &&
            (state is ConnectionState.Connected || state is ConnectionState.Connecting)
    }

    /** autoConnect 會一直等到 iPhone 回到範圍內；直接連線則應該有結果，等太久就改為 [onSilence]。 */
    private fun open(
        device: BluetoothDevice,
        autoConnect: Boolean,
        timeoutMs: Long = CONNECT_TIMEOUT_MS,
        onSilence: ConnectionState = ConnectionState.Error(context.getString(R.string.error_bluetooth_stuck))
    ) {
        _connectionState.value = ConnectionState.Connecting(device.displayName)

        // A new link starts from scratch: stale characteristics would make it skip the ANCS subscription.
        clearCharacteristics()
        // 先接上新的再放掉舊的：最後一個使用者離開時，系統會把連線切斷
        val previous = gatt
        gatt = connectGatt(device, autoConnect)
        previous?.close()

        connectTimeout?.cancel()
        if (autoConnect || gatt == null) return
        connectTimeout = scope.launch {
            delay(timeoutMs)
            // 小米 Watch 5 的藍牙堆疊用完連線編號後，不會回覆成功也不會回覆失敗
            Log.e(TAG, "No answer to the connection request")
            record(DiagnosticEvent.CONNECT_FAILED, null)
            gatt?.disconnect()
            gatt?.close()
            gatt = null
            _connectionState.value = onSilence
            if (autoReconnect) scheduleReconnect()
        }
    }

    /**
     * Reconnect to a previously bonded device using autoConnect.
     */
    fun reconnect(device: BluetoothDevice) {
        if (isActive(device)) {
            Log.d(TAG, "Already connected/connecting, skipping reconnect")
            return
        }

        reconnectJob?.cancel()
        this.targetDevice = device
        this.autoReconnect = true
        this.userDisconnected = false
        this.serviceDiscoveryRetries = 0
        open(device, autoConnect = true) // chipset whitelist, battery efficient
    }

    /**
     * GATT callbacks run on the main thread, like the coroutines that share this
     * class's state (characteristics, descriptor queue, reconnect job).
     * Null (Bluetooth off) is treated like a disconnect.
     */
    private fun connectGatt(device: BluetoothDevice, autoConnect: Boolean): BluetoothGatt? {
        val connection = device.connectGatt(
            context,
            autoConnect,
            gattCallback,
            BluetoothDevice.TRANSPORT_LE,
            BluetoothDevice.PHY_LE_1M_MASK,
            Handler(Looper.getMainLooper())
        )
        if (connection == null) {
            Log.w(TAG, "connectGatt failed (Bluetooth off?)")
            _connectionState.value = ConnectionState.Disconnected()
            if (autoReconnect) scheduleReconnect()
        }
        return connection
    }

    /**
     * Bluetooth was turned back on: reconnect right away instead of waiting for the backoff.
     * Falls back to the bonded iPhone when there is no target yet: a service started with
     * Bluetooth off sees no bonded devices, so it never set one.
     */
    fun onBluetoothOn() {
        if (userDisconnected || reconnectsByAdvertising) return
        val device = targetDevice ?: PairedIPhone.find(context) ?: return
        reconnectDelay = INITIAL_RECONNECT_DELAY_MS
        reconnect(device)
    }

    /** The stack is gone: our BluetoothGatt is dead and no disconnect callback will come. */
    fun onBluetoothOff() {
        reconnectJob?.cancel()
        connectTimeout?.cancel()
        movedTo = null
        clearCharacteristics()
        gatt?.close()
        gatt = null
        _connectionState.value = ConnectionState.Disconnected(context.getString(R.string.error_bluetooth_off))
    }

    /**
     * Write to the ANCS Control Point characteristic.
     */
    fun writeControlPoint(data: ByteArray): Boolean {
        val gatt = this.gatt ?: return false
        val char = controlPointChar ?: return false

        char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        char.value = data
        // 被系統拒絕的寫入不會有 callback，所以只在成功送出時記錄
        return gatt.writeCharacteristic(char).also { sent ->
            if (sent) lastControlPointCommand = data[0].toInt()
        }
    }

    /** Cached real device name read from GAP characteristic */
    private var cachedDeviceName: String? = null

    private fun resolveDeviceName(): String =
        cachedDeviceName ?: (targetDevice ?: gatt?.device)?.displayName ?: "iPhone"

    /**
     * Read the real device name from the GAP (Generic Access Profile) service.
     * The Device Name characteristic (0x2A00) contains the actual iPhone name
     * (e.g., "Karthik's iPhone Max") rather than the truncated BLE advertising name.
     */
    fun readGapDeviceName() {
        val gatt = this.gatt ?: return
        val gapServiceUuid = java.util.UUID.fromString("00001800-0000-1000-8000-00805f9b34fb")
        val deviceNameUuid = java.util.UUID.fromString("00002A00-0000-1000-8000-00805f9b34fb")
        val service = gatt.getService(gapServiceUuid) ?: return
        val char = service.getCharacteristic(deviceNameUuid) ?: return
        gatt.readCharacteristic(char)
        Log.i(TAG, "Reading GAP Device Name characteristic")
    }

    /**
     * Called from GattCallback when a characteristic read completes.
     * If it's the GAP Device Name, cache and broadcast it.
     */
    fun onCharacteristicRead(characteristicUuid: java.util.UUID, value: ByteArray) {
        val deviceNameUuid = java.util.UUID.fromString("00002A00-0000-1000-8000-00805f9b34fb")
        if (characteristicUuid == deviceNameUuid) {
            val name = String(value, Charsets.UTF_8)
            if (name.isNotBlank() && !isTruncatedBleName(name)) {
                cachedDeviceName = name
                Log.i(TAG, "GAP Device Name received")
                _connectionState.value = ConnectionState.Connected(name)
                onDeviceNameResolved?.invoke(name)
            }
        }
    }

    /** Callback to notify the UI when the real device name is resolved */
    var onDeviceNameResolved: ((String) -> Unit)? = null

    /**
     * Read the companion app's status characteristic to notify the iPhone app
     * that the watch has connected. This triggers didReceiveRead on the iOS side.
     */
    private fun readCompanionStatus() {
        val gatt = this.gatt ?: return
        val companionServiceUuid = java.util.UUID.fromString("A0E3D5B1-4C6F-4E8A-9B2D-7F1E3A5C8D0B")
        val statusCharUuid = java.util.UUID.fromString("A0E3D5B2-4C6F-4E8A-9B2D-7F1E3A5C8D0B")
        val service = gatt.getService(companionServiceUuid)
        if (service != null) {
            val char = service.getCharacteristic(statusCharUuid)
            if (char != null) {
                gatt.readCharacteristic(char)
                Log.i(TAG, "Reading companion status characteristic to notify iPhone app")
            } else {
                Log.d(TAG, "Companion status characteristic not found")
            }
        } else {
            Log.d(TAG, "Companion service not found — iPhone companion app may not be running")
        }
    }

    /**
     * Subscribe to the call state characteristic from the iOS companion app.
     * When enabled, the companion pushes real-time call state (ringing/active/ended).
     */
    fun subscribeToCallState() {
        val gatt = this.gatt ?: return
        val service = gatt.getService(AncsConstants.COMPANION_SERVICE_UUID) ?: run {
            Log.d(TAG, "subscribeToCallState: companion service not found")
            return
        }
        val char = service.getCharacteristic(AncsConstants.CALL_STATE_CHARACTERISTIC_UUID) ?: run {
            Log.d(TAG, "subscribeToCallState: call state characteristic not found")
            return
        }
        subscribeToCharacteristic(char)
        Log.i(TAG, "Subscribing to call state characteristic")
    }

    /**
     * Write quick reply payload to the iPhone companion app via BLE.
     * Format: "callerName|replyMessage"
     *
     * @return whether the write was sent; false while another GATT operation is in flight
     */
    fun writeQuickReply(payload: String): Boolean {
        val gatt = this.gatt ?: run {
            Log.e(TAG, "writeQuickReply: no GATT connection")
            return false
        }
        val service = gatt.getService(AncsConstants.COMPANION_SERVICE_UUID) ?: run {
            Log.e(TAG, "writeQuickReply: companion service not found")
            return false
        }
        val char = service.getCharacteristic(AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID) ?: run {
            Log.e(TAG, "writeQuickReply: quick reply characteristic not found")
            return false
        }
        val data = payload.toByteArray(Charsets.UTF_8)
        char.value = data
        char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val success = gatt.writeCharacteristic(char)
        Log.i(TAG, "writeQuickReply: wrote ${data.size} bytes, success=$success")
        return success
    }

    fun disconnect() {
        autoReconnect = false
        userDisconnected = true
        reconnectJob?.cancel()
        connectTimeout?.cancel()
        movedTo = null
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        clearCharacteristics()
        targetDevice = null
        _connectionState.value = ConnectionState.Idle
    }

    private fun subscribeToCharacteristic(characteristic: BluetoothGattCharacteristic) {
        val gatt = this.gatt ?: return

        gatt.setCharacteristicNotification(characteristic, true)

        val descriptor = characteristic.getDescriptor(AncsConstants.CCCD_UUID)
        if (descriptor == null) {
            Log.e(TAG, "CCCD not found for ${characteristic.uuid}")
            return
        }

        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE

        // Queue the write since BLE only allows one outstanding GATT operation at a time
        descriptorWriteQueue.add(characteristic to descriptor)
        if (!isWritingDescriptor) {
            processDescriptorWriteQueue()
        }
    }

    private fun processDescriptorWriteQueue() {
        if (descriptorWriteQueue.isEmpty()) return
        val gatt = this.gatt ?: return
        val entry = descriptorWriteQueue.poll() ?: return
        isWritingDescriptor = true
        if (!gatt.writeDescriptor(entry.second)) {
            // The stack is busy with another GATT operation (a read, an ANCS request), so
            // no callback will come and the queue would stall. Try again shortly.
            Log.w(TAG, "writeDescriptor rejected for ${entry.first.uuid}, retrying")
            scope.launch {
                delay(300)
                if (this@BleConnectionManager.gatt === gatt) {
                    descriptorWriteQueue.addFirst(entry)
                    isWritingDescriptor = false
                    processDescriptorWriteQueue()
                }
            }
        }
    }

    /** In [ReconnectMode.ADVERTISE] the iPhone reconnects to us; AncsService advertises for it. */
    private val reconnectsByAdvertising: Boolean
        get() = ReconnectMode.get(context) == ReconnectMode.ADVERTISE

    private fun scheduleReconnect() {
        if (reconnectsByAdvertising) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            Log.i(TAG, "Scheduling reconnect in ${reconnectDelay}ms")
            delay(nextReconnectDelay())
            targetDevice?.let { reconnect(it) }
        }
    }

    private fun nextReconnectDelay(): Long =
        reconnectDelay.also { reconnectDelay = (it * 2).coerceAtMost(MAX_RECONNECT_DELAY_MS) }

    private fun clearCharacteristics() {
        notificationSourceChar = null
        controlPointChar = null
        dataSourceChar = null
        descriptorWriteQueue.clear()
        isWritingDescriptor = false
        ams.reset()
    }

    fun destroy() {
        autoReconnect = false
        reconnectJob?.cancel()
        connectTimeout?.cancel()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }
}
