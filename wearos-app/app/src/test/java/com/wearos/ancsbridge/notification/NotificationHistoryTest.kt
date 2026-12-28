package com.wearos.ancsbridge.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationHistoryTest {

    private fun item(uid: Long, text: String = "m$uid") = HistoryItem(uid, "LINE", "t$uid", text, time = uid)

    @Test
    fun `nothing is recorded unless the user turned history on`() {
        val history = NotificationHistory(capacity = 3)
        history.record(item(1), enabled = false)
        assertTrue(history.items.value.isEmpty())
    }

    @Test
    fun `newest first, bounded, and an update replaces its own entry`() {
        val history = NotificationHistory(capacity = 3)
        (1L..4L).forEach { history.record(item(it), enabled = true) }
        assertEquals(listOf(4L, 3L, 2L), history.items.value.map { it.uid })

        history.record(item(3, "edited"), enabled = true)
        assertEquals(listOf(3L, 4L, 2L), history.items.value.map { it.uid })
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
