package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ancs.LinkCheck.Step
import com.wearos.ancsbridge.ancs.LinkProbe.Result
import com.wearos.ancsbridge.diagnostics.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 何時查證、何時恢復、何時告訴使用者。時間由測試控制；手錶睡著時只有 elapsed 前進。 */
class LinkCheckTest {

    private var elapsed = 0L
    private var uptime = 0L
    private val check = LinkCheck { Moment(elapsed, elapsed, uptime) }
    private val steps = mutableListOf<Pair<Long, Step>>()

    private fun awake(minutes: Int) {
        elapsed += minutes * 60_000L
        uptime += minutes * 60_000L
    }

    private fun asleep(minutes: Int) {
        elapsed += minutes * 60_000L
    }

    private fun minutesOf(vararg wanted: Step) = steps.filter { it.second in wanted }.map { it.first }

    /** 服務的做法：醒著時每分鐘看一次。恢復與保底一律當成訂閱成功，iPhone 重列舊通知。 */
    private fun run(minutes: Int, isReading: Boolean = false, result: () -> Result = { Result.PASSED }) {
        repeat(minutes) {
            awake(1)
            val step = check.nextStep(isReading) ?: return@repeat
            steps += elapsed / 60_000 to step
            if (step == Step.CHECK) check.onChecked(result()) else subscribe()
        }
    }

    private fun subscribe() {
        check.onLost()
        check.onSubscribed()
        check.onEvent(isPreExisting = true)
    }

    private fun failUntilItStops() = run(300) { Result.NO_ANSWER }

    // --- 查證 ---

    @Test
    fun `half an hour without an event leads to a check`() {
        subscribe()
        run(95)
        assertEquals(listOf(30L, 60L, 90L), minutesOf(Step.CHECK))
        assertFalse(check.isFailing)
    }

    /** 平常有通知時完全不查。 */
    @Test
    fun `any event starts the half hour over`() {
        subscribe()
        repeat(20) {
            run(29)
            check.onEvent(isPreExisting = it % 2 == 0)
        }
        assertTrue("$steps", steps.isEmpty())
    }

    /** 整晚沒有通知：查證與重新訂閱的次數，而且不能說收不到。 */
    @Test
    fun `a quiet night`() {
        subscribe()
        run(8 * 60)
        println("RESULT|整晚醒著、沒有通知，8 小時|查證 ${minutesOf(Step.CHECK).size} 次，重新訂閱 ${minutesOf(Step.RENEW)} 分")
        assertEquals(16, minutesOf(Step.CHECK).size + minutesOf(Step.RENEW).size)
        assertEquals("三小時一次，下一次要再六小時", 1, minutesOf(Step.RENEW).size)
        assertTrue(minutesOf(Step.RESUBSCRIBE, Step.RECONNECT).isEmpty())
        assertFalse(check.isFailing)
    }

    /** 睡著的時間也算，但醒來只做一次，不會把睡著時錯過的補上。 */
    @Test
    fun `a night asleep does not add up`() {
        subscribe()
        asleep(150)
        run(10)
        assertEquals(1, steps.size)
    }

    @Test
    fun `opening the app checks at once but not every time`() {
        subscribe()
        awake(2)
        assertNull("剛連上", check.nextStep(isReading = false, isOpened = true))
        awake(3)
        assertEquals(Step.CHECK, check.nextStep(isReading = false, isOpened = true))
        check.onChecked(Result.PASSED)
        awake(4)
        assertNull(check.nextStep(isReading = false, isOpened = true))
        awake(1)
        assertEquals(Step.CHECK, check.nextStep(isReading = false, isOpened = true))
    }

    @Test
    fun `nothing is asked while messages are being read or the iPhone is gone`() {
        subscribe()
        check.onWaiting(isFirst = true)
        awake(4)
        asleep(300)
        assertNull(check.nextStep(isReading = true, isOpened = true))
        check.onLost()
        assertNull(check.nextStep(isReading = false, isOpened = true))
    }

