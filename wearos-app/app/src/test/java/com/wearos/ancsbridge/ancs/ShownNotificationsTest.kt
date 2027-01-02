package com.wearos.ancsbridge.ancs

import android.app.Notification
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.diagnostics.Moment
import com.wearos.ancsbridge.model.AncsNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 完整流程在 [MessageRecoveryTest]，這裡只有不容易用流程重現的情況。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShownNotificationsTest {

    private val app = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)

    private fun notification(time: Long) = NotificationCompat.Builder(app, "test")
        .setSmallIcon(android.R.drawable.ic_dialog_info).setWhen(time)

    private fun shownNotifications(capacity: Int) = ShownNotifications(app, capacity, MessageGroup(app))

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

    /** 程序被系統結束時來不及收。通話中的滑不掉，那時掛斷的話會一直留著；還在講的，連上後會再列出來。 */
    @Test
    fun `a call in progress left by a killed process goes away and messages stay`() {
        val killed = shownNotifications(capacity = 5)
        killed.show(1, time = 100)
        killed.show(killed.idFor(2), notification(200).setOngoing(true), alerts = false)
        killed.show(3, time = 300)
        shownNotifications(capacity = 5)
        assertEquals(listOf(100L, 300L), times)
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

    /** 手錶最久過了 1.51 秒才處理完。這段時間裡，剛移除的仍查得到，不能再算一次。 */
    @Test
    @Config(shadows = [QueueingNotificationManager::class])
    fun `one that is still being removed is counted only once`() {
        val system = shadowOf(manager) as QueueingNotificationManager
        val shown = shownNotifications(capacity = 2)
        fun showMissed(uid: Long, isLast: Boolean = false) =
            shown.show(shown.idFor(uid), notification(uid * 100), alerts = false, isMissed = true, isLast = isLast)
        showMissed(1)
        showMissed(2)
        system.drain()
        showMissed(3)
        showMissed(4)
        system.drain()
        showMissed(5, isLast = true)
        system.drain()
        assertEquals(listOf(400L, 500L), times.sorted())
        assertEquals(app.getString(R.string.unlisted_title, 3), cardTitle)
        // 卡片剛貼出、還查不到時又多一則，不能從零算起
        repeat(2) { assertEquals(emptyList<Any>(), shown.choose(listOf(tooOld(uid = 10L + it)))) }
        system.drain()
        assertEquals(app.getString(R.string.unlisted_title, 5), cardTitle)
    }

    private fun tooOld(uid: Long) = missed(uid, date = "19600101T000000")

    private fun missed(uid: Long, date: String) = MissedBatch.Message(
        AncsNotification(
            uid, categoryId = 4, eventFlags = 0, appIdentifier = "app", title = "", subtitle = null, message = "",
            date = date, appDisplayName = null, positiveActionLabel = null, negativeActionLabel = null
        ),
        receivedAt = Moment.now(), show = {}
    )

    private val cardTitle
        get() = manager.activeNotifications.single { it.id == UnlistedNotice.NOTIFICATION_ID }
            .notification.extras.getString(Notification.EXTRA_TITLE)

    /** 剛提醒過的，內容靜音更新後（例如到了勿擾時段）仍是剛提醒過的。照 iPhone 的時間排的話，下一則就把它擠掉。 */
    @Test
    fun `a quiet update keeps the time of the alert`() {
        val shown = shownNotifications(capacity = 2)
        shown.show(shown.idFor(1), notification(900), alerts = false)
        shown.show(shown.idFor(2), notification(100), alerts = true)
        shown.show(shown.idFor(2), notification(100), alerts = false)
        shown.show(shown.idFor(3), notification(950), alerts = false)
        assertEquals(listOf(100L, 950L), times.sorted())
    }

    /** 通話中的是用手錶掛斷的入口，再舊也要留著，但仍佔一個位置。 */
    @Test
    fun `a call in progress is never pushed out but takes a place`() {
        val shown = shownNotifications(capacity = 3)
        shown.show(shown.idFor(1), notification(100).setOngoing(true), alerts = false)
        (2L..6L).forEach { shown.show(it, time = it * 100) }
        assertEquals(listOf(100L, 500L, 600L), times.sorted())
        val newer = (10L..14L).map { missed(it, date = "20270102T0000%02d".format(it)) }
        assertEquals("補收的只能用剩下的兩個位置", listOf(13L, 14L), shown.choose(newer).map { it.notification.uid })
        assertEquals(listOf(100L), times)
    }

    /** 被擠掉的訊息內容有改時會再列出，之後一樣佔一個位置。 */
    @Test
    fun `one that is listed again counts towards the limit`() {
        val shown = shownNotifications(capacity = 2)
        shown.show(1, time = 100)
        shown.show(2, time = 200)
        shown.show(3, time = 300)
        shown.show(1, time = 400)
        shown.show(4, time = 500)
        assertEquals(listOf(400L, 500L), times.sorted())
    }
}
