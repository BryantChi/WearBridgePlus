package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.model.AncsEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AncsRequesterTest {

    private val written = mutableListOf<ByteArray>()
    private var writeSucceeds = true
    private val requester = AncsRequester(responseTimeoutMs = 5_000) { data ->
        written += data
        writeSucceeds
    }

    private fun event(uid: Long) = AncsEvent(
        eventId = 0, eventFlags = 0, categoryId = 4, categoryCount = 1, notificationUid = uid
    )

    /** 依 ANCS 規格手工排出 GetNotificationAttributes 的回應。 */
    private fun response(uid: Int, title: String): ByteArray {
        fun attr(id: Int, value: String): ByteArray {
            val b = value.toByteArray(Charsets.UTF_8)
            return byteArrayOf(id.toByte(), b.size.toByte(), 0) + b
        }
        return byteArrayOf(0, uid.toByte(), 0, 0, 0) +
            attr(0, "jp.naver.line") + attr(1, title) + attr(2, "") + attr(3, "嗨") + attr(5, "20261228T120000")
    }

    private fun appResponse(appId: String, name: String): ByteArray {
        val b = name.toByteArray(Charsets.UTF_8)
        return byteArrayOf(1) + appId.toByteArray() + byteArrayOf(0) + byteArrayOf(0, b.size.toByte(), 0) + b
    }

    @Test
    fun `a slow response is still delivered to its own request`() = runTest {
        val first = async { requester.fetchNotification(event(1)) }
        val second = async { requester.fetchNotification(event(2)) }
        runCurrent()

        // 上游固定等 500 ms 就送下一筆；回應比較慢時，兩則通知會互相污染
        advanceTimeBy(2_000)
        assertEquals("第二筆必須等第一筆結束才送出", 1, written.size)

        requester.onDataSource(response(1, "小明"))
        runCurrent()
        assertEquals(2, written.size)
        requester.onDataSource(response(2, "小華"))

        assertEquals("小明", first.await()?.title)
        assertEquals("小華", second.await()?.title)
    }

    @Test
    fun `the next request goes out as soon as the response completes`() = runTest {
        val first = async { requester.fetchNotification(event(1)) }
        val second = async { requester.fetchNotification(event(2)) }
        runCurrent()
        requester.onDataSource(response(1, "小明"))
        runCurrent()
        requester.onDataSource(response(2, "小華"))
        first.await()
        second.await()

        assertEquals("不應該有固定的等待時間", 0L, currentTime)
    }

    @Test
    fun `a missing response times out and does not block later requests`() = runTest {
        val first = async { requester.fetchNotification(event(1)) }
        val second = async { requester.fetchNotification(event(2)) }
        advanceTimeBy(5_001)
        assertEquals(2, written.size)

        requester.onDataSource(response(2, "小華"))

        assertNull(first.await())
        assertEquals("小華", second.await()?.title)
    }

    @Test
    fun `an error reply from the iPhone ends the request immediately`() = runTest {
        // 通知在讀取前就被滑掉：iPhone 回 0xA2，而且不會再送任何 Data Source 資料
        val first = async { requester.fetchNotification(event(1)) }
        runCurrent()
        requester.onRequestRejected()

        assertNull(first.await())
        assertEquals(0L, currentTime)
    }

    @Test
    fun `a rejected write returns null without waiting`() = runTest {
        writeSucceeds = false
        assertNull(requester.fetchNotification(event(1)))
        assertEquals(0L, currentTime)
    }

    @Test
    fun `losing the link ends the pending request`() = runTest {
        val first = async { requester.fetchNotification(event(1)) }
        runCurrent()
        requester.onLinkLost()

        assertNull(first.await())
        assertEquals(0L, currentTime)
    }

    @Test
    fun `app name is fetched once and then served from the cache`() = runTest {
        val name = async { requester.fetchAppName("jp.naver.line") }
        runCurrent()
        assertEquals(1, written.single()[0].toInt())
        requester.onDataSource(appResponse("jp.naver.line", "LINE"))

        assertEquals("LINE", name.await())
        assertEquals("LINE", requester.fetchAppName("jp.naver.line"))
        assertEquals(1, written.size)
    }

    @Test
    fun `app name split at every byte is reassembled`() = runTest {
        val full = appResponse("com.apple.mobilecal", "行事曆")
        for (cut in 1 until full.size) {
            val fresh = AncsRequester(responseTimeoutMs = 5_000) { true }
            val name = async { fresh.fetchAppName("com.apple.mobilecal") }
            runCurrent()
            fresh.onDataSource(full.copyOfRange(0, cut))
            fresh.onDataSource(full.copyOfRange(cut, full.size))
            assertEquals("cut at $cut", "行事曆", name.await())
        }
    }

    @Test
    fun `an app name that could not be fetched is asked again next time`() = runTest {
        assertNull(async { requester.fetchAppName("jp.naver.line") }.await())

        val retry = async { requester.fetchAppName("jp.naver.line") }
        runCurrent()
        requester.onDataSource(appResponse("jp.naver.line", "LINE"))
        assertEquals("LINE", retry.await())
    }

    @Test
    fun `asking goes to the iPhone even when the name is known`() = runTest {
        val first = async { requester.fetchAppName("jp.naver.line") }
        runCurrent()
        requester.onDataSource(appResponse("jp.naver.line", "LINE"))
        assertEquals("LINE", first.await())
        assertEquals("LINE", requester.fetchAppName("jp.naver.line"))
        assertEquals("平常用記住的", 1, written.size)

        val asked = async { requester.ask("jp.naver.line") }
        runCurrent()
        assertEquals(2, written.size)
        requester.onDataSource(appResponse("jp.naver.line", "LINE"))
        assertEquals(AncsRequester.Answer.ANSWERED, asked.await())
    }

    /** 沒回答過的不能列入，否則查證時會把它當成「以前會回答」。 */
    @Test
    fun `only apps that answered are remembered, latest first`() = runTest {
        listOf("a" to true, "b" to false, "c" to true).forEach { (app, answers) ->
            val asked = async { requester.ask(app) }
            runCurrent()
            if (answers) requester.onDataSource(appResponse(app, app)) else advanceTimeBy(5_001)
            asked.await()
        }
        assertEquals(listOf("c", "a"), requester.answeredApps)
        requester.onLinkLost()
        assertEquals("重新連線後仍然可以問", listOf("c", "a"), requester.answeredApps)
    }
}
