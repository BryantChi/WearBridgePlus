package com.wearos.ancsbridge.ancs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class AncsSessionTest {

    private val taipei: TimeZone = TimeZone.getTimeZone("Asia/Taipei")

    // 2026-12-28 12:00:00 台北時間 = 04:00:00 UTC
    private val noon = 1_798_430_400_000L

    @Test
    fun `ANCS date is read in the local time zone`() {
        assertEquals(noon, AncsSession.parseDate("20261228T120000", taipei))
        assertNull(AncsSession.parseDate("", taipei))
        assertNull(AncsSession.parseDate(null, taipei))
        assertNull(AncsSession.parseDate("not a date", taipei))
    }

    @Test
    fun `a message arriving seconds after reconnecting is shown`() {
        // 上游在重連後 60 秒內丟掉所有非來電通知，這段時間的 LINE 訊息會無聲消失
        val session = AncsSession(startedAt = noon)
        assertFalse(session.isBacklog(notificationTime = noon + 10_000, now = noon + 10_500))
    }

    @Test
    fun `old notifications replayed right after reconnecting are backlog`() {
        val session = AncsSession(startedAt = noon)
        assertTrue(session.isBacklog(notificationTime = noon - 3_600_000, now = noon + 5_000))
    }

    @Test
    fun `clock difference between watch and iPhone does not hide a new message`() {
        val session = AncsSession(startedAt = noon)
        assertFalse(session.isBacklog(notificationTime = noon - 90_000, now = noon + 5_000))
    }

    @Test
    fun `a notification without a date is shown rather than lost`() {
        assertFalse(AncsSession(startedAt = noon).isBacklog(notificationTime = null, now = noon + 5_000))
    }

    @Test
    fun `after the grace period an old date no longer hides a notification`() {
        // 例如 iOS 排程摘要：通知時間較舊，但現在才送達
        val session = AncsSession(startedAt = noon)
        assertFalse(session.isBacklog(notificationTime = noon - 3_600_000, now = noon + 60_000))
    }

    /** 用時間當識別碼，同一毫秒內換了兩次，或時鐘往回調時，也不能和上一個相同。 */
    @Test
    fun `no session has the number of the previous one`() {
        assertFalse(AncsSession(1_000, previousId = 1_000).accepts(1_000))
        assertFalse(AncsSession(900, previousId = 1_000).accepts(1_000))
    }

    @Test
    fun `an action button from a previous connection is refused`() {
        // 通知編號只在同一次連線內有效；拿舊編號去操作，可能動到另一則通知
        val old = AncsSession(startedAt = noon)
        val current = AncsSession(startedAt = noon + 1)
        assertTrue(current.accepts(current.id))
        assertFalse(current.accepts(old.id))
    }
}
