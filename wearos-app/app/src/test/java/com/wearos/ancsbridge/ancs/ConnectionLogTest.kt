package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.AdvertiseSettings
import android.content.Intent
import android.provider.Settings
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.diagnostics.DiagnosticEntry
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.ADVERTISE_FAILED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.ADVERTISING
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.ADVERTISING_AGAIN
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.BLUETOOTH_OFF
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.CONNECTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.CONNECT_FAILED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.DISCONNECTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.LINKED_IN
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.PROCESS_ENDED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.REACHED_OUT
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.SERVICE_STARTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.STOPPED_REACHING_OUT
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.UNLISTED_LINKED_IN
import com.wearos.ancsbridge.diagnostics.StartReason
import com.wearos.ancsbridge.diagnostics.sleptBefore
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.viewmodel.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowActivityManager
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

private var failedQueries = 0

/** 有些手錶的系統服務可能不讓 App 查。 */
@Implements(ActivityManager::class)
class BrokenActivityManager : ShadowActivityManager() {
    @Implementation
    override fun getHistoricalProcessExitReasons(packageName: String?, pid: Int, maxNum: Int): List<ApplicationExitInfo> {
        failedQueries++
        throw SecurityException("not allowed")
    }
}

/** iPhone 離開範圍後沒有自動連回時，只看診斷頁的紀錄能分辨哪些原因，又有哪些分不出來。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, RecordingAdvertiser::class])
class ConnectionLogTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private var service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val log get() = app.diagnostics.state.value.log
    private val events get() = log.map { it.event }

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        iPhone = FakeIPhone(app)
        iPhone.onXiaomi()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun send(intent: Intent?) {
        service.get().onStartCommand(intent, 0, 0)
        idle()
    }

    private fun start(intent: Intent? = Intent(AncsService.ACTION_START)) {
        service.create()
        send(intent)
    }

    /** 連線穩定一陣子之後，iPhone 離開範圍。 */
    private fun leave() {
        start()
        iPhone.accept()
        idleFor(Duration.ofMinutes(5))
        iPhone.dropLink()
    }

    private fun count(event: DiagnosticEvent) = log.count { it.event == event }
    private fun newest(event: DiagnosticEvent): DiagnosticEntry = log.first { it.event == event }

    /** 斷線之後的紀錄，舊的在前。 */
    private fun sinceLeaving() = log.takeWhile { it.event != DISCONNECTED }.reversed()

    /** 正常：手錶找過 3 次之後只等待，iPhone 回來時自己連進來。 */
    @Test
    fun `coming back is listed step by step`() {
        leave()
        idleFor(Duration.ofMinutes(10))
        iPhone.linkIn()
        iPhone.accept()
        val steps = sinceLeaving().map { it.event }
        assertEquals(ADVERTISING, steps.first())
        assertEquals(3, steps.count { it == REACHED_OUT })
        assertEquals(3, steps.count { it == CONNECT_FAILED })
        assertEquals(listOf(STOPPED_REACHING_OUT, ADVERTISING_AGAIN, LINKED_IN, CONNECTED), steps.takeLast(4))
        val again = newest(ADVERTISING_AGAIN)
        assertTrue("$again", again.count in 9..10)
    }

    /**
     * 原因 1（iPhone 沒有連進來）與原因 3（iPhone 已連上手錶系統，但 App 不知道）的紀錄完全一樣。
     * 只看手錶分不出來，還要看 iPhone 的藍牙頁。
     */
    @Test
    fun `an unnoticed link looks the same as an iPhone that is away`() {
        leave()
        idleFor(Duration.ofMinutes(10))
        iPhone.isJoinedOnSystemBy(iPhone.paired)
        val before = events
        idleFor(Duration.ofMinutes(30))
        assertEquals("nothing but the counter changes", before, events)
        assertEquals(ADVERTISING_AGAIN, events.first())
        assertTrue(newest(ADVERTISING_AGAIN).count in 38..40)
    }

    /** 原因 2：睡著時計時停住，下一次主動連線就會拖很久。 */
    @Test
    fun `sleep between two attempts is visible`() {
        leave()
        idleFor(Duration.ofSeconds(30))
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(20))
        idleFor(Duration.ofMinutes(2))
        assertEquals(Duration.ofMinutes(20).toMillis(), log.indices.sumOf { log.sleptBefore(it) ?: 0 })
        assertEquals("awake time is not counted as sleep", 1, log.indices.count { (log.sleptBefore(it) ?: 0) > 0 })
    }

    /** 原因 4：連進來的位址認不得，後面沒有「已連線」。 */
    @Test
    fun `an unknown address that is not taken over is visible`() {
        leave()
        idleFor(Duration.ofMinutes(10))
        iPhone.linkIn(iPhone.stranger)
        idleFor(Duration.ofMinutes(5))
        val steps = sinceLeaving().map { it.event }
        assertEquals(1, steps.count { it == UNLISTED_LINKED_IN })
        assertFalse(CONNECTED in steps)
        assertEquals("the pause in advertising has an end", listOf(ADVERTISING, ADVERTISING_AGAIN), steps.takeLast(2))
    }

    /** 原因 5：App 以為還連著，所以沒有「中斷連線」，也沒有在廣播。 */
    @Test
    fun `a connection that is only believed to exist ends with Connected`() {
        start()
        iPhone.accept()
        idleFor(Duration.ofMinutes(30))
        assertEquals(CONNECTED, events.first())
    }

    /** 原因 7：按了「中斷連線」，之後不會開始廣播。 */
    @Test
    fun `after the user disconnects nothing follows`() {
        start()
        iPhone.accept()
        send(Intent(AncsService.ACTION_DISCONNECT))
        idleFor(Duration.ofMinutes(30))
        assertEquals(DISCONNECTED, events.first())
    }

    /** 原因 8：藍牙卡住，廣播沒有任何回覆。 */
    @Test
    fun `advertising without an answer never counts as started`() {
        leave()
        idleFor(Duration.ofMinutes(5))
        advertiserAnswers = false
        idleFor(Duration.ofHours(1))
        assertEquals(ADVERTISE_FAILED, events.first())
        assertEquals(null, log.first().code)
        assertTrue("${log.first()}", log.first().count > 100)
        assertEquals("the reason is not pushed out", 1, count(DISCONNECTED))
        advertiserAnswers = true
        idleFor(Duration.ofMinutes(5))
        assertEquals(listOf(ADVERTISING_AGAIN, ADVERTISING, ADVERTISE_FAILED), events.take(3))
    }

    @Test
    fun `a day of waiting takes one line and few writes`() {
        leave()
        idleFor(Duration.ofMinutes(5))
        val before = events
        idleFor(Duration.ofHours(24))
        assertEquals(before, events)
        assertTrue("${log.first()}", log.first().count > 1_400)
    }

    /** 別人的裝置反覆連進來，也不能把斷線當時的紀錄擠掉。 */
    @Test
    fun `a stranger who keeps linking in does not push out the absence`() {
        leave()
        repeat(24 * 6) {
            iPhone.linkIn(iPhone.stranger)
            idleFor(Duration.ofMinutes(10))
        }
        assertEquals(1, count(DISCONNECTED))
        assertEquals(1, count(SERVICE_STARTED))
        assertTrue("${log.size} entries", log.size < 50)
        assertEquals(24 * 6, log.filter { it.event == UNLISTED_LINKED_IN }.sumOf { it.count })
    }

    /** 連線不滿一分鐘又斷線時次數不會歸零，每次斷線都會再走到「用完」。 */
    @Test
    fun `running out of attempts is recorded once per absence`() {
        leave()
        idleFor(Duration.ofMinutes(10))
        assertEquals(1, count(STOPPED_REACHING_OUT))
        repeat(3) {
            iPhone.linkIn()
            iPhone.accept()
            idleFor(Duration.ofSeconds(20))
            iPhone.dropLink()
            idleFor(Duration.ofMinutes(2))
        }
        assertEquals(1, count(STOPPED_REACHING_OUT))

        iPhone.linkIn()
        iPhone.accept()
        idleFor(Duration.ofMinutes(5))
        iPhone.dropLink()
        idleFor(Duration.ofMinutes(10))
        assertEquals("a new absence", 2, count(STOPPED_REACHING_OUT))
    }

    @Test
    fun `a third attempt that gets through is not running out`() {
        leave()
        val before = iPhone.connectionAttempts
        while (iPhone.connectionAttempts < before + 3) idleFor(Duration.ofSeconds(1))
        idleFor(Duration.ofSeconds(14))
        iPhone.accept()
        assertTrue(AncsService.sharedConnectionState.value is ConnectionState.Connected)
        idleFor(Duration.ofMinutes(5))
        assertEquals(0, count(STOPPED_REACHING_OUT))
    }

    /** 接通了但還沒開始收通知：還不知道成不成功，等它真的失敗才算用完。 */
    @Test
    fun `a third attempt still getting through is not running out yet`() {
        leave()
        iPhone.neverAnswers()
        val before = iPhone.connectionAttempts
        while (iPhone.connectionAttempts < before + 3) idleFor(Duration.ofSeconds(1))
        idleFor(Duration.ofSeconds(10))
        iPhone.accept()
        idleFor(Duration.ofSeconds(8))
        assertFalse(AncsService.sharedConnectionState.value is ConnectionState.Connected)
        assertEquals(0, count(STOPPED_REACHING_OUT))
        idleFor(Duration.ofMinutes(1))
        assertEquals(1, count(STOPPED_REACHING_OUT))
    }

    /** 其他手錶不會停止主動尋找。 */
    @Test
    fun `other watches never run out`() {
        ShadowBuild.setModel("Pixel Watch 3")
        leave()
        idleFor(Duration.ofHours(24))
        assertEquals(0, count(STOPPED_REACHING_OUT))
        assertEquals(1, count(DISCONNECTED))
    }

    /** 配對畫面的廣播是使用者開的，和等 iPhone 回來無關。 */
    @Test
    fun `advertising on the pairing screen is not listed`() {
        leave()
        idleFor(Duration.ofSeconds(5))
        val before = log
        val screen = MainViewModel(app)
        screen.pairWithoutApp()
        idleFor(Duration.ofSeconds(30))
        assertTrue(screen.isScanning.value)
        assertEquals(1, iPhone.advertisements)
        assertEquals(before, log)
        screen.stopScan()
    }

    /** 系統太晚才回覆成功：App 已經放棄這次廣播，不能記成成功。 */
    @Test
    fun `a late answer is not a start`() {
        advertiserAnswers = false
        start()
        idleFor(Duration.ofSeconds(1))
        assertFalse(ADVERTISING in events)
        send(Intent(AncsService.ACTION_DISCONNECT))
        checkNotNull(unanswered).onStartSuccess(AdvertiseSettings.Builder().build())
        idle()
        assertFalse(ADVERTISING in events)
    }

    private fun reasonOf(intent: Intent?): Int? {
        start(intent)
        return newest(SERVICE_STARTED).code
    }

    private val byBootReceiver get() = Intent(AncsService.ACTION_RECONNECT)

    @Test
    fun `opening the app is the reason`() = assertEquals(StartReason.APP_OPENED.code, reasonOf(Intent(AncsService.ACTION_START)))

    @Test
    fun `tapping Reconnect is the reason`() {
        MainViewModel(app).reconnect()
        assertEquals(StartReason.RECONNECT.code, reasonOf(shadowOf(app).nextStartedService))
    }

    /** START_STICKY：系統結束服務後自己重啟，沒有 intent。 */
    @Test
    fun `a restart by the system is the reason`() = assertEquals(StartReason.SYSTEM.code, reasonOf(null))

    @Test
    fun `an action of a stopped app is another reason`() =
        assertEquals(StartReason.OTHER.code, reasonOf(Intent(AncsService.ACTION_CLEAR_ALL)))

    private fun startAgain(intent: Intent?): Int? {
        service.destroy()
        idle()
        service = Robolectric.buildService(AncsService::class.java)
        return reasonOf(intent)
    }

    private fun reboot() {
        val count = Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, 0)
        Settings.Global.putInt(app.contentResolver, Settings.Global.BOOT_COUNT, count + 1)
    }

    private fun update() {
        shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).lastUpdateTime += 86_400_000
    }

    /** 開機與更新由同一個接收器啟動，intent 完全一樣，只能和上次啟動時比較。 */
    @Test
    fun `a reboot and an update are told apart`() {
        reboot()
        start()
        reboot()
        assertEquals(StartReason.BOOT.code, startAgain(byBootReceiver))
        update()
        assertEquals(StartReason.UPDATE.code, startAgain(byBootReceiver))
    }

    /** 分不出來就說不知道：沒有上次的紀錄、兩件事都發生過，或都沒有。 */
    @Test
    fun `an unclear start is called unknown`() {
        reboot()
        assertEquals(StartReason.UNKNOWN.code, reasonOf(byBootReceiver))
        assertEquals(StartReason.UNKNOWN.code, startAgain(byBootReceiver))
        reboot()
        update()
        assertEquals(StartReason.UNKNOWN.code, startAgain(byBootReceiver))
    }

    @Test
    fun `a watch that does not count its boots gives no reason`() {
        start()
        update()
        assertEquals(StartReason.UNKNOWN.code, startAgain(byBootReceiver))
    }

    /** 查上次怎麼結束只是附帶的，查詢失敗時服務還是要能啟動。 */
    @Test
    @Config(shadows = [BrokenActivityManager::class])
    fun `the service starts even if the last exit cannot be read`() {
        app.diagnostics.record(DISCONNECTED) // 有上次的紀錄才會去查
        start()
        assertEquals("asked", 1, failedQueries)
        assertEquals(1, count(SERVICE_STARTED))
        assertEquals(0, count(PROCESS_ENDED))
        iPhone.accept()
        assertEquals(CONNECTED, events.first())
    }

    @Test
    fun `later commands do not change the reason`() {
        start(null)
        send(Intent(AncsService.ACTION_START))
        assertEquals(StartReason.SYSTEM.code, newest(SERVICE_STARTED).code)
        assertEquals(1, count(SERVICE_STARTED))
    }

    @Test
    fun `turning Bluetooth off is listed`() {
        leave()
        app.sendBroadcast(
            Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF)
        )
        idle()
        assertTrue("$events", events.indexOf(BLUETOOTH_OFF) in 0 until events.indexOf(DISCONNECTED))
    }
}
