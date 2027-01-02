package com.wearos.ancsbridge.diagnostics

import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.ADVERTISE_FAILED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.CONNECTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.DISCONNECTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.NOTIFICATION_SHOWN
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.SERVICE_STARTED
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsTest {

    private var now = 0L
    private val diagnostics = Diagnostics(capacity = 4) { now++.let { Moment(it, it, it) } }

    @Test
    fun `notifications are counted but do not push connection events out of the log`() {
        diagnostics.serviceStarted(batteryPercent = 80)
        diagnostics.record(CONNECTED)
        repeat(100) { diagnostics.record(NOTIFICATION_SHOWN) }

        val state = diagnostics.state.value
        assertEquals(100, state.count(NOTIFICATION_SHOWN))
        assertEquals(listOf(CONNECTED, SERVICE_STARTED), state.connectionLog.map { it.event })
        assertEquals(80, state.batteryAtStart)
    }

    /** 無法廣播時每 15 秒重試一次，全部留下的話，十分鐘就會把其他紀錄擠光。 */
    @Test
    fun `the same failure over and over is listed once`() {
        diagnostics.serviceStarted(batteryPercent = null)
        repeat(100) { diagnostics.record(ADVERTISE_FAILED, 3) }
        diagnostics.record(ADVERTISE_FAILED, 1)

        val state = diagnostics.state.value
        assertEquals(listOf(1, 3, null), state.connectionLog.map { it.code })
        assertEquals("the latest time is kept", 100L, state.connectionLog[1].time)
        assertEquals(101, state.count(ADVERTISE_FAILED))
    }

    /** 分得出「沒收到」和「收到了卻沒處理完」。 */
    @Test
    fun `the last times are kept apart`() {
        now = 5
        diagnostics.happened(LastTime.EVENT_RECEIVED)
        now = 9
        diagnostics.happened(LastTime.EVENT_HANDLED)
        now = 20
        diagnostics.happened(LastTime.EVENT_RECEIVED)
        assertEquals(mapOf(LastTime.EVENT_RECEIVED to 20L, LastTime.EVENT_HANDLED to 9L), diagnostics.state.value.lastTimes)
        assertEquals("不佔連線紀錄", 0, diagnostics.state.value.log.size)
    }

    @Test
    fun `a flapping connection keeps the start time`() {
        diagnostics.serviceStarted(batteryPercent = null)
        repeat(10) {
            diagnostics.record(CONNECTED)
            diagnostics.record(DISCONNECTED)
        }
        val state = diagnostics.state.value
        assertEquals(4, state.connectionLog.size)
        assertEquals(DISCONNECTED, state.connectionLog.first().event)
        assertEquals(0L, state.startedAt?.time)
        assertEquals(10, state.count(DISCONNECTED))
    }
}
