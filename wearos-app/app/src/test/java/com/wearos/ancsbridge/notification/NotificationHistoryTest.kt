package com.wearos.ancsbridge.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationHistoryTest {

    private fun item(id: Int, text: String = "m$id") = HistoryItem(id, "LINE", "t$id", text, time = id.toLong())

    @Test
    fun `nothing is recorded unless the user turned history on`() {
        val history = NotificationHistory(capacity = 3)
        history.record(item(1), enabled = false)
        assertTrue(history.items.value.isEmpty())
    }

    @Test
    fun `newest first, bounded, and an update replaces its own entry`() {
        val history = NotificationHistory(capacity = 3)
        (1..4).forEach { history.record(item(it), enabled = true) }
        assertEquals(listOf(4, 3, 2), history.items.value.map { it.id })

        history.record(item(3, "edited"), enabled = true)
        assertEquals(listOf(3, 4, 2), history.items.value.map { it.id })
        assertEquals("edited", history.items.value.first().message)
    }

    @Test
    fun `turning history off erases what was kept`() {
        val history = NotificationHistory(capacity = 3)
        history.record(item(1), enabled = true)
        history.record(item(2), enabled = false)
        assertTrue(history.items.value.isEmpty())
    }
}
