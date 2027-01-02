package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ancs.LinkCheck.Step
import com.wearos.ancsbridge.ancs.LinkProbe.Result
import com.wearos.ancsbridge.diagnostics.Moment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 照 2027-01-02 的時間線跑一次：00:02 連上，之後一個事件都沒有，到 14:26 使用者自己處理才恢復。
 * 864 分裡手錶只醒 87 分。每次醒多久沒有記錄，所以短的、長的都算。
 */
class SilentNightTest {

    private enum class Cause(val result: Result, val fixedBy: Set<Step>) {
        /** 藍牙系統清掉了登記：iPhone 照常送、照常回答，App 什麼都收不到。 */
        REGISTRATION_LOST(Result.NO_ANSWER, setOf(Step.RENEW, Step.RESUBSCRIBE, Step.RECONNECT)),
        ANSWERS_BUT_DOES_NOT_PUSH(Result.PASSED, setOf(Step.RENEW)),
        NO_ANSWER_UNTIL_SUBSCRIBED_AGAIN(Result.NO_ANSWER, setOf(Step.RENEW, Step.RESUBSCRIBE, Step.RECONNECT)),
        NO_ANSWER_UNTIL_RECONNECTED(Result.NO_ANSWER, setOf(Step.RECONNECT)),
        NO_ANSWER_AT_ALL(Result.NO_ANSWER, emptySet());

        fun answer(hasApps: Boolean) = if (hasApps || result == Result.PASSED) result else Result.UNKNOWN
    }

    /** [nap] 一覺睡多久（分）。睡著時什麼都不做，所以最多可能晚這麼久。 */
    private class Night(val recoveredAt: Int?, val toldAt: Int?, val steps: List<Step>, val nap: Int)

    private fun night(cause: Cause, hasApps: Boolean, awakeSeconds: Int): Night {
        val nap = awakeSeconds * (864 - 87) / 87 / 60
        var elapsed = 0L
        var uptime = 0L
        val check = LinkCheck { Moment(elapsed, elapsed, uptime) }
        val steps = mutableListOf<Step>()
        var toldAt: Int? = null
        var untilLook = 60
        var untilSleep = awakeSeconds
        check.onSubscribed()
        while (elapsed < 864 * 60_000L) {
            if (untilSleep-- == 0) {
                elapsed += awakeSeconds * 1_000L * (864 - 87) / 87
                untilSleep = awakeSeconds
            }
            elapsed += 1_000
            uptime += 1_000
            if (--untilLook > 0) continue
            untilLook = 60
            do {
                val step = check.nextStep(isReading = false)
                if (check.isFailing && toldAt == null) toldAt = (elapsed / 60_000).toInt()
                steps += step ?: break
                when (step) {
                    Step.CHECK -> check.onChecked(cause.answer(hasApps))
                    in cause.fixedBy -> return Night((elapsed / 60_000).toInt(), toldAt, steps, nap)
                    else -> check.onSubscribed()
                }
            } while (step == Step.CHECK) // 查證完馬上決定下一步
        }
        return Night(null, toldAt, steps, nap)
    }

    private fun clock(minutes: Int?) = minutes?.let { "%02d:%02d".format((it + 2) / 60, (it + 2) % 60) } ?: "沒有"

    private fun nights(cause: Cause, hasApps: Boolean) = listOf(3, 10, 30, 90, 300, 900).map { awakeSeconds ->
        night(cause, hasApps, awakeSeconds).also {
            println(
                "RESULT|$cause|${if (hasApps) "有兩個以上的 App 可問" else "沒有 App 可問"}|每次醒 $awakeSeconds 秒" +
                    "|恢復 ${clock(it.recoveredAt)}|少收 ${it.recoveredAt ?: 864} 分|提示 ${clock(it.toldAt)}" +
                    "|查證 ${it.steps.count { step -> step == Step.CHECK }} 次，其他 ${it.steps - Step.CHECK}"
            )
        }
    }

    private operator fun List<Step>.minus(other: Step) = filter { it != other }

    @Test
    fun `a lost registration is found within the first hours`() {
        listOf(Cause.REGISTRATION_LOST, Cause.NO_ANSWER_UNTIL_SUBSCRIBED_AGAIN).forEach { cause ->
            nights(cause, hasApps = true).forEach { assertTrue("${it.recoveredAt}", it.recoveredAt!! <= 90 + it.nap) }
        }
    }

    /** 查證問不出來或查不到問題，只剩三小時的保底。 */
    @Test
    fun `the safety net is the only way back when the check finds nothing`() {
        val all = nights(Cause.ANSWERS_BUT_DOES_NOT_PUSH, hasApps = true) +
            nights(Cause.REGISTRATION_LOST, hasApps = false) +
            nights(Cause.NO_ANSWER_UNTIL_SUBSCRIBED_AGAIN, hasApps = false)
        all.forEach {
            assertTrue("${it.recoveredAt}", it.recoveredAt!! in 180..200 + it.nap)
            assertNull("還在查的時候不能說收不到", it.toldAt)
        }
    }

    @Test
    fun `a link that only a reconnection brings back`() {
        nights(Cause.NO_ANSWER_UNTIL_RECONNECTED, hasApps = true).forEach { assertTrue(it.recoveredAt!! <= 90 + it.nap) }
    }

    /** 手錶自己救不回來時，要說出來，而且不能一直重連。 */
    @Test
    fun `the user is told when nothing helps`() {
        nights(Cause.NO_ANSWER_AT_ALL, hasApps = true).forEach {
            assertTrue("${it.toldAt}", it.toldAt!! <= 150 + 2 * it.nap)
            assertEquals(listOf(Step.RESUBSCRIBE, Step.RECONNECT, Step.RECONNECT), it.steps - Step.CHECK)
        }
    }

    /** 已知的限制：問不出結果，保底也沒有用，就不會提示。 */
    @Test
    fun `nobody is told when nothing can be asked`() {
        nights(Cause.NO_ANSWER_AT_ALL, hasApps = false).forEach {
            assertNull(it.recoveredAt)
            assertNull(it.toldAt)
        }
    }
}
