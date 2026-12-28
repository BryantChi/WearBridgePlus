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
            NotificationPlan(AncsApplication.CHANNEL_SOCIAL, "小美", "晚上吃飯嗎？", "LINE", sender = "小美"),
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

    @Test
    fun `sender, group and text are tidied`() {
        val plan = plan(notification(title = "\u200E小美 ", subtitle = " 大學\n同學 ", message = "小美：到了\n\n\n\n在門口 "))
        assertEquals("小美", plan.title)
        assertEquals("LINE · 大學 同學", plan.conversationTitle)
        assertEquals("到了\n\n在門口", plan.text)
    }

    @Test
    fun `a name shown once is not repeated above the message`() {
        assertEquals("LINE", plan(notification(subtitle = "小美")).conversationTitle)
        assertEquals("LINE", plan(notification(subtitle = "LINE")).conversationTitle)
    }

    @Test
    fun `an app that puts its own name in the title shows the subtitle instead`() {
        val plan = plan(notification(title = "LINE", subtitle = "小美"))
        assertEquals("小美", plan.title)
        assertEquals("LINE", plan.conversationTitle)
    }

    /** 先遮驗證碼再整理文字。反過來做，被縮短或刪掉的文字可能剛好是用來認出驗證碼的字眼。 */
    @Test
    fun `tidying never brings back a code`() {
        val byTitle = plan(notification(title = "驗證碼", message = "驗證碼：482913"))
        assertEquals("••••••", byTitle.text)
        val byLink = plan(notification(title = "銀行", message = "482913 https://bank.example/passcode/aaaaaaaaaaaaaaaa"))
        assertEquals("•••••• bank.example/…", byLink.text)
        val inLink = plan(notification(message = "驗證碼連結 https://bank.example/login?code=482913&from=sms&x=1"))
        assertEquals("驗證碼連結 bank.example/…", inLink.text)
    }

    @Test
    fun `only messages from people have a sender`() {
        assertEquals("小美", plan(notification()).sender)
        assertEquals("小美", plan(notification(app = "com.tinyspeck.chatlyio", category = AncsConstants.CATEGORY_BUSINESS_FINANCE)).sender)
        assertEquals(null, plan(notification(app = "com.example.bank", title = "刷卡通知", category = AncsConstants.CATEGORY_OTHER)).sender)
        assertEquals(null, plan(notification(title = "")).sender)
        assertEquals(null, plan(notification(), NotificationSettings(privacy = ContentPrivacy.HIDE_CONTENT)).sender)
    }
}
