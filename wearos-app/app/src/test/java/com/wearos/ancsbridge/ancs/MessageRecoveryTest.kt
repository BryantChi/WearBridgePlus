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

    private fun shown(uid: Int): Notification? =
        shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(1000 + uid)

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
        assertNull(shown(11))
        assertNull(shown(12))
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
        iPhone.dropLink()
        reconnect()
        receive(2, clock - 30_000, flags = OLD)
        assertQuiet(2)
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
        val before = iPhone.lastReadUid
        iPhone.notify(2, category = AncsConstants.CATEGORY_INCOMING_CALL, flags = OLD)
        assertEquals("來電不必讀", before, iPhone.lastReadUid)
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

    /** 手錶最多留 20 則。iPhone 送來的順序不一定，要留下時間最新的，也不能擠掉剛收到的。 */
    @Test
    fun `only the newest messages are kept`() {
        connectAndReceiveOne()
        iPhone.dropLink()
        reconnect()
        val start = later(1)
        receive(100, later(60))
        (30 downTo 2).forEach { receive(it, start + it * 1_000L, flags = OLD) }
        assertNotNull("剛收到的", shown(100))
        assertEquals((12..30).toList(), (1..30).filter { shown(it) != null })
    }

    // endregion
}
