package com.wearos.ancsbridge.ui

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ancs.FakeIPhone
import com.wearos.ancsbridge.ancs.TrackingBluetoothManager
import com.wearos.ancsbridge.ancs.idle
import com.wearos.ancsbridge.ancs.idleFor
import com.wearos.ancsbridge.ancs.messages
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.health.WorkoutService
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.update.AppVersion
import com.wearos.ancsbridge.update.Release
import com.wearos.ancsbridge.update.UpdateMode
import com.wearos.ancsbridge.update.UpdateNotice
import com.wearos.ancsbridge.update.Updater
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * App 的畫面還留著時，沒按過「中斷連線」就只回到畫面。按過的話，點通知一律重新連線；從 App 清單回來
 * 則看畫面當初由誰打開：由通知打開的會重新連線，由 App 清單打開的不會，和 1.0.12 相同。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, shadows = [TrackingBluetoothManager::class])
class NotificationReconnectTest {

    /** 沒有它的話，「正在連線」的動畫會讓模擬的時間一直前進，連線馬上就逾時。 */
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val manager = app.getSystemService(NotificationManager::class.java)
    private var service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val state get() = AncsService.sharedConnectionState.value

    /** App 清單用的 Intent。 */
    private val fromList = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setComponent(ComponentName(app, MainActivity::class.java))

    init {
        app.setUpdateMode(UpdateMode.OFF) // 測試時不要真的連上 GitHub
        shadowOf(app).grantPermissions(*STARTUP_REQUIRED_PERMISSIONS.toTypedArray(), Manifest.permission.BLUETOOTH_ADVERTISE)
        iPhone = FakeIPhone(app)
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        markDisconnected(false) // 標記屬於整個行程，不能留給下一項測試
    }

    private fun markDisconnected(pressed: Boolean) =
        MainActivity::class.java.getDeclaredField("disconnected").apply { isAccessible = true }.setBoolean(null, pressed)

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    /** 模擬環境只記下 App 要求啟動服務，要自己送過去。傳回送了幾次。 */
    private fun deliverStarts(): Int {
        idle()
        val starts = generateSequence { shadowOf(app).nextStartedService }
            .filter { it.component?.className == AncsService::class.java.name }.toList()
        starts.forEach { service.get().onStartCommand(it, 0, 0) }
        idle()
        return starts.size
    }

    /** 等 iPhone 時首頁沒有「中斷連線」按鈕，所以直接做按鈕會做的兩件事。按得到的情況用 [press]。 */
    private fun disconnect() {
        markDisconnected(true)
        service.get().onStartCommand(Intent(AncsService.ACTION_DISCONNECT), 0, 0)
        idle()
        assertEquals(ConnectionState.Idle, state)
    }

