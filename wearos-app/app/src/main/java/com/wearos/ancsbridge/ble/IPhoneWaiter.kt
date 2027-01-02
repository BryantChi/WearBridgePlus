package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [ReconnectMode.ADVERTISE]（不裝 App 直接配對）斷線時，把 iPhone 等回來。兩邊同時進行，先接上的算數：
 * 手錶廣播，等 iPhone 自己連進來；手錶也定期主動去連。
 *
 * 主要靠廣播：iPhone 看到 ANCS 徵求標記，幾秒內就會自己連進來。主動去連只是備援，而且次數有限，
 * 見 [MAX_ATTEMPTS]。
 */
@SuppressLint("MissingPermission")
class IPhoneWaiter(
    private val context: Context,
    private val scope: CoroutineScope,
    private val connectionManager: BleConnectionManager,
    private val advertiser: AncsAdvertiser,
    private val record: (DiagnosticEvent, Int?) -> Unit
) {

    private companion object {
        const val TAG = "IPhoneWaiter"

        // some watches restart Bluetooth without a STATE_CHANGED broadcast (OnePlus Watch 2's
        // co-processor handover), silently dropping the advertising set, so restart it on this
        // cadence while waiting for the iPhone
        const val ADVERTISE_REFRESH_MS = 60_000L
        const val ADVERTISE_RETRY_MS = 15_000L

        // 小米 Watch 5 實測，連續約 6 次沒有回應後，藍牙會卡住，要重新開機才會恢復。
        // iPhone 不在旁邊時就會一直沒有回應，所以試幾次就好；啟動時和使用者按下按鈕時還會另外試一次
        const val MAX_ATTEMPTS = 3
        const val MAX_CLAIMS = 5
        const val MAX_PAUSE_MS = 15 * 60_000L
        // 先讓 iPhone 有時間自己連進來，否則兩邊會同時搶著接通
        const val FIRST_PAUSE_MS = 10_000L
        const val FIRST_CLAIM_PAUSE_MS = 60_000L
        const val MAX_CLAIM_PAUSE_MS = 15 * 60_000L
        // iPhone 在旁邊時幾秒內就會有結果
        const val DIRECT_ATTEMPT_MS = 15_000L
        // iPhone 已經連進來，用配對時的位址應該馬上就接上
        const val CLAIM_MS = 8_000L
        // 使用者按下「重新連線」後，多久以內連進來的裝置視為就是他要的
        const val ASKED_WINDOW_MS = 2 * 60_000L
    }

    private var job: Job? = null
    private var askedUntil = 0L

    // 失敗後間隔逐次拉長。連上以前都不歸零，否則反覆「接通又斷開」時會一直重連
    private var pause = FIRST_PAUSE_MS
    private var attemptsLeft = MAX_ATTEMPTS
    private var claimPause = FIRST_CLAIM_PAUSE_MS
    private var claimsLeft = MAX_CLAIMS
    private var nextClaimAt = 0L

    /** 次數用完已經記過了。次數沒有歸零以前，每次斷線都會再走到用完，不必重複記。 */
    private var isRunOutRecorded = false

    private val now get() = SystemClock.elapsedRealtime()

    /** 開始等待。已經在等、已經連上，或使用者選擇中斷時不做任何事。 */
    fun start() {
        if (ReconnectMode.get(context) != ReconnectMode.ADVERTISE) return
        if (connectionManager.isUserDisconnected) return
        // 已經連上就不必廣播：重新開啟 App 時也會走到這裡，否則會一直廣播到下次斷線
        if (connectionManager.connectionState.value is ConnectionState.Connected) return
        // 還沒配對過就不廣播：連入的 iPhone 會被忽略，還會占住連線，讓配對畫面等不到它
        if (!connectionManager.expectsIPhone) return
        if (job?.isActive == true) return
        job = scope.launch {
            delay(connectionManager.silentLinkPause.remainingMs)
            // 配對期間暫停，等配對結束再繼續
            advertiser.isPairing.collectLatest { pairing -> if (!pairing) waitWhilePaired() }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        connectionManager.stopTryingQuietly()
    }

    /** 重新從最短的間隔開始：連上了，或藍牙重新開啟。 */
    fun resetPauses() {
        connectionManager.silentLinkPause.skip()
        pause = FIRST_PAUSE_MS
        attemptsLeft = MAX_ATTEMPTS
        claimsLeft = MAX_CLAIMS
        claimPause = FIRST_CLAIM_PAUSE_MS
        nextClaimAt = 0
        askedUntil = 0
        isRunOutRecorded = false
    }

    /** 使用者按了「重新連線」。背景嘗試的次數不歸零，否則一直按就會讓藍牙卡住。 */
    fun askedByUser() {
        connectionManager.silentLinkPause.skip()
        // iPhone 多半剛回到旁邊，這次沒接上也要很快再試
        pause = FIRST_PAUSE_MS
        claimPause = FIRST_CLAIM_PAUSE_MS
        nextClaimAt = 0
        askedUntil = now + ASKED_WINDOW_MS
    }

    private suspend fun waitWhilePaired() = coroutineScope {
        launch { keepReachingOut() }
        advertise()
        stop() // 配對被移除了；不停掉的話，重新配對後 start() 會以為還在等
    }

    private suspend fun keepReachingOut() {
        try {
            while (attemptsLeft > 0) {
                delay(pause)
                if (connectionManager.isBusy) continue
                if (isXiaomiWatch5) attemptsLeft--
                pause = (pause * 4).coerceAtMost(MAX_PAUSE_MS)
                connectionManager.reachOut(quietly = true)
                delay(DIRECT_ATTEMPT_MS)
                if (connectionManager.isTryingQuietly) record(DiagnosticEvent.CONNECT_FAILED, null)
                connectionManager.stopTryingQuietly()
                // 其他手錶在休息期間交給藍牙晶片等 iPhone 出現，幾乎不耗電。小米 Watch 5 沒有這個功能
                if (!isXiaomiWatch5 && !connectionManager.isBusy) connectionManager.reachOut(quietly = true, autoConnect = true)
            }
            // 最後一次正在接通時還不知道結果；真的失敗的話，會重新開始等待並再走到這裡
            if (!isRunOutRecorded && !connectionManager.isBusy) {
                isRunOutRecorded = true
                record(DiagnosticEvent.STOPPED_REACHING_OUT, null)
            }
        } finally {
            connectionManager.stopTryingQuietly()
        }
    }

    /** 廣播到 iPhone 連進來為止。等待期間配對可能被移除，每一輪都要再確認。 */
    @Suppress("TooGenericExceptionCaught") // 沒有權限、藍牙關閉等都會丟出不同的例外，都不該讓服務閃退
    private suspend fun advertise() {
        // 只供記錄：接手連入的裝置或失敗之後，廣播停了一段時間，要另外列一筆，才看得出停了多久
        var event = DiagnosticEvent.ADVERTISING
        val onStarted = {
            record(event, null)
            event = DiagnosticEvent.ADVERTISING_AGAIN
        }
        while (connectionManager.expectsIPhone) {
            try {
                val device = withTimeoutOrNull(ADVERTISE_REFRESH_MS) { advertiser.advertise(background = true, onStarted).first() }
                if (device != null) {
                    event = DiagnosticEvent.ADVERTISING
                    takeOver(device)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Advertising unavailable: ${e.message}")
                event = DiagnosticEvent.ADVERTISING
                record(DiagnosticEvent.ADVERTISE_FAILED, (e as? AdvertisingFailedException)?.errorCode)
                delay(ADVERTISE_RETRY_MS)
            }
        }
    }

    private suspend fun takeOver(device: BluetoothDevice) {
        // 傳統藍牙那一份配對連不上 ANCS，要改用 BLE 的那一份
        val isListed = PairedIPhone.isSaved(context, device) ||
            device.bondState == BluetoothDevice.BOND_BONDED && device.type != BluetoothDevice.DEVICE_TYPE_CLASSIC
        record(if (isListed) DiagnosticEvent.LINKED_IN else DiagnosticEvent.UNLISTED_LINKED_IN, device.kindCode)
        if (isListed) connectionManager.attach(device) else claim(device)
        // 有結果以前不重新廣播：重新廣播會關掉 GattServer，iPhone 的連線就斷了
        connectionManager.connectionState.first { it !is ConnectionState.Connecting && it !is ConnectionState.Bonding }
    }

    /**
     * 連進來的位址不在配對清單裡：可能是換了隨機位址的 iPhone，也可能是陌生裝置，從位址分不出來。
     * 所以改用配對時的位址去接，陌生裝置的位址不同，接不上。還是接不上，而且使用者剛按過「重新連線」時，
     * 才比照配對畫面和它重新配對。背景不能這樣做，否則任何人都能把假通知送到手錶上。
     */
    private suspend fun claim(device: BluetoothDevice) {
        // 它還連著時，系統不會回應下面的要求：小米 Watch 5 上，它可能就是那支 iPhone
        advertiser.release(device)
        val wasAsked = now < askedUntil
        if (wasAsked || now >= nextClaimAt && claimsLeft > 0) {
            if (isXiaomiWatch5) claimsLeft--
            nextClaimAt = now + claimPause
            claimPause = (claimPause * 2).coerceAtMost(MAX_CLAIM_PAUSE_MS)
            connectionManager.reachOut(quietly = true)
            delay(CLAIM_MS)
            if (!connectionManager.isGettingThrough) connectionManager.stopTryingQuietly()
        }
        if (connectionManager.isGettingThrough) return
        if (wasAsked && device.hasChangingAddress) {
            Log.i(TAG, "Pairing again as ${device.logId}")
            connectionManager.connect(device, autoReconnect = false)
        } else {
            delay(ADVERTISE_REFRESH_MS)
        }
    }
}
