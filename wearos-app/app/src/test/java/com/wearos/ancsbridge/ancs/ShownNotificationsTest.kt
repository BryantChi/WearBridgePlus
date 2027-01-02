package com.wearos.ancsbridge.ancs

import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 完整流程在 [MessageRecoveryTest]，這裡只有不容易用流程重現的情況。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShownNotificationsTest {

    private val app = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)

    private fun notification(time: Long) = NotificationCompat.Builder(app, "test")
        .setSmallIcon(android.R.drawable.ic_dialog_info).setWhen(time)

    private fun shownNotifications(capacity: Int) = ShownNotifications(manager, capacity, MessageGroup(app))

    private fun ShownNotifications.show(uid: Long, time: Long) = idFor(uid).also { show(it, notification(time), alerts = false) }

    private val times get() = app.messages.map { it.`when` }

    @Test
    fun `the oldest is removed by its time and not by when it was listed`() {
        val shown = shownNotifications(capacity = 2)
        shown.show(1, time = 300)
        shown.show(2, time = 100)
        shown.show(3, time = 200)
        assertEquals(listOf(300L, 200L), times)
        shown.show(1, time = 400)
        assertEquals("更新不佔新的位置", listOf(400L, 200L), times)
    }

    /** 系統併組時用本 App 的名義貼出摘要，編號可能是最大的整數；接著往下編就會變成負數。 */
    @Test
    fun `the summary made by the system is not one of ours`() {
        manager.notify("ranker_group", Int.MAX_VALUE, notification(500).build())
        val shown = shownNotifications(capacity = 1)
        assertEquals(1000, shown.show(1, time = 300))
        shown.show(2, time = 400)
        assertEquals(listOf(400L), times)
        shown.cancelAll()
        assertNotNull(manager.activeNotifications.singleOrNull())
    }
}
