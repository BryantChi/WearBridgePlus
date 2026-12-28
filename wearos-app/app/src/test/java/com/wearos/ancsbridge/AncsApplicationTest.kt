package com.wearos.ancsbridge

import com.wearos.ancsbridge.notification.ContentPrivacy
import com.wearos.ancsbridge.notification.HistoryItem
import com.wearos.ancsbridge.notification.NotificationSettings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AncsApplicationTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication

    private fun recordMessage() = app.history.record(HistoryItem(1, "LINE", "小明", "驗證碼 482913", 0), enabled = true)

    /** 改成隱藏後，先前以完整內容記下的通知不能還留在「最近的通知」裡。 */
    @Test
    fun `hiding more content also removes what was already listed`() {
        app.changeNotificationSettings(NotificationSettings(keepHistory = true, privacy = ContentPrivacy.SHOW_ALL))
        recordMessage()
        app.changeNotificationSettings(NotificationSettings(keepHistory = true, privacy = ContentPrivacy.HIDE_CODES))
        assertEquals(emptyList<HistoryItem>(), app.history.items.value)
    }

    @Test
    fun `showing more content or changing something else keeps the list`() {
        app.changeNotificationSettings(NotificationSettings(keepHistory = true, privacy = ContentPrivacy.HIDE_CODES))
        recordMessage()
        app.changeNotificationSettings(
            NotificationSettings(keepHistory = true, privacy = ContentPrivacy.SHOW_ALL, followIPhoneSilence = true)
        )
        assertEquals(1, app.history.items.value.size)
    }

    @Test
    fun `turning the list off empties it`() {
        app.changeNotificationSettings(NotificationSettings(keepHistory = true))
        recordMessage()
        app.changeNotificationSettings(NotificationSettings(keepHistory = false))
        assertEquals(emptyList<HistoryItem>(), app.history.items.value)
    }
}
