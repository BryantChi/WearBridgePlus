package com.wearos.ancsbridge.notification

import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.model.AncsNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NotificationPlanTest {

    private fun notification(
        app: String = "jp.naver.line", title: String = "小美", subtitle: String? = null,
        message: String = "晚上吃飯嗎？", category: Int = AncsConstants.CATEGORY_SOCIAL
    ) = AncsNotification(1, app, null, title, subtitle, message, null, category, 0, null, null)

    private fun plan(
        notification: AncsNotification,
        settings: NotificationSettings = NotificationSettings(),
        delivery: Delivery = Delivery.ALERT
    ) = planNotification(notification, settings, delivery, appLabel = "LINE", hiddenText = "新通知")

    @Test
    fun `a normal message shows sender, text and app`() {
        assertEquals(
            NotificationPlan(AncsApplication.CHANNEL_SOCIAL, "小美", "晚上吃飯嗎？", "LINE"),
            plan(notification())
        )
    }

    @Test
    fun `the subtitle names the group instead of being lost`() {
        assertEquals("LINE · 大學同學", plan(notification(subtitle = "大學同學")).conversationTitle)
    }

    @Test
    fun `a subtitle used as the text is not repeated`() {
        val plan = plan(notification(subtitle = "你有新訊息", message = ""))
        assertEquals("你有新訊息", plan.text)
        assertEquals("LINE", plan.conversationTitle)
    }

    @Test
    fun `hiding the content hides sender, group and text everywhere`() {
        val hidden = plan(
            notification(subtitle = "大學同學"), NotificationSettings(privacy = ContentPrivacy.HIDE_CONTENT)
        )
        assertEquals(NotificationPlan(AncsApplication.CHANNEL_SOCIAL, "LINE", "新通知", "LINE"), hidden)
    }

    @Test
    fun `a code is masked wherever it appears`() {
        val plan = plan(notification(title = "銀行", subtitle = "驗證碼 482913", message = "請勿告訴他人"))
        assertFalse(plan.toString(), plan.toString().contains("482913"))
    }

    @Test
    fun `a quiet delivery uses the quiet channel whatever the app or vibration`() {
        val settings = NotificationSettings(vibration = VibrationStyle.LONG)
        assertEquals(AncsApplication.CHANNEL_QUIET, plan(notification(), settings, Delivery.QUIET).channelId)
        assertEquals("${AncsApplication.CHANNEL_SOCIAL}_long", plan(notification(), settings).channelId)
    }

    @Test
    fun `alarms and reminders use the schedule channel regardless of category`() {
        val alarm = notification(app = "com.apple.mobiletimer", category = AncsConstants.CATEGORY_OTHER)
        assertEquals(AncsApplication.CHANNEL_SCHEDULE, plan(alarm).channelId)
    }

    @Test
    fun `a notification without a title is labelled with its app`() {
        assertEquals("LINE", plan(notification(title = "")).title)
    }
}
