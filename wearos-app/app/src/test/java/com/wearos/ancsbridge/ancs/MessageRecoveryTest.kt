package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.notification.AppRule
import com.wearos.ancsbridge.notification.NotificationSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

private const val LINE = "jp.naver.line"
private const val WHATSAPP = "net.whatsapp.WhatsApp"
private const val OLD = AncsConstants.EVENT_FLAG_PRE_EXISTING

/** 讀取失敗，或斷線期間收到的訊息，不能無聲無息地消失。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class])
class MessageRecoveryTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val iPhone: FakeIPhone
    private var service = Robolectric.buildService(AncsService::class.java)

    /**
     * iPhone 上的時間，由測試推進。模擬環境的時鐘不會跟著 idleFor 前進，所以全部排在最近兩分鐘內：
     * 再早就會被當成重送的舊通知，再晚就是未來。ANCS 的時間只到秒。
     */
    private var clock = System.currentTimeMillis() / 1000 * 1000 - 110_000

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        iPhone = FakeIPhone(app)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun connect() {
        service.create()
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
    }

    private fun reconnect() {
        idleFor(Duration.ofSeconds(4))
        iPhone.accept()
    }

    /** 手錶重新開機或 App 更新：程序裡的記憶全部消失。 */
    private fun restartWatch() {
        service.destroy()
        idle()
        service = Robolectric.buildService(AncsService::class.java)
        connect()
    }

    private fun shown(uid: Int): Notification? = app.messages.find { it.message == "第 $uid 則" }

    private fun later(seconds: Long): Long {
        clock += seconds * 1000
        return clock
    }

    /** 上次連線時，處理到哪個時間的訊息。 */
    private fun lastHandled(time: Long) {
        PairedIPhone.remember(app, iPhone.device)
        app.getSharedPreferences("wearbridge", 0).edit().putLong(MissedMessages.KEY, time).commit()
    }

    private fun answer(uid: Int, time: Long?, from: String = LINE, text: String = "第 $uid 則") {
        iPhone.answer(uid, from, "小明", text, time = time)
        // 每次啟動後第一次看到這個 App，手錶會多問一次名稱
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName(from, "LINE")
    }

    private fun receive(uid: Int, time: Long, flags: Int = 0) {
        iPhone.notify(uid, flags = flags)
        answer(uid, time)
    }

    /** 連線並正常收到一則，之後才有「上次收到哪裡」可以比較。 */
    private fun connectAndReceiveOne() {
        lastHandled(clock)
        connect()
        receive(1, later(1))
        idleFor(Duration.ofSeconds(61))
    }

    private fun assertQuiet(uid: Int) = assertEquals(AncsApplication.CHANNEL_QUIET, shown(uid)?.channelId)

    // region 讀取失敗

    @Test
    fun `a message the iPhone did not answer in time is read again`() {
        connect()
        iPhone.notify(1)
        idleFor(Duration.ofSeconds(7))
        answer(1, later(1))
        assertNotNull(shown(1))
        assertNotEquals("仍然要提醒", AncsApplication.CHANNEL_QUIET, shown(1)?.channelId)
    }

    @Test
    fun `the next message does not wait for the second try`() {
        connect()
        iPhone.notify(1)
        iPhone.notify(2)
        idleFor(Duration.ofMillis(5_100))
        answer(2, later(1))
        assertNotNull(shown(2))
        idleFor(Duration.ofSeconds(1))
        answer(1, later(1))
        assertNotNull(shown(1))
    }

    @Test
    fun `an iPhone that never answers is given up after three tries`() {
        connect()
        iPhone.notify(1)
        idleFor(Duration.ofSeconds(60))
        assertEquals(1, app.diagnostics.state.value.count(DiagnosticEvent.NOTIFICATION_READ_FAILED))
        iPhone.answer(1, LINE, "小明", "太晚了")
        assertNull(shown(1))
        receive(2, later(1))
        assertNotNull("之後的訊息照常", shown(2))
    }

    @Test
    fun `a message cleared on the iPhone is not read again`() {
        connect()
        iPhone.notify(1)
        idleFor(Duration.ofMillis(5_100))
        iPhone.remove(1)
        iPhone.notify(2)
        answer(2, later(1))
        idleFor(Duration.ofSeconds(10))
        assertNotEquals(1, iPhone.lastReadUid)
    }

    /** 來電一收到就響了，內容只是補上姓名。過了幾秒再讀到，可能早已接聽或拒接，不能又響一次。 */
    @Test
    fun `a call is not read again`() {
        connect()
        iPhone.notify(1, category = AncsConstants.CATEGORY_INCOMING_CALL)
        idleFor(Duration.ofMillis(5_100))
        iPhone.notify(2)
        answer(2, later(1))
        idleFor(Duration.ofSeconds(10))
        assertNotEquals(1, iPhone.lastReadUid)
    }

    // endregion
    // region 斷線期間的訊息

    /** 已經過了一段時間，補上的訊息放進清單就好，一次震好幾下只會嚇人。 */
    @Test
    fun `a message that came while disconnected is listed quietly after reconnecting`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        receive(2, later(5), flags = OLD)
        assertEquals("第 2 則", shown(2)?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertQuiet(2)
    }

    /** iOS 有時不會標上「既有」，要看時間才知道。 */
    @Test
    fun `it is found even when the iPhone does not mark it as old`() {
        val anHourAgo = clock - 3_600_000
        lastHandled(anHourAgo)
        connect()
        receive(1, anHourAgo - 60_000)
        receive(2, anHourAgo + 60_000)
        assertNull("上次收過的", shown(1))
        assertQuiet(2)
    }

    /** iPhone 每次重連都會送出通知中心裡的所有通知，換了編號；使用者可能早就在手錶上滑掉了。 */
    @Test
    fun `messages already received are not shown again`() {
        connectAndReceiveOne()
        val received = clock
        receive(2, later(5))
        iPhone.dropLink()
        reconnect()
        receive(11, received - 120_000, flags = OLD)
        iPhone.notify(12, flags = OLD)
        iPhone.answer(12, LINE, "小明", "第 2 則", time = clock)
        assertEquals(listOf("第 1 則", "第 2 則"), app.messages.map { it.message })
    }

    @Test
    fun `messages that came while the watch restarted are listed too`() {
        connectAndReceiveOne()
        val received = clock
        restartWatch()
        receive(2, received, flags = OLD)
        receive(3, later(5), flags = OLD)
        assertNull("重新開機前收過的", shown(2))
        assertQuiet(3)
    }

    /** 剛配對的 iPhone 可能有上百則舊通知，那些不是漏掉的，連讀都不必讀。 */
    @Test
    fun `the first connection leaves the old notifications alone`() {
        connect()
        iPhone.notify(1, flags = OLD)
        assertNull(iPhone.lastReadUid)
    }

    @Test
    fun `another iPhone starts from scratch`() {
        connectAndReceiveOne()
        PairedIPhone.forget(app)
        iPhone.dropLink()
        reconnect()
        val before = iPhone.lastReadUid
        iPhone.notify(2, flags = OLD)
        assertEquals(before, iPhone.lastReadUid)
    }

    @Test
    fun `new messages come before the ones being caught up`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        (2..4).forEach { iPhone.notify(it, flags = OLD) }
        iPhone.notify(9)
        answer(2, later(1))
        assertEquals(9, iPhone.lastReadUid)
    }

    /** 新訊息先處理完，不能因此以為舊的也都收過了。 */
    @Test
    fun `a link lost while catching up does not lose the rest`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        val missed = later(1)
        iPhone.notify(2, flags = OLD)
        iPhone.notify(9)
        idleFor(Duration.ofMillis(5_100))
        answer(9, later(5))
        assertNotNull(shown(9))
        restartWatch()
        receive(3, missed, flags = OLD)
        assertQuiet(3)
    }

    /** 剛連上時新訊息可能比舊通知先到，這時還不知道有沒有漏掉的。 */
    @Test
    fun `a new message right after reconnecting does not hide the missed ones`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        val missed = later(1)
        receive(9, later(5))
        restartWatch()
        receive(3, missed, flags = OLD)
        assertQuiet(3)
    }

    @Test
    fun `a message that could not be read before the link dropped is found again`() {
        connectAndReceiveOne()
        val unread = later(1)
        iPhone.notify(2)
        idleFor(Duration.ofMillis(5_100))
        receive(9, later(5))
        restartWatch()
        receive(3, unread, flags = OLD)
        assertQuiet(3)
    }

    /** 延遲不一定，較早的訊息可能比較晚才送到。 */
    @Test
    fun `a message overtaken by a newer one is found again`() {
        connectAndReceiveOne()
        val overtaken = later(1)
        receive(2, later(30))
        iPhone.dropLink()
        reconnect()
        receive(3, overtaken, flags = OLD)
        assertQuiet(3)
    }

    @Test
    fun `a connection without any message keeps the place`() {
        lastHandled(clock)
        connect()
        idleFor(Duration.ofSeconds(61))
        restartWatch()
        receive(2, later(5), flags = OLD)
        assertQuiet(2)
    }

    @Test
    fun `a call missed while disconnected does not ring`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        iPhone.notify(2, category = AncsConstants.CATEGORY_INCOMING_CALL, flags = OLD)
        answer(2, later(1), from = "com.apple.mobilephone", text = "來電") // 讀了才認得出之後重列的是同一通
        assertNull("也不能變成訊息", shown(2))
        iPhone.notify(3, flags = OLD)
        answer(3, later(1), from = WHATSAPP, text = "Incoming voice call")
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        assertNull(notifications.getNotification(AncsService.NOTIFICATION_ID_CALL))
    }

    @Test
    fun `a blocked app stays hidden`() {
        app.notificationSettings.update { it.copy(appRules = mapOf(LINE to AppRule.BLOCKED)) }
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        receive(2, later(5), flags = OLD)
        assertNull(shown(2))
    }

    /** 手錶最多留 [LIMIT] 則。iPhone 送來的順序不一定，要留下時間最新的，也不能擠掉剛收到的。 */
    @Test
    fun `only the newest messages are kept`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        // 這裡的時鐘不會前進，斷線前提醒過的那則會像剛剛才提醒，所以先清掉，只比較補收的
        app.getSystemService(NotificationManager::class.java).cancelAll()
        reconnect()
        val start = later(1)
        receive(100, later(60))
        (50 downTo 2).forEach { receive(it, start + it * 1_000L, flags = OLD) }
        assertNotNull("剛收到的", shown(100))
        assertEquals((52 - LIMIT..50).toList(), (1..50).filter { shown(it) != null })
    }

    /** 使用者已經滑掉的不佔位置。清單是空的，補收的訊息卻說放不下，使用者就永遠看不到。 */
    @Test
    fun `messages swiped away make room for missed ones`() {
        connectAndReceiveOne()
        val missed = later(1)
        (2..LIMIT + 1).forEach { receive(it, later(1)) }
        iPhone.dropLink()
        app.getSystemService(NotificationManager::class.java).cancelAll()
        reconnect()
        receive(90, missed, flags = OLD)
        assertQuiet(90)
    }

    /** iPhone 的通知中心可能有上百則，一口氣送到時一則都不能掉。 */
    @Test
    fun `a missed message is found among a hundred old ones`() {
        connectAndReceiveOne()
        val received = clock
        val missed = later(5)
        iPhone.dropLink()
        reconnect()
        iPhone.notifyAllAtOnce(1..100, flags = OLD)
        (1..99).forEach { answer(it, received - 3_600_000) }
        answer(100, missed)
        assertQuiet(100)
    }

    /** 內容已經讀到，等 App 名稱時斷線：重連後 iPhone 再送一次，不能當成已經顯示過。 */
    @Test
    fun `a message is not lost when the link drops while its app name is read`() {
        lastHandled(clock)
        connect()
        iPhone.notify(1)
        val time = later(1)
        iPhone.answer(1, LINE, "小明", "第 1 則", time = time)
        assertEquals("正在等 App 名稱", AncsConstants.COMMAND_GET_APP_ATTRIBUTES, iPhone.lastCommand)
        iPhone.dropLink()
        reconnect()
        receive(1, time, flags = OLD)
        assertNotNull(shown(1))
    }

    /** 重新開機前收過的訊息，新的程序沒有紀錄可以比對，第二次連線也不能再列一次。 */
    @Test
    fun `messages from before a restart are not listed on a later connection either`() {
        connectAndReceiveOne()
        val received = clock
        restartWatch()
        app.getSystemService(NotificationManager::class.java).cancelAll()
        receive(1, received, flags = OLD)
        idleFor(Duration.ofSeconds(61))
        iPhone.dropLink()
        reconnect()
        receive(1, received, flags = OLD)
        assertNull(shown(1))
    }

    /** 斷線期間來了好幾則，連上時一起送到。每則都提醒，手錶就會震個不停。 */
    @Test
    fun `messages from a short disconnection alert only once`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        (2..4).forEach { receive(it, later(1)) }
        assertEquals(1, (2..4).count { shown(it)?.channelId != AncsApplication.CHANNEL_QUIET })
        receive(5, System.currentTimeMillis())
        assertNotEquals("剛傳來的照常提醒", AncsApplication.CHANNEL_QUIET, shown(5)?.channelId)
    }

    /** 已經顯示過的又送來一次，不能用掉那唯一一次提醒。 */
    @Test
    fun `a message shown before does not use up the one alert`() {
        connectAndReceiveOne()
        val shown = clock
        iPhone.dropLink()
        reconnect()
        receive(1, shown)
        receive(2, later(1))
        assertNotEquals(AncsApplication.CHANNEL_QUIET, shown(2)?.channelId)
    }

    // endregion
    // region 通知編號：iPhone 每次連線都從頭編號

    @Test
    fun `a message after reconnecting does not replace an earlier one with the same number`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        iPhone.notify(1)
        answer(1, later(5), text = "後來的訊息")
        assertEquals(listOf("第 1 則", "後來的訊息"), app.messages.map { it.message })
    }

    @Test
    fun `nor after the watch restarted`() {
        connectAndReceiveOne()
        restartWatch()
        iPhone.notify(1)
        answer(1, later(5), text = "後來的訊息")
        assertEquals(listOf("第 1 則", "後來的訊息"), app.messages.map { it.message })
    }

    /** 「最近的通知」用同一個編號記錄，也不能互相蓋掉。 */
    @Test
    fun `the list of recent notifications keeps both`() {
        app.changeNotificationSettings(NotificationSettings(keepHistory = true))
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        iPhone.notify(1)
        answer(1, later(5), text = "後來的訊息")
        assertEquals(listOf("後來的訊息", "第 1 則"), app.history.items.value.map { it.message })
    }

    /** iPhone 清除的是這次連線的 1 號，不是上次連線的 1 號。 */
    @Test
    fun `clearing on the iPhone does not remove an earlier message with the same number`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        iPhone.notify(1)
        iPhone.remove(1)
        assertNotNull(shown(1))
    }

    @Test
    fun `clearing on the iPhone removes the message itself`() {
        connect()
        receive(1, later(1))
        receive(2, later(1))
        iPhone.remove(1)
        assertEquals(listOf("第 2 則"), app.messages.map { it.message })
    }

    /** 舊通知的按鈕如果指到新的編號，按下去操作的就是另一則訊息。 */
    @Test
    fun `the button of an earlier message keeps pointing at that message`() {
        fun receiveWithButton(text: String) {
            iPhone.notify(1, flags = AncsConstants.EVENT_FLAG_POSITIVE_ACTION or AncsConstants.EVENT_FLAG_NEGATIVE_ACTION)
            iPhone.answer(1, LINE, "小明", text, actions = listOf("打開", "清除"), time = later(1))
            if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName(LINE, "LINE")
        }
        fun session(index: Int) = shadowOf(app.messages[index].actions.last().actionIntent).savedIntent
            .getLongExtra(NotificationActionReceiver.EXTRA_SESSION_ID, -1)
        connect()
        receiveWithButton("第 1 則")
        val before = session(0)
        iPhone.dropLink()
        reconnect()
        receiveWithButton("第 2 則")
        assertEquals(before, session(0))
        assertNotEquals(before, session(1))
    }

    /** 服務重新啟動後，還留在手錶上的也要算進上限，否則超過系統上限後，新訊息會被系統丟掉。 */
    @Test
    fun `messages left from before a restart count towards the limit`() {
        lastHandled(clock)
        connect()
        (1..LIMIT).forEach { receive(it, later(1)) }
        restartWatch()
        receive(LIMIT + 1, later(1))
        // 第 1 則提醒過，其餘是剛連上時一起送到的，只列出來。所以離開的是沒有提醒過的裡面最舊的
        assertEquals(listOf(1) + (3..LIMIT + 1), (1..LIMIT + 1).filter { shown(it) != null })
    }

    // endregion

    // region 斷線時其他通知的處理

    /** 斷線後收不到「通話結束」，而這則通知又滑不掉。 */
    @Test
    fun `a call in progress does not stay when the link drops`() {
        connect()
        iPhone.notify(1, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        answer(1, later(1))
        assertNotNull(shown(1))
        iPhone.dropLink()
        assertNull(shown(1))
    }

    /** 小米 Watch 5 會為重貼的狀態通知震動，連靜音的低重要度通知也一樣；斷線再連上就連續震好幾下。 */
    @Test
    fun `a change of the connection does not alert again`() {
        connect()
        val status = shadowOf(app.getSystemService(NotificationManager::class.java))
            .getNotification(AncsService.SERVICE_NOTIFICATION_ID)
        assertNotEquals(0, status.flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }

    // endregion
}
