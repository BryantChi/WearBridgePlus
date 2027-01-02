package com.wearos.ancsbridge.ancs

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.notification.AppRule
import com.wearos.ancsbridge.viewmodel.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import java.time.Duration
import kotlin.random.Random

private const val HOUR = 3_600_000L
private const val CARD = 994
private const val SUMMARY = 995

/** 補收 50 則時放不下的。 */
private const val UNLISTED = 50 - LIMIT

/**
 * 斷線期間的訊息超過清單的上限時，要告訴使用者還有幾則沒有列出。
 * 2027-01-02 手錶 14 小時沒有收到訊息，重新連線後補收 50 則，其中 30 則不見了，使用者無從知道。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class])
class UnlistedNoticeTest : BurstHarness() {

    private val manager = app.getSystemService(NotificationManager::class.java)
    private val log get() = Shadow.extract<PostLog>(manager).all
    private val card: Notification? get() = manager.activeNotifications.find { it.id == CARD }?.notification
    private val cardPosts get() = log.count { it.first == CARD }

    /** 卡片上寫的數字。沒有卡片就是 0。 */
    private val number: Int
        get() = card?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.let { Regex("\\d+").find(it)!!.value.toInt() } ?: 0

    private val fifty = (1..50).map { now - it * 10 * 60_000L }

    /** 上次連線是 20 小時前，這次連上後一口氣送來，都標成舊通知。 */
    private fun catchUp(times: List<Long> = fifty) {
        lastHandled(now - 20 * HOUR)
        connect()
        sendMissed(times)
    }

    private fun sendMissed(times: List<Long>, from: Int = 1) = times.forEachIndexed { i, time -> send(from + i, "補 $time", time, OLD) }

    private fun receiveNew(uid: Int, text: String = "新 $uid") {
        send(uid, text)
        answerAll()
    }

    // region 數字

    /** 依 2027-01-02 手錶留下的 17 則還原。沒留下的時間不明，用逐漸變新、但都比留下的早的代替。 */
    private val asOnTheWatch: List<Long>
        get() {
            val minutesAgo = mapOf(
                0 to 55, 3 to 40, 6 to 84, 8 to 139, 23 to 138, 27 to 140, 28 to 85, 29 to 80, 32 to 135,
                34 to 50, 35 to 22, 36 to 142, 39 to 136, 41 to 110, 42 to 20, 45 to 137, 49 to 25
            )
            return (0..49).map { now - (minutesAgo[it] ?: (840 - it * 13)) * 60_000L }
        }

    /** 新到舊時，較舊的連貼都沒有貼過。沒算進去的話，使用者會以為全部都在這裡。 */
    @Test
    fun `the number is right in whatever order they arrive`() {
        val orders = mapOf(
            "舊到新" to fifty.reversed(), "新到舊" to fifty, "混合" to fifty.shuffled(Random(1)), "手錶實際的順序" to asOnTheWatch
        )
        connect()
        for ((name, times) in orders) {
            manager.cancelAll()
            idleFor(Duration.ofSeconds(3))
            log.clear()
            lastHandled(now - 20 * HOUR)
            restart()
            sendMissed(times)
            assertTrue("$name：補收的不提醒", shown().none { it.alerts })
            assertEquals(name, UNLISTED, number)
            assertEquals("$name：留下最新的", times.sorted().takeLast(LIMIT), app.messages.map { it.`when` }.sorted())
            assertEquals("$name：只貼一次", 1, cardPosts)
        }
    }

    /** 在 iPhone 上清掉沒列出的，手錶就不該再請使用者去看。一次清掉很多則時，卡片只更新一次。 */
    @Test
    fun `the number goes down when they are cleared on the iPhone`() {
        catchUp()
        answerAll()
        val unlisted = (1..50).filter { uid -> app.messages.none { it.message == "補 ${fifty[uid - 1]}" } }
        assertEquals("前提", UNLISTED, unlisted.size)
        val before = cardPosts
        unlisted.take(5).forEach { remove(it) }
        idleFor(Duration.ofSeconds(2))
        assertEquals(UNLISTED - 5, number)
        assertEquals(before + 1, cardPosts)
        unlisted.drop(5).forEach { remove(it) }
        idleFor(Duration.ofSeconds(2))
        assertNull("沒有了", card)
        assertEquals("列出來的不受影響", LIMIT, app.messages.size)
    }

    /** 列出過又被較新的擠掉的也算。已列出的在 iPhone 清掉，和沒有列出的數字無關。 */
    @Test
    fun `those pushed out later are known too`() {
        catchUp(fifty.take(LIMIT))
        answerAll()
        receiveNew(900)
        receiveNew(901)
        assertEquals(2, number)
        sendMissed(fifty.drop(LIMIT), from = 100)
        answerAll()
        idleFor(Duration.ofSeconds(3))
        val all = number
        assertEquals(UNLISTED + 2, all)
        remove(LIMIT) // 最舊的，第一個被擠掉
        remove(1) // 還列著
        idleFor(Duration.ofSeconds(2))
        assertEquals(all - 1, number)
    }

    /** 重新連線後 iPhone 換了編號，不能把別則的移除算在它們頭上。 */
    @Test
    fun `numbers from an earlier connection are not guessed`() {
        catchUp()
        answerAll()
        reconnect()
        (1..50).forEach { remove(it) }
        idleFor(Duration.ofSeconds(2))
        assertEquals(UNLISTED, number)
    }

    /** 使用者滑掉卡片，數字從零開始。之前那些之後才清掉，不能從新的數字裡扣。 */
    @Test
    fun `a dismissed card starts from zero`() {
        catchUp()
        answerAll()
        manager.cancel(CARD)
        idleFor(Duration.ofSeconds(3))
        sendMissed(fifty.map { it - HOUR * 9 }.take(3), from = 200)
        answerAll()
        idleFor(Duration.ofSeconds(3))
        assertEquals("前提", 3, number)
        (1..50).filter { uid -> app.messages.none { it.message == "補 ${fifty[uid - 1]}" } }.forEach { remove(it) }
        idleFor(Duration.ofSeconds(2))
        assertEquals(3, number)
    }

    @Test
    fun `nothing is said when all of them fit`() {
        catchUp(fifty.take(LIMIT))
        answerAll()
        assertEquals(LIMIT, app.messages.size)
        assertEquals(0, cardPosts)
    }

    /** 平常清單滿了之後，每來一則就擠掉一則看過的。那不是漏收，也不能每則都更新卡片。 */
    @Test
    fun `messages that alerted are never counted`() {
        connect()
        pass(61)
        repeat(60) { receiveNew(1 + it) }
        assertEquals(LIMIT, app.messages.size)
        assertEquals(0, cardPosts)
    }

    /** 設為靜音的 App 也走靜音頻道，但它們是準時列出的，不是補收的。 */
    @Test
    fun `messages of quiet apps are not counted`() {
        app.notificationSettings.update { it.copy(appRules = mapOf("app" to AppRule.QUIET)) }
        connect()
        pass(61)
        repeat(LIMIT + 10) { receiveNew(1 + it) }
        assertEquals(0, cardPosts)
    }

    /** 補收時列出的是靜音的，使用者可能還沒看過，之後被新訊息擠掉也要算。全部擠掉後就不再變。 */
    @Test
    fun `missed ones pushed out later are added until none is left`() {
        catchUp()
        answerAll()
        pass(61)
        receiveNew(100)
        assertEquals(UNLISTED + 1, number)
        (101 until 100 + LIMIT).forEach(::receiveNew)
        assertEquals(50, number)
        val before = cardPosts
        (150..160).forEach(::receiveNew)
        assertEquals(50, number)
        assertEquals(before, cardPosts)
    }

    /** 斷線前看過的被補收的擠掉，不算在內。模擬的時鐘不會前進，所以把它們的提醒時間改成 19 小時前。 */
    @Test
    fun `ones seen before the disconnection are not counted`() {
        lastHandled(now - 20 * HOUR)
        connect()
        pass(61)
        (1..LIMIT).forEach {
            send(it, "斷線前 $it", now - 19 * HOUR + it)
            answerAll()
        }
        assertEquals(LIMIT, app.messages.size)
        app.messages.forEach { it.extras.putLong("wearbridge.rank", now - 19 * HOUR) }
        reconnect()
        sendMissed(fifty.take(LIMIT + 5), from = 200)
        answerAll()
        assertEquals(5, number)
    }

    @Test
    fun `one cleared on the iPhone is not counted`() {
        catchUp(fifty.take(LIMIT + 1))
        answerAll()
        assertEquals(1, number)
        (1..5).forEach(::remove)
        pass(61)
        repeat(5) { receiveNew(100 + it) }
        assertEquals(1, number)
    }

    // endregion

    // region 同一則不重複算

    @Test
    fun `reconnecting does not count them again`() {
        catchUp()
        answerAll()
        pass(61)
        reconnect()
        sendMissed(fifty, from = 300)
        answerAll()
        assertEquals(UNLISTED, number)
    }

    @Test
    fun `the iPhone sending them again does not count them again`() {
        catchUp()
        answerAll()
        pass(170)
        fifty.forEachIndexed { i, time -> send(300 + i, "補 $time", time) }
        answerAll()
        assertEquals(UNLISTED, number)
    }

    /** 重新啟動後記憶體是空的，數字要從卡片接著算。 */
    @Test
    fun `a restart of the app keeps the number`() {
        catchUp()
        answerAll()
        pass(61)
        answerAll()
        restart()
        sendMissed(fifty, from = 300)
        answerAll()
        assertEquals(UNLISTED, number)
        pass(61)
        receiveNew(100)
        assertEquals(UNLISTED + 1, number)
    }

    /** 讀到一半斷線，重新連線後從頭送一次。 */
    @Test
    fun `a link lost halfway does not count them twice`() {
        catchUp(fifty.reversed())
        repeat(LIMIT + 5) { answerNextMessage() }
        reconnect()
        sendMissed(fifty.reversed(), from = 300)
        answerAll()
        assertEquals(UNLISTED, number)
    }

    // endregion

    // region 卡片本身

    /** 它不能震動、不能排到訊息前面，點了也不做任何事。 */
    @Test
    fun `the card is quiet and comes after the messages`() {
        catchUp()
        answerAll()
        pass(61)
        receiveNew(100)
        val card = card!!
        assertEquals(AncsApplication.CHANNEL_QUIET, card.channelId)
        assertTrue(card.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals("系統不為它提醒", Notification.GROUP_ALERT_SUMMARY, card.groupAlertBehavior)
        assertEquals("和訊息同一組，系統才不會強制併組", app.messages.first().group, card.group)
        assertTrue("排在所有訊息之後", app.messages.all { it.`when` > card.`when` })
        assertNull(card.contentIntent)
        assertEquals("滑得掉", 0, card.flags and Notification.FLAG_ONGOING_EVENT)
        assertNotNull(card.extras.getCharSequence(Notification.EXTRA_TEXT))
    }

    /** 貼在新訊息之後的話，小米手錶可能把它當成另一次提醒。 */
    @Test
    fun `the card is updated before the new message`() {
        catchUp()
        answerAll()
        pass(61)
        log.clear()
        receiveNew(100)
        assertEquals(listOf(CARD, 1000 + LIMIT), log.map { it.first }.filter { it == CARD || it >= 1000 })
    }

    @Test
    fun `the card does not use up a place`() {
        catchUp()
        answerAll()
        pass(61)
        (100..140).forEach(::receiveNew)
        assertEquals(LIMIT, app.messages.size)
        assertNotNull(card)
    }

    /** 只剩卡片沒有意義，而且會讓摘要一直留著。 */
    @Test
    fun `the card and the summary leave with the last message`() {
        catchUp()
        answerAll()
        (1..50).forEach(::remove)
        idleFor(Duration.ofSeconds(3))
        assertEquals(0, app.messages.size)
        assertNull(card)
        assertTrue(manager.activeNotifications.none { it.id == SUMMARY })
    }

    /** 較舊的 Android 沒有摘要，一樣要帶走。 */
    @Test
    @Config(sdk = [35])
    fun `the card leaves with the last message before Android 16 too`() {
        catchUp()
        answerAll()
        assertEquals(UNLISTED, number)
        (1..50).forEach(::remove)
        idleFor(Duration.ofSeconds(3))
        assertNull(card)
    }

    /** 在手錶上滑掉時 iPhone 不會送來移除，要由通知自己告訴 App。 */
    @Test
    @Config(sdk = [35])
    fun `swiping the last message away takes the card before Android 16 too`() {
        catchUp()
        answerAll()
        pass(61)
        val swiped = app.messages.last().deleteIntent
        manager.activeNotifications.filter { it.id >= 1000 }.forEach { manager.cancel(it.id) }
        NotificationActionReceiver().onReceive(app, shadowOf(swiped).savedIntent)
        idleFor(Duration.ofSeconds(3))
        assertNull(card)
    }

    @Test
    fun `swiping the card away starts from zero`() {
        catchUp()
        answerAll()
        pass(61)
        manager.cancel(CARD)
        receiveNew(100)
        assertEquals(1, number)
    }

    @Test
    fun `clearing everything starts from zero`() {
        catchUp()
        answerAll()
        MainViewModel(app).clearAllNotifications()
        service.get().onStartCommand(Intent(AncsService.ACTION_CLEAR_ALL), 0, 0)
        idle()
        assertNull(card)
        assertEquals(0, app.messages.size)
        pass(61)
        repeat(LIMIT + 1) { receiveNew(100 + it) }
        assertEquals(0, number)
    }

    /** 補收完之後來了兩則新的，擠掉一則補收的。還有一則沒讀完，所以數字還沒寫到卡片上。 */
    private fun countOneMore() {
        catchUp()
        answerAll()
        pass(61)
        send(100, "新的甲")
        send(101, "新的乙")
        answerNextMessage()
        assertEquals(UNLISTED, number)
    }

    @Test
    fun `clearing everything also forgets what is not on the card yet`() {
        countOneMore()
        service.get().onStartCommand(Intent(AncsService.ACTION_CLEAR_ALL), 0, 0)
        answerAll()
        assertEquals(listOf("新的乙"), app.messages.map { it.message })
        assertEquals(0, number)
    }

    // endregion

    // region 什麼時候出現

    /** 手錶睡著時計時會停住。卡片由最後一則讀完帶出來，不靠計時，也就不需要喚醒鎖。 */
    @Test
    fun `it appears without any time passing`() {
        catchUp()
        idle()
        val before = SystemClock.uptimeMillis()
        repeat(60) { answerOne(); idle() }
        assertEquals(before, SystemClock.uptimeMillis())
        assertEquals(UNLISTED, number)
    }

    /** iPhone 不回答其中一則時，要試三次才放棄；其他的已經數好了。 */
    @Test
    fun `one that is never answered does not keep it away`() {
        catchUp()
        send(60, "讀不到的", now - 1000, OLD)
        var seconds = 0
        while (card == null && seconds < 120) {
            idle()
            answerAllBut(60)
            idleFor(Duration.ofSeconds(1))
            seconds++
        }
        assertEquals(UNLISTED, number)
        assertTrue("$seconds 秒", seconds <= 20)
    }

    /** 新訊息一直來時永遠讀不完，所以最多等一分鐘就先貼出來。 */
    @Test
    fun `new messages that keep coming do not keep it away`() {
        catchUp()
        var unread = 50
        var uid = 100
        var seconds = 0
        while (card == null && seconds < 180) {
            send(uid, "新 $uid")
            uid++
            unread++
            // 永遠留一則沒讀
            var answers = 0
            while (unread > 1 && answers++ < 3) {
                answerNextMessage()
                unread--
            }
            idleFor(Duration.ofSeconds(1))
            seconds++
        }
        assertNotNull("180 秒還沒出現", card)
        assertTrue("$seconds 秒", seconds in 55..70)
    }

    @Test
    fun `a link lost halfway shows what was counted so far`() {
        catchUp(fifty.reversed())
        repeat(LIMIT + 5) { answerNextMessage() }
        assertEquals(0, number)
        dropLink()
        assertEquals(5, number)
    }

    /** 訊息在服務結束後仍留在手錶上，所以數字也要留下。 */
    @Test
    fun `stopping the service shows what was counted so far`() {
        catchUp(fifty.reversed())
        repeat(LIMIT + 5) { answerNextMessage() }
        service.destroy()
        assertEquals(5, number)
        startAgain()
    }

    @Test
    fun `stopping the service leaves no card on its own`() {
        countOneMore()
        manager.cancelAll()
        service.destroy()
        assertNull(card)
        startAgain()
    }

    // endregion
}