    private fun ActivityScenario<MainActivity>.receive(intent: Intent): Int {
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }
        return deliverStarts()
    }

    private fun tapOn(id: Int): Intent = shadowOf(shadowOf(manager).getNotification(id).contentIntent).savedIntent

    private val status get() = tapOn(AncsService.SERVICE_NOTIFICATION_ID)

    /** App 真正貼出的四種通知。訊息要連線中才收得到。 */
    private fun allTaps(): Map<String, Intent> {
        iPhone.notify(1)
        iPhone.answer(1, "jp.naver.line", "小明", "你好")
        iPhone.answerAppName("jp.naver.line", "LINE")
        idle()
        UpdateNotice(app, app.getSharedPreferences("test", Context.MODE_PRIVATE))
            .show(Release(AppVersion(listOf(9, 9)), notes = "", url = "", size = 1, sha256 = null))
        shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val workout = Robolectric.buildService(WorkoutService::class.java).create().startCommand(0, 1).get()
        return mapOf(
            "訊息" to shadowOf(app.messages.single().contentIntent).savedIntent,
            "連線狀態" to status,
            "運動" to shadowOf(shadowOf(workout).lastForegroundNotification.contentIntent).savedIntent,
            "有新版本" to tapOn(Updater.NOTIFICATION_ID)
        )
    }

    /** 讓 App 以為服務正在執行；模擬環境不會自己列出來。 */
    private fun serviceIsRunning(running: Boolean = true) {
        val info = ActivityManager.RunningServiceInfo().apply { service = ComponentName(app, AncsService::class.java) }
        shadowOf(app.getSystemService(ActivityManager::class.java)).setServices(listOf(info).filter { running })
    }

    private fun ActivityScenario<MainActivity>.tapEvery20Seconds(times: Int) = repeat(times) {
        receive(status)
        idleFor(Duration.ofSeconds(20))
    }

    private fun turnBluetooth(on: Boolean) {
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(on)
        val state = if (on) BluetoothAdapter.STATE_ON else BluetoothAdapter.STATE_OFF
        app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, state))
        idle()
    }

    private fun press(button: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(button))
        compose.onNodeWithText(button).performClick()
        deliverStarts()
    }

    private fun open(connected: Boolean = true, test: (ActivityScenario<MainActivity>) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            deliverStarts()
            serviceIsRunning()
            if (connected) {
                iPhone.accept()
                assertConnected()
            }
            test(scenario)
        }
    }

    private fun assertConnected() = assertTrue("$state", state is ConnectionState.Connected)

    @Test
    fun `after Disconnect a tap on any notification reconnects`() = open { scenario ->
        for ((name, tap) in allTaps()) {
            disconnect()
            scenario.receive(tap)
            assertTrue("$name：$state", state is ConnectionState.Connecting)
            iPhone.accept()
            assertConnected()
        }
    }

    /** 防止退步：由 App 清單打開的畫面不會重新連線。先點過一次通知，確認標記沒有留下來。 */
    @Test
    fun `after Disconnect the app list and the screen turning on do not reconnect`() = open { scenario ->
        scenario.receive(status)
        disconnect()
        assertEquals(0, scenario.receive(fromList))
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(0, deliverStarts())
        assertEquals(ConnectionState.Idle, state)
    }

    // region 按「中斷連線」並離開後，從 App 清單打開
    //
    // 期望值是 1.0.12 在模擬器（Wear OS 6）上的結果，每種走 3 次。那一版由通知打開的畫面，按返回離開會關閉，
    // 按錶冠離開則會在上面再疊一個，兩種都會重新連線；由清單打開的畫面會留著，所以不會。
    // 每一輪都重新按「中斷連線」，數字是從清單打開時要求啟動服務的次數。

    @Test
    fun `a screen opened by a notification reconnects`() {
        assertEquals("按返回離開", listOf(1), disconnectAndReopen(fromNotification, Leave.BACK))
        assertEquals("按錶冠離開", listOf(1), disconnectAndReopen(fromNotification, Leave.CROWN))
    }

    @Test
    fun `a screen opened from the app list does not reconnect`() {
        assertEquals("按返回離開", listOf(0), disconnectAndReopen(fromList, Leave.BACK))
        assertEquals("按錶冠離開", listOf(0), disconnectAndReopen(fromList, Leave.CROWN))
    }

    /** 藍牙關過之後，狀態就看不出使用者按過「中斷連線」。 */
    @Test
    fun `a screen opened by a notification reconnects although Bluetooth was off in between`() {
        ActivityScenario.launch<MainActivity>(fromNotification).use { scenario ->
            deliverStarts()
            press("停止連線")
            turnBluetooth(on = false)
            turnBluetooth(on = true)
            scenario.leave(Leave.CROWN)
            assertEquals(1, scenario.returnWith(fromList))
        }
    }

    /** 1.0.12 按返回後，第二次的畫面是由清單打開的。 */
    @Test
    fun `after leaving with back it counts as opened from the app list`() {
        assertEquals(listOf(1, 0, 0), disconnectAndReopen(fromNotification, Leave.BACK, Leave.BACK, Leave.CROWN))
    }

    @Test
    fun `leaving with the crown reconnects every time`() {
        assertEquals(listOf(1, 1, 1, 0), disconnectAndReopen(fromNotification, Leave.CROWN, Leave.CROWN, Leave.BACK, Leave.CROWN))
    }

    @Test
    fun `a tap does not change who opened the screen`() {
        for (leave in Leave.entries) {
            assertEquals("$leave", listOf(0), disconnectAndReopen(fromList, leave) { it.receive(fromNotification) })
        }
    }

    @Test
    fun `a recreated screen remembers who opened it`() {
        for (leave in Leave.entries) {
            assertEquals("$leave", listOf(1), disconnectAndReopen(fromNotification, leave) { it.recreate() })
            assertEquals("$leave", listOf(0), disconnectAndReopen(fromList, leave) { it.recreate() })
        }
    }

    /** 防止退步：沒按過「中斷連線」時不會多連；1.0.12 會多連一次。 */
    @Test
    fun `without Disconnect a screen opened by a notification does not call again`() {
        for (leave in Leave.entries) {
            ActivityScenario.launch<MainActivity>(fromNotification).use { scenario ->
                deliverStarts()
                assertTrue("$state", state !is ConnectionState.Idle)
                scenario.leave(leave)
                assertEquals("$leave", 0, scenario.returnWith(fromList))
            }
        }
    }

    /** 防止退步：螢幕亮起和從「最近使用」回來時，系統不會送來新的 Intent。 */
    @Test
    fun `the screen turning on or returning from recents does not reconnect`() {
        for (leave in Leave.entries) {
            ActivityScenario.launch<MainActivity>(fromNotification).use { scenario ->
                deliverStarts()
                disconnect()
                scenario.leave(leave)
                assertEquals("$leave", 0, scenario.returnWith(null))
                assertEquals(ConnectionState.Idle, state)
            }
        }
    }

    private enum class Leave { BACK, CROWN }

    private val fromNotification get() = MainActivity.openIntent(app)

    /** 打開畫面，每一輪都中斷、離開，再從清單回來。傳回每一輪回來時要求啟動服務的次數。 */
    private fun disconnectAndReopen(
        openedBy: Intent,
        vararg rounds: Leave,
        afterOpening: (ActivityScenario<MainActivity>) -> Unit = {}
    ): List<Int> = ActivityScenario.launch<MainActivity>(openedBy).use { scenario ->
        afterOpening(scenario)
        deliverStarts()
        rounds.map {
            disconnect()
            scenario.leave(it)
            scenario.returnWith(fromList)
        }
    }

    /** 模擬器上看到的差別：按錶冠時系統會通知是使用者要離開，按返回與右滑都不會。 */
    private fun ActivityScenario<MainActivity>.leave(how: Leave) {
        if (how == Leave.CROWN) onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnUserLeaving(it) }
        moveToState(Lifecycle.State.CREATED)
    }

    /** 和系統的順序一樣，先送 Intent，畫面才回到最上面。 */
    private fun ActivityScenario<MainActivity>.returnWith(intent: Intent?): Int {
        if (intent != null) onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }
        moveToState(Lifecycle.State.RESUMED)
        return deliverStarts()
    }

    // endregion

    /** 重建的畫面本來就會要求一次，但不能因為先前點過通知而多一次。 */
    @Test
    fun `a recreated screen does not repeat the tap`() = open { scenario ->
        scenario.receive(status)
        scenario.recreate()
        assertEquals(1, deliverStarts())
    }

    /** 防止退步。 */
    @Test
    fun `a tap while connected leaves the link alone`() = open { scenario ->
        val attempts = iPhone.connectionAttempts
        scenario.tapEvery20Seconds(3)
        assertConnected()
        assertEquals(attempts, iPhone.connectionAttempts)
        assertEquals(1, iPhone.openLinks)
    }

    @Test
    fun `a tap while waiting keeps the watch waiting`() = open(connected = false) { scenario ->
        iPhone.onXiaomi()
        idleFor(Duration.ofMinutes(5))
        scenario.tapEvery20Seconds(3)
        assertEquals(1, iPhone.advertisements)
        iPhone.linkIn()
        iPhone.accept()
        assertConnected()
    }

    // region 小米 Watch 5：連續約 6 次沒有回應，藍牙就會卡住，要重新開機

    /** 服務本來就在等 iPhone。每多要求一次就多主動連一次，小米 Watch 5 連續太多次藍牙會卡住。 */
    @Test
    fun `without Disconnect a tap never calls`() = open(connected = false) { scenario ->
        idleFor(Duration.ofMinutes(5))
        for (tap in listOf(fromNotification, newVersion, fromNotification)) {
            assertEquals(0, scenario.receive(tap))
            idleFor(Duration.ofSeconds(20))
        }
        assertEquals(1, iPhone.advertisements)
    }

    /** 真的按按鈕：「停止連線」和「中斷連線」做同一件事，「重新連線」則取消它。 */
    @Test
    fun `the buttons decide whether a tap calls`() = open { scenario ->
        press("中斷連線")
        assertEquals(1, scenario.receive(status))
        press("停止連線")
        press("重新連線")
        assertTrue("$state", state is ConnectionState.Connecting)
        assertEquals(0, scenario.receive(status))
    }

    /** 每次中斷後的第一次都要連，不管先前點過幾次。 */
    @Test
    fun `after Disconnect a tap always calls`() = open(connected = false) { scenario ->
        iPhone.onXiaomi()
        idleFor(Duration.ofMinutes(5))
        scenario.tapEvery20Seconds(2)
        repeat(3) {
            press("重新連線")
            press("停止連線")
            assertEquals(ConnectionState.Idle, state)
            val attempts = iPhone.connectionAttempts
            scenario.tapEvery20Seconds(3)
            assertEquals(attempts + 1, iPhone.connectionAttempts)
        }
    }

    /** 中斷後關過藍牙，狀態看起來就和正在等 iPhone 一樣，但其實沒有在等。 */
    @Test
    fun `after Disconnect a tap calls although Bluetooth was off in between`() = open(connected = false) { scenario ->
        iPhone.onXiaomi()
        idleFor(Duration.ofSeconds(20)) // 打開 App 的那次已經結束
        press("重新連線")
        press("停止連線")
        turnBluetooth(on = false)
        turnBluetooth(on = true)
        assertTrue("$state", state is ConnectionState.Disconnected)
        assertEquals(1, scenario.receive(status))
        assertTrue("$state", state is ConnectionState.Connecting)
    }

    // endregion

    // region 小米 Watch 5：同一次離開的主動連線次數，和 1.0.12 比較
    //
    // before 是 1.0.12 的次數。量法：把這幾個情境放進 1.0.12 的原始碼（31f6f14）用同樣的模擬環境執行，不是實機。
    // 唯一的差別是點通知，照模擬器的實測安排。1.0.12 只有當初由一般通知打開的畫面，再點一般通知時會
    // 直接回到前面，不多連；其他情況（由清單或「有新版本」打開，或點的是「有新版本」）都另開一個新畫面。
    // 打開與重建畫面不受限制，和 1.0.12 相同，所以總數仍可能超過 6 次。

    @Test
    fun `opening the app and waiting`() = compare(before = 4, now = 4) { openAndWait() }

    @Test
    fun `ten taps while waiting`() = compare(before = 14, now = 4) { openAndWait().tapEvery20Seconds(10) }

    @Test
    fun `ten taps and one recreated screen`() = compare(before = 15, now = 5) {
        openAndWait().apply { tapEvery20Seconds(10) }.recreateEvery20Seconds(1)
    }

    @Test
    fun `ten taps and three recreated screens`() = compare(before = 17, now = 7) {
        openAndWait().apply { tapEvery20Seconds(10) }.recreateEvery20Seconds(3)
    }

    @Test
    fun `one recreated screen without a tap`() = compare(before = 5, now = 5) { openAndWait().recreateEvery20Seconds(1) }

    @Test
    fun `leaving and opening the app three times without a tap`() = compare(before = 7, now = 7) {
        var screen = openAndWait()
        repeat(3) { screen = screen.leaveAndOpen() }
    }

    @Test
    fun `one tap, then leaving and opening the app`() = compare(before = 6, now = 5) {
        openAndWait().apply { tapEvery20Seconds(1) }.leaveAndOpen()
    }

    @Test
    fun `the service started at boot, the app opened later and one tap`() = compare(before = 6, now = 5) {
        service.get().onStartCommand(Intent(AncsService.ACTION_RECONNECT), 0, 0)
        idleFor(Duration.ofMinutes(5))
        openScreen(Duration.ofSeconds(20)).tapEvery20Seconds(1)
    }

    @Test
    fun `three more taps on a screen opened by a tap`() = compare(before = 4, now = 4) {
        openedByTap { repeat(3) { tapAfterLeaving(fromNotification) } }
    }

    @Test
    fun `the new version on a screen opened by another notification`() = compare(before = 5, now = 4) {
        openedByTap { tapAfterLeaving(newVersion) }
    }

    @Test
    fun `another notification on a screen opened by the new version`() = compare(before = 5, now = 4) {
        openScreen(Duration.ofMinutes(5), newVersion).tapAfterLeaving(fromNotification)
    }

    // 以下是離開後從 App 清單打開。1.0.12 的畫面這時是關閉、疊一層還是留著，照模擬器的實測安排。
    // 都先等 5 分鐘讓背景的 3 次用完；否則背景重試剛好落在每一步的交界，差一點時間就會多算或少算一次。

    @Test
    fun `three rounds of tap, Disconnect, back and the app list`() = compare(before = 7, now = 6) {
        openedByTap {
            repeat(3) { round ->
                if (round > 0) comeBack(fromNotification)
                pause(Leave.BACK)
                comeBack(fromList)
            }
        }
    }

    @Test
    fun `three rounds of tap, back and the app list without Disconnect`() = compare(before = 7, now = 4) {
        openedByTap {
            repeat(3) { round ->
                if (round > 0) comeBack(fromNotification)
                leave(Leave.BACK)
                comeBack(fromList)
            }
        }
    }

    @Test
    fun `Disconnect, back and the app list twice`() = compare(before = 5, now = 5) {
        openedByTap { repeat(2) { pause(Leave.BACK); comeBack(fromList) } }
    }

    @Test
    fun `Disconnect, the crown and the app list twice`() = compare(before = 6, now = 6) {
        openedByTap { repeat(2) { pause(Leave.CROWN); comeBack(fromList) } }
    }

    @Test
    fun `the app list, a tap, Disconnect and the app list`() = compare(before = 5, now = 4) {
        openAndWait().run { comeBack(fromNotification); pause(Leave.BACK); comeBack(fromList) }
    }

    @Test
    fun `a tap, a recreated screen, Disconnect and the app list`() = compare(before = 6, now = 6) {
        openedByTap { recreateEvery20Seconds(1); pause(Leave.BACK); comeBack(fromList) }
    }

    private fun openedByTap(then: ActivityScenario<MainActivity>.() -> Unit) =
        openScreen(Duration.ofMinutes(5), fromNotification).then()

    private val newVersion get() = MainActivity.openIntent(app, showUpdate = true)

    private fun ActivityScenario<MainActivity>.tapAfterLeaving(tap: Intent) {
        leave(Leave.CROWN)
        comeBack(tap)
    }

    private fun ActivityScenario<MainActivity>.pause(how: Leave) {
        disconnect()
        idleFor(Duration.ofSeconds(20))
        leave(how)
    }

    private fun ActivityScenario<MainActivity>.comeBack(with: Intent) {
        returnWith(with)
        idleFor(Duration.ofSeconds(20))
    }

    private fun compare(before: Int, now: Int, scenario: () -> Unit) {
        iPhone.onXiaomi()
        serviceIsRunning()
        scenario()
        assertTrue("${iPhone.connectionAttempts} 次，1.0.12 是 $before 次", iPhone.connectionAttempts <= before)
        assertEquals(now, iPhone.connectionAttempts)
    }

    private fun openScreen(thenWait: Duration, openedBy: Intent = fromList): ActivityScenario<MainActivity> {
        val screen = ActivityScenario.launch<MainActivity>(openedBy)
        deliverStarts()
        idleFor(thenWait)
        return screen
    }

    private fun openAndWait() = openScreen(Duration.ofMinutes(5))

    private fun ActivityScenario<MainActivity>.recreateEvery20Seconds(times: Int) = repeat(times) {
        recreate()
        deliverStarts()
        idleFor(Duration.ofSeconds(20))
    }

    private fun ActivityScenario<MainActivity>.leaveAndOpen(): ActivityScenario<MainActivity> {
        moveToState(Lifecycle.State.DESTROYED)
        return openScreen(Duration.ofSeconds(20))
    }

    // endregion

    /** 其他手錶同樣不能比 1.0.12 多。 */
    @Test
    fun `other watches do not call for more taps on a screen opened by a tap`() {
        ActivityScenario.launch<MainActivity>(fromNotification).use { scenario ->
            deliverStarts()
            serviceIsRunning()
            repeat(3) {
                idleFor(Duration.ofSeconds(20))
                scenario.leave(Leave.CROWN)
                assertEquals(0, scenario.returnWith(fromNotification))
            }
        }
    }

    /**
     * 畫面還在，但服務停了，也沒按過「中斷連線」：點通知要啟動服務，而且真的去連 iPhone。
     *
     * 由通知打開的畫面，這裡刻意比 1.0.12 多連 1 次：那一版只回到畫面，服務一直沒有啟動，之後就收不到通知。
     * 能恢復接收比少連一次重要。
     */
    @Test
    fun `a tap starts a service that is not running and calls`() {
        for ((name, openedBy) in mapOf("由通知打開" to fromNotification, "由清單打開" to fromList)) {
            ActivityScenario.launch<MainActivity>(openedBy).use { scenario ->
                deliverStarts()
                serviceIsRunning()
                iPhone.onXiaomi()
                idleFor(Duration.ofMinutes(5))
                stopService()
                val attempts = iPhone.connectionAttempts
                scenario.leave(Leave.CROWN)
                assertEquals(name, 1, scenario.returnWith(fromNotification))
                assertTrue("$name：$state", state is ConnectionState.Connecting)
                assertEquals(name, attempts + 1, iPhone.connectionAttempts)
            }
        }
    }

    /** 服務停掉，行程還在。之後的啟動要求由新的服務接手，和系統一樣。 */
    private fun stopService() {
        service.get().onStartCommand(Intent(AncsService.ACTION_STOP), 0, 0)
        service.destroy()
        idle()
        serviceIsRunning(false)
        service = Robolectric.buildService(AncsService::class.java).create()
    }

    /** 沒有藍牙權限時啟動服務會閃退。和打開新的畫面一樣，再問一次權限。 */
    @Test
    fun `without the Bluetooth permission a tap asks for it instead of starting the service`() = open(connected = false) { scenario ->
        val tap = status
        serviceIsRunning(false) // 沒有這項權限時，服務不可能在執行
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        assertEquals(0, scenario.receive(tap))
        scenario.onActivity {
            val asked = generateSequence { shadowOf(it).nextStartedActivityForResult }.map { r -> r.intent.action }.toList()
            assertTrue("$asked", asked.any { action -> action?.contains("REQUEST_PERMISSIONS") == true })
        }
    }
}
