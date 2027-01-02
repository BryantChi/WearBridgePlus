package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ancs.LinkCheck.Step
import com.wearos.ancsbridge.ancs.LinkProbe.Result
import com.wearos.ancsbridge.diagnostics.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 何時查證。時間由測試控制；手錶睡著時只有 elapsed 前進。 */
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

    private val checks get() = steps.map { it.first }

    /** 服務的做法：醒著時每分鐘看一次。 */
    private fun run(minutes: Int, isReading: Boolean = false, result: () -> Result = { Result.PASSED }) {
        repeat(minutes) {
            awake(1)
            val step = check.nextStep(isReading) ?: return@repeat
            steps += elapsed / 60_000 to step
            check.onChecked(result())
        }
    }

    private fun subscribe() {
        check.onLost()
        check.onSubscribed()
        check.onEvent()
    }

    // --- 查證 ---

    @Test
    fun `half an hour without an event leads to a check`() {
        subscribe()
        run(95)
        assertEquals(listOf(30L, 60L, 90L), checks)
    }

    /** 平常有通知時完全不查。 */
    @Test
    fun `any event starts the half hour over`() {
        subscribe()
        repeat(20) {
            run(29)
            check.onEvent()
        }
        assertTrue("$steps", steps.isEmpty())
    }

    /** 整晚沒有通知：查證的次數。 */
    @Test
    fun `a quiet night`() {
        subscribe()
        run(8 * 60)
        println("RESULT|整晚醒著、沒有通知，8 小時|查證 ${checks.size} 次")
        assertEquals(16, checks.size)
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
        awake(4)
        asleep(300)
        assertNull(check.nextStep(isReading = true, isOpened = true))
        check.onLost()
        assertNull(check.nextStep(isReading = false, isOpened = true))
    }

    /** 不知道不算失敗，也不能讓兩次失敗變成不連續而永遠湊不滿。 */
    @Test
    fun `not knowing is no failure`() {
        subscribe()
        run(170) { Result.UNKNOWN }
        assertEquals(listOf(30L, 60L, 90L, 120L, 150L), steps.map { it.first })
    }

    /** 一次失敗可能只是訊號差；隔兩分鐘再確認。 */
    @Test
    fun `a failure is checked again two minutes later`() {
        subscribe()
        run(70) { Result.NO_ANSWER }
        assertEquals(listOf(30L, 32L, 62L), steps.map { it.first })
    }
}
