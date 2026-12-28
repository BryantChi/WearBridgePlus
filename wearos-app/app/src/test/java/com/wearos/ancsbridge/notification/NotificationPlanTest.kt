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
            NotificationPlan(AncsApplication.CHANNEL_SOCIAL, "小美", "晚上吃飯嗎？", group = null, sender = "小美"),
            plan(notification())
        )
    }

    @Test
    fun `the subtitle names the group instead of being lost`() {
        assertEquals("大學同學", plan(notification(subtitle = "大學同學")).group)
        // 群組名稱剛好和內文開頭相同，也還是群組
        val family = plan(notification(subtitle = "家", message = "家裡沒米了"))
        assertEquals("家", family.group)
        assertEquals("家裡沒米了", family.text)
    }

    /** 主旨放在標題會把寄件人擠掉；它也是內容，所以一樣要遮驗證碼、隱藏時不能顯示。 */
    @Test
    fun `a subtitle that is not a group is shown above the text`() {
        fun email(subject: String) =
            notification(app = "com.apple.mobilemail", subtitle = subject, message = "請查收", category = AncsConstants.CATEGORY_EMAIL)
        val plan = plan(email("週會改期"))
        assertEquals("小美", plan.title)
        assertEquals("週會改期\n請查收", plan.text)
        assertEquals(null, plan.group)

        val event = notification(app = "com.apple.mobilecal", subtitle = "第一會議室", category = AncsConstants.CATEGORY_SCHEDULE)
        assertEquals("第一會議室\n晚上吃飯嗎？", plan(event).text)

        assertEquals("驗證碼 ••••••\n請查收", plan(email("驗證碼 482913")).text)
        assertEquals("新通知", plan(email("週會改期"), NotificationSettings(privacy = ContentPrivacy.HIDE_CONTENT)).text)
    }

    @Test
    fun `a subtitle that says the same as the text is shown once`() {
        val payment = notification(
            app = "com.example.bank", subtitle = "交易成功 ", message = "交易成功", category = AncsConstants.CATEGORY_OTHER
        )
        assertEquals("交易成功", plan(payment).text)
        // Gmail 的內文開頭就是主旨
        val mail = notification(
            app = "com.google.Gmail", subtitle = "週會改期", message = "週會改期 改到星期四下午", category = AncsConstants.CATEGORY_EMAIL
        )
        assertEquals("週會改期 改到星期四下午", plan(mail).text)
        // 只是剛好同樣的字開頭，不算重複
        assertEquals("發票\n發票已開立", plan(mail.copy(subtitle = "發票", message = "發票已開立")).text)
    }

    /** 只有聊天的副標題才是群組名稱。 */
    @Test
    fun `a missed call is not shown as a group`() {
        val call = plan(
            notification(
                app = "com.apple.mobilephone", subtitle = "手機", message = "未接來電", category = AncsConstants.CATEGORY_MISSED_CALL
            )
        )
        assertEquals(null, call.group)
        assertEquals("手機\n未接來電", call.text)
        assertEquals("小美", call.sender)
    }

    @Test
    fun `a subtitle used as the text is not repeated`() {
        val plan = plan(notification(subtitle = "你有新訊息", message = ""))
        assertEquals("你有新訊息", plan.text)
        assertEquals(null, plan.group)
    }

    @Test
    fun `hiding the content hides sender, group and text everywhere`() {
        val hidden = plan(
            notification(subtitle = "大學同學"), NotificationSettings(privacy = ContentPrivacy.HIDE_CONTENT)
        )
        assertEquals(NotificationPlan(AncsApplication.CHANNEL_SOCIAL, "LINE", "新通知"), hidden)
    }

    @Test
    fun `a code is masked wherever it appears`() {
        val plan = plan(notification(title = "銀行", subtitle = "驗證碼 482913", message = "請勿告訴他人"))
        assertFalse(plan.toString(), plan.toString().contains("482913"))
    }

    /** 「驗證碼」三個字和數字可能分別在標題、副標題、內文，不管怎麼拆都要認得。 */
    @Test
    fun `a code is masked wherever the word for it is`() {
        val word = "您的驗證碼"
        val code = "482913"
        for ((title, subtitle, message) in listOf(
            Triple("Apple", word, code), Triple("Apple", code, word),
            Triple(word, code, "請勿告訴他人"), Triple(word, "Apple", code),
            Triple(code, word, "請勿告訴他人"), Triple(code, "Apple", word)
        )) for (category in listOf(AncsConstants.CATEGORY_EMAIL, AncsConstants.CATEGORY_SOCIAL, AncsConstants.CATEGORY_OTHER)) {
            val plan = plan(notification(title = title, subtitle = subtitle, message = message, category = category))
            assertFalse("$title / $subtitle / $message", plan.toString().contains(code))
        }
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
        assertEquals("大學 同學", plan.group)
        assertEquals("到了\n\n在門口", plan.text)
    }

    @Test
    fun `a name shown once is not repeated above the message`() {
        assertEquals(null, plan(notification(subtitle = "小美")).group)
        assertEquals(null, plan(notification(subtitle = "LINE")).group)
    }

    @Test
    fun `an app that puts its own name in the title shows the subtitle instead`() {
        val plan = plan(notification(title = "LINE", subtitle = "小美"))
        assertEquals("小美", plan.title)
        assertEquals(null, plan.group)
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
