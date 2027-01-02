package com.wearos.ancsbridge.ancs

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Vibrator
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ams.AmsMediaSession
import com.wearos.ancsbridge.ble.AncsAdvertiser
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.BleScanner
import com.wearos.ancsbridge.ble.BondStateReceiver
import com.wearos.ancsbridge.ble.IPhoneWaiter
import com.wearos.ancsbridge.ble.LinkWatcher
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.LastTime
import com.wearos.ancsbridge.diagnostics.Moment
import com.wearos.ancsbridge.diagnostics.lastExit
import com.wearos.ancsbridge.diagnostics.readStartMarks
import com.wearos.ancsbridge.diagnostics.startReason
import com.wearos.ancsbridge.model.AncsEvent
import com.wearos.ancsbridge.model.AncsNotification
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.notification.Avatar
import com.wearos.ancsbridge.notification.Delivery
import com.wearos.ancsbridge.notification.HistoryItem
import com.wearos.ancsbridge.notification.NotificationPlan
import com.wearos.ancsbridge.notification.planNotification
import com.wearos.ancsbridge.ui.ActiveCallActivity
import com.wearos.ancsbridge.ui.IncomingCallActivity
import com.wearos.ancsbridge.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.time.LocalTime

/**
 * Foreground service that manages the BLE connection to iPhone and ANCS notification pipeline.
 *
 * Pipeline: BLE scan → connect → bond → subscribe → receive NS events →
 *           fetch attributes via CP → parse DS response → post Android notification
 */
@SuppressLint("MissingPermission")
class AncsService : Service() {

    companion object {
        private const val TAG = "AncsService"
        const val SERVICE_NOTIFICATION_ID = 1

        const val ACTION_START = "com.wearos.ancsbridge.START"
        const val ACTION_STOP = "com.wearos.ancsbridge.STOP"
        const val ACTION_CONNECT = "com.wearos.ancsbridge.CONNECT"
        const val ACTION_DISCONNECT = "com.wearos.ancsbridge.DISCONNECT"
        const val ACTION_RECONNECT = "com.wearos.ancsbridge.RECONNECT"
        const val ACTION_PERFORM_NOTIFICATION_ACTION = "com.wearos.ancsbridge.PERFORM_ACTION"
        const val ACTION_SEND_QUICK_REPLY = "com.wearos.ancsbridge.QUICK_REPLY"
        const val ACTION_CLEAR_ALL = "com.wearos.ancsbridge.CLEAR_ALL"
        const val EXTRA_DEVICE_ADDRESS = "device_address"
        const val EXTRA_ACTION_ID = "action_id"
        /** 使用者按了「重新連線」，不是開機或更新後自動恢復。 */
        const val EXTRA_ASKED_BY_USER = "asked_by_user"
        const val EXTRA_QUICK_REPLY_TEXT = "quick_reply_text"
        const val NOTIFICATION_ID_CALL = 999
        private const val WRITE_ATTEMPTS = 5
        private const val WRITE_RETRY_DELAY_MS = 200L
        private const val READ_ATTEMPTS = 3
        private const val READ_RETRY_DELAY_MS = 1_000L
        // App 名稱只是輔助資訊，等太久會拖慢通知，寧可先用內建名稱
        private const val APP_NAME_TIMEOUT_MS = 1_500L
        private const val STABLE_CONNECTION_MS = 60_000L
        private const val NO_CALL = -1L
        private const val UNLISTED_UPDATE_DELAY_MS = 1_000L

        /** Shared connection state observable by the ViewModel */
        private val _sharedConnectionState = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
        val sharedConnectionState: StateFlow<ConnectionState> = _sharedConnectionState.asStateFlow()

        private var pausedCheck: () -> Boolean = { true }

        private val _isNotReceiving = MutableStateFlow(false)

        /** 已連線，卻確定收不到通知，而且自動恢復的次數用完了。要請使用者處理。 */
        val isNotReceiving: StateFlow<Boolean> = _isNotReceiving.asStateFlow()

        private var openedListener: () -> Unit = {}

        /** 使用者打開了 App。只是通知正在執行的服務，不會啟動它。 */
        fun onAppOpened() = openedListener()

        /**
         * 服務沒有在執行，或已經中斷而不會等 iPhone 回來：按了「中斷連線」、清除所有資料，或配對失敗。
         * 從 [sharedConnectionState] 看不出來，配對失敗與關過藍牙後，狀態和還在等的時候一樣。
         */
        val isPaused: Boolean get() = pausedCheck()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var connectionManager: BleConnectionManager
    private lateinit var scanner: BleScanner
    private lateinit var advertiser: AncsAdvertiser
    private lateinit var waiter: IPhoneWaiter
    private lateinit var notificationManager: NotificationManager
    private lateinit var vibrator: Vibrator
    private lateinit var amsMediaSession: AmsMediaSession

    private val requester = AncsRequester { data -> writeControlPointWithRetry(data) }
    private val linkKeeper = LinkKeeper(
        scope,
        LinkProbe({ connectionManager.ancs.readSubscription() }, requester, onPassed = { connectionManager.silentLinkPause.reset() }),
        isInCall = { callUid != NO_CALL || ongoingCallUid != NO_CALL },
        waiting = { unfinishedEvents.mapTo(HashSet()) { it.event.notificationUid } },
        renew = { isNewLink -> if (isNewLink) connectionManager.startOver() else connectionManager.resubscribe() },
        diagnostics = { diagnostics }
    )
    private val redeliveryFilter = RedeliveryFilter()
    private val app get() = application as AncsApplication
    private val settings get() = app.notificationSettings.settings.value
    private val diagnostics get() = app.diagnostics
    private var isStartReasonKnown = false

    private lateinit var shownNotifications: ShownNotifications
    private lateinit var missedMessages: MissedMessages

    // 目前（或最近一次）的 ANCS 連線；通知編號只在同一次連線內有效
    private var session = AncsSession(startedAt = 0)
    private var isSessionActive = false
    private var sessionEndedAt = 0L
    private var wasConnected = false

    /** iPhone 列出來電的編號。接聽後它仍列為來電，直到掛斷。 */
    private var callUid = NO_CALL

    private val handledCalls = HandledCalls()

    /** ANCS uid of the "call in progress" notification, shown as an ongoing activity */
    private var ongoingCallUid = NO_CALL

    // 記下事件所屬的連線，斷線後排隊中的舊事件就不會再拿去查詢。
    private val eventQueue = ReadingQueue<QueuedEvent>()

    // 排隊中、處理中與等待重試的事件。讀取內容和 App 名稱都要等 iPhone 回應，這段期間通知可能已在 iPhone 上被清除。
    private val unfinishedEvents = mutableListOf<QueuedEvent>()
    private val missedBatch = MissedBatch()
    private var unlistedUpdate: Job? = null

    /** 決定要列出、還沒輪到的補收訊息。 */
    private val missedToShow = ArrayDeque<MissedBatch.Message>()

    private class QueuedEvent(val event: AncsEvent, val session: AncsSession) {
        /** 收到事件的時間。前面排隊的多，或 iPhone 停住不回答時，讀到內容可能是好幾分鐘後。 */
        val receivedAt = Moment.now()
        var isRemoved = false
        var failedReads = 0

        /** 可以晚一點讀。電話不行。 */
        val isOld = event.isPreExisting && !event.isIncomingCall && !event.isOngoingCall

        /** 斷線期間收到的，現在才補上。 */
        var isMissed = false
    }

    /** 已被清除，或屬於先前的連線：編號已失效，顯示出來也無法操作，之後更不會有人來移除它。 */
    private fun isStale(queued: QueuedEvent) =
        queued.isRemoved || !isSessionActive || queued.session !== session

    private fun dropUnfinished(uid: Long) =
        unfinishedEvents.filter { it.event.notificationUid == uid }.forEach { it.isRemoved = true }

    override fun onCreate() {
        super.onCreate()
        connectionManager = BleConnectionManager(this, diagnostics::record)
        scanner = BleScanner(this)
        advertiser = (application as AncsApplication).advertiser
        pausedCheck = { connectionManager.isUserDisconnected }
        openedListener = { linkKeeper.look(isOpened = true) }
        waiter = IPhoneWaiter(this, scope, connectionManager, advertiser, diagnostics::record)
        notificationManager = getSystemService(NotificationManager::class.java)
        shownNotifications = ShownNotifications(this, ShownNotifications.CAPACITY, app.messageGroup)
        missedMessages = MissedMessages(this)
        vibrator = getSystemService(Vibrator::class.java)

        // Register bond state receiver
        registerReceiver(connectionManager.bondStateReceiver, BondStateReceiver.intentFilter)
        registerReceiver(connectionManager.linkWatcher, LinkWatcher.intentFilter)
        // Reset on Bluetooth off, reconnect as soon as it comes back on
        registerReceiver(bluetoothStateReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))

        // Register PhoneAccount for Telecom framework integration
        // This lets us show incoming calls via the system call UI
        AncsConnectionService.registerPhoneAccount(this)

        startForeground(SERVICE_NOTIFICATION_ID, buildServiceNotification(getString(R.string.status_starting)))
        diagnostics.serviceStarted(
            getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 1..100 },
            readStartMarks(this)
        ) { since -> lastExit(this, since) }