    // --- 恢復 ---

    /** 一次失敗可能只是訊號差；隔兩分鐘再確認。 */
    @Test
    fun `one failure is not enough and the second comes two minutes later`() {
        subscribe()
        val results = ArrayDeque(listOf(Result.NO_ANSWER, Result.PASSED))
        run(40) { results.removeFirst() }
        assertEquals(listOf(30L to Step.CHECK, 32L to Step.CHECK), steps)

        steps.clear()
        run(40) { Result.NO_ANSWER }
        assertEquals(listOf(62L to Step.CHECK, 64L to Step.CHECK, 65L to Step.RESUBSCRIBE), steps.take(3))
    }

    /** 不知道不算失敗，也不能讓兩次失敗變成不連續而永遠湊不滿。 */
    @Test
    fun `not knowing is no failure`() {
        subscribe()
        run(170) { Result.UNKNOWN }
        assertEquals(listOf(30L, 60L, 90L, 120L, 150L), steps.map { it.first })
        assertTrue(steps.all { it.second == Step.CHECK })
        assertFalse(check.isFailing)
    }

    /** 每次訂閱都成功、查證都失敗：先在同一條連線上試，再斷線兩次，然後停下來告訴使用者。 */
    @Test
    fun `recovering stops after three times`() {
        subscribe()
        run(24 * 60) { Result.NO_ANSWER }
        println("RESULT|查證一直失敗|恢復的時間（分） ${steps.filter { it.second != Step.CHECK }}")
        assertEquals(listOf(Step.RESUBSCRIBE, Step.RECONNECT, Step.RECONNECT), steps.map { it.second } - Step.CHECK)
        assertTrue(minutesOf(Step.RENEW).isEmpty())
        assertTrue(check.isFailing)
    }

    @Test
    fun `the user is told only after everything was tried`() {
        subscribe()
        run(60) { Result.NO_ANSWER }
        assertEquals(1, minutesOf(Step.RECONNECT).size)
        assertFalse(check.isFailing)
        run(24 * 60) { Result.NO_ANSWER }
        assertTrue(check.isFailing)
        subscribe()
        assertTrue("重新連上不代表好了", check.isFailing)
        run(1)
        assertFalse("問得到就是好了，不必等半小時", check.isFailing)
    }

    /** 不穩定的連線：自然斷線重連不能讓次數歸零。 */
    @Test
    fun `an unstable link does not start the count over`() {
        subscribe()
        repeat(24 * 4) {
            run(15) { Result.NO_ANSWER }
            subscribe()
        }
        run(24 * 60) { Result.NO_ANSWER }
        assertEquals(3, minutesOf(Step.RESUBSCRIBE, Step.RECONNECT).size)
    }

    @Test
    fun `a passed check or a new notification starts the count over`() {
        listOf<() -> Unit>({ check.onChecked(Result.PASSED) }, { check.onEvent(isPreExisting = false) }).forEach { recover ->
            subscribe()
            failUntilItStops()
            assertTrue(check.isFailing)
            recover()
            assertFalse(check.isFailing)
            steps.clear()
            failUntilItStops()
            assertEquals(3, minutesOf(Step.RESUBSCRIBE, Step.RECONNECT).size)
        }
    }

    /** 重新訂閱後 iPhone 一定會重列，有時還沒標成舊的。把它當成恢復的話，會無限重來。 */
    @Test
    fun `relisted notifications do not start the count over`() {
        subscribe()
        failUntilItStops()
        subscribe()
        check.onEvent(isPreExisting = false)
        assertTrue(check.isFailing)
        awake(2)
        check.onEvent(isPreExisting = true)
        assertTrue(check.isFailing)
    }

    // --- 保底 ---

