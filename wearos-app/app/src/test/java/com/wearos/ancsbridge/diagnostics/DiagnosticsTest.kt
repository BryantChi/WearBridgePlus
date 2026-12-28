package com.wearos.ancsbridge.diagnostics

import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.CONNECTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.DISCONNECTED
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.NOTIFICATION_SHOWN
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent.SERVICE_STARTED
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsTest {

    private var now = 0L
    private val diagnostics = Diagnostics(capacity = 4) { now++ }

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
        assertEquals(0L, state.startedAt)
        assertEquals(10, state.count(DISCONNECTED))
    }
}