        // Listen for Notification Source events
        scope.launch {
            connectionManager.ancs.notificationSourceEvents.collect { data ->
                handleNotificationSourceEvent(data)
            }
        }

        // Listen for Data Source events
        scope.launch {
            connectionManager.ancs.dataSourceEvents.collect { data -> requester.onDataSource(data) }
        }
        scope.launch {
            connectionManager.ancs.readRequestRejections.collect { requester.onRequestRejected() }
        }
        scope.launch {
            connectionManager.quickReplyFailures.collect { reportFailedAction() }
        }

        // Listen for companion app call state events (Live Call Status feature)
        scope.launch {
            connectionManager.callStateEvents.collect { data ->
                handleCompanionCallState(data)
            }
        }

        // 每次訂閱成功就是新的工作階段，但不一定重新連線過：iPhone 的服務改變後，是在同一條連線上重新訂閱
        scope.launch {
            connectionManager.session.collectLatest { subscription ->
                if (isSessionActive) endSession()
                if (subscription != null) runSession(subscription.isSameLink)
            }
        }

        // Update service notification and shared state based on connection state
        scope.launch {
            connectionManager.connectionState.collectLatest { state ->
                // Publish to shared flow so ViewModel can observe
                _sharedConnectionState.value = state

                val text = when (state) {
                    is ConnectionState.Idle -> getString(R.string.status_idle)
                    is ConnectionState.Scanning -> getString(R.string.scanning)
                    is ConnectionState.Connecting -> getString(R.string.connecting_to, state.deviceName ?: "iPhone")
                    is ConnectionState.Bonding -> getString(R.string.pairing_with, state.deviceName ?: "iPhone")
                    is ConnectionState.Connected -> connectedText(state)
                    is ConnectionState.Disconnected -> getString(R.string.disconnected)
                    is ConnectionState.Error -> getString(R.string.error_with_reason, state.message)
                }
                // 讀到 iPhone 名稱時會再收到一次 Connected，那仍是同一次連線
                val isConnected = state is ConnectionState.Connected
                if (isConnected != wasConnected) {
                    diagnostics.record(if (isConnected) DiagnosticEvent.CONNECTED else DiagnosticEvent.DISCONNECTED)
                }
                wasConnected = isConnected
                if (state is ConnectionState.Error) diagnostics.record(DiagnosticEvent.CONNECTION_ERROR)
                notificationManager.notify(SERVICE_NOTIFICATION_ID, buildServiceNotification(text))

                // ReconnectMode.ADVERTISE: advertise while the link is down so the iPhone can
                // come back. Not on Idle: it's also the initial value, which can arrive after
                // onStartCommand started advertising; user Disconnect stops it explicitly.
                when (state) {
                    is ConnectionState.Connected -> {
                        waiter.stop()
                        // 穩定連線一陣子才算恢復。iPhone 若接通後馬上斷開，立刻歸零會變成每隔幾秒重連一次；
                        // 這段時間內狀態一改變，collectLatest 就會取消這裡
                        delay(STABLE_CONNECTION_MS)
                        waiter.resetPauses()
                    }
                    is ConnectionState.Disconnected, is ConnectionState.Error -> {
                        releaseLink()
                        waiter.start()
                    }
                    else -> Unit
                }
            }
        }

        scope.launch {
            linkKeeper.isFailing.collect { isFailing ->
                if (isFailing == _isNotReceiving.value) return@collect
                _isNotReceiving.value = isFailing
                val state = connectionManager.connectionState.value
                if (state is ConnectionState.Connected) {
                    notificationManager.notify(SERVICE_NOTIFICATION_ID, buildServiceNotification(connectedText(state)))
                }
            }
        }

        // Mirror the iPhone's playback (AMS) as a local media session
        amsMediaSession = AmsMediaSession(this) { command -> connectionManager.ams.sendCommand(command) }
        scope.launch {
            connectionManager.ams.state.collect { state -> amsMediaSession.update(state) }
        }

