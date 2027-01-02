package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ancs.LinkCheck.Step
import com.wearos.ancsbridge.ancs.LinkProbe.Result
import com.wearos.ancsbridge.diagnostics.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [isReading]：有兩則在等內容。 */
internal fun LinkCheck.nextStep(isReading: Boolean, isOpened: Boolean = false) =
    nextStep(if (isReading) setOf(1L, 2L) else emptySet(), isOpened = isOpened)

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

    /** 醒著時每分鐘看一次。服務查證完還會馬上再看一次，這裡不算。恢復與保底一律當成訂閱成功，iPhone 重列舊通知。 */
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

    /** 失敗過一次，之後收到了事件，就不是連續失敗。 */
    @Test
    fun `an event in between starts the failures over`() {
        subscribe()
        val results = ArrayDeque(listOf(Result.NO_ANSWER, Result.NO_ANSWER, Result.PASSED))
        run(30) { results.removeFirst() }
        check.onEvent(isPreExisting = true)
        run(31) { results.removeFirst() }
        assertEquals(listOf(Step.CHECK, Step.CHECK), steps.map { it.second })
    }

    /** 提示之後仍要照平常的間隔查，自己好了才收得掉提示；也不能每兩分鐘查一次。 */
    @Test
    fun `after giving up it still looks every half hour`() {
        subscribe()
        failUntilItStops()
        assertTrue(check.isFailing)
        steps.clear()
        run(300) { Result.NO_ANSWER }
        println("RESULT|提示之後 5 小時還是失敗|查證 ${steps.size} 次")
        assertTrue("$steps", steps.all { it.second == Step.CHECK })
        assertTrue("${steps.size}", steps.size in 9..20)
        run(32) { Result.PASSED }
        assertFalse(check.isFailing)
    }

    /** 失敗過一次，之後都問不出來：回到平常的間隔，不能每兩分鐘一直查下去。 */
    @Test
    fun `one failure and then not knowing`() {
        subscribe()
        val results = ArrayDeque(listOf(Result.NO_ANSWER))
        run(24 * 60) { results.removeFirstOrNull() ?: Result.UNKNOWN }
        println("RESULT|失敗一次之後都不知道，24 小時|查證 ${minutesOf(Step.CHECK).size} 次，保底 ${minutesOf(Step.RENEW)} 分")
        assertEquals(listOf(30L, 32L, 62L, 92L), minutesOf(Step.CHECK).take(4))
        assertTrue("${minutesOf(Step.CHECK).size}", minutesOf(Step.CHECK).size <= 49)
        assertEquals("保底照常", 2, minutesOf(Step.RENEW).size)
    }

    /** 送出的要求沒有結果時，系統會擋住下一筆，所以兩次失敗中間常夾著問不出來的。 */
    @Test
    fun `not knowing in between does not hide the second failure`() {
        subscribe()
        val results = ArrayDeque(listOf(Result.NO_ANSWER, Result.UNKNOWN, Result.NO_ANSWER))
        run(63) { results.removeFirst() }
        assertEquals(listOf(30L to Step.CHECK, 32L to Step.CHECK, 62L to Step.CHECK, 63L to Step.RESUBSCRIBE), steps)
    }

    /** 手錶每次只醒一下子，一次只來得及做一件事。查證不能每次都搶在保底前面。 */
    @Test
    fun `the safety net gets its turn when the watch is awake only briefly`() {
        for (result in listOf(Result.PASSED, Result.UNKNOWN, null)) {
            steps.clear()
            subscribe()
            check.onEvent(isPreExisting = false).also { awake(2) }
            check.onEvent(isPreExisting = false)
            val results = ArrayDeque(listOfNotNull(Result.NO_ANSWER.takeIf { result == null }))
            val start = elapsed
            repeat(24) { // 12 小時多
                asleep(31)
                run(1) { results.removeFirstOrNull() ?: result ?: Result.UNKNOWN }
            }
            val renewals = minutesOf(Step.RENEW).map { it - start / 60_000 }
            println("RESULT|每 32 分鐘醒 1 分鐘|${result ?: "失敗一次之後都不知道"}|保底 $renewals 分，查證 ${minutesOf(Step.CHECK).size} 次")
            assertTrue("$result $renewals", renewals.first() <= 180 + 32)
            check.onLost()
        }
    }

    /** 不知道不算失敗。 */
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

    /** 中途好了，就不能照半小時前的結果斷線重連。 */
    @Test
    fun `the third recovery needs a fresh failure`() {
        for (result in listOf(Result.PASSED, Result.UNKNOWN, Result.NO_ANSWER)) {
            subscribe()
            awake(2)
            check.onRead(isPreExisting = false) // 從頭算
            check.onEvent(isPreExisting = false)
            steps.clear()
            var failed = 0
            val isFixed = { minutesOf(Step.RECONNECT).isNotEmpty() && failed >= 2 }
            val start = elapsed / 60_000
            run(120) {
                if (isFixed()) return@run result
                if (minutesOf(Step.RECONNECT).isNotEmpty()) failed++
                Result.NO_ANSWER
            }
            val since = minutesOf(Step.RECONNECT).first()
            val checks = minutesOf(Step.CHECK).filter { it > since }.map { it - since }
            val recoveries = steps.filter { it.second != Step.CHECK }.map { it.first - start to it.second }
            println("RESULT|第二次恢復後失敗兩次，再來是 $result|之後第 $checks 分查證，恢復 $recoveries")
            assertEquals("$result", if (result == Result.NO_ANSWER) 2 else 1, minutesOf(Step.RECONNECT).size)
            assertEquals("等的時候不必每兩分鐘查，但動手前一定要查一次", 30L, checks[2])
            assertFalse(result == Result.PASSED && check.isFailing)
        }
    }

    /** 每一次都問不出來的話，之後照平常的間隔問；問到失敗才動手。 */
    @Test
    fun `not knowing before the third recovery only puts it off`() {
        subscribe()
        var checksAfter = 0
        run(200) {
            if (minutesOf(Step.RECONNECT).isNotEmpty()) checksAfter++
            if (checksAfter in 3..4) Result.UNKNOWN else Result.NO_ANSWER
        }
        val (second, third) = minutesOf(Step.RECONNECT)
        assertEquals("30 分鐘時不知道，60 分鐘時也不知道，90 分鐘時失敗", 91L, third - second)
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
        check.onUnread(1)
        run(200)
        check.onWaiting(isFirst = true)
        run(1, isReading = true)
        check.onRead(isPreExisting = false)
        check.onWaiting(isFirst = true)
        check.onUnread(2)
        run(20)
        assertTrue("$steps", minutesOf(Step.RESUBSCRIBE, Step.RECONNECT).isEmpty())
    }

    @Test
    fun `two unreadable messages in a row are stuck`() {
        subscribe()
        repeat(2) {
            check.onWaiting(isFirst = true)
            check.onUnread(it.toLong())
        }
        run(4)
        assertTrue("$steps", steps.isEmpty())
        run(1)
        assertEquals(listOf(Step.RESUBSCRIBE), steps.map { it.second })
    }

    /** 中間讀到過別則，就不是連續讀不到。 */
    @Test
    fun `reading one in between starts the unreadable ones over`() {
        subscribe()
        repeat(6) {
            check.onWaiting(isFirst = true)
            check.onUnread(it.toLong())
            run(6)
            check.onRead(isPreExisting = true)
        }
        assertTrue("$steps", minutesOf(Step.RESUBSCRIBE, Step.RECONNECT).isEmpty())
    }

    /** 事件照常送來、App 也問得到，只有內容讀不到：那些都不能讓次數歸零，否則每五分鐘就重來一次。 */
    @Test
    fun `broken reading is limited even though events and answers arrive`() {
        subscribe()
        repeat(24 * 60) {
            check.onEvent(isPreExisting = false)
            check.onWaiting(isFirst = true)
            check.onUnread(it.toLong())
            check.onChecked(Result.PASSED)
            run(1)
        }
        assertEquals(listOf(Step.RESUBSCRIBE, Step.RECONNECT, Step.RECONNECT), steps.map { it.second } - Step.CHECK)
        assertTrue(check.isFailing)
        check.onRead(isPreExisting = false)
        assertFalse("讀到新的一則就是好了", check.isFailing)
    }

    private fun failToRead() = repeat(300) {
        check.onEvent(isPreExisting = false)
        check.onWaiting(isFirst = true)
        check.onUnread(it.toLong())
        run(1)
    }

    /** 讀不到內容時不必查證，所以第三次恢復前的半小時只靠恢復自己守住。太快再連一次，小米 Watch 5 可能會卡住。 */
    @Test
    fun `broken reading also waits half an hour before the third recovery`() {
        subscribe()
        failToRead()
        val (first, second, third) = minutesOf(Step.RESUBSCRIBE, Step.RECONNECT)
        assertTrue("$steps", second - first < 10)
        assertEquals("$steps", 30, third - second)
    }

    /** 讀得到重列的，只能收掉因為讀不到而提示的。兩種都不讓次數歸零。 */
    @Test
    fun `a relisted notification that can be read only takes back the notice about reading`() {
        subscribe()
        failToRead()
        assertTrue(check.isFailing)
        subscribe()
        check.onChecked(Result.PASSED)
        assertTrue("問得到 App 不代表讀得到內容", check.isFailing)
        check.onRead(isPreExisting = true)
        assertFalse(check.isFailing)
        steps.clear()
        failToRead()
        assertEquals("次數早就用完了", 0, minutesOf(Step.RESUBSCRIBE, Step.RECONNECT).size)
        assertTrue(check.isFailing)
        check.onRead(isPreExisting = false)

        failUntilItStops()
        assertTrue(check.isFailing)
        check.onRead(isPreExisting = true)
        assertTrue("因為收不到而提示的", check.isFailing)
    }

    /** 讀不到之後又變成收不到：查證成功就收掉，但還沒有真的讀到，次數不歸零。 */
    @Test
    fun `a passed check takes back the notice about receiving even if reading broke before`() {
        subscribe()
        repeat(7) {
            check.onEvent(isPreExisting = false)
            check.onWaiting(isFirst = true)
            check.onUnread(it.toLong())
            run(1)
        }
        assertEquals(1, minutesOf(Step.RESUBSCRIBE).size)
        subscribe()
        failUntilItStops()
        assertTrue(check.isFailing)
        check.onChecked(Result.PASSED)
        assertFalse(check.isFailing)
        steps.clear()
        failUntilItStops()
        assertEquals(0, minutesOf(Step.RESUBSCRIBE, Step.RECONNECT).size)
    }

    private operator fun List<Step>.minus(other: Step) = filter { it != other }
}
