package com.wearos.ancsbridge.ancs

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.notification.AppRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.random.Random

private const val HOUR = 3_600_000L

/**
 * 補收的訊息先讀完，決定要留哪些，再一次列出。
 * 2027-01-02 手錶補收 50 則時，貼了 50 次又取消 30 次，用掉系統給 App 的更新次數，也讓清單一直變動。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class])
class MissedBatchTest : BurstHarness() {

    private val manager = app.getSystemService(NotificationManager::class.java)
    private val log get() = Shadow.extract<PostLog>(manager)
    private val posted get() = log.posts.map { it.text }
    private val listed get() = app.messages.map { it.message }
    private val number get() = manager.activeNotifications.find { it.id == UnlistedNotice.NOTIFICATION_ID }
        ?.notification?.extras?.getString("android.title")?.let { Regex("\\d+").find(it)!!.value.toInt() } ?: 0

    private val sixty = (1..60).map { now - it * 10 * 60_000L }
    private val newest = (1..LIMIT).map { "補 ${it - 1}" }.toSet()

    /** 第 0 則最新，編號依送來的順序。 */
    private fun sendMissed(order: List<Int> = sixty.indices.toList(), from: Int = 1) =
        order.forEachIndexed { uid, i -> send(from + uid, "補 $i", sixty[i], OLD) }

    private fun catchUp(order: List<Int> = sixty.indices.toList()) {
        lastHandled(now - 20 * HOUR)
        connect()
        sendMissed(order)
    }

    private fun answer(count: Int) = repeat(count) { answerNextMessage() }

    /** 程序被系統結束，沒有機會收尾：結束服務時貼出的都不算。 */
    private fun kill() {
        service.destroy()
        manager.cancelAll()
        log.posts.clear()
    }

    // region 先決定再貼

    @Test
    fun `each one is posted once and only the ones that stay`() {
        val all = sixty.indices.toList()
        val orders = mapOf(
            "新到舊" to all, "舊到新" to all.reversed(), "混合" to all.shuffled(Random(1)),
            "前半倒過來" to all.take(30).reversed() + all.drop(30)
        )
        connect()
        for ((name, order) in orders) {
            service.destroy()
            startOver()
            manager.cancelAll()
            catchUp(order)
            log.posts.clear()
            log.cancelled.clear()
            answerAll()
            assertEquals("$name：貼出幾次", LIMIT, posted.size)
            assertEquals("$name：留下最新的", newest, posted.toSet())
            assertEquals("$name：沒有貼了又刪", emptyList<Int>(), log.cancelled)
            assertEquals("$name：沒有列出的", 60 - LIMIT, number)
            assertTrue("$name：不提醒", log.posts.none { it.alerts })
        }
    }

    private val recorded get() = app.history.items.value.map { it.message }

    private fun keepHistory(enabled: Boolean) = app.notificationSettings.update { it.copy(keepHistory = enabled) }

    /** 放不下的，手錶上只剩通知紀錄看得到。紀錄最多 50 則，不能為了舊的擠掉剛收到的。 */
    @Test
    fun `the ones that do not fit are kept in the history`() {
        keepHistory(true)
        catchUp()
        send(200, "剛到")
        answerAll()
        assertEquals(listOf("剛到") + (0..48).map { "補 $it" }, recorded.sortedBy { if (it == "剛到") -1 else it.drop(2).toInt() })
        assertEquals("每則的編號都不同", 50, app.history.items.value.map { it.id }.toSet().size)
        assertEquals("最新的在最上面", "補 0", recorded.first())
        assertEquals("放不下的排在列出的後面", (LIMIT - 1..48).map { "補 $it" }, recorded.filter { it != "剛到" }.takeLast(50 - LIMIT))
    }

    @Test
    fun `filtered ones and a history turned off keep nothing`() {
        catchUp()
        // 下一則列出時會清空，只看最後的話，看不出中途存過
        var everKept = false
        val watching = CoroutineScope(Dispatchers.Unconfined).launch { app.history.items.collect { if (it.isNotEmpty()) everKept = true } }
        answerAll()
        watching.cancel()
        assertFalse(everKept)

        service.destroy()
        startOver()
        manager.cancelAll()
        keepHistory(true)
        app.notificationSettings.update { it.copy(appRules = mapOf("app" to AppRule.BLOCKED)) }
        catchUp()
        answerAll()
        assertEquals(emptyList<String>(), recorded)
    }

    /** 手錶的清單照貼出的先後排的話，最新的也要在最上面。 */
    @Test
    fun `they are posted from the oldest to the newest after the card`() {
        catchUp()
        answerAll()
        assertEquals((LIMIT - 1 downTo 0).map { "補 $it" }, posted)
        val ids = log.all.map { it.first }
        assertTrue(ids.indexOf(UnlistedNotice.NOTIFICATION_ID) in 0 until ids.indexOfFirst { it >= 1000 })
    }

    /** 清單上已經有的，比補收的舊才讓出位置，而且只移除需要的數量。 */
    @Test
    fun `only as many listed ones leave as needed`() {
        lastHandled(now - 20 * HOUR)
        connect()
        pass(61)
        app.notificationSettings.update { it.copy(appRules = mapOf("app" to AppRule.QUIET)) }
        repeat(LIMIT) { send(100 + it, "原有 $it", now - 15 * HOUR - it * 1000L) }
        answerAll()
        app.notificationSettings.update { it.copy(appRules = emptyMap()) }
        reconnect()
        log.cancelled.clear()
        sendMissed((0..9).toList(), from = 200)
        answerAll()
        assertEquals(10, log.cancelled.size)
        assertEquals(((0..9).map { "補 $it" } + (0 until LIMIT - 10).map { "原有 $it" }).toSet(), listed.toSet())
        assertEquals("原有的不是補收的", 0, number)
    }

    /** 上次補收的被這次的擠掉時，數字也要先寫好，卡片只更新一次。 */
    @Test
    fun `ones pushed out by the next batch are on the card before it is posted`() {
        catchUp()
        answerAll()
        pass(61)
        answerAll()
        reconnect()
        log.all.clear()
        repeat(5) { send(500 + it, "後來 $it", now - 60_000L * (it + 1), OLD) }
        answerAll()
        assertEquals(60 - LIMIT + 5, number)
        val ids = log.all.map { it.first }
        assertEquals(1, ids.count { it == UnlistedNotice.NOTIFICATION_ID })
        assertTrue(ids.indexOf(UnlistedNotice.NOTIFICATION_ID) < ids.indexOfFirst { it >= 1000 })
    }

    // endregion

    // region 新訊息與來電不等

    @Test
    fun `a new message alerts at once while the missed ones wait`() {
        catchUp()
        answer(20)
        send(900, "新的")
        answer(2) // 正在讀的那一則，接著就是新的
        assertEquals(listOf(Post("新的", alerts = true)), log.posts)
        answerAll()
        assertTrue("剛提醒過的不能被擠掉", "新的" in listed)
        assertEquals(LIMIT, listed.size)
        assertEquals(60 - LIMIT + 1, number)
    }

    /** 一次要列出 38 則。貼到一半有人打來，來電畫面不能等全部貼完；中途移除的也不能再列出來。 */
    @Test
    fun `a call that comes while they are being listed is shown first`() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        catchUp()
        answer(sixty.size - 1)
        val before = log.all.size
        log.onMessage = {
            log.onMessage = {}
            // 藍牙的結果排進主執行緒，和手錶上一樣。兩件事要分開排：send 會等到全部貼完才返回
            val main = Handler(Looper.getMainLooper())
            main.post { send(200, "", category = AncsConstants.CATEGORY_INCOMING_CALL) }
            main.post { remove(1) } // 最新的那一則，最後才輪到
        }
        answer(1)
        idleFor(Duration.ofSeconds(2))
        val ids = log.all.drop(before).map { it.first }
        val first = ids.indexOfFirst { it >= 1000 }
        val call = ids.indexOf(AncsService.NOTIFICATION_ID_CALL)
        assertTrue("第 ${call - first} 則之後才顯示來電", call - first in 1..3)
        assertEquals("移除的不能列出來", LIMIT - 1, app.messages.size)
        assertEquals("連貼都沒有貼", LIMIT - 1, posted.size)
    }

    /** 列到一半斷線或服務停止。已經讀到的都要列出來：iPhone 不知道多久才會回來，服務停止後更沒有人會列。 */
    private fun assertAllAreListedDespite(interruption: () -> Unit) {
        catchUp()
        answer(sixty.size - 1)
        log.onMessage = {
            log.onMessage = {}
            Handler(Looper.getMainLooper()).postAtFrontOfQueue(interruption)
        }
        answer(1)
        idleFor(Duration.ofSeconds(2))
        assertEquals("前提：已經打斷了，而且每一則只貼一次", LIMIT, posted.size)
        assertEquals(LIMIT, app.messages.size)
    }

    @Test
    fun `losing the link halfway does not leave the rest out`() = assertAllAreListedDespite { dropLink() }

    @Test
    fun `stopping the service halfway does not leave the rest out`() = assertAllAreListedDespite { service.destroy() }

    @Test
    fun `calls do not wait`() {
        catchUp()
        answer(20)
        send(900, "來電", category = AncsConstants.CATEGORY_INCOMING_CALL)
        assertTrue(log.all.any { it.first == AncsService.NOTIFICATION_ID_CALL })
        remove(900, AncsConstants.CATEGORY_INCOMING_CALL)
        send(901, "通話中", now - HOUR, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        answer(3)
        assertEquals("掛斷的按鈕在這裡，要馬上看得到", listOf("通話中"), posted)
    }

    /** 剛提醒過的填滿清單時，補收的一則都不貼，只算進數字。 */
    @Test
    fun `missed ones do not push out the ones that just alerted`() {
        catchUp()
        answer(5)
        repeat(LIMIT) { send(900 + it, "新 $it") }
        answerAll()
        assertEquals((0 until LIMIT).map { "新 $it" }.toSet(), listed.toSet())
        assertEquals(LIMIT, posted.size)
        assertEquals(60, number)
    }

    /** 行事曆的時間可能在未來，不能因此排在剛提醒過的前面。 */
    @Test
    fun `missed ones dated in the future do not push them out either`() {
        lastHandled(now - 20 * HOUR)
        connect()
        send(1, "明天的行程", now + 24 * HOUR, OLD)
        repeat(LIMIT) { send(900 + it, "新 $it") }
        answerAll()
        assertEquals((0 until LIMIT).map { "新 $it" }.toSet(), listed.toSet())
        assertEquals(1, number)
    }

    /** 已經列出的那一則只是換了內容，不必為它移除別則。 */
    @Test
    fun `an update of a listed one makes nobody leave`() {
        catchUp((0 until LIMIT).toList())
        answerAll()
        log.cancelled.clear()
        send(LIMIT, "改過", sixty[LIMIT - 1], OLD, event = AncsConstants.EVENT_ID_MODIFIED) // 最舊的那一則
        answerAll()
        assertEquals(emptyList<Int>(), log.cancelled)
        assertEquals(LIMIT, listed.size)
        assertTrue("改過" in listed)
        assertEquals(0, number)
    }

    /** 重新訂閱後，iPhone 會把整個通知中心再送一次。 */
    @Test
    fun `only the new one is posted when four hundred are sent again`() {
        connect()
        repeat(30) { send(1 + it, "看過 $it") }
        answerAll()
        pass(61)
        reconnect()
        log.posts.clear()
        log.cancelled.clear()
        repeat(30) { send(1000 + it, "看過 $it", flags = OLD) }
        sendOldOnes(from = 2000, flags = OLD, count = 370)
        send(5000, "新的")
        assertEquals(listOf(Post("新的", alerts = true)), shown())
        assertEquals(emptyList<Int>(), log.cancelled)
        assertEquals(0, number)
    }

    // endregion

    // region 等待時發生的事

    @Test
    fun `one removed on the iPhone while waiting is neither listed nor counted`() {
        catchUp()
        answer(50)
        (1..10).forEach(::remove)
        answerAll()
        assertEquals((10 until 10 + LIMIT).map { "補 $it" }.toSet(), listed.toSet())
        assertEquals(50 - LIMIT, number)
    }

    /** 未接來電在之後的通話結束時，iPhone 會先移除再新增。還沒列出過的不能當成看過的重送。 */
    @Test
    fun `one removed and added again while waiting is not lost`() {
        catchUp((0..4).toList())
        answer(3)
        idleFor(Duration.ofSeconds(4)) // 3 秒內收到相同的，會當成連續傳來的好幾則
        remove(1)
        send(900, "補 0", sixty[0], OLD)
        answerAll()
        assertEquals((0..4).map { "補 $it" }.toSet(), listed.toSet())
    }

    @Test
    fun `the same one sent again while waiting is listed once`() {
        catchUp((0..4).toList())
        answer(3)
        pass(5)
        send(900, "補 0", sixty[0], OLD)
        answerAll()
        assertEquals((0..4).map { "補 $it" }.toSet(), listed.toSet())
        assertEquals(5, posted.size)
    }

    /** 內容改過的已經即時列出了，先讀到的舊內容不能在最後蓋過它。 */
    @Test
    fun `one changed while waiting keeps the new text`() {
        catchUp((0..4).toList())
        answer(3)
        moveSessionBack(61)
        send(1, "改過", sixty[0], event = AncsConstants.EVENT_ID_MODIFIED)
        answerAll()
        assertEquals(setOf("改過", "補 1", "補 2", "補 3", "補 4"), listed.toSet())
        assertEquals(5, posted.size)
    }

    /** 使用者清除的是看得到的。還在等的他沒看過，不能跟著消失。 */
    @Test
    fun `clearing the list does not lose the ones that wait`() {
        catchUp((0..4).toList())
        answer(3)
        service.get().onStartCommand(Intent(AncsService.ACTION_CLEAR_ALL), 0, 0)
        answerAll()
        assertEquals(5, listed.size)
    }

    /** 讀到的先列出來，iPhone 不知道多久才會回來。其餘的下次再補，已經列出的不重複。 */
    @Test
    fun `a link lost while waiting loses nothing`() {
        catchUp((0..9).toList())
        answer(6)
        assertEquals(emptyList<String>(), posted)
        dropLink()
        assertEquals((0..5).map { "補 $it" }.toSet(), listed.toSet())
        reconnect()
        sendMissed((0..9).toList(), from = 500)
        answerAll()
        assertEquals((0..9).map { "補 $it" }.toSet(), listed.toSet())
        assertEquals("沒有重複", 10, posted.size)
    }

    /** 一則正在等著重試時斷線。等它的話，可能已經重新連上，舊訊息的按鈕就會對到新連線的別則。 */
    @Test
    fun `a link lost while one is read again lists the others at once`() {
        catchUp((0..9).toList())
        answerAllBut(10)
        idleFor(Duration.ofSeconds(5))
        assertEquals(emptyList<String>(), posted)
        dropLink()
        assertEquals((0..8).map { "補 $it" }.toSet(), listed.toSet())
    }

    @Test
    fun `stopping the service while waiting loses nothing`() {
        catchUp((0..9).toList())
        answer(6)
        service.destroy()
        assertEquals((0..5).map { "補 $it" }.toSet(), listed.toSet())
        startAgain()
        sendMissed((0..9).toList(), from = 500)
        answerAll()
        assertTrue(listed.toSet().containsAll((0..9).map { "補 $it" }))
    }

    /** 程序被結束時，記憶體裡等著的都沒了。不能已經記成收過，下次連線才補得回來。 */
    @Test
    fun `the process killed while waiting finds them all next time`() {
        lastHandled(now - 20 * HOUR)
        connect()
        pass(61) // 收到哪裡，連線滿 60 秒後才會記錄
        sendMissed()
        answer(30)
        kill()
        startAgain()
        sendMissed(from = 500)
        answerAll()
        assertEquals(newest, listed.toSet())
        assertEquals(60 - LIMIT, number)
    }

    // endregion

    // region 等多久

    @Test
    fun `nothing is posted until all of them are read`() {
        catchUp()
        answer(59)
        assertEquals(emptyList<String>(), posted)
        answer(1)
        assertEquals(LIMIT, posted.size)
    }

    /** 一則一直讀不到時，試三次才放棄，其他的不能一直等它。 */
    @Test
    fun `one that is never answered holds the others back for seconds only`() {
        catchUp()
        send(900, "讀不到的", now - 1000, OLD)
        val seconds = secondsUntilPosted { answerAllBut(900) }
        assertTrue("$seconds 秒", seconds <= 20)
        assertEquals(newest, listed.toSet())
    }

    /** 新訊息一直來時永遠讀不完，所以最多等一分鐘，先列出讀到的。 */
    @Test
    fun `they appear after a minute although new messages keep coming`() {
        catchUp()
        answer(30)
        var uid = 900
        val seconds = secondsUntilPosted { second ->
            // 每 2 秒讀一則，一半是新的、一半是補收的
            if (second % 4 == 0) send(uid++, "新的")
            if (second % 2 == 0) answer(1)
        }
        assertTrue("$seconds 秒", seconds in 55..65)
    }

    /** 計時不能用睡著就停住的時鐘，也不能靠計時器叫醒手錶。醒來後讀完或放棄下一則時就列出。 */
    @Test
    fun `they appear soon after the watch wakes up`() {
        catchUp()
        answer(30)
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(10))
        idle()
        assertEquals("睡著時什麼都不會發生", emptyList<String>(), posted)
        val before = SystemClock.uptimeMillis()
        secondsUntilPosted { }
        assertTrue(SystemClock.uptimeMillis() - before <= 6_000)
        assertEquals((0..29).map { "補 $it" }.toSet(), listed.toSet())
        answerAll()
        assertEquals("其餘的照常補完", newest, listed.toSet())
        assertEquals(60 - LIMIT, number)
    }

    /** 每過一秒做一次 [step]，直到列出補收的。 */
    private fun secondsUntilPosted(step: (Int) -> Unit): Int {
        var seconds = 0
        while (posted.none { it.orEmpty().startsWith("補") } && seconds < 120) {
            step(seconds)
            idleFor(Duration.ofSeconds(1))
            seconds++
        }
        return seconds
    }

    // endregion
}
