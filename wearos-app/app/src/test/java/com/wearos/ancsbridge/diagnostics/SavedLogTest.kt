package com.wearos.ancsbridge.diagnostics

import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.ADVERTISE_FAILED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.CONNECTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.CONNECT_FAILED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.DISCONNECTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.NOTIFICATION_SHOWN
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.REACHED_OUT
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.SERVICE_STARTED
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** App 更新或手錶重新開機後，連線紀錄還要在，否則查不出離開範圍後為什麼沒有連回來。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SavedLogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var file: File
    private val background = TestScope(StandardTestDispatcher())
    private var now = Moment(1_800_000_000_000, 5_000_000, 4_000_000)
    private var writes = 0

    @Before
    fun chooseFile() {
        file = File(folder.root, "log")
    }

    private fun store(write: (File, String) -> Unit = ::writeWhole) = DiagnosticsStore(file, background) { target, text ->
        writes++
        write(target, text)
    }

    /** 每次都像新的程序：只看得到檔案裡的東西。 */
    private fun open(capacity: Int = 100, store: DiagnosticsStore = store()) = Diagnostics(capacity, store) { now }

    private fun later(ms: Long) {
        now = Moment(now.time + ms, now.elapsed + ms, now.uptime + ms)
        background.advanceTimeBy(ms)
        background.runCurrent()
    }

    private fun Diagnostics.events() = state.value.log.map { it.event }

    @Test
    fun `the log survives a new process`() {
        open().apply {
            serviceStarted(90)
            record(DISCONNECTED)
            record(CONNECT_FAILED, 133)
        }
        later(10_000)
        val log = open().state.value.log
        assertEquals(listOf(CONNECT_FAILED to 133, DISCONNECTED to null, SERVICE_STARTED to null), log.map { it.event to it.code })
        assertEquals(Moment(1_800_000_000_000, 5_000_000, 4_000_000), log.first().at)
    }

    /** 已執行多久、電量與通知計數說的都是「這次啟動」，舊紀錄不能混進來。 */
    @Test
    fun `duration battery and counts start over`() {
        open().apply {
            serviceStarted(90)
            record(NOTIFICATION_SHOWN)
            record(DISCONNECTED)
        }
        later(3_600_000)
        val next = open()
        assertNull("nothing is running yet", next.state.value.startedAt)
        assertEquals(0, next.state.value.count(DISCONNECTED))
        next.serviceStarted(50)
        val state = next.state.value
        assertEquals(now, state.startedAt)
        assertEquals(50, state.batteryAtStart)
        assertEquals(0, state.count(NOTIFICATION_SHOWN))
        assertEquals(1, state.count(SERVICE_STARTED))
        assertEquals(listOf(SERVICE_STARTED, DISCONNECTED, SERVICE_STARTED), next.events())
    }

    @Test
    fun `only the newest entries are kept but always the current start`() {
        val diagnostics = open(capacity = 6)
        diagnostics.serviceStarted(null)
        repeat(20) {
            later(1_000)
            diagnostics.record(CONNECTED)
            diagnostics.record(DISCONNECTED)
        }
        later(10_000)
        val log = open(capacity = 6).state.value.log
        assertEquals(6, log.size)
        assertEquals(DISCONNECTED, log.first().event)
        assertEquals(SERVICE_STARTED, log.last().event)
        assertTrue("the start is saved", file.readText().lines().size < 10)
    }

    /** 兩次啟動之間的事不能合併，否則看不出服務中途被結束過。 */
    @Test
    fun `repeats are not merged across two starts`() {
        open().apply {
            serviceStarted(null)
            record(ADVERTISE_FAILED)
        }
        later(10_000)
        val next = open()
        next.serviceStarted(null)
        next.record(ADVERTISE_FAILED)
        assertEquals(listOf(ADVERTISE_FAILED, SERVICE_STARTED, ADVERTISE_FAILED, SERVICE_STARTED), next.events())
    }

    private fun savedText(): String {
        open().apply {
            serviceStarted(null, StartMarks(bootCount = 7, updatedAt = 1_700_000_000_000))
            record(DISCONNECTED)
            record(REACHED_OUT, 211)
            record(CONNECT_FAILED)
        }
        later(10_000)
        return file.readText()
    }

    /** 在任何一個位元組截斷，都不能閃退，也不能把截到一半的數字當成真的。 */
    @Test
    fun `a file cut off anywhere gives only whole entries`() {
        val text = savedText()
        val whole = open().state.value.log
        assertEquals(4, whole.size)
        text.indices.forEach { end ->
            file.writeText(text.take(end))
            val log = open().state.value.log
            assertEquals("cut at $end", whole.take(log.size), log)
        }
    }

    @Test
    fun `garbage is ignored and does not stop new records`() {
        listOf(byteArrayOf(), byteArrayOf(0, -1, -128, 10, 32), ByteArray(5_000) { (it * 31).toByte() }, "1 a b c\n\n;;;\n1".toByteArray())
            .forEach { garbage ->
                file.writeBytes(garbage)
                val diagnostics = open()
                assertEquals(emptyList<DiagnosticEvent>(), diagnostics.events())
                diagnostics.serviceStarted(null)
                later(10_000)
                assertEquals(listOf(SERVICE_STARTED), open().events())
            }
    }

    /** 較新的版本可能多了事件；換回舊版時略過那一筆就好。 */
    @Test
    fun `an unknown event is skipped and the rest is kept`() {
        val lines = savedText().lines()
        val unknown = lines[2].replaceFirst(Regex("^\\d+"), "987")
        file.writeText((lines.take(2) + unknown + lines.drop(3)).joinToString("\n"))
        assertEquals(listOf(CONNECT_FAILED, DISCONNECTED, SERVICE_STARTED), open().events())
    }

    @Test
    fun `a file in another format is not guessed at`() {
        file.writeText(savedText().replaceFirst("1 ", "2 "))
        assertEquals(emptyList<DiagnosticEvent>(), open().events())
    }

    @Test
    fun `a failing write neither crashes nor stops later ones`() {
        var isFull = true
        val store = store { target, text -> if (isFull) throw IOException("disk full") else writeWhole(target, text) }
        val diagnostics = open(store = store)
        diagnostics.serviceStarted(null)
        later(10_000)
        assertFalse(file.exists())
        assertEquals(listOf(SERVICE_STARTED), diagnostics.events())
        isFull = false
        diagnostics.record(DISCONNECTED)
        later(10_000)
        assertEquals(listOf(DISCONNECTED, SERVICE_STARTED), open().events())
    }

    @Test
    fun `an unreadable file does not crash`() {
        file.mkdirs()
        val diagnostics = open()
        diagnostics.serviceStarted(null)
        later(10_000)
        assertEquals(listOf(SERVICE_STARTED), diagnostics.events())
    }

    @Test
    fun `clearing removes the file and what was still waiting to be written`() {
        val diagnostics = open()
        diagnostics.serviceStarted(null)
        later(10_000)
        diagnostics.record(CONNECTED)
        background.runCurrent() // 寫入一次後會休息一下，接下來的這筆還在排隊
        diagnostics.record(CONNECT_FAILED, 133)
        diagnostics.clear()
        assertEquals(emptyList<DiagnosticEvent>(), diagnostics.events())
        background.runCurrent()
        assertFalse("the file is removed at once", file.exists())
        later(60_000)
        assertFalse(file.exists())
    }

    /** 清除時會先中斷連線，那筆「中斷連線」在清除之後才記下。它可以留，舊的不能跟著回來。 */
    @Test
    fun `after clearing only new events are saved`() {
        val diagnostics = open()
        diagnostics.serviceStarted(null)
        diagnostics.record(CONNECTED)
        diagnostics.clear()
        diagnostics.record(DISCONNECTED)
        later(10_000)
        assertEquals(listOf(DISCONNECTED), open().events())
        assertTrue("still running", diagnostics.state.value.startedAt != null)
    }

    /** 無法廣播時每 20 秒重試一次。每次都寫檔的話，一天要寫四千多次。 */
    @Test
    fun `repeats are written at most every 15 minutes`() {
        val diagnostics = open()
        diagnostics.serviceStarted(null)
        repeat(24 * 180) {
            later(20_000)
            diagnostics.record(ADVERTISE_FAILED)
        }
        assertTrue("$writes writes in a day", writes in 90..100)
        val saved = open().state.value.log.first()
        val latest = diagnostics.state.value.log.first()
        assertEquals(24 * 180, latest.count)
        assertTrue("${latest.time - saved.time} ms lost", latest.time - saved.time < 15 * 60_000)
    }

    /** 新的事件要馬上寫：更新 App 時，系統會直接結束程序。 */
    @Test
    fun `a new event is written at once`() {
        val diagnostics = open()
        diagnostics.serviceStarted(null)
        later(10_000)
        diagnostics.record(DISCONNECTED)
        background.runCurrent()
        assertEquals(listOf(DISCONNECTED, SERVICE_STARTED), open().events())
    }

    @Test
    fun `a burst of events is written together`() {
        val diagnostics = open()
        diagnostics.serviceStarted(null)
        repeat(100) {
            later(100)
            diagnostics.record(if (it % 2 == 0) CONNECTED else DISCONNECTED)
        }
        later(10_000)
        assertTrue("$writes writes", writes <= 7)
        assertEquals(DISCONNECTED, open().events().first())
    }

    /** 檔案裡只能有數字，任何文字都混不進去。 */
    @Test
    fun `the file holds nothing but numbers`() {
        assertTrue(savedText(), savedText().matches(Regex("[-0-9 ;\n]+")))
    }

    @Test
    fun `every saved event has its own number`() {
        val ids = DiagnosticEvent.entries.mapNotNull { it.id }
        assertEquals(ids.distinct(), ids)
        assertTrue(ids.size > 10)
    }

    private fun writeWhole(target: File, text: String) = target.writeText(text)
}
