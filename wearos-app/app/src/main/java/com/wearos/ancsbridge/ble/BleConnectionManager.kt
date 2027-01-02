package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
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
import java.util.UUID

/**
 * 訂閱成功了一次。
 * @param isSameLink 在同一條連線上重新訂閱的，不是重新連線
 */
data class Subscription(val number: Int, val isSameLink: Boolean)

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
        // 正常 3–8 秒就能讀到服務
        private const val SILENT_LINK_TIMEOUT_MS = 15_000L
        // 探索服務加上訂閱通常只要幾秒
        private const val SUBSCRIBE_TIMEOUT_MS = 20_000L
        // 連線還在，換用新位址應該馬上就接上
        private const val MOVED_LINK_TIMEOUT_MS = 10_000L
        // iPhone 就在旁邊時幾秒內會有結果；再等下去，使用者會以為按了沒反應
        /** Without these there is no ANCS session. */
        private val REQUIRED = setOf(AncsConstants.DATA_SOURCE_UUID, AncsConstants.NOTIFICATION_SOURCE_UUID)
        private const val REACH_OUT_TIMEOUT_MS = 15_000L
        /** 要求斷線後，系統多久沒有回覆就自己放掉。 */
        private const val DISCONNECT_TIMEOUT_MS = 5_000L
        private const val MAX_QUICK_RETRIES = 3
        private const val QUICK_RETRY_DELAY_MS = 500L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    /** 第幾個 ANCS 工作階段；null 表示現在沒有訂閱。編號、按鈕與排隊中的通知都只屬於一個工作階段。 */
    private val _session = MutableStateFlow<Subscription?>(null)
    val session: StateFlow<Subscription?> = _session.asStateFlow()
    private var sessions = 0

    // 不設上限：剛連上時，iPhone 會把通知中心的上百則一口氣送來，放不下的會直接消失
    private val _notificationSourceEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = Int.MAX_VALUE)
    val notificationSourceEvents: SharedFlow<ByteArray> = _notificationSourceEvents.asSharedFlow()

    private val _dataSourceEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = Int.MAX_VALUE)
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

    private var quickRetries = 0

    private var connectTimeout: Job? = null

    /** 接通後等 iPhone 回應，之後等第一次訂閱完成，見 [giveUpSilentLink]。 */
    private var silenceTimeout: Job? = null

    val linkWatcher = LinkWatcher(scope, ::followNewAddress)

    /** 已經接通的連線。[gatt] 不等於它時，表示還在等 iPhone 回應。 */
    private var linkedGatt: BluetoothGatt? = null
    val isLinked: Boolean get() = gatt != null && gatt === linkedGatt

    /** 這次已經接通過，正在往「開始收通知」前進；中間可能短暫斷線再接上。 */
    val isGettingThrough: Boolean
        get() = isLinked || linkedGatt != null && _connectionState.value is ConnectionState.Connecting

    /** 背景嘗試中的連線。接通以前不改變畫面，否則會一直在「正在連線」和「尚未連上」之間跳動。 */
    private var quietGatt: BluetoothGatt? = null
    val isTryingQuietly: Boolean get() = gatt != null && gatt === quietGatt

    /** 有連線，或正在進行使用者看得到的連線。背景不能插手。 */
    val isBusy: Boolean get() = gatt != null && !isTryingQuietly

    /** 有沒有 iPhone 會自己連回來。剛配對完、還沒開始收通知就斷線時也算。 */
    val expectsIPhone: Boolean get() = bondCompleted || PairedIPhone.isKnown(context)

    private val subscriptions = SubscriptionQueue(scope, ::onSubscriptionRefused) { gatt }
    private val companion = CompanionClient(subscriptions) { gatt }
    private val gapName = GapDeviceName { gatt }
    private val subscriptionReader = SubscriptionReader { gatt }
    private val resubscription = Resubscription(
        scope,
        forget = ::forgetServices,
        search = { gatt?.discoverServices() == true },
        onSlow = {
            ams.dropKeptState()
            _connectionState.value = ConnectionState.Connecting(resolveDeviceName())
        },
        giveUp = { gatt?.let(::giveUpSilentLink) }
    )

    /** 配對後正在訂閱時，iPhone 的服務又改變了。 */
    private var changedWhilePairing = false

    /** 訂閱 ANCS 之後才恢復的：iPhone App 的通話狀態與音樂。 */
    private var optionalServices: Job? = null

    val silentLinkPause = SilentLinkPause()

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
            if (!PairedIPhone.isSaved(context, device)) awaitingFirstSession = true
            PairedIPhone.remember(context, device, linkedAs = gatt?.device)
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
            // 配對可能改掛在別的位址名下，所以也要看還認不認得 iPhone
            val isGone = isTarget(device) || bondCompleted && !PairedIPhone.isKnown(context)
            // 重新配對時，系統會先移除舊的配對，這時不能中斷
            if (isGone && _connectionState.value !is ConnectionState.Bonding) {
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
            giveUpAfter(SILENT_LINK_TIMEOUT_MS, gatt)
            linkWatcher.onReached(gatt.device)

            // Request higher MTU for less fragmentation
            gatt.requestMtu(TARGET_MTU)
        },
        onDisconnected = { gatt, status ->
            Log.i(TAG, "Disconnected, status=$status")
            gatt.close()
            if (gatt !== this.gatt) return@GattCallback
            connectTimeout?.cancel()
            silenceTimeout?.cancel()
            clearCharacteristics()
            if (!isLinked) record(DiagnosticEvent.CONNECT_FAILED, status)
            val wasQuiet = isTryingQuietly
            val wasUnused = isLinked && gatt.services.isEmpty()
            this.gatt = null
            if (wasQuiet) return@GattCallback // 背景會再試，畫面不變
            if (wasUnused && movedTo == null && retryAtOnce()) return@GattCallback
            // 換位址途中斷線不影響配對，等結果出來再重新連線
            if (movedTo != null) awaitMovedPairing(gatt.device) else onLinkLost()
        },
        onServicesDiscoveredCallback = { gatt, status ->
            if (resubscription.isPausing) return@GattCallback // 服務又改變了，這次找到的已經不能用
            // 這次連線可能尋找兩次（MTU 回報了兩次）。已經開始訂閱的話，計時的是訂閱，不能停掉
            if (notificationSourceChar == null) silenceTimeout?.cancel()
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Service discovery failed: $status")
                if (resubscription.isActive) return@GattCallback resubscription.request()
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
                if (resubscription.isActive) resubscription.awaitAncs() else retryWithoutAncs(gatt)
                return@GattCallback
            }

            // ANCS service found — get characteristics
            Log.i(TAG, "ANCS service found!")
            serviceDiscoveryRetries = 0

            // If already subscribed (rediscovery for companion service), just read companion
            if (notificationSourceChar != null && dataSourceChar != null) {
                Log.i(TAG, "ANCS already subscribed, checking companion service")
                companion.readStatus()
                return@GattCallback
            }

            subscribe(gatt, ancsService)
        },
        onNotificationSourceChanged = { data ->
            _notificationSourceEvents.tryEmit(data)
        },
        onDataSourceChanged = { data ->
            _dataSourceEvents.tryEmit(data)
        },
        onDescriptorWritten = { descriptor, status ->
            val written = subscriptions.onWritten(descriptor.characteristic.uuid) ?: return@GattCallback // 服務改變之前送出的
            // 沒取消成功也沒關係：本來就沒有訂閱的話，iPhone 可能會拒絕
            if (!written.enables) return@GattCallback dataSourceChar?.let(::subscribeTo) ?: Unit
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.e(TAG, "Descriptor write failed: $status for ${descriptor.characteristic.uuid}, bond=${gatt?.device?.bondState}")
                return@GattCallback onSubscriptionRefused(descriptor.characteristic.uuid)
            }

            val charUuid = descriptor.characteristic.uuid
            when (charUuid) {
                AncsConstants.DATA_SOURCE_UUID -> {
                    Log.i(TAG, "Subscribed to Data Source, now subscribing to Notification Source")
                    notificationSourceChar?.let(::subscribeTo)
                }
                AncsConstants.NOTIFICATION_SOURCE_UUID -> {
                    Log.i(TAG, "Subscribed to Notification Source — ANCS session active!")
                    silenceTimeout?.cancel()
                    targetDevice?.let { PairedIPhone.remember(context, it, linkedAs = gatt?.device) }
                    awaitingFirstSession = false
                    quickRetries = 0
                    // The bonded-but-no-ANCS retry connects with autoReconnect off; a working
                    // session should reconnect on its own again.
                    if (targetDevice != null) autoReconnect = true
                    // 訂閱成功才算恢復正常。只看藍牙連上就歸零的話，看不到 ANCS 時會每隔幾秒重連，一直耗電
                    reconnectDelay = INITIAL_RECONNECT_DELAY_MS
                    // Show initial name (may be truncated BLE name)
                    val deviceName = resolveDeviceName()
                    _session.value = Subscription(++sessions, isSameLink = resubscription.isActive)
                    resubscription.onSubscribed()
                    _connectionState.value = ConnectionState.Connected(deviceName)
                    if (changedWhilePairing) return@GattCallback resubscription.request()
                    // Read the real iPhone name from GAP service
                    gapName.read()
                    // Read companion status to notify iPhone app
                    companion.readStatus()
                    // Subscribe to call state from companion app (if available)
                    optionalServices = scope.launch {
                        delay(500) // Small delay to avoid GATT queue congestion
                        companion.subscribeToCallState()
                        // Then set up music control (AMS), once the reads above have settled
                        delay(1000)
                        this@BleConnectionManager.gatt?.let { g ->
                            ams.attach(g).forEach { subscriptions.add(it) }
                        }
                    }
                }
                AmsConstants.ENTITY_UPDATE_UUID -> ams.onEntityUpdateSubscribed()
            }

            // Process next queued descriptor write
            subscriptions.next()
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
            // After MTU negotiation, discover services.
            // 同一次連線可能收到不只一次回報。找到 ANCS 後不能再找：尋找期間系統會丟掉送來的通知
            if (notificationSourceChar == null && !resubscription.isActive) gatt?.discoverServices()
        },
        onCharacteristicReadCallback = { characteristic, value ->
            val name = gapName.onRead(characteristic.uuid, value)
            // 結果可能在服務改變之後才到，那時已經收不到通知
            if (name != null && _connectionState.value is ConnectionState.Connected) {
                _connectionState.value = ConnectionState.Connected(name)
            }
        },
        onCallStateChanged = { data ->
            _callStateEvents.tryEmit(data)
        },
        onOtherCharacteristicChanged = { uuid, data ->
            ams.onCharacteristicChanged(uuid, data)
        },
        onServicesChanged = { gatt ->
            if (notificationSourceChar != null) record(DiagnosticEvent.SERVICES_CHANGED, null)
            // ANCS 不保證一直存在（例如 iPhone 重新開機後還沒解鎖）。它出現時 iPhone 會通知，不必等下一次重連
            when {
                notificationSourceChar == null && !resubscription.isActive -> gatt.discoverServices()
                // 配對途中不能打斷，等訂閱完成再重來
                _connectionState.value is ConnectionState.Bonding || movedTo != null -> changedWhilePairing = true
                else -> resubscription.request()
            }
        }
    ).also {
        it.isCurrent = { link -> link === gatt }
        it.onDescriptorReadCallback = subscriptionReader::onRead
    }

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
        resubscription.cancel() // 配對有自己的時限
        _session.value = null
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
     * 開始訂閱。Data Source 要先訂閱（Apple 的要求），完成後才訂閱 Notification Source。
     *
     * 重新訂閱時先取消 Notification Source：取消才會結束舊的工作階段（Apple 的規格），
     * 之後 iPhone 把通知中心重列一次，中間漏掉的才補得回來。
     */
    private fun subscribe(gatt: BluetoothGatt, ancs: BluetoothGattService) {
        notificationSourceChar = ancs.getCharacteristic(AncsConstants.NOTIFICATION_SOURCE_UUID)
        controlPointChar = ancs.getCharacteristic(AncsConstants.CONTROL_POINT_UUID)
        dataSourceChar = ancs.getCharacteristic(AncsConstants.DATA_SOURCE_UUID)

        // 少了 Control Point 的話訂閱得到，但要不到任何內容
        if (notificationSourceChar == null || dataSourceChar == null || controlPointChar == null) {
            Log.e(TAG, "Missing ANCS characteristics")
            if (resubscription.isActive) return resubscription.request()
            _connectionState.value = ConnectionState.Error(context.getString(R.string.error_ancs_incomplete))
            gatt.disconnect() // 留著連線的話，之後按「重新連線」會以為還連著而沒有動作
            return
        }
        if (resubscription.isActive) {
            if (!subscriptions.remove(notificationSourceChar!!)) onSubscribeFailed()
            return
        }
        // 配對途中有自己的時限，見 [subscribeAfterBonding]
        if (_connectionState.value is ConnectionState.Connecting) {
            giveUpAfter(SUBSCRIBE_TIMEOUT_MS, gatt)
        }
        subscribeTo(dataSourceChar!!)
    }

    private fun subscribeTo(characteristic: BluetoothGattCharacteristic) {
        if (!subscriptions.add(characteristic, isRequired = true)) onSubscribeFailed()
    }

    /** 音樂與通話狀態沒有也沒關係，跳過它，後面的才輪得到。 */
    private fun onSubscriptionRefused(uuid: UUID) {
        if (uuid in REQUIRED) return onSubscribeFailed()
        if (uuid == AmsConstants.ENTITY_UPDATE_UUID) ams.dropKeptState() // 之後不會再更新
        subscriptions.next()
    }

    /** 沒有這一項就收不到通知。重新訂閱時先在同一條連線上再試，第一次就失敗則斷線重來。 */
    private fun onSubscribeFailed() {
        if (resubscription.isActive) resubscription.request() else gatt?.disconnect()
    }

    private fun giveUpAfter(ms: Long, link: BluetoothGatt) {
        silenceTimeout?.cancel()
        silenceTimeout = scope.launch {
            delay(ms)
            giveUpSilentLink(link)
        }
    }

    /**
     * 接通了，但 iPhone 一直沒有回應。不放掉的話會永遠停在「正在連線」。放掉後等 iPhone 自己連回來。
     */
    private fun giveUpSilentLink(link: BluetoothGatt) {
        if (gatt !== link) return
        Log.w(TAG, "Linked, but no answer from ${link.device.logId}")
        record(DiagnosticEvent.CONNECT_FAILED, null)
        silentLinkPause.onSilent()
        gatt = null // 先放掉，接下來的斷線通知才不會被當成「剛接通就斷線」而馬上重連
        link.disconnect()
        link.close()
        clearCharacteristics()
        onLinkLost()
    }

    /**
     * 主動去連 [old] 接通了，系統卻說接通的是 [new]：那是同一支 iPhone 現在的位址，改用它。
     *
     * 要先放掉舊的連線：iPhone 還連著時，用另一個位址提出的要求不會有任何回應（實測白等 15 秒）。
     * 斷線後由 [retryAtOnce] 用新的位址去連；已經斷線的話，它也已經排定了。
     */
    private fun followNewAddress(old: BluetoothDevice, new: BluetoothDevice) {
        PairedIPhone.remember(context, new, linkedAs = old)
        targetDevice = new
        gatt?.disconnect()
    }

    /**
     * 配對完成，沿用原本的連線訂閱。位址換過也一樣：iPhone 還在同一條連線上，1.0.2 實測訂閱得到。
     * 一直沒有結果時，才用新位址另外連。
     */
    private fun subscribeAfterBonding(device: BluetoothDevice) {
        val link = gatt ?: return onLinkLost()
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

    /**
     * 小米 Watch 5 常在接通後幾毫秒內就斷線，還來不及讀取服務；馬上再連一次通常就好。
     * 一直這樣才算失敗。
     */
    private fun retryAtOnce(): Boolean {
        if (quickRetries >= MAX_QUICK_RETRIES) return false
        quickRetries++
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(QUICK_RETRY_DELAY_MS)
            val device = targetDevice
            if (gatt == null && device != null) {
                open(device, autoConnect = false, REACH_OUT_TIMEOUT_MS, ConnectionState.Disconnected())
            }
        }
        return true
    }

    private fun onLinkLost() {
        _connectionState.value = ConnectionState.Disconnected()
        if (autoReconnect && targetDevice != null) scheduleReconnect()
    }

    /**
     * 小米 Watch 5 偶爾會誤報失敗。不能因為對方接受訂閱就當作配對成功：真的 iPhone 會擋下沒有配對的手錶，
     * 但假冒的裝置可以照樣接受。系統裡有配對的話，就在背景等 iPhone 回來，由系統用金鑰確認是它（[LinkWatcher]）。
     */
    private fun failPairing(reason: String) {
        Log.e(TAG, "Pairing failed: $reason")
        disconnect() // 會把狀態設為 Idle，所以原因要在它之後才顯示
        if (isXiaomiWatch5 && PairedIPhone.isKnown(context)) allowReconnect()
        _connectionState.value = ConnectionState.Error(context.getString(R.string.error_pairing_failed))
    }

    /** 已配對，卻看不到 ANCS。 */
    private fun retryWithoutAncs(gatt: BluetoothGatt) {
        val device = targetDevice ?: gatt.device // 連線可能還沿用配對前的位址
        if (PairedIPhone.isSaved(context, device) && !awaitingFirstSession) {
            // 曾經正常使用的 iPhone 不能放棄：可能只是還沒解鎖。保持連線等它通知；
            // 等不到就斷線重來，間隔逐次拉長
            Log.w(TAG, "ANCS not offered by the known iPhone, waiting")
            reconnectJob?.cancel()
            reconnectJob = scope.launch {
                delay(nextReconnectDelay())
                // 重新訂閱時也沒有，但那是 ANCS 出現過之後的事，有自己的時限
                if (this@BleConnectionManager.gatt === gatt && notificationSourceChar == null && !resubscription.isActive) {
                    gatt.disconnect()
                }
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

        reconnectJob?.cancel()
        this.autoReconnect = autoReconnect
        this.userDisconnected = false
        this.targetDevice = device
        this.serviceDiscoveryRetries = 0
        this.quickRetries = 0
        linkWatcher.reachOutTo(null)
        // 記住的 iPhone 已經配對過；它的位址可能查不到配對，再要求一次會失敗
        this.bondCompleted = PairedIPhone.isSaved(context, device)
        this.movedTo = null
        open(device, autoConnect = false) // faster initial connection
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
        // 剛接通就斷線、馬上要重試時，背景也不能插手，否則重試會被跳過，永遠停在「正在連線」
        if (isLinked || quietly && isGettingThrough) return
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter?.isEnabled != true) {
            // 使用者按了「重新連線」，要說出為什麼沒有動作
            if (!quietly) _connectionState.value = ConnectionState.Disconnected(context.getString(R.string.error_bluetooth_off))
            return
        }
        val linked = PairedIPhone.linkedToSystem(context)
        val device = linked ?: PairedIPhone.find(context) ?: return
        val showsProgress = !quietly || isBusy
        record(DiagnosticEvent.REACHED_OUT, device.kindCode)
        dropPending()
        targetDevice = device
        bondCompleted = true
        quickRetries = 0
        // 早就接通的話，系統不會再廣播一次；這時看到的廣播是別人的
        linkWatcher.reachOutTo(device.takeIf { linked == null })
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
        linkedGatt = null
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
        if (PairedIPhone.isSaved(context, device)) bondCompleted = true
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
        linkWatcher.onConnecting(device)
        val connection = device.withAddressType(context).connectGatt(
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
        silenceTimeout?.cancel()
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

    /** 已連線卻收不到通知：在同一條連線上重新尋找服務並訂閱，iPhone 會把通知中心重列一次。 */
    fun resubscribe() {
        // 沒有工作階段時，正在做的事本來就會訂閱
        if (_session.value != null) resubscription.request()
    }

    /** 重新訂閱也收不到：放掉這條連線，照平常斷線後的方式重新連線。 */
    fun startOver() {
        val link = gatt ?: return
        link.disconnect()
        giveUpAfter(DISCONNECT_TIMEOUT_MS, link)
    }

    /** iPhone 上的通知訂閱是不是還開著。 */
    internal suspend fun readSubscription(): SubscriptionReader.State =
        notificationSourceChar?.let { subscriptionReader.read(it) } ?: SubscriptionReader.State.UNKNOWN

    private fun resolveDeviceName(): String =
        gapName.known ?: (targetDevice ?: gatt?.device)?.displayName ?: "iPhone"

    /** @return whether the write was sent; false while another GATT operation is in flight */
    fun writeQuickReply(payload: String): Boolean = companion.writeQuickReply(payload)

    fun disconnect() {
        autoReconnect = false
        userDisconnected = true
        reconnectJob?.cancel()
        connectTimeout?.cancel()
        silenceTimeout?.cancel()
        movedTo = null
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        clearCharacteristics()
        targetDevice = null
        _connectionState.value = ConnectionState.Idle
    }

    /** In [ReconnectMode.ADVERTISE] the iPhone reconnects to us; AncsService advertises for it. */
    private val reconnectsByAdvertising: Boolean
        get() = ReconnectMode.get(context) == ReconnectMode.ADVERTISE

    private fun scheduleReconnect() {
        if (reconnectsByAdvertising) return
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            Log.i(TAG, "Scheduling reconnect in ${reconnectDelay}ms")
            delay(maxOf(nextReconnectDelay(), silentLinkPause.remainingMs))
            targetDevice?.let { reconnect(it) }
        }
    }

    private fun nextReconnectDelay(): Long =
        reconnectDelay.also { reconnectDelay = (it * 2).coerceAtMost(MAX_RECONNECT_DELAY_MS) }

    private fun clearCharacteristics() {
        resubscription.cancel()
        forgetServices()
    }

    /** 找到的服務與訂閱都作廢，連線還在。 */
    private fun forgetServices() {
        silenceTimeout?.cancel()
        optionalServices?.cancel()
        changedWhilePairing = false
        notificationSourceChar = null
        controlPointChar = null
        dataSourceChar = null
        subscriptions.clear()
        _session.value = null
        ams.reset(keepState = resubscription.isBrief)
    }

    fun destroy() {
        autoReconnect = false
        reconnectJob?.cancel()
        connectTimeout?.cancel()
        clearCharacteristics()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }
}
