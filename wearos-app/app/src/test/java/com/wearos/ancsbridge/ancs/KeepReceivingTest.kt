package com.wearos.ancsbridge.ancs

import android.app.KeyguardManager
import android.app.Notification
import android.content.Intent
import android.os.SystemClock
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.LastTime
import com.wearos.ancsbridge.diagnostics.RenewalReason
import com.wearos.ancsbridge.model.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/** 「已連線，卻收不到通知」時，真正的服務會不會自己恢復；沒有問題時，使用者不能看到任何變化。 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class, ServiceGatt::class],
    instrumentedPackages = ["com.wearos.ancsbridge"]
)
class KeepReceivingTest : ReceivingHarness() {

    private val isNotReceiving get() = AncsService.isNotReceiving.value

    /** 連上，而且兩個 App 都回答過名稱，之後才有得問。 */
    private fun connectAndReceive() {
        connect()
        receive("一")
        receive("二", from = MAIL)
        pass(5)
        posts.clear()
    }

    private fun minutes(count: Int) = pass(count * 60L, step = 5)

    // region 正常時什麼都看不到

    /** 一覺到天亮，iPhone 沒有任何通知。 */
    @Test
    fun `a quiet night changes nothing the user can see`() {
        connectAndReceive()
        val status = statusTexts
        val before = listed
        val searches = link.searches
        minutes(8 * 60)
        println("RESULT|真正的服務，整晚醒著沒有通知 8 小時|讀訂閱狀態 ${link.reads} 次，重新訂閱 $resubscriptions 次")
        assertEquals("沒有貼出任何訊息", emptyList<Post>(), posts)
        assertEquals(emptyList<Int>(), cancelled)
        assertEquals(before, listed)
        assertEquals("常駐通知一次都不重貼，內容相同的也算", status, statusTexts)
        assertTrue("$state", state is ConnectionState.Connected)
        assertFalse(isNotReceiving)
        assertEquals("同一條連線", 1, iPhone.connectionAttempts)
        assertTrue("${link.reads}", link.reads in 10..16)
        assertEquals("保底一次", 1, resubscriptions)
        assertEquals(RenewalReason.SAFETY_NET.code, app.diagnostics.state.value.log.first().code)
        assertEquals(1, link.searches - searches)
    }

    /** 空的通知中心，而且從來沒有 App 可以問：什麼都查不出來，但不能說收不到。 */
    @Test
    fun `an empty notification center is no problem`() {
        connect()
        minutes(8 * 60)
        assertEquals(emptyList<Post>(), posts)
        assertFalse(isNotReceiving)
        assertEquals(1, iPhone.connectionAttempts)
        assertEquals(1, resubscriptions)
    }

    /** 之前一直不回應訂閱的 iPhone 好了，但沒有新通知：查證正常就算好了，下次再發生時不能從 4 分鐘等起。 */
    @Test
    fun `a passed check starts the count of silent links over`() {
        connectAndReceive()
        val pause = ReflectionHelpers.getField<BleConnectionManager>(service.get(), "connectionManager").silentLinkPause
        repeat(4) { pause.onSilent() }
        minutes(31)
        assertEquals("前提：查證過", 1, link.reads)
        pause.onSilent()
        assertEquals(0, pause.remainingMs)
    }

    /** 睡著時什麼都不做，醒來也不會把錯過的補上。 */
    @Test
    fun `nothing is done while the watch sleeps`() {
        connectAndReceive()
        sleep(170)
        assertEquals(0, link.reads)
        pass(120)
        assertEquals(1, link.reads)
    }

    /** 一直切歌時，音樂占著藍牙。問不成只是不知道，連續幾次也不能當成收不到。 */
    @Test
    fun `music taking up the link is not mistaken for a failure`() {
        iPhone.offersMusic = true
        connectAndReceive()
        link.isBusy = true
        minutes(170)
        assertEquals("一次都沒問成", 0, link.reads)
        link.isBusy = false
        minutes(5)
        assertFalse(isNotReceiving)
        assertEquals(1, iPhone.connectionAttempts)
        assertEquals(0, resubscriptions)
    }

    /** 手錶系統回報錯誤（例如 133）不是 iPhone 說關閉了。以前讀成功過也一樣。 */
    @Test
    fun `errors of the watch itself are not mistaken for a failure`() {
        connectAndReceive()
        minutes(35)
        assertEquals("前提：成功過", 1, link.reads)
        link.readStatus = 133
        minutes(130)
        assertTrue("前提：又查過", link.reads > 2)
        assertEquals(0, count(DiagnosticEvent.CHECK_FAILED))
        assertEquals(0, resubscriptions)
    }

    /** 查證途中來了新訊息：照常提醒，不必等查證問完。 */
    @Test
    fun `a message during a check is not held up`() {
        connectAndReceive()
        link.readStatus = null
        pass(1_860)
        assertEquals("前提：還在等讀取的結果", 1, link.reads)
        receive("新的")
        assertEquals(listOf(Post("新的", alerts = true)), posts)
    }

    /** 還在等讀取的結果時收到通知，就不必再問了。之後才逾時的那一次不能算成收不到。 */
    @Test
    fun `a check that is overtaken by a message does not count as failed`() {
        connectAndReceive()
        minutes(32)
        link.readStatus = null
        repeatUntil({ link.reads == 2 }) { pass(1) }
        receive("新的")
        pass(30)
        assertEquals(0, count(DiagnosticEvent.CHECK_FAILED))
    }

    @Test
    fun `nothing is asked while a call rings or is in progress`() {
        connectAndReceive()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        receive("", from = "com.apple.mobilephone", category = AncsConstants.CATEGORY_ACTIVE_CALL)
        minutes(115)
        assertEquals(0, link.reads)
        assertEquals(0, resubscriptions)
    }

    /** 掛斷的事件也可能收不到，不能因為「還在通話」就永遠不查。 */
    @Test
    fun `a call whose end was missed does not stop the checks forever`() {
        connectAndReceive()
        receive("", from = "com.apple.mobilephone", category = AncsConstants.CATEGORY_ACTIVE_CALL)
        posts.clear()
        breakLink(Fault.REGISTRATION_LOST)
        receive("收不到的")
        minutes(130)
        assertTrue("$posts", Post("收不到的", alerts = false) in posts)
    }

    // endregion

    // region 恢復

    private fun assertReceives(text: String) {
        pass(70)
        posts.clear()
        receive(text)
        assertEquals(listOf(Post(text, alerts = true)), posts)
    }

    @Test
    fun `a lost registration is restored on the same link and the missed message is listed`() {
        connectAndReceive()
        breakLink(Fault.REGISTRATION_LOST)
        receive("收不到的")
        assertEquals("前提", emptyList<Post>(), posts)
        minutes(40)
        assertEquals(listOf(Post("收不到的", alerts = false)), posts)
        assertEquals(1, iPhone.connectionAttempts)
        assertReceives("之後的")
        assertFalse(isNotReceiving)
    }

    @Test
    fun `a silent iPhone is reached again by reconnecting`() {
        connectAndReceive()
        breakLink(Fault.SILENT_LINK)
        receive("收不到的")
        minutes(50)
        assertEquals(2, iPhone.connectionAttempts)
        assertEquals(listOf("一", "二", "收不到的"), listed)
        assertReceives("之後的")
    }

    /** 查證完馬上動手。手錶可能下一秒就睡著，等到下一次再看會晚好幾十分鐘。 */
    @Test
    fun `the recovery starts as soon as the second check has failed`() {
        connectAndReceive()
        breakLink(Fault.SILENT_FOREVER)
        repeatUntil({ count(DiagnosticEvent.CHECK_FAILED) == 2 }) { pass(1) }
        assertEquals(1, count(DiagnosticEvent.RENEWED))
    }

    /** iPhone 突然完全不回答，幾分鐘後才斷線重連。 */
    private fun minutesUntilReconnecting(blocks: Boolean): Int {
        connectAndReceive()
        minutes(35) // 讀成功過
        breakLink(Fault.SILENT_LINK)
        link.blocksAfterNoAnswer = blocks
        var waited = 0
        while (iPhone.connectionAttempts == 1 && waited < 12 * 60) {
            minutes(1)
            waited++
        }
        println("RESULT|iPhone 完全不回答，直到斷線重連|${if (blocks) "讀取沒有結果時，系統不收下一筆" else "系統照收"}|$waited 分後重新連線")
        return waited
    }

    @Test
    fun `a silent iPhone is noticed within an hour`() = assertTrue(minutesUntilReconnecting(blocks = false) <= 60)

    /** Android 在前一筆沒有結果時不收下一筆，這時 App 問不出去，只知道「不知道」。 */
    @Test
    fun `a silent iPhone that blocks the watch`() = assertTrue(minutesUntilReconnecting(blocks = true) <= 200)

    /** 系統沒有回覆斷線的結果時，不能永遠停在舊的連線。 */
    @Test
    fun `reconnecting does not depend on an answer to the disconnection`() {
        connectAndReceive()
        breakLink(Fault.SILENT_LINK)
        link.answersDisconnect = false
        receive("收不到的")
        minutes(50)
        assertEquals(2, iPhone.connectionAttempts)
        assertEquals(listOf("一", "二", "收不到的"), listed)
    }

    /** 「不使用 App 配對」的手錶：斷線後由等待 iPhone 的流程接手。 */
    @Test
    fun `a watch that waits for the iPhone recovers too`() {
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        connectAndReceive()
        breakLink(Fault.SILENT_LINK)
        receive("收不到的")
        minutes(50)
        assertEquals(listOf("一", "二", "收不到的"), listed)
        assertEquals(1, iPhone.openLinks)
    }

    /** 問得到回答，iPhone 卻不再送事件：只有保底能恢復。 */
    @Test
    fun `an iPhone that answers but sends nothing is fixed by the safety net`() {
        connectAndReceive()
        breakLink(Fault.NOT_PUSHED)
        receive("收不到的")
        minutes(175)
        assertEquals(emptyList<Post>(), posts)
        minutes(10)
        assertEquals(listOf(Post("收不到的", alerts = false)), posts)
        assertReceives("之後的")
    }

    /** 每次訂閱都成功，查證都失敗：次數有上限，最後明白告訴使用者，常駐通知也改。 */
    @Test
    fun `it stops trying and says so`() {
        connectAndReceive()
        breakLink(Fault.SILENT_FOREVER)
        minutes(60)
        assertFalse("還在試", isNotReceiving)
        minutes(24 * 60)
        println("RESULT|真正的服務，一直救不回來 25 小時|連線 ${iPhone.connectionAttempts} 次，重新訂閱 $resubscriptions 次（含重新連線）")
        assertEquals("第一次加上斷線重連兩次", 3, iPhone.connectionAttempts)
        assertTrue(isNotReceiving)
        assertEquals(app.getString(R.string.not_receiving), statusTexts.last())
        assertEquals("只說一次", 1, statusTexts.count { it == app.getString(R.string.not_receiving) })
        breakLink(Fault.NONE)
        receive("好了")
        assertFalse(isNotReceiving)
        assertNotEquals(app.getString(R.string.not_receiving), statusTexts.last())
    }

    /** 下次再發生時，要從診斷頁看得出是哪一種原因、App 做了什麼。 */
    @Test
    fun `the log tells what was found and done`() {
        connectAndReceive()
        minutes(31)
        val times = app.diagnostics.state.value.lastTimes
        assertEquals(LastTime.entries.toSet(), times.keys)
        assertTrue(times.getValue(LastTime.CHECK_PASSED) > times.getValue(LastTime.EVENT_RECEIVED))
        breakLink(Fault.SILENT_FOREVER)
        minutes(240)
        assertEquals(times, app.diagnostics.state.value.lastTimes)
        val wanted = setOf(DiagnosticEvent.CHECK_FAILED, DiagnosticEvent.RENEWED, DiagnosticEvent.RECOVERY_GAVE_UP)
        val log = app.diagnostics.state.value.log.reversed().filter { it.event in wanted }.map { it.event to it.code }
        assertEquals(
            listOf(RenewalReason.SAME_LINK, RenewalReason.NEW_LINK, RenewalReason.NEW_LINK).map { it.code },
            log.filter { it.first == DiagnosticEvent.RENEWED }.map { it.second }
        )
        assertEquals(1, log.count { it.first == DiagnosticEvent.RECOVERY_GAVE_UP })
        assertEquals(DiagnosticEvent.CHECK_FAILED to LinkProbe.Result.NO_ANSWER.code, log.first())
    }

    /** 使用者自己中斷的，查證與恢復都不能把它連回來。 */
    @Test
    fun `disconnecting by hand stays disconnected`() {
        connectAndReceive()
        breakLink(Fault.SILENT_FOREVER)
        minutes(33)
        send(AncsService.ACTION_DISCONNECT)
        val attempts = iPhone.connectionAttempts
        minutes(300)
        assertEquals(ConnectionState.Idle, state)
        assertEquals(attempts, iPhone.connectionAttempts)
    }

    // endregion

    // region 讀取

    @Test
    fun `reading that gets nowhere is recovered`() {
        connectAndReceive()
        var isStalled = true
        neverReads = { isStalled }
        repeat(4) { receive("卡住 $it") }
        minutes(5)
        isStalled = false
        minutes(4)
        assertEquals(1, resubscriptions)
        assertTrue("$listed", listed.containsAll(List(4) { "卡住 $it" }))
        assertEquals(1, iPhone.connectionAttempts)
    }

    @Test
    fun `one message that cannot be read does not lead to a recovery`() {
        connectAndReceive()
        neverReads = { it == "讀不到" }
        receive("讀不到")
        repeat(20) {
            minutes(2)
            receive("照常 $it")
        }
        assertEquals(1, count(DiagnosticEvent.NOTIFICATION_READ_FAILED))
        assertEquals(0, resubscriptions)
        assertEquals(20, posts.size)
    }

    /** 例如一直更新進度的 App。只有它讀不到、其他都沒有新的，不是連線的問題。更新得比讀取還快時也一樣。 */
    private fun assertOneUnreadableIsHarmless(everySeconds: Int) {
        connectAndReceive()
        neverReads = { it == "讀不到" }
        receive("讀不到")
        repeat(3600 / everySeconds) {
            iPhone.notify(3, AncsConstants.EVENT_ID_MODIFIED, AncsConstants.CATEGORY_SOCIAL)
            pass(everySeconds.toLong(), step = minOf(everySeconds, 5).toLong())
        }
        assertEquals("重新訂閱", 0, resubscriptions)
        assertEquals("重新連線", 1, iPhone.connectionAttempts)
        assertFalse(isNotReceiving)
    }

    @Test
    fun `one unreadable message that keeps updating`() = assertOneUnreadableIsHarmless(everySeconds = 180)

    @Test
    fun `one unreadable message that updates faster than it is given up`() = assertOneUnreadableIsHarmless(everySeconds = 3)

    @Test
    fun `two different messages that cannot be read still count`() {
        connectAndReceive()
        neverReads = { it.startsWith("讀不到") }
        receive("讀不到一")
        receive("讀不到二")
        minutes(7)
        assertEquals(1, resubscriptions)
    }

    /** 照提示寫的做。 */
    private fun reconnectByHand() {
        send(AncsService.ACTION_DISCONNECT)
        pass(3)
        service.get().onStartCommand(Intent(AncsService.ACTION_RECONNECT).putExtra(AncsService.EXTRA_ASKED_BY_USER, true), 0, 0)
        pass(20)
    }

    private val isTold get() = isNotReceiving to (statusTexts.last() == app.getString(R.string.not_receiving))

    /** 使用者照提示重新連線，真的好了，提示就要收掉；不能等到下一則新訊息，那可能是隔天。 */
    @Test
    fun `the notice goes away once the old notifications can be read`() {
        connectAndReceive()
        neverReads = { true }
        repeatUntil({ isNotReceiving }) {
            receive("壞")
            minutes(3)
        }
        assertEquals("首頁與常駐通知", true to true, isTold)
        neverReads = { false }
        posts.clear()
        reconnectByHand()
        assertEquals("首頁與常駐通知", false to false, isTold)
        assertTrue("$posts", posts.none { it.alerts })
        val status = manager.activeNotifications.single { it.id == AncsService.SERVICE_NOTIFICATION_ID }.notification
        assertTrue("不能震動", status.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    /** 提示是服務說的。服務停止後沒有人會收掉它，下次打開會以為現在還收不到。 */
    @Test
    fun `the notice goes away when the service stops`() {
        connectAndReceive()
        breakLink(Fault.SILENT_FOREVER)
        minutes(240)
        assertTrue("前提", isNotReceiving)
        service.destroy()
        assertFalse(isNotReceiving)
    }

    /** 因為收不到而提示的，重列本來就收得到，不能證明好了。 */
    @Test
    fun `old notifications do not take back that nothing new arrives`() {
        connectAndReceive()
        breakLink(Fault.SILENT_FOREVER)
        minutes(240)
        breakLink(Fault.NONE)
        reconnectByHand()
        assertTrue(isDoneReading)
        assertEquals("還沒查證", true to true, isTold)
        pass(120)
        assertEquals(false to false, isTold)
    }

    /** 每次重新連線都讀得到重列的，之後新的又讀不到：次數不能因此歸零，否則會一直重連。 */
    @Test
    fun `reading that only works right after connecting is not reconnected forever`() {
        connectAndReceive()
        val unreadable = HashSet<String>()
        neverReads = { it in unreadable }
        var number = 0
        fun hours(count: Int) = repeat(count * 20) {
            val before = resubscriptions
            unreadable += "壞 ${++number}"
            receive("壞 $number")
            minutes(3)
            if (resubscriptions > before) unreadable.clear()
        }
        hours(24)
        println("RESULT|每次重連都讀得到重列、之後又壞掉，24 小時|重新訂閱 $resubscriptions 次，連線 ${iPhone.connectionAttempts} 次")
        assertEquals(3, resubscriptions)
        assertTrue(isNotReceiving)
        unreadable.clear()
        reconnectByHand()
        assertFalse(isNotReceiving)
        val attempts = iPhone.connectionAttempts
        hours(2)
        assertEquals("不再重連，再提示一次", attempts to true, iPhone.connectionAttempts to isNotReceiving)
    }

    // endregion

    // region 重列

    /** 一直等不到時要失敗，不能讓整套測試停在這裡。 */
    private fun repeatUntil(isDone: () -> Boolean, step: () -> Unit) {
        repeat(10_000) {
            if (isDone()) return
            step()
        }
        throw AssertionError("一直等不到")
    }

    /** 走到保底重新訂閱，iPhone 剛把 400 則重列完，手錶還沒開始讀。 */
    private fun relist400() {
        fillCenter(400)
        connectAndReceive()
        answerDelayMs = 120
        minutes(179)
        repeatUntil({ resubscriptions > 0 }) {
            idleFor(Duration.ofMillis(500))
            serve(most = 0)
        }
        posts.clear()
    }

    private fun waitUntil(isDone: () -> Boolean): Long {
        val start = SystemClock.uptimeMillis()
        repeatUntil(isDone) { serve(most = 1) }
        return SystemClock.uptimeMillis() - start
    }

    /** 保底重新訂閱時，iPhone 把整個通知中心重列一次。只有新的那則會提醒，其他都不能貼出來。 */
    @Test
    fun `400 relisted notifications and a new one`() {
        relist400()
        repeat(50) { serve(most = 1) }
        arrive("新的")
        val waited = waitUntil { posts.isNotEmpty() }
        val rest = waitUntil { isDoneReading }
        pass(300)
        assertEquals("舊的一則都不能貼出", listOf(Post("新的", alerts = true)), posts)
        assertEquals(emptyList<Int>(), cancelled)
        assertTrue("$waited", waited < 1_000)
        println("RESULT|重列 400 則，每次回答 120 毫秒|新訊息等了 $waited 毫秒，全部讀完約 ${(50 * 120 + waited + rest) / 1_000} 秒")
    }

    private val isSessionActive
        get() = AncsService::class.java.getDeclaredField("isSessionActive").apply { isAccessible = true }.getBoolean(service.get())

    /** 重新訂閱的空檔裡才到的，重列時也標成舊的，但使用者還沒看過。 */
    @Test
    fun `a message that comes while subscribing again alerts`() {
        fillCenter(400)
        connectAndReceive()
        minutes(179)
        repeatUntil({ !isSessionActive }) { idleFor(Duration.ofMillis(50)) }
        val start = SystemClock.uptimeMillis()
        val writes = link.writes.size
        receive("空檔中")
        repeatUntil({ isSessionActive }) { idleFor(Duration.ofMillis(50)) }
        println("RESULT|重新訂閱的空檔|等待 ${SystemClock.uptimeMillis() - start} 毫秒，另加尋找服務 1 次、寫入 ${link.writes.size - writes} 次的來回時間")
        pass(60)
        assertEquals(listOf(Post("空檔中", alerts = true)), posts)
        assertEquals("前提：保底做的", 1, resubscriptions)
    }

    /** 來電不必等前面的讀完。 */
    @Test
    fun `a call rings at once during the relisting`() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        relist400()
        repeat(50) { serve(most = 1) }
        val rung = count(DiagnosticEvent.INCOMING_CALL)
        arrive("", category = AncsConstants.CATEGORY_INCOMING_CALL)
        assertEquals(rung + 1, count(DiagnosticEvent.INCOMING_CALL))
    }

    // endregion

    /** 打開 App 時馬上查，不必等半小時；但不能每開一次就查一次。 */
    @Test
    fun `opening the app checks at once`() {
        connectAndReceive()
        minutes(6)
        repeat(3) {
            AncsService.onAppOpened()
            pass(2)
        }
        assertEquals(1, link.reads)
    }
}