        startEventProcessor()
    }

    private fun connectedText(state: ConnectionState.Connected) =
        if (linkKeeper.isFailing.value) getString(R.string.not_receiving)
        else getString(R.string.connected_to, state.deviceName ?: "iPhone")

    private suspend fun runSession(isSameLink: Boolean) {
        val now = System.currentTimeMillis()
        handledCalls.onConnected(wasListed = session.isSettled)
        session = AncsSession(now, previousId = session.id, resubscribedSince = sessionEndedAt.takeIf { isSameLink })
        missedMessages.onConnected(now)
        shownNotifications.onConnected()
        redeliveryFilter.onConnected()
        isSessionActive = true
        linkKeeper.onSubscribed()
        delay(STABLE_CONNECTION_MS)
        session.isSettled = true
        saveProgress()
        updateUnlistedLater()
        linkKeeper.watch()
    }

    private fun endSession() {
        // 已經讀到的先列出來，iPhone 不知道多久才會回來。要在換工作階段之前：按鈕用的是這一次的編號
        showMissed()
        isSessionActive = false
        sessionEndedAt = System.currentTimeMillis()
        linkKeeper.onLost()
        endCallsOnScreen()
        requester.onLinkLost()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        recordStartReason(intent)
        when (intent?.action) {
            ACTION_START, null -> {
                // Try to reconnect to bonded iPhone
                tryReconnectBonded()
            }
            ACTION_CONNECT -> {
                waiter.stop() // 接下來要連的是使用者選的 iPhone，失敗或斷線後才再等原本那支
                advertiser.handOver()
                val address = intent.getStringExtra(EXTRA_DEVICE_ADDRESS)
                if (address != null) {
                    val device = scanner.let {
                        val manager = getSystemService(BLUETOOTH_SERVICE) as android.bluetooth.BluetoothManager
                        manager.adapter.getRemoteDevice(address)
                    }
                    connectionManager.connect(device)
                }
            }
            ACTION_DISCONNECT -> {
                releaseLink()
                connectionManager.disconnect()
            }
            ACTION_RECONNECT -> {
                if (intent.getBooleanExtra(EXTRA_ASKED_BY_USER, false)) startWaitingOver()
                tryReconnectBonded()
            }
            ACTION_PERFORM_NOTIFICATION_ACTION -> {
                val uid = intent.getLongExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_UID, -1)
                val actionId = intent.getIntExtra(EXTRA_ACTION_ID, -1)
                val sessionId = intent.getLongExtra(NotificationActionReceiver.EXTRA_SESSION_ID, -1)
                if (uid != -1L && actionId != -1) {
                    performNotificationAction(uid, actionId, sessionId)
                }
            }
            ACTION_SEND_QUICK_REPLY -> {
                val replyText = intent.getStringExtra(EXTRA_QUICK_REPLY_TEXT) ?: return START_STICKY
                val callerName = intent.getStringExtra("caller_name") ?: getString(R.string.unknown_caller)
                val payload = "$callerName|$replyText"
                Log.i(TAG, "Sending quick reply via BLE")
                scope.launch {
                    if (!retryWrite { connectionManager.writeQuickReply(payload) }) reportFailedAction()
                }
            }
            ACTION_CLEAR_ALL -> {
                Log.i(TAG, "Clearing all notifications")
                shownNotifications.cancelAll()
                notificationManager.cancel(NOTIFICATION_ID_CALL)
            }
            ACTION_STOP -> {
                releaseLink()
                connectionManager.disconnect()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_STICKY
    }

    /** 只有第一個要求是啟動的原因，之後的只是操作。 */
    private fun recordStartReason(intent: Intent?) {
        if (isStartReasonKnown) return
        isStartReasonKnown = true
        diagnostics.startedBecause(startReason(intent, diagnostics.previousMarks, diagnostics.marks))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        pausedCheck = { true }
        openedListener = {}
        _isNotReceiving.value = false
        try {
            unregisterReceiver(connectionManager.bondStateReceiver)
        } catch (_: IllegalArgumentException) { }
        try {
            unregisterReceiver(connectionManager.linkWatcher)
        } catch (_: IllegalArgumentException) { }
        try {
            unregisterReceiver(bluetoothStateReceiver)
        } catch (_: IllegalArgumentException) { }
        amsMediaSession.release()
        connectionManager.destroy()
        advertiser.close()
        scope.cancel()
        // 訊息會留在手錶上，已經讀到和數到的也要留下
        showMissed()
        shownNotifications.updateUnlisted(isDone = true)
    }

    /**
     * A Bluetooth restart (toggle, stack crash, OTA, some OEM co-processor handovers) kills
     * every GATT client without an onConnectionStateChange callback, so the service stayed
     * in Connecting/Connected with a dead BluetoothGatt. Reset on OFF, reconnect on ON.
     */
    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    Log.w(TAG, "Bluetooth going off: resetting connection")
                    if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) == BluetoothAdapter.STATE_OFF) {
                        diagnostics.record(DiagnosticEvent.BLUETOOTH_OFF)
                    }
                    waiter.stop()
                    advertiser.close()
                    connectionManager.onBluetoothOff()
                }
                BluetoothAdapter.STATE_ON -> {
                    Log.i(TAG, "Bluetooth on: reconnecting")
                    diagnostics.record(DiagnosticEvent.BLUETOOTH_ON)
                    // ADVERTISE mode: restart on the live stack (no-op in AUTO_CONNECT)
                    waiter.stop()
                    waiter.resetPauses()
                    waiter.start()
                    connectionManager.onBluetoothOn()
                }
            }
        }
    }

    /**
     * 放掉連入的 iPhone。失敗後不放的話，它會留在舊的連線上，重試時配對畫面等不到它。
     * 配對畫面正在等 iPhone 時不能關，那是同一個 GattServer。
     */
    private fun releaseLink() {
        waiter.stop()
        if (!advertiser.isPairing.value) advertiser.close()
    }

    /**
     * 工作階段結束後，編號不再有效，iPhone 也不會再通知移除。電話還在的話，下一個工作階段會重列，
     * 那時重新顯示，畫面上的姓名與按鈕才一定是同一通。不猜重列的是不是原本那一通。
     */
    private fun endCallsOnScreen() {
        if (callUid != NO_CALL) dismissCallScreen()
        shownNotifications.cancelOngoing()
        clearOngoingCall()
    }

    /** Dismisses the call screen, Telecom call and call notification. */
    private fun dismissCallScreen() {
        callUid = NO_CALL
        vibrator.cancel()
        notificationManager.cancel(NOTIFICATION_ID_CALL)
        AncsConnectionService.endActiveCall()
        sendBroadcast(Intent(IncomingCallActivity.ACTION_CALL_ENDED).apply {
            setPackage(packageName)
        })
    }

    /** 使用者按了「重新連線」。iPhone 可能已經連進來卻沒被接手，要放掉那條連線，它重新連進來時才會再收到通知。 */
    private fun startWaitingOver() {
        if (!connectionManager.isBusy) releaseLink()
        waiter.askedByUser()
    }

    private fun tryReconnectBonded() {
        PairedIPhone.forgetIfUnpaired(this)
        if (ReconnectMode.get(this) == ReconnectMode.ADVERTISE) {
            connectionManager.allowReconnect()
            waiter.start()
            // 不能只等 iPhone 連進來：它不一定會連，按「重新連線」也要看得到動作
            if (!connectionManager.isBusy) connectionManager.reachOut(quietly = false)
            return
        }
        val device = PairedIPhone.find(this)
        if (device != null) {
            Log.i(TAG, "Found bonded device")
            connectionManager.reconnect(device)
        } else {
            Log.i(TAG, "No bonded iPhone found")
        }
    }

    /** 既有的通知要讀到時間，才知道是不是斷線期間漏掉的。沒有上次可比就不必讀。 */
    private fun isWorthReading(event: AncsEvent): Boolean =
        // 通話中的沒有列出來，就不能用手錶掛斷；來電要認得出是哪一通
        event.isOngoingCall || event.isIncomingCall || missedMessages.isPossible

    private fun handleNotificationSourceEvent(data: ByteArray) {
        val event = NotificationSourceParser.parse(data) ?: run {
            Log.w(TAG, "Failed to parse NS event")
            return
        }

        if (!event.isPreExisting) connectionManager.silentLinkPause.reset()
        linkKeeper.onEvent(event.isPreExisting)
        Log.d(TAG, "NS event: id=${event.eventId} cat=${event.categoryId} uid=${event.notificationUid}")

        when {
            event.isAdded || event.isModified -> {
                if (event.isPreExisting && !isWorthReading(event)) {
                    Log.d(TAG, "Skipping pre-existing NS event uid=${event.notificationUid}")
                    return
                }

                // MODIFIED on active call = call was answered on iPhone.
                // Transition the call overlay to "Active on iPhone" state.
                if (event.isModified && event.isIncomingCall && isKnownCall(event.notificationUid)) {
                    Log.i(TAG, "Call MODIFIED (answered on iPhone) uid=${event.notificationUid}")
                    handledCalls.onHandled(event.notificationUid)
                    if (callUid != event.notificationUid) return
                    vibrator.cancel()
                    // Cancel the CallStyle notification — no longer ringing
                    notificationManager.cancel(NOTIFICATION_ID_CALL)
                    // Stop ringing in Telecom too: while its call rings it holds a
                    // FULL_WAKE_LOCK, keeping the screen on for the whole call
                    AncsConnectionService.endActiveCall()
                    // Tell the activity to transition to "active call" UI
                    sendBroadcast(Intent(IncomingCallActivity.ACTION_CALL_ANSWERED).apply {
                        setPackage(packageName)
                    })
                    return
                }

                if (event.isIncomingCall && event.isPreExisting) {
                    // 重新連線時就在的來電，可能早就接聽了，不響
                    if (!session.isSameLink) handledCalls.onHandled(event.notificationUid)
                    if (!session.isSameLink || handledCalls.mayBeListedAgain) {
                        enqueue(QueuedEvent(event, session)) // 讀到內容才知道，見 ringUnlessHandled
                        return
                    }
                }

                if (event.isIncomingCall && !settings.allowsCall(minuteOfDay())) {
                    Log.i(TAG, "Quiet hours: not ringing for uid=${event.notificationUid}")
                    diagnostics.record(DiagnosticEvent.NOTIFICATION_FILTERED)
                    return
                }

                if (event.isIncomingCall) {
                    // IMMEDIATELY show call screen — don't wait for attribute fetch.
                    // The NS payload already tells us it's a call. We'll update
                    // the caller name later if attributes arrive in time.
                    Log.i(TAG, "Incoming call NS event (cat=1) uid=${event.notificationUid} — showing call screen NOW")
                    showIncomingCall(unknownCall(event))
                }

                // Enqueue attribute fetch (for all notifications including calls)
                enqueue(QueuedEvent(event, session))
            }
            event.isRemoved -> {
                dropUnfinished(event.notificationUid)
                missedBatch.remove(event.notificationUid)
                missedToShow.removeAll { it.notification.uid == event.notificationUid }
                shownNotifications.cancel(event.notificationUid)
                redeliveryFilter.onRemoved(event.notificationUid)
                handledCalls.onEnded(event.notificationUid)
                updateUnlistedLater()
                if (event.notificationUid == ongoingCallUid) {
                    Log.i(TAG, "Call in progress ended uid=${event.notificationUid}")
                    clearOngoingCall()
                }

                // If this was the call on screen, dismiss everything (not for another
                // call ending while a second one rings: call waiting).
                if (callUid == event.notificationUid) {
                    Log.i(TAG, "Call ended (REMOVE) uid=${event.notificationUid}")
                    dismissCallScreen()
                }
            }
        }
    }

    private fun unknownCall(event: AncsEvent) = AncsNotification(
        uid = event.notificationUid,
        categoryId = event.categoryId,
        eventFlags = event.eventFlags,
        appIdentifier = "com.apple.mobilephone",
        title = "",
        subtitle = null,
        message = "",
        date = null,
        appDisplayName = null,
        positiveActionLabel = null,
        negativeActionLabel = null
    )

    /** 正在響的、處理過的，或還在讀內容、不知道要不要響的。 */
    private fun isKnownCall(uid: Long) = callUid == uid || handledCalls.isHandled(uid) ||
        unfinishedEvents.any { it.event.notificationUid == uid && it.event.isIncomingCall }

    /** iPhone 重列的來電。確定是接聽或拒接過的那一通才不響，[call] 是 null 表示讀不到內容。 */
    private fun ringUnlessHandled(event: AncsEvent, call: AncsNotification?) {
        val uid = event.notificationUid
        if (!handledCalls.hasRung(uid) && callUid == uid) callUid = NO_CALL // 只是安靜地列出來，現在可能是新的一通
        if (callUid != uid && handledCalls.isHandled(uid)) {
            if (callUid == NO_CALL) callUid = uid // 還在通話中
            return
        }
        if (callUid != uid && event.isIncomingCall && !settings.allowsCall(minuteOfDay())) {
            diagnostics.record(DiagnosticEvent.NOTIFICATION_FILTERED)
            return
        }
        showIncomingCall(call?.copy(appDisplayName = fallbackAppName(call.appIdentifier)) ?: unknownCall(event))
    }

    /**
     * Handle call state pushed from the iOS companion app via BLE.
     * This is the "Live Call Status" feature — more reliable than ANCS MODIFIED events.
     * Values: 0x00=idle, 0x01=ringing, 0x02=active (answered), 0x03=ended
     */
    private fun handleCompanionCallState(data: ByteArray) {
        if (data.isEmpty()) return
        val state = data[0]
        Log.i(TAG, "Companion call state: ${when (state) {
            AncsConstants.CALL_STATE_RINGING -> "ringing"
            AncsConstants.CALL_STATE_ACTIVE -> "active"
            AncsConstants.CALL_STATE_ENDED -> "ended"
            else -> "idle"
        }}")

        when (state) {
            AncsConstants.CALL_STATE_ACTIVE -> {
                // Call was answered on iPhone — transition overlay
                if (callUid != NO_CALL) {
                    Log.i(TAG, "Companion: call answered on iPhone, transitioning overlay")
                    handledCalls.onHandled(callUid)
                    vibrator.cancel()
                    notificationManager.cancel(NOTIFICATION_ID_CALL)
                    AncsConnectionService.endActiveCall()
                    sendBroadcast(Intent(IncomingCallActivity.ACTION_CALL_ANSWERED).apply {
                        setPackage(packageName)
                    })
                }
            }
            AncsConstants.CALL_STATE_ENDED -> {
                // Call ended on iPhone — dismiss everything
                if (callUid != NO_CALL) {
                    Log.i(TAG, "Companion: call ended on iPhone, dismissing overlay")
                    dropUnfinished(callUid)
                    handledCalls.onEnded(callUid)
                    dismissCallScreen()
                }
            }
        }
    }

    private fun startEventProcessor() {
        scope.launch {
            while (true) {
                val queued = eventQueue.next()
                if (process(queued)) {
                    unfinishedEvents -= queued
                    diagnostics.happened(LastTime.EVENT_HANDLED)
                } else {
                    readAgainLater(queued)
                }
                val isDone = unfinishedEvents.isEmpty()
                // 要在記錄收到哪裡之前。每貼一則就讓出主執行緒：一次最多 38 則，這時打來的電話不能等全部貼完
                prepareMissed(isDone)
                while (showNextMissed()) yield()
                saveProgress()
                shownNotifications.updateUnlisted(isDone)
            }
        }
    }

    /** 馬上全部列出來，用在工作階段或服務要結束時。 */
    private fun showMissed() {
        while (showNextMissed()) Unit // 之前還沒列完的
        prepareMissed(isDone = true)
        while (showNextMissed()) Unit
    }

    private fun showNextMissed(): Boolean {
        missedToShow.removeFirstOrNull()?.show?.invoke()
        return missedToShow.isNotEmpty()
    }

    private fun prepareMissed(isDone: Boolean) {
        val missed = missedBatch.take(isDone)
        // 放不下的也算處理過了，已經寫在卡片上
        missed.forEach { redeliveryFilter.remember(it.notification, it.receivedAt.elapsed) }
        val chosen = shownNotifications.choose(missed)
        // 放不下的，手錶上只剩通知紀錄看得到
        val left = (missed - chosen.toSet()).mapNotNull { it.historyItem() }
        if (left.isNotEmpty()) app.history.recordOlder(left, enabled = settings.keepHistory)
        missedToShow += chosen
    }

    /** 在 iPhone 上一次清掉很多則時，合併成一次更新。 */
    private fun updateUnlistedLater() {
        unlistedUpdate?.cancel()
        unlistedUpdate = scope.launch {
            delay(UNLISTED_UPDATE_DELAY_MS)
            shownNotifications.updateUnlisted(isDone = unfinishedEvents.isEmpty())
        }
    }

    private fun enqueue(queued: QueuedEvent) {
        linkKeeper.onWaiting(isFirst = unfinishedEvents.isEmpty())
        unfinishedEvents += queued
        eventQueue.add(queued, isOld = queued.isOld)
    }

    /** 等待時不佔用佇列，其他訊息照常處理。 */
    private fun readAgainLater(queued: QueuedEvent) = scope.launch {
        delay(READ_RETRY_DELAY_MS)
        eventQueue.add(queued, isOld = queued.isOld)
    }

    /** 全部處理完才記錄收到哪裡：中途斷線的話，下次要從同一個地方重新找。 */
    private fun saveProgress() {
        val isAllDone = unfinishedEvents.isEmpty() && missedToShow.isEmpty()
        if (!isSessionActive || !session.isSettled || !isAllDone) return
        missedMessages.save()
        shownNotifications.relisted.onAllRead()
    }

    /** 放棄讀取 */
    private fun onUnread(event: AncsEvent) {
        diagnostics.record(DiagnosticEvent.NOTIFICATION_READ_FAILED)
        linkKeeper.onUnread(event.notificationUid)
        if (!event.isIncomingCall) shownNotifications.relisted.onUnread(event.notificationUid)
        else if (event.isPreExisting) ringUnlessHandled(event, call = null)
    }

    /** @return false 表示沒讀到內容，要再試一次 */
    private suspend fun process(queued: QueuedEvent): Boolean {
        if (isStale(queued)) return true
        val event = queued.event
        val notification = requester.fetchNotification(event)
        if (isStale(queued)) return true
        if (notification == null) {
            Log.w(TAG, "No attributes received for uid=${event.notificationUid}")
            // 來電一收到就響鈴了，內容只是補上姓名。晚幾秒才讀到的話可能已經接聽或拒接，不能又響一次
            if (!event.isIncomingCall && ++queued.failedReads < READ_ATTEMPTS) return false
            onUnread(event)
            return true
        }
        linkKeeper.onRead(event.isPreExisting)
        shownNotifications.relisted.onRead(notification)
        val time = AncsSession.parseDate(notification.date)
        val now = System.currentTimeMillis()
        val isOld = !event.isIncomingCall &&
            (event.isPreExisting || queued.session.isBacklog(time, queued.receivedAt.time))
        missedMessages.onHandled(time, now)
        if (isOld && !event.isOngoingCall && !missedMessages.isMissed(time)) {
            Log.d(TAG, "Skipping notification from before the disconnection uid=${event.notificationUid}")
            diagnostics.record(DiagnosticEvent.NOTIFICATION_BACKLOG_SKIPPED)
            // iPhone 之後可能整批再送一次，而且沒有標成舊通知，那時只能靠內容認出來，否則上百則都會當成新訊息。
            redeliveryFilter.remember(notification)
            return true
        }
        queued.isMissed = isOld && (event.isOngoingCall || !queued.session.isFromGap(time, queued.receivedAt.time))
        postNotification(queued, notification)
        return true
    }

    private suspend fun postNotification(queued: QueuedEvent, notification: AncsNotification) {
        Log.d(TAG, "postNotification: uid=${notification.uid} cat=${notification.categoryId} " +
            "flags=0x${notification.eventFlags.toString(16)} missed=${queued.isMissed}")

        if (!queued.isMissed && (queued.event.isIncomingCall || ringsAsCall(notification))) {
            handledCalls.onRead(notification)
            // 來電要立刻顯示，不等 iPhone 回覆 App 名稱
            ringUnlessHandled(queued.event, notification)
            return
        }

        // iOS re-adds some notifications under a new uid without the PreExisting flag
        // (the Phone app's missed call, after every call). Announce each one once.
        val receivedAt = queued.receivedAt.elapsed
        if (redeliveryFilter.isRedelivery(notification, receivedAt) || missedBatch.isRedelivery(notification, receivedAt)) {
            Log.d(TAG, "Skipping redelivered notification uid=${notification.uid}")
            return
        }

        val appName = resolveAppName(notification.appIdentifier)
        if (isStale(queued)) return
        val delivery = deliveryOf(queued, notification)
        // 被過濾的 App 也要記下來，使用者才能在設定裡找到它並改回來
        app.notificationSettings.recordApp(notification.appIdentifier, appName ?: notification.appIdentifier)
        if (delivery == Delivery.DROP) {
            Log.d(TAG, "Filtered out by app rule uid=${notification.uid}")
            redeliveryFilter.remember(notification, receivedAt)
            diagnostics.record(DiagnosticEvent.NOTIFICATION_FILTERED)
            return
        }

        val appLabel = appName ?: notification.appIdentifier
        val plan = planNotification(
            notification, settings, delivery, appLabel, hiddenText = getString(R.string.new_notification)
        )
        val icon = AppIconMapper.getIcon(this, notification.appIdentifier, notification.categoryId, appName)
        val color = AppIconMapper.getColor(notification.appIdentifier)
        val avatar = Avatar.ofApp(this, icon, color, AppIconMapper.getLogo(notification.appIdentifier))
        val card = Card(plan, appLabel, icon, color, avatar)

        // 通話中的要馬上看得到，那是用手錶掛斷的入口
        if (queued.isMissed && notification.categoryId != AncsConstants.CATEGORY_ACTIVE_CALL) {
            missedBatch.add(
                MissedBatch.Message(notification, queued.receivedAt, historyItem = { historyItem(nextUnlistedId--, notification, card) }) {
                    show(queued, notification, delivery, card)
                }
            )
        } else {
            // 確定要處理了才記下。等 App 名稱時斷線的話，重連後 iPhone 會再送一次，那時還要顯示
            redeliveryFilter.remember(notification, receivedAt)
            missedBatch.remove(notification.uid)
            show(queued, notification, delivery, card)
        }
    }

    /** 圖示要先畫好：補收的會一次列出幾十則，那時才畫會擋住剛收到的訊息。 */
    private class Card(
        val plan: NotificationPlan, val appLabel: String, val icon: IconCompat, val color: Int, val avatar: IconCompat
    )

    private fun show(queued: QueuedEvent, notification: AncsNotification, delivery: Delivery, card: Card) {
        val contentIntent = PendingIntent.getActivity(
            this, 0,
            MainActivity.openIntent(this),
            PendingIntent.FLAG_IMMUTABLE
        )

        // Layout: contentTitle = sender, contentText = message preview, subText = app name
        val senderName = card.plan.title
        val messagePreview = card.plan.text
        val notifTime = timeOf(notification)
        val notifId = shownNotifications.idFor(notification.uid)

        val builder = NotificationCompat.Builder(this, card.plan.channelId)
            .setSmallIcon(card.icon)
            .setColor(card.color)
            // 有的手錶顯示這張、有的顯示 MessagingStyle 裡的頭像，兩邊都給同一張
            .setLargeIcon(card.avatar.toIcon(this))
            .setContentTitle(senderName)
            .setContentText(messagePreview)
            .setSubText(card.appLabel)
            .setTicker("$senderName: $messagePreview")
            .setWhen(notifTime)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .setPriority(
                if (delivery == Delivery.QUIET) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH
            )
            .setCategory(androidCategory(notification.categoryId))
            .setSound(android.provider.Settings.System.DEFAULT_NOTIFICATION_URI)

        // MessagingStyle — Samsung One UI Watch renders this with message body
        // in the heads-up overlay, matching native Android-paired notification style.
        // BigTextStyle only shows body in expanded view, not the overlay.
        if (messagePreview.isNotEmpty()) {
            builder.setStyle(messagingStyle(card.plan, card.avatar, card.appLabel, notifTime))
        }

        addActions(builder, notification, notifId)

        // Never call setNotificationSilent() — it suppresses the heads-up overlay
        // on Wear OS. Let the channel handle sound/vibration.

        if (notification.categoryId == AncsConstants.CATEGORY_ACTIVE_CALL) {
            showAsOngoingCall(notification, senderName, notifId, builder)
        }

        shownNotifications.show(
            notifId, builder,
            alerts = delivery == Delivery.ALERT,
            isMissed = queued.isMissed,
            isLast = unfinishedEvents.size == 1
        )
        shownNotifications.relisted.onShown(notifId, notification)
        diagnostics.record(DiagnosticEvent.NOTIFICATION_SHOWN)
        app.history.record(historyItem(notifId, notification, card), enabled = settings.keepHistory)
    }

    private fun historyItem(id: Int, notification: AncsNotification, card: Card) =
        HistoryItem(id, card.appLabel, card.plan.title, card.plan.text, timeOf(notification))

    /** 沒有列在手錶上的沒有通知編號，在通知紀錄裡用負數，才不會和列出的相同。 */
    private var nextUnlistedId = -1

    private fun timeOf(notification: AncsNotification) =
        AncsSession.parseDate(notification.date) ?: System.currentTimeMillis()

    private fun deliveryOf(queued: QueuedEvent, notification: AncsNotification): Delivery {
        val delivery = settings.delivery(
            notification.appIdentifier,
            isSilentOnIPhone = notification.eventFlags and AncsConstants.EVENT_FLAG_SILENT != 0,
            minuteOfDay = minuteOfDay()
        )
        if (delivery != Delivery.ALERT) return delivery
        // 晚了才補上的只列出來：重新連上時一次震好幾下，也分不出哪些是剛傳來的
        val isQuiet = queued.isMissed ||
            queued.session.isAnotherFromBefore(AncsSession.parseDate(notification.date), queued.receivedAt.time)
        return if (isQuiet) Delivery.QUIET else Delivery.ALERT
    }

    private fun addActions(builder: NotificationCompat.Builder, notification: AncsNotification, notifId: Int) {
        if (notification.positiveActionLabel != null) {
            val positiveIntent = PendingIntent.getBroadcast(
                this, notifId,
                NotificationActionReceiver.intent(this, NotificationActionReceiver.ACTION_POSITIVE, notification.uid, session.id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(R.drawable.ic_check, notification.positiveActionLabel, positiveIntent)
        }

        if (notification.negativeActionLabel != null) {
            val negativeIntent = PendingIntent.getBroadcast(
                this, notifId + 500_000,
                NotificationActionReceiver.intent(this, NotificationActionReceiver.ACTION_NEGATIVE, notification.uid, session.id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(R.drawable.ic_close, notification.negativeActionLabel, negativeIntent)
        }
    }

    private fun messagingStyle(
        plan: NotificationPlan, avatar: IconCompat, appLabel: String, time: Long
    ): NotificationCompat.MessagingStyle {
        val sender = Person.Builder().setName(plan.title).setIcon(avatar).build()
        // 「我」不能和寄件人是同一個人，否則手錶會把收到的訊息排成像是自己傳的
        val me = Person.Builder().setName(getString(R.string.me)).build()
        // 系統會把這個標題接在寄件人前面，只在群組需要；App 名稱已經在 subText。
        // OnePlus 的手錶沒有它就會顯示「null」，所以給 App 名稱
        val conversationTitle = plan.group ?: appLabel.takeIf { Build.MANUFACTURER.equals("OnePlus", ignoreCase = true) }
        return NotificationCompat.MessagingStyle(me)
            .setConversationTitle(conversationTitle)
            .setGroupConversation(plan.group != null)
            .addMessage(plan.text, time, sender)
    }

    private fun ringsAsCall(notification: AncsNotification): Boolean {
        // Detect incoming calls by category OR by message content
        // WhatsApp sends calls as cat=4 (Social) with "☎" or "Incoming" in message
        // Regular phone may send as cat=1 (IncomingCall) or cat=2 with "Incoming" content
        val callApps = setOf(
            "net.whatsapp.WhatsApp", "net.whatsapp.WhatsAppSMB",
            "com.apple.mobilephone", "com.apple.facetime"
        )
        val isIncomingCall = CallDetection.isIncomingCall(
            categoryId = notification.categoryId,
            appIdentifier = notification.appIdentifier,
            title = notification.title,
            message = notification.message,
            hasPositiveAction = notification.positiveActionLabel != null,
            callApps = callApps
        )
        if (!isIncomingCall) return false
        // category 1 的來電一收到就響鈴了，那時還不知道是哪個 App，所以不看 App 規則。
        // 其他類別是讀到內容才認出是來電，跟著該 App 的設定；不響鈴的照一般通知處理。
        return if (notification.categoryId == AncsConstants.CATEGORY_INCOMING_CALL) {
            settings.allowsCall(minuteOfDay())
        } else {
            settings.ringsFor(notification.appIdentifier, minuteOfDay())
        }
    }

    private fun minuteOfDay(): Int = LocalTime.now().toSecondOfDay() / 60

    @SuppressLint("WakelockTimeout")
    private fun showIncomingCall(notification: AncsNotification) {
        val callerName = notification.title.ifEmpty { getString(R.string.incoming_call) }
        val appName = notification.appDisplayName ?: getString(R.string.phone)

        // Track active call UID to avoid duplicate showIncomingCall calls
        if (callUid == notification.uid) {
            // Already showing — just update caller name if it changed
            if (notification.title.isNotEmpty()) {
                AncsConnectionService.activeConnection?.updateCallerName(callerName)
                // Also update the IncomingCallActivity via broadcast
                sendBroadcast(Intent(IncomingCallActivity.ACTION_CALLER_NAME_UPDATED).apply {
                    setPackage(packageName)
                    putExtra(IncomingCallActivity.EXTRA_NOTIFICATION_UID, notification.uid)
                    putExtra(NotificationActionReceiver.EXTRA_SESSION_ID, session.id)
                    putExtra(IncomingCallActivity.EXTRA_CALLER_NAME, callerName)
                    // 收到事件時只知道是來電；讀到內容後才知道是電話還是 LINE 之類的 App
                    putExtra(IncomingCallActivity.EXTRA_APP_NAME, appName)
                })
                Log.i(TAG, "Updated caller for uid=${notification.uid}")
            }
            return
        }
        callUid = notification.uid
        handledCalls.onRinging(callUid)
        diagnostics.record(DiagnosticEvent.INCOMING_CALL)

        // 1. Report to Telecom framework — self-managed connection allows
        //    our foreground service to launch activities while ringing
        AncsConnectionService.reportIncomingCall(
            this, notification.uid, session.id, callerName, appName
        )

        // 2. Directly launch call activity — the Telecom self-managed connection
        //    grants us the background activity start exception
        val callIntent = Intent(this, IncomingCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            putExtra(IncomingCallActivity.EXTRA_CALLER_NAME, callerName)
            putExtra(IncomingCallActivity.EXTRA_NOTIFICATION_UID, notification.uid)
            putExtra(NotificationActionReceiver.EXTRA_SESSION_ID, session.id)
            putExtra(IncomingCallActivity.EXTRA_APP_NAME, appName)
        }
        try {
            startActivity(callIntent)
            Log.i(TAG, "Started IncomingCallActivity directly")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start IncomingCallActivity: ${e.message}")
        }

        // 3. Post CallStyle notification as fallback
        // 每一通用自己的識別，否則下一通會把這張卡片的按鈕更新成它的：手指正要拒接甲，掛掉的卻是乙
        val callId = "${session.id}-${notification.uid}"
        val screenIntent = Intent(callIntent).setIdentifier(callId)
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this, 0, screenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val answerPendingIntent = PendingIntent.getActivity(
            this, 1, screenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val declinePendingIntent = PendingIntent.getBroadcast(
            this, 2,
            NotificationActionReceiver.intent(this, NotificationActionReceiver.ACTION_NEGATIVE, notification.uid, session.id)
                .setIdentifier(callId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val caller = androidx.core.app.Person.Builder()
            .setName(callerName)
            .setImportant(true)
            .build()
        val callNotification = NotificationCompat.Builder(this, AncsApplication.CHANNEL_INCOMING_CALL)
            .setSmallIcon(R.drawable.ic_phone)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setOngoing(true)
            .setAutoCancel(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setStyle(
                NotificationCompat.CallStyle.forIncomingCall(
                    caller, declinePendingIntent, answerPendingIntent
                )
            )
            .build()
        notificationManager.notify(NOTIFICATION_ID_CALL, callNotification)
        Log.i(TAG, "Posted CallStyle notification")
    }


    /**
     * Control Point writes are not queued, and only one GATT operation may be outstanding:
     * a write issued while another is in flight is rejected on the spot. Without a retry
     * the request is lost — e.g. the attributes of the notification that arrives right
     * after a call is answered from the watch, whose action write is still in flight.
     */
    private suspend fun writeControlPointWithRetry(data: ByteArray): Boolean =
        retryWrite { connectionManager.ancs.writeControlPoint(data) }

    private suspend fun retryWrite(write: () -> Boolean): Boolean {
        repeat(WRITE_ATTEMPTS) { attempt ->
            if (write()) return true
            if (attempt < WRITE_ATTEMPTS - 1) delay(WRITE_RETRY_DELAY_MS)
        }
        return false
    }

    private fun reportFailedAction() {
        diagnostics.record(DiagnosticEvent.ACTION_FAILED)
        Toast.makeText(this, R.string.action_failed, Toast.LENGTH_LONG).show()
    }

    private fun performNotificationAction(uid: Long, actionId: Int, sessionId: Long) {
        // Cancel vibration (in case this is a call answer/decline)
        vibrator.cancel()
        if (!isSessionActive || !session.accepts(sessionId)) {
            Log.w(TAG, "Refusing action $actionId for uid=$uid from an earlier connection")
            Toast.makeText(this, R.string.action_expired, Toast.LENGTH_LONG).show()
            return
        }
        val data = ControlPointWriter.buildPerformNotificationAction(uid, actionId)
        scope.launch {
            if (!writeControlPointWithRetry(data)) {
                // 沒有送出就保留通知，讓使用者知道這個操作沒有完成
                Log.e(TAG, "Failed to send action $actionId for uid=$uid")
                reportFailedAction()
                return@launch
            }
            handledCalls.onAction(uid)
            shownNotifications.cancel(uid)
        }
    }

    /** iPhone 上的 App 名稱優先（語言與 iPhone 相同）；讀不到才用內建對照。 */
    private suspend fun resolveAppName(appIdentifier: String): String? {
        if (appIdentifier.isEmpty()) return null
        return withTimeoutOrNull(APP_NAME_TIMEOUT_MS) { requester.fetchAppName(appIdentifier) }
            ?: fallbackAppName(appIdentifier)
    }

    private fun fallbackAppName(appIdentifier: String): String? =
        if (appIdentifier.isEmpty()) null
        else if (appIdentifier == "com.apple.mobilephone") getString(R.string.phone)
        else knownAppNames[appIdentifier] ?: appIdentifier.substringAfterLast(".")

    private fun buildNotificationText(notification: AncsNotification): String {
        return buildString {
            if (notification.title.isNotEmpty()) {
                append(notification.title)
            }
            if (!notification.subtitle.isNullOrEmpty()) {
                if (isNotEmpty()) append(": ")
                append(notification.subtitle)
            }
            if (notification.message.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append(notification.message)
            }
        }
    }

    /**
     * A call in progress on the iPhone: pin its notification and publish it as an ongoing
     * activity, so the watch face shows a chip that opens a screen with a hang-up button.
     * Swiping the notification away would otherwise lose the only way to end the call
     * from the watch.
     */
    private fun showAsOngoingCall(
        notification: AncsNotification,
        callerName: String,
        notifId: Int,
        builder: NotificationCompat.Builder
    ) {
        val touchIntent = PendingIntent.getActivity(
            this, notifId,
            Intent(this, ActiveCallActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(ActiveCallActivity.EXTRA_CALLER_NAME, callerName)
                putExtra(ActiveCallActivity.EXTRA_NOTIFICATION_UID, notification.uid)
                putExtra(NotificationActionReceiver.EXTRA_SESSION_ID, session.id)
                putExtra(ActiveCallActivity.EXTRA_END_LABEL, notification.negativeActionLabel)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        builder
            .setOngoing(true)
            .setAutoCancel(false)
            .setCategory(Notification.CATEGORY_CALL)
            .setContentIntent(touchIntent)
            // The user just answered on the iPhone; no need to buzz the watch about it
            .setSilent(true)

        OngoingActivity.Builder(applicationContext, notifId, builder)
            .setStaticIcon(R.drawable.ic_phone)
            .setTouchIntent(touchIntent)
            .setStatus(Status.Builder().addTemplate(callerName).build())
            .build()
            .apply(applicationContext)

        ongoingCallUid = notification.uid
        Log.i(TAG, "Showing call in progress as ongoing activity uid=${notification.uid}")
    }

    private fun clearOngoingCall() {
        ongoingCallUid = NO_CALL
        sendBroadcast(Intent(ActiveCallActivity.ACTION_ACTIVE_CALL_ENDED).apply {
            setPackage(packageName)
        })
    }

    private fun androidCategory(categoryId: Int): String = when (categoryId) {
        AncsConstants.CATEGORY_INCOMING_CALL -> Notification.CATEGORY_CALL
        AncsConstants.CATEGORY_MISSED_CALL -> Notification.CATEGORY_MISSED_CALL
        AncsConstants.CATEGORY_VOICEMAIL -> Notification.CATEGORY_VOICEMAIL
        AncsConstants.CATEGORY_SOCIAL -> Notification.CATEGORY_SOCIAL
        AncsConstants.CATEGORY_SCHEDULE -> Notification.CATEGORY_EVENT
        AncsConstants.CATEGORY_EMAIL -> Notification.CATEGORY_EMAIL
        else -> Notification.CATEGORY_MESSAGE
    }

    private fun buildServiceNotification(text: String): Notification {
        val intent = PendingIntent.getActivity(
            this, 0,
            MainActivity.openIntent(this),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, AncsApplication.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notification_default)
            .setContentTitle("WearBridge")
            .setContentText(text)
            .setContentIntent(intent)
            .setOngoing(true)
            .setSilent(true)
            // 每次連線狀態改變都會重貼，而小米 Watch 5 對靜音的狀態通知仍會提醒；這一項是否有效還沒有實機確認
            .setOnlyAlertOnce(true)
            .build()
    }

    private val knownAppNames = mapOf(
        // Apple Apps
        "com.apple.MobileSMS" to "Messages",
        "com.apple.mobilemail" to "Mail",
        "com.apple.mobilecal" to "Calendar",
        "com.apple.facetime" to "FaceTime",
        "com.apple.reminders" to "Reminders",
        "com.apple.news" to "News",
        "com.apple.mobilenotes" to "Notes",
        "com.apple.Health" to "Health",
        "com.apple.Fitness" to "Fitness",
        "com.apple.weather" to "Weather",
        "com.apple.Maps" to "Maps",
        "com.apple.Music" to "Music",
        "com.apple.stocks" to "Stocks",
        "com.apple.camera" to "Camera",
        "com.apple.Passbook" to "Wallet",
        "com.apple.Preferences" to "Settings",
        "com.apple.mobiletimer" to "Clock",
        "com.apple.podcasts" to "Podcasts",
        "com.apple.findmy" to "Find My",
        "com.apple.Photos" to "Photos",
        "com.apple.TestFlight" to "TestFlight",
        "com.apple.AppStore" to "App Store",
        "com.apple.Passwords" to "Passwords",
        "com.apple.tips" to "Tips",
        "com.apple.shortcuts" to "Shortcuts",
        "com.apple.Home" to "Home",
        "com.apple.iBooks" to "Books",
        "com.apple.tv" to "TV",
        "com.apple.ScreenTimeNotifications" to "Screen Time",

        // Messaging
        "net.whatsapp.WhatsApp" to "WhatsApp",
        "net.whatsapp.WhatsAppSMB" to "WhatsApp Business",
        "ph.telegra.Telegraph" to "Telegram",
        "jp.naver.line" to "LINE",
        "com.tencent.xin" to "WeChat",
        "com.facebook.Messenger" to "Messenger",
        "org.whispersystems.signal" to "Signal",
        "com.tinyspeck.chatlyio" to "Slack",
        "com.hammerandchisel.discord" to "Discord",

        // Social
        "com.atebits.Tweetie2" to "X",
        "com.burbn.instagram" to "Instagram",
        "com.facebook.Facebook" to "Facebook",
        "com.linkedin.LinkedIn" to "LinkedIn",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.toyopagroup.picaboo" to "Snapchat",
        "com.burbn.barcelona" to "Threads",
        "com.reddit.Reddit" to "Reddit",

        // Email & Productivity
        "com.google.Gmail" to "Gmail",
        "com.microsoft.Office.Outlook" to "Outlook",
        "com.google.calendar" to "Google Calendar",
        "notion.id" to "Notion",
        "com.grammarly.keyboard" to "Grammarly",

        // Google Apps
        "com.google.GoogleMobile" to "Google",
        "com.google.Maps" to "Google Maps",
        "com.google.Drive" to "Google Drive",
        "com.google.Photos" to "Google Photos",
        "com.google.photos" to "Google Photos",
        "com.google.Chromecast" to "Google Home",
        "com.google.chrome.ios" to "Chrome",
        "com.google.ios.youtube" to "YouTube",

        // Entertainment & Media
        "com.spotify.client" to "Spotify",
        "com.shazam.Shazam" to "Shazam",

        // Ride-sharing & Delivery
        "com.ubercab.UberClient" to "Uber",
        "com.ubercab.UberEats" to "Uber Eats",

        // Finance & Banking
        "au.com.westpac.ConsultWPC" to "Westpac",
        "au.com.westpac.banking" to "Westpac",
        "com.stake.stake" to "Stake",
        "au.com.hellostake" to "Stake",
        "com.afterpay.afterpay-consumer" to "Afterpay",

        // Health & Fitness
        "com.anytimefitness.club" to "Anytime Fitness",
        "com.anytimefitness.atfmobile" to "Anytime Fitness",
        "au.com.hotdoc.app" to "HotDoc",
        "com.hotdoc.patient" to "HotDoc",

        // Telecom
        "com.jio.myjio" to "Jio",
        "com.ril.ajio" to "Jio",

        // Shopping & Services
        "au.com.auspost" to "AusPost",
        "com.auspost.MyPost" to "AusPost",

        // Smart Home
        "com.philips.hue.gen4" to "Hue",
        "com.signify.hue.blue" to "Hue",

        // Gaming
        "com.microsoft.smartglass" to "Xbox",
        "com.microsoft.xboxapp" to "Xbox",

        // VPN
        "com.surfshark.vpnclient" to "Surfshark",

        // Other
        "com.producthunt.ProductHuntApp" to "Product Hunt",
        "com.github.stormbreaker.prod" to "GitHub",
    )
}