    @Test
    fun `the safety net runs after three hours and then six and then no more`() {
        subscribe()
        run(48 * 60)
        val times = minutesOf(Step.RENEW)
        println("RESULT|48 小時沒有新通知|保底的時間（分） $times")
        assertEquals(2, times.size)
        assertTrue("$times", times[0] in 180L..182L && times[1] - times[0] in 360L..362L)
    }

    @Test
    fun `only a new notification rearms the safety net`() {
        subscribe()
        run(24 * 60)
        steps.clear()
        subscribe()
        run(12 * 60)
        assertTrue(minutesOf(Step.RENEW).isEmpty())
        check.onEvent(isPreExisting = false)
        run(4 * 60)
        assertEquals(1, minutesOf(Step.RENEW).size)
    }

    /** 查不出結果時，只有保底能恢復。 */
    @Test
    fun `the safety net also runs when nothing can be found out`() {
        subscribe()
        run(4 * 60) { Result.UNKNOWN }
        assertEquals(1, minutesOf(Step.RENEW).size)
    }

    // --- 讀取卡住 ---

    @Test
    fun `reading that gets nowhere for five minutes awake leads to a recovery`() {
        subscribe()
        check.onWaiting(isFirst = true)
        asleep(300)
        run(4, isReading = true)
        assertTrue("睡著的時間不算", steps.isEmpty())
        run(1, isReading = true)
        assertEquals(listOf(Step.RESUBSCRIBE), steps.map { it.second })
    }

    /** 一直有新的排進來，前面的卻沒有讀完：不能每來一則就重新計時。 */
    @Test
    fun `more messages arriving do not hide that reading is stuck`() {
        subscribe()
        check.onWaiting(isFirst = true)
        repeat(5) {
            run(1, isReading = true)
            check.onWaiting(isFirst = false)
        }
        assertEquals(listOf(Step.RESUBSCRIBE), steps.map { it.second })
    }

    /** 大量補收很久才讀完，但一直有進展。 */
    @Test
    fun `slow progress is not stuck`() {
        subscribe()
        check.onWaiting(isFirst = true)
        repeat(20) {
            run(4, isReading = true)
            check.onRead(isPreExisting = true)
            check.onWaiting(isFirst = false)
        }
        assertTrue("$steps", steps.isEmpty())
    }

    /** 一則讀不到、其他照常：不恢復。很久以後又來一則，也不能拿之前的時間來算。 */
    @Test
    fun `a single unreadable message is not stuck`() {
        subscribe()
        check.onWaiting(isFirst = true)
        check.onUnread()
        run(200)
        check.onWaiting(isFirst = true)
        run(1, isReading = true)
        check.onRead(isPreExisting = false)
        check.onWaiting(isFirst = true)
        check.onUnread()
        run(20)
        assertTrue("$steps", minutesOf(Step.RESUBSCRIBE, Step.RECONNECT).isEmpty())
    }

    @Test
    fun `two unreadable messages in a row are stuck`() {
        subscribe()
        repeat(2) {
            check.onWaiting(isFirst = true)
            check.onUnread()
        }
        run(4)
        assertTrue("$steps", steps.isEmpty())
        run(1)
        assertEquals(listOf(Step.RESUBSCRIBE), steps.map { it.second })
    }

    /** 事件照常送來、App 也問得到，只有內容讀不到：那些都不能讓次數歸零，否則每五分鐘就重來一次。 */
    @Test
    fun `broken reading is limited even though events and answers arrive`() {
        subscribe()
        repeat(24 * 60) {
            check.onEvent(isPreExisting = false)
            check.onWaiting(isFirst = true)
            check.onUnread()
            check.onChecked(Result.PASSED)
            run(1)
        }
        assertEquals(listOf(Step.RESUBSCRIBE, Step.RECONNECT, Step.RECONNECT), steps.map { it.second } - Step.CHECK)
        assertTrue(check.isFailing)
        check.onRead(isPreExisting = false)
        assertFalse("讀到新的一則就是好了", check.isFailing)
    }

    private operator fun List<Step>.minus(other: Step) = filter { it != other }
}
