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

    /** 補收時放不下的比清單上的都舊，只能用掉剩下的位置，並照時間排進去。 */
    @Test
    fun `older ones go below the newer and never push them out`() {
        val history = NotificationHistory(capacity = 4)
        listOf(9, 2, 8).forEach { history.record(item(it), enabled = true) }
        history.recordOlder(listOf(item(3), item(5), item(1), item(4)), enabled = true)
        assertEquals(listOf(8, 9, 5, 4), history.items.value.map { it.id })
        history.recordOlder(listOf(item(3)), enabled = true)
        assertEquals(listOf(8, 9, 5, 4), history.items.value.map { it.id })
        history.recordOlder(listOf(item(6)), enabled = false)
        assertTrue(history.items.value.isEmpty())
    }

    @Test
    fun `turning history off erases what was kept`() {
        val history = NotificationHistory(capacity = 3)
        history.record(item(1), enabled = true)
        history.record(item(2), enabled = false)
        assertTrue(history.items.value.isEmpty())
    }
}
