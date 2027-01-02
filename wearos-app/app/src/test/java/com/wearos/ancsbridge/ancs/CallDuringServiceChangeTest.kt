package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.TelecomManager
import androidx.compose.runtime.State
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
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
 * 響鈴或通話中，iPhone 的服務改變了。重新訂閱後，iPhone 會替同一通電話換編號，舊的編號可能已經是別則通知或別通電話。
 * 所以不猜是不是同一通：舊的畫面全部收掉，照 iPhone 重列的重新顯示。畫面上的姓名和按鈕操作到的，一定是同一通。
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

    private fun ring(uid: Int = 1, flags: Int = 0) =
        iPhone.notify(uid, category = INCOMING, flags = flags or POSITIVE or NEGATIVE)

    private fun answerWithName(uid: Int, name: String) =
        iPhone.answer(uid, "com.apple.mobilephone", name, "來電", actions = listOf("接聽", "拒絕"), time = started)

    /** 上次問過之後，來電畫面啟動了幾次。 */
    private fun rings() = starts().size

    private fun starts() = generateSequence { shadowOf(app).nextStartedActivity }
        .filter { it.component?.className == IncomingCallActivity::class.java.name }.toList()

    private fun screen() = Robolectric.buildActivity(IncomingCallActivity::class.java, starts().single()).create().get()

    private fun IncomingCallActivity.tap(action: Int) = press {
        IncomingCallActivity::class.java.getDeclaredMethod("performAction", Int::class.java)
            .apply { isAccessible = true }.invoke(this, action)
    }

    private val IncomingCallActivity.shownName: Any?
        get() = (IncomingCallActivity::class.java.getDeclaredField("callerNameState").apply { isAccessible = true }
            .get(this) as State<*>).value

    @Test
    fun `a call that still rings is shown again under its new number`() {
        ring()
        val before = screen()
        changeServices()
        assertTrue("按鈕已經失效", before.isFinishing && callCard == null)
        ring(7, flags = OLD)
        val screen = screen()
        answerWithName(7, "小明")
        assertEquals("小明", screen.shownName)
        screen.tap(AncsConstants.ACTION_POSITIVE)
        assertEquals(7 to AncsConstants.ACTION_POSITIVE, performed)
        assertEquals("不能變成一般訊息", 0, app.messages.size)
    }

    /** 還沒讀到姓名時，畫面也不能寫著上一通是誰。 */
    @Test
    fun `the name on screen is never the one of the previous call`() {
        ring()
        screen()
        answerWithName(1, "小明")
        changeServices()
        ring(7, flags = OLD)
        val screen = screen()
        assertEquals(app.getString(R.string.incoming_call), screen.shownName)
        answerWithName(7, "小華")
        assertEquals("小華", screen.shownName)
    }

    /** 上一通在中間掛斷，或在手錶上拒接了而移除的事件漏掉。之後打來的是另一通。 */
    @Test
    fun `another call afterwards rings`() {
        for (isDeclined in listOf(false, true)) {
            ring()
            val screen = screen()
            if (isDeclined) screen.tap(AncsConstants.ACTION_NEGATIVE)
            changeServices()
            ring(7)
            assertEquals(1, rings())
            iPhone.remove(7, INCOMING)
            pass(70)
        }
    }

    /** 重新訂閱的幾秒內打來的，iPhone 會標成既有的。 */
    @Test
    fun `a call that comes while subscribing again rings`() {
        changeServices()
        ring(7, flags = OLD)
        assertEquals(1, rings())
    }

    /** 重新連線時就在的來電，可能早就接聽了，不響；之後服務再改變時也一樣。 */
    @Test
    fun `a call from before reconnecting never rings`() {
        iPhone.dropLink()
        idle()
        pass(4)
        iPhone.accept()
        pass(5)
        rings()
        ring(5, flags = OLD)
        answerWithName(5, "小明")
        assertEquals(0, rings())
        changeServices()
        ring(7, flags = OLD)
        answerWithName(7, "小明")
        assertEquals(0, rings())
    }

    /** 真的送出去，再把系統廣播的交給接收端：模擬環境不會自己啟動 Manifest 裡的接收端。 */
    private fun PendingIntent.tap() = press {
        send()
        idle()
        val receiver = NotificationActionReceiver::class.java.name
        NotificationActionReceiver().onReceive(app, shadowOf(app).broadcastIntents.last { it.component?.className == receiver })
    }

    private fun callButton(name: String) = callCard!!.notification.extras.getParcelable(name, PendingIntent::class.java)!!

    @Test
    fun `buttons from before send nothing`() {
        ring()
        val decline = callButton(Notification.EXTRA_DECLINE_INTENT)
        val screen = screen()
        changeServices()
        iPhone.notify(1, flags = OLD) // 現在 1 是一則訊息
        iPhone.answer(1, "app", "標題", "內容", time = started - 3_600_000)
        ring(7, flags = OLD)
        answerWithName(7, "小華") // 沒有在等 iPhone 回答，按了就會送出去
        screen.tap(AncsConstants.ACTION_POSITIVE)
        decline.tap()
        assertNull(performed)
    }

    /** 換編號之後，另一通剛好用了同一個編號。 */
    @Test
    fun `a button from before does not decline the call that now has its number`() {
        ring(1)
        answerWithName(1, "小明")
        val decline = callButton(Notification.EXTRA_DECLINE_INTENT)
        changeServices()
        ring(1, flags = OLD)
        answerWithName(1, "小華")
        decline.tap()
        assertNull(performed)
    }

    /** 插播時，兩通的工作階段相同。手指正要按的是甲，按下去不能變成乙。 */
    @Test
    fun `the decline button always declines the call it was shown for`() {
        ring(1)
        answerWithName(1, "小明")
        val decline = callButton(Notification.EXTRA_DECLINE_INTENT)
        ring(2)
        answerWithName(2, "小華")
        decline.tap()
        assertEquals(1 to AncsConstants.ACTION_NEGATIVE, performed)
        changeServices()
        rings()
        ring(7, flags = OLD)
        answerWithName(7, "小明")
        assertEquals("剛拒接的那一通又列出來，不能再響", 0, rings())
    }

    /** 全螢幕畫面與接聽都是打開來電畫面，畫面上的按鈕操作 Intent 裡寫的那一通。 */
    @Test
    fun `opening the call screen always opens the call it was shown for`() {
        ring(1)
        val answer = callButton(Notification.EXTRA_ANSWER_INTENT)
        val fullScreen = callCard!!.notification.fullScreenIntent
        changeServices()
        ring(7, flags = OLD)
        starts()
        for (button in listOf(answer, fullScreen)) {
            button.send()
            idle()
            assertEquals(1L, starts().single().getLongExtra(IncomingCallActivity.EXTRA_NOTIFICATION_UID, -1))
        }
    }

    /** 甲響，乙插播還沒讀到姓名。用甲的卡片打開來電畫面後才讀到：畫面上是誰，按下去就要是誰。 */
    @Test
    fun `the name on screen belongs to the call the buttons act on`() {
        for ((action, first) in listOf(AncsConstants.ACTION_NEGATIVE to 1, AncsConstants.ACTION_POSITIVE to 11)) {
            val second = first + 1
            ring(first)
            answerWithName(first, "小明")
            val open = callButton(Notification.EXTRA_ANSWER_INTENT)
            ring(second)
            starts()
            open.send()
            idle()
            val screen = screen()
            val name = screen.shownName
            answerWithName(second, "小華")
            assertEquals("乙的姓名不能寫到甲的畫面上", name, screen.shownName)
            screen.tap(action)
            assertEquals(first to action, performed)
            listOf(first, second).forEach { iPhone.remove(it, INCOMING) }
            idle()
        }
    }

    /** 甲已經在 iPhone 接聽，乙正在插播。甲又更新時，只有甲的事，乙要繼續響。 */
    @Test
    fun `an update of the answered call leaves the waiting one ringing`() {
        ring(1)
        answerWithName(1, "小明")
        iPhone.notify(1, AncsConstants.EVENT_ID_MODIFIED, INCOMING)
        starts()
        ring(2)
        val screen = screen()
        answerWithName(2, "小華")
        val vibrator = app.getSystemService(Vibrator::class.java)
        vibrator.vibrate(VibrationEffect.createOneShot(60_000, 100))
        iPhone.notify(1, AncsConstants.EVENT_ID_MODIFIED, INCOMING)
        pass(6) // 接聽後的畫面 5 秒後會自己關掉
        assertTrue("畫面與卡片", !screen.isFinishing && callCard != null)
        assertTrue("震動", shadowOf(vibrator).isVibrating)
        screen.tap(AncsConstants.ACTION_NEGATIVE)
        assertEquals(2 to AncsConstants.ACTION_NEGATIVE, performed)
    }

    /** 來電畫面只有一個，乙插播時換成乙的。 */
    @Test
    fun `the name of a waiting call still appears on its own screen`() {
        ring(1)
        val controller = Robolectric.buildActivity(IncomingCallActivity::class.java, starts().single()).create()
        answerWithName(1, "小明")
        assertEquals("小明", controller.get().shownName)
        ring(2)
        controller.newIntent(starts().single())
        answerWithName(2, "小華")
        assertEquals("小華", controller.get().shownName)
        controller.get().tap(AncsConstants.ACTION_NEGATIVE)
        assertEquals(2 to AncsConstants.ACTION_NEGATIVE, performed)
    }

    /** 重新訂閱後編號剛好相同，卻是另一通。舊的 Intent 打開的畫面，按鈕已經失效。 */
    @Test
    fun `the name of a later call with the same number stays off the old screen`() {
        ring(1)
        val before = starts().single()
        changeServices()
        ring(1, flags = OLD)
        val screen = Robolectric.buildActivity(IncomingCallActivity::class.java, before).create().get()
        val current = screen()
        answerWithName(1, "小華")
        assertEquals(listOf(app.getString(R.string.incoming_call), "小華"), listOf(screen.shownName, current.shownName))
        screen.tap(AncsConstants.ACTION_NEGATIVE)
        assertNull(performed)
    }

    /** 一般訊息與通話中的用各張卡片自己的編號，本來就不會互相更新。 */
    @Test
    fun `cards of messages and calls in progress keep their own buttons`() {
        fun message(uid: Int, flags: Int = 0) {
            iPhone.notify(uid, flags = flags or POSITIVE or NEGATIVE)
            iPhone.answer(uid, "app", "標題", "訊息 $uid", actions = listOf("好", "不好"), time = started)
            if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName("app", "App")
        }
        fun uidOf(button: PendingIntent) =
            shadowOf(button).savedIntent.getLongExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_UID, -1)
        message(1)
        talk(2, "小明")
        val buttons = app.messages.single { it.message == "訊息 1" }.actions.map { it.actionIntent }
        val touch = app.messages.single { it.title == "小明" }.contentIntent
        changeServices()
        talk(1, "小華", OLD)
        message(2)
        assertEquals(listOf(1L, 1L), buttons.map(::uidOf))
        assertEquals(2L, shadowOf(touch).savedIntent.getLongExtra(ActiveCallActivity.EXTRA_NOTIFICATION_UID, -1))
        buttons[0].tap()
        assertNull("舊的按鈕什麼都不做", performed)
    }

    /**
     * 系統的來電介面（手環鈕、耳機）接聽或拒接的，也必須是正在響的這一通。
     * 系統還沒建立連線就結束的編號，會留在整個 App 共用的紀錄裡，所以這裡的編號都不和別的測試重複。
     */
    private fun systemCall(): Connection {
        val extras = shadowOf(app.getSystemService(TelecomManager::class.java)).allIncomingCalls.last().extras
        val telecom = Robolectric.buildService(AncsConnectionService::class.java).create().get()
        return telecom.onCreateIncomingConnection(null, ConnectionRequest(null, null, Bundle(extras)))
    }

    @Test
    fun `the call screen of the system answers and declines the ringing call`() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TELECOM, true)
        ring(21)
        answerWithName(21, "小明")
        press(systemCall()::onAnswer)
        assertEquals("接聽", 21 to AncsConstants.ACTION_POSITIVE, performed)
        iPhone.remove(21, INCOMING)
        ring(22)
        answerWithName(22, "小華")
        press(systemCall()::onReject)
        assertEquals("拒接", 22 to AncsConstants.ACTION_NEGATIVE, performed)
    }

    /** 同一個編號在重新訂閱後可能是別通電話。 */
    @Test
    fun `the call screen of the system does nothing after the change`() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TELECOM, true)
        ring(23)
        answerWithName(23, "小明")
        val before = systemCall()
        changeServices()
        ring(23)
        answerWithName(23, "小明")
        press(before::onAnswer)
        press(before::onReject)
        assertNull(performed)
    }

    @Test
    fun `a message with the old number does not end the call`() {
        ring()
        screen()
        changeServices()
        ring(7, flags = OLD)
        val screen = screen()
        iPhone.remove(1)
        assertTrue(!screen.isFinishing && callCard != null)
        iPhone.remove(7, INCOMING)
        idle()
        assertTrue("真的結束了", screen.isFinishing && callCard == null)
    }

    /** 接聽後 iPhone 仍把它列為來電，直到掛斷。講到一半不能又響起來，服務改變幾次都一樣。 */
    @Test
    fun `an answered call does not ring again`() {
        for (isAnsweredOnWatch in listOf(false, true)) {
            ring()
            answerWithName(1, "小明")
            val screen = screen()
            if (isAnsweredOnWatch) screen.tap(AncsConstants.ACTION_POSITIVE)
            else iPhone.notify(1, event = AncsConstants.EVENT_ID_MODIFIED, category = INCOMING)
            for (uid in listOf(7, 3)) {
                changeServices()
                iPhone.notify(uid, category = INCOMING, flags = OLD or NEGATIVE)
                answerWithName(uid, "小明")
                assertEquals(0, rings())
                assertNull(callCard)
                pass(70)
            }
            iPhone.remove(3, INCOMING)
            ring(4)
            assertEquals("下一通要響", 1, rings())
            iPhone.remove(4, INCOMING)
            changeServices()
            ring(5, flags = OLD)
            assertEquals("已經掛斷的那一通不再算數", 1, rings())
            iPhone.remove(5, INCOMING)
            pass(6) // 不再等它的內容
        }
    }

    @Test
    fun `answering on the iPhone is still noticed`() {
        ring()
        screen()
        changeServices()
        ring(7, flags = OLD)
        iPhone.notify(7, event = AncsConstants.EVENT_ID_MODIFIED, category = INCOMING)
        assertNull(callCard)
    }

    @Test
    fun `losing the link dismisses the call`() {
        ring()
        val screen = screen()
        iPhone.dropLink()
        idle()
        assertTrue(screen.isFinishing)
        assertNull(callCard)
    }

    // endregion

    // region 通話中

    private fun talk(uid: Int = 1, name: String = "小明", flags: Int = 0) {
        iPhone.notify(uid, category = ACTIVE, flags = flags or NEGATIVE)
        iPhone.answer(uid, "com.apple.mobilephone", name, "通話中", actions = listOf("掛斷"), time = started)
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName("com.apple.mobilephone", "電話")
    }

    private val started = System.currentTimeMillis()

    private val Notification.title get() = extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private val calls get() = app.messages.map { it.title }

    private fun hangUpScreen(name: String = "小明") = Robolectric.buildActivity(
        ActiveCallActivity::class.java, shadowOf(app.messages.single { it.title == name }.contentIntent).savedIntent
    ).create().get()

    private fun ActiveCallActivity.hangUp() = press {
        ActiveCallActivity::class.java.getDeclaredMethod("endCall").apply { isAccessible = true }.invoke(this)
    }

    @Test
    fun `hanging up works after the change`() {
        talk()
        val before = hangUpScreen()
        changeServices()
        assertTrue("按鈕已經失效", before.isFinishing && calls.isEmpty())
        iPhone.notify(1, flags = OLD)
        iPhone.answer(1, "app", "標題", "內容", time = started - 3_600_000)
        talk(7, flags = OLD)
        before.hangUp()
        assertNull("之前就開著的畫面", performed)
        assertEquals("安靜地重新列出", AncsApplication.CHANNEL_QUIET, app.messages.single().channelId)
        hangUpScreen().hangUp()
        assertEquals(7 to AncsConstants.ACTION_NEGATIVE, performed)
    }

    /** 保留一通、正在講另一通。每張卡片掛斷的都要是上面寫的那一通，結束後也都要消失。 */
    @Test
    fun `two calls keep their own buttons`() {
        talk(1, "小明")
        talk(2, "小華")
        changeServices()
        talk(11, "小明", OLD)
        talk(12, "小華", OLD)
        assertEquals(setOf("小明", "小華"), calls.toSet())
        hangUpScreen("小華").hangUp()
        assertEquals(12 to AncsConstants.ACTION_NEGATIVE, performed)
        iPhone.remove(12, ACTIVE)
        iPhone.remove(11, ACTIVE)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `the next call is not shown under the name of the previous one`() {
        talk(1, "小明")
        changeServices()
        talk(7, "小華")
        assertEquals(listOf("小華"), calls)
    }

    /** 階段一結束就收，不能等到重新訂閱好：途中按接聽或掛斷，用的是已經失效的編號。 */
    @Test
    fun `calls are taken down as soon as the services change`() {
        talk(1, "小明")
        ring(2)
        answerWithName(2, "小華")
        idle()
        assertTrue("前提", callCard != null && calls.isNotEmpty())
        iPhone.changeServices()
        assertNull("來電", callCard)
        assertEquals("通話中", emptyList<String>(), calls)
    }

    @Test
    fun `no call stays listed while ANCS is gone`() {
        talk(1, "小明")
        talk(2, "小華")
        val screen = hangUpScreen("小華")
        iPhone.changeServices(hasAncs = false)
        pass(5)
        assertEquals(emptyList<String>(), calls)
        assertTrue(screen.isFinishing)
    }

    /** 手錶上只有這張卡片能掛斷。補收的再多、再新，都不能把它擠掉。 */
    @Test
    fun `missed messages do not push the call in progress out`() {
        talk()
        pass(70) // 記下收到哪裡，之後的才算補收
        val later = System.currentTimeMillis() + 60_000
        changeServices()
        talk(7, flags = OLD)
        val uids = (10..LIMIT + 14).onEach { iPhone.notify(it, flags = OLD) }
        repeat(uids.count()) {
            val uid = iPhone.lastReadUid!!
            iPhone.answer(uid, "jp.naver.line", "小華", "訊息 $uid", time = later + uid * 1000)
            if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName("jp.naver.line", "LINE")
        }
        pass(2)
        assertEquals("掛斷的入口還在，而且算在上限裡", 1 to LIMIT, calls.count { it == "小明" } to calls.size)
    }

    @Test
    fun `a message with the old number does not remove the call in progress`() {
        talk()
        changeServices()
        talk(7, flags = OLD)
        iPhone.remove(1)
        assertEquals(1, calls.size)
        iPhone.remove(7, ACTIVE)
        assertEquals(0, calls.size)
    }

    /** 平常斷線重連也一樣：沒有這張卡片，就不能用手錶掛斷。 */
    @Test
    fun `a call in progress comes back after reconnecting`() {
        talk()
        iPhone.dropLink()
        idle()
        assertEquals(0, calls.size)
        pass(4)
        iPhone.accept()
        talk(7, flags = OLD)
        assertEquals(listOf("小明"), calls)
    }

    // endregion
}
