package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ancs.LinkProbe.Result
import com.wearos.ancsbridge.ble.SubscriptionReader.State
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 查證的結果。最重要的是不能把「問不到」當成「收不到」。 */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkProbeTest {

    private enum class Reply { NAME, NONE, REJECTED, BUSY, LOST }

    private val replies = mutableMapOf<String, Reply>()
    private val asked = mutableListOf<String>()
    private var subscribed = State.ON
    private lateinit var scope: TestScope
    private val requester: AncsRequester = AncsRequester(responseTimeoutMs = 5_000) { command -> answer(command) }
    private val probe = LinkProbe({ subscribed }, requester)

    private fun answer(command: ByteArray): Boolean {
        val app = String(command, 1, command.size - 1).substringBefore('\u0000')
        asked += app
        val reply = replies[app] ?: Reply.NAME
        if (reply == Reply.BUSY) return false
        scope.launch {
            delay(50)
            when (reply) {
                Reply.NAME -> requester.onDataSource(
                    byteArrayOf(1) + app.toByteArray() + byteArrayOf(0, 0, 1, 0) + "名".toByteArray().copyOf(1)
                )
                Reply.REJECTED -> requester.onRequestRejected()
                Reply.LOST -> requester.onLinkLost()
                else -> Unit
            }
        }
        return true
    }

    private fun test(vararg known: String, block: suspend TestScope.() -> Unit) = runTest {
        scope = this
        known.forEach { requester.fetchAppName(it) }
        asked.clear()
        block()
    }

    @Test
    fun `an answer and an open subscription pass`() = test("a", "b") {
        assertEquals(Result.PASSED, probe.check())
        assertEquals("一個回答就夠了，而且不能用記住的名稱", 1, asked.size)
    }

    @Test
    fun `two known apps without an answer are a failure`() = test("a", "b") {
        replies["a"] = Reply.NONE
        replies["b"] = Reply.NONE
        val before = currentTime
        assertEquals(Result.NO_ANSWER, probe.check())
        assertEquals(10_000, currentTime - before)
    }

    /** 例如剛在 iPhone 上刪除的 App。下一次先問有回答的那個，不必再等。 */
    @Test
    fun `one silent app is no failure`() = test("a", "b") {
        replies["b"] = Reply.NONE
        assertEquals(Result.PASSED, probe.check())
        asked.clear()
        assertEquals(Result.PASSED, probe.check())
        assertEquals(listOf("a"), asked)
    }

    @Test
    fun `too few apps to ask means not knowing`() = test("a") {
        replies["a"] = Reply.NONE
        assertEquals(Result.UNKNOWN, probe.check())
    }

    @Test
    fun `no app to ask means not knowing`() = test {
        assertEquals(Result.UNKNOWN, probe.check())
    }

    /** 忙碌、iPhone 回錯誤、中途斷線都不是收不到。 */
    @Test
    fun `a busy link or a refusal means not knowing`() = test("a", "b", "c") {
        listOf(Reply.BUSY, Reply.REJECTED, Reply.LOST).forEach { reply ->
            listOf("a", "b", "c").forEach { replies[it] = reply }
            assertEquals("$reply", Result.UNKNOWN, probe.check())
        }
    }

    @Test
    fun `a subscription that was open and is now closed is a failure`() = test("a", "b") {
        probe.check()
        subscribed = State.OFF
        assertEquals(Result.NOT_SUBSCRIBED, probe.check())
    }

    /** 讀不回訂閱狀態時仍要問 App，否則 iPhone 完全不回答會查不出來。 */
    @Test
    fun `the apps are asked even when the subscription cannot be read`() = test("a", "b") {
        probe.check()
        asked.clear()
        subscribed = State.UNKNOWN
        assertEquals("有回答", Result.UNKNOWN, probe.check())
        assertEquals(1, asked.size)
        replies["a"] = Reply.NONE
        replies["b"] = Reply.NONE
        assertEquals("兩個都沒有回答", Result.NO_ANSWER, probe.check())
    }

    /** 沒有一次讀到「開啟」的話，可能是這支 iPhone 本來就不照實回答，不能每晚都判定失效。 */
    @Test
    fun `a subscription never seen open proves nothing`() = test("a", "b") {
        listOf(State.OFF, State.UNKNOWN).forEach {
            subscribed = it
            assertEquals("$it", Result.UNKNOWN, probe.check())
        }
    }

    /** 只讀 App 名稱的查證，要排在正在讀的通知後面，不能把它擠掉。 */
    @Test
    fun `the check waits for the message being read`() = test("a", "b") {
        replies["slow"] = Reply.NONE
        val message = async { requester.ask("slow") }
        runCurrent()
        val before = currentTime
        assertEquals(Result.PASSED, probe.check())
        assertTrue(currentTime - before >= 5_000)
        message.await()
    }
}
