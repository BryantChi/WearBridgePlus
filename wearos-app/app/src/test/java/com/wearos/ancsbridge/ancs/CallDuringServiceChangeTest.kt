package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.ui.ActiveCallActivity
import com.wearos.ancsbridge.ui.IncomingCallActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

private const val INCOMING = AncsConstants.CATEGORY_INCOMING_CALL
private const val ACTIVE = AncsConstants.CATEGORY_ACTIVE_CALL
private const val OLD = AncsConstants.EVENT_FLAG_PRE_EXISTING
private const val POSITIVE = AncsConstants.EVENT_FLAG_POSITIVE_ACTION
private const val NEGATIVE = AncsConstants.EVENT_FLAG_NEGATIVE_ACTION

/**
 * 響鈴或通話中，iPhone 的服務改變了。重新訂閱後，同一通電話換了新編號，而舊的編號可能已經是別則通知：
 * 按「拒接」卻清除了一則訊息，或訊息被清除時關掉來電畫面，都不能發生。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, ServiceGatt::class])
class CallDuringServiceChangeTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val iPhone: FakeIPhone
    private val service = Robolectric.buildService(AncsService::class.java)

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        // 沒鎖定時，模擬環境會呼叫來電畫面沒有提供的回呼而當掉
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        iPhone = FakeIPhone(app)
        PairedIPhone.remember(app, iPhone.device)
        service.create()
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
        pass(70)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun pass(seconds: Long) = idleFor(Duration.ofSeconds(seconds))

    private fun changeServices() {
        iPhone.changeServices()
        pass(4)
    }

    private val callCard get() = manager.activeNotifications.find { it.id == AncsService.NOTIFICATION_ID_CALL }

    /** 畫面上的按鈕按下去，送到 App 的服務為止。 */
    private fun press(button: () -> Unit) {
        while (shadowOf(app).nextStartedService != null) Unit
        button()
        idle()
        generateSequence { shadowOf(app).nextStartedService }
            .filter { it.action == AncsService.ACTION_PERFORM_NOTIFICATION_ACTION }
            .forEach { service.get().onStartCommand(it, 0, 0) }
        idle()
    }

    /** iPhone 收到的操作：對哪一個編號、接聽（0）或拒接（1）。 */
    private val performed: Pair<Int, Int>?
        get() = iPhone.link.latestWrittenBytes
            ?.takeIf { it.first().toInt() == AncsConstants.COMMAND_PERFORM_NOTIFICATION_ACTION }
            ?.let { it[1].toInt() to it[5].toInt() }

    // region 響鈴

    private fun ring(uid: Int = 1) {
        iPhone.notify(uid, category = INCOMING, flags = POSITIVE or NEGATIVE)
        iPhone.answer(uid, "com.apple.mobilephone", "小明", "來電", actions = listOf("接聽", "拒絕"))
    }

    private fun screen(): IncomingCallActivity {
        val intent = generateSequence { shadowOf(app).nextStartedActivity }
            .last { it.component?.className == IncomingCallActivity::class.java.name }
        return Robolectric.buildActivity(IncomingCallActivity::class.java, intent).create().get()
    }

    private fun IncomingCallActivity.tap(action: Int) = press {
        IncomingCallActivity::class.java.getDeclaredMethod("performAction", Int::class.java)
            .apply { isAccessible = true }.invoke(this, action)
    }

    private fun relistCall(uid: Int) = iPhone.notify(uid, category = INCOMING, flags = OLD or POSITIVE or NEGATIVE)

    @Test
    fun `the call screen follows the call to its new number`() {
        ring()
        val screen = screen()
        changeServices()
        iPhone.notify(1, flags = OLD) // 現在 1 是一則訊息
        relistCall(7)
        assertNull("不能又響一次", shadowOf(app).nextStartedActivity)
        screen.tap(AncsConstants.ACTION_POSITIVE)
        assertEquals(7 to AncsConstants.ACTION_POSITIVE, performed)
    }

    @Test
    fun `the decline button on the call notification follows too`() {
        ring()
        val button = callCard!!.notification.extras.getParcelable(Notification.EXTRA_DECLINE_INTENT, PendingIntent::class.java)
        val decline = shadowOf(button).savedIntent
        changeServices()
        relistCall(7)
        press { NotificationActionReceiver().onReceive(app, decline) }
        assertEquals(7 to AncsConstants.ACTION_NEGATIVE, performed)
    }

    /** 服務改變兩次，第一個畫面上的按鈕仍然有效。 */
    @Test
    fun `the call screen follows through several changes`() {
        ring()
        val screen = screen()
        changeServices()
        relistCall(7)
        pass(60)
        changeServices()
        relistCall(3)
        screen.tap(AncsConstants.ACTION_NEGATIVE)
        assertEquals(3 to AncsConstants.ACTION_NEGATIVE, performed)
    }

    /** 還不知道新編號：寧可說沒有成功，也不能送給別則。 */
    @Test
    fun `nothing is sent before the new number is known`() {
        ring()
        val screen = screen()
        changeServices()
        iPhone.notify(1, flags = OLD)
        screen.tap(AncsConstants.ACTION_POSITIVE)
        assertNull(performed)
    }

    @Test
    fun `a message with the old number does not end the call`() {
        ring()
        val screen = screen()
        changeServices()
        relistCall(7)
        iPhone.remove(1)
        assertTrue(!screen.isFinishing && callCard != null)
        iPhone.remove(7, INCOMING)
        idle()
        assertTrue("真的結束了", screen.isFinishing && callCard == null)
    }

    @Test
    fun `answering on the iPhone is still noticed`() {
        ring()
        screen()
        changeServices()
        relistCall(7)
        iPhone.notify(7, event = AncsConstants.EVENT_ID_MODIFIED, category = INCOMING)
        assertNull(callCard)
    }

    /** 中間就掛斷的話，iPhone 不會再列出它，也不會再通知移除。 */
    @Test
    fun `a call that ended in between is dismissed`() {
        ring()
        val screen = screen()
        changeServices()
        assertTrue("還不能確定", !screen.isFinishing)
        pass(11)
        assertTrue(screen.isFinishing)
        assertNull(callCard)
    }

    @Test
    fun `a name that was not read yet is filled in afterwards`() {
        iPhone.notify(1, category = INCOMING, flags = POSITIVE or NEGATIVE)
        val screen = screen()
        changeServices()
        relistCall(7)
        iPhone.answer(7, "com.apple.mobilephone", "小明", "來電", actions = listOf("接聽", "拒絕"))
        val shown = IncomingCallActivity::class.java.getDeclaredField("callerNameState").apply { isAccessible = true }.get(screen)
        assertEquals("小明", (shown as androidx.compose.runtime.State<*>).value)
        assertEquals("不能變成一般訊息", 0, app.messages.size)
    }

    @Test
    fun `losing the link while waiting dismisses the call`() {
        ring()
        val screen = screen()
        iPhone.changeServices()
        iPhone.dropLink()
        idle()
        assertTrue(screen.isFinishing)
        assertNull(callCard)
    }

    /** ANCS 消失了好幾分鐘，回來時的是另一通電話，一定要響鈴。 */
    @Test
    fun `a later call rings even though the earlier one never ended`() {
        ring()
        screen()
        iPhone.changeServices(hasAncs = false)
        pass(5 * 60)
        changeServices()
        iPhone.notify(7, category = INCOMING, flags = POSITIVE or NEGATIVE)
        assertEquals(IncomingCallActivity::class.java.name, shadowOf(app).nextStartedActivity?.component?.className)
    }

    // endregion

    // region 通話中

    private fun talk(uid: Int = 1, flags: Int = NEGATIVE) {
        iPhone.notify(uid, category = ACTIVE, flags = flags)
        iPhone.answer(uid, "com.apple.mobilephone", "小明", "通話中", actions = listOf("掛斷"), time = started)
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName("com.apple.mobilephone", "電話")
    }

    private val started = System.currentTimeMillis()

    private fun hangUpScreen() = Robolectric.buildActivity(
        ActiveCallActivity::class.java, shadowOf(app.messages.single().contentIntent).savedIntent
    ).create().get()

    private fun ActiveCallActivity.hangUp() = press {
        ActiveCallActivity::class.java.getDeclaredMethod("endCall").apply { isAccessible = true }.invoke(this)
    }

    @Test
    fun `hanging up works after the change`() {
        talk()
        val id = manager.activeNotifications.single { it.id >= 1000 }.id
        val openBefore = hangUpScreen()
        changeServices()
        iPhone.notify(1, flags = OLD)
        talk(7, OLD or NEGATIVE)
        assertEquals("同一張卡片", listOf(id), manager.activeNotifications.filter { it.id >= 1000 }.map { it.id })
        hangUpScreen().hangUp()
        assertEquals(7 to AncsConstants.ACTION_NEGATIVE, performed)
        iPhone.notify(200) // 蓋掉上一筆寫入
        openBefore.hangUp()
        assertEquals("之前就開著的畫面", 7 to AncsConstants.ACTION_NEGATIVE, performed)
    }

    @Test
    fun `a call in progress that ended in between leaves the list`() {
        talk()
        val screen = hangUpScreen()
        changeServices()
        pass(11)
        assertEquals(0, app.messages.size)
        assertTrue(screen.isFinishing)
    }

    @Test
    fun `a message with the old number does not remove the call in progress`() {
        talk()
        changeServices()
        talk(7, OLD or NEGATIVE)
        iPhone.remove(1)
        assertEquals(1, app.messages.size)
        iPhone.remove(7, ACTIVE)
        assertEquals(0, app.messages.size)
    }

    /** 沒有在通話時，重列的舊電話照舊略過。 */
    @Test
    fun `relisted calls are skipped when none was shown`() {
        changeServices()
        relistCall(7)
        talk(8, OLD or NEGATIVE)
        assertNull(callCard)
        assertEquals(0, app.messages.size)
    }

    // endregion
}
