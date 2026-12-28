package com.wearos.ancsbridge.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRulesTest {

    private val line = "jp.naver.line"
    private val game = "com.example.game"
    private val noon = 12 * 60
    private val twoAm = 2 * 60
    private val sleep = QuietHours(startMinute = 23 * 60, endMinute = 7 * 60)

    private fun NotificationSettings.decide(app: String = line, silent: Boolean = false, minute: Int = noon) =
        delivery(app, isSilentOnIPhone = silent, minuteOfDay = minute)

    @Test
    fun `an app the user never configured alerts normally`() {
        assertEquals(Delivery.ALERT, NotificationSettings().decide())
    }

    @Test
    fun `a blocked app never reaches the watch, not even silently`() {
        val settings = NotificationSettings(appRules = mapOf(game to AppRule.BLOCKED))
        assertEquals(Delivery.DROP, settings.decide(game))
        assertEquals(Delivery.ALERT, settings.decide(line))
    }

    @Test
    fun `allow-list mode lets only chosen apps through`() {
        val settings = NotificationSettings(blockNewApps = true, appRules = mapOf(line to AppRule.NORMAL))
        assertEquals(Delivery.ALERT, settings.decide(line))
        assertEquals(Delivery.DROP, settings.decide(game))
    }

    @Test
    fun `a quiet app is shown without alerting`() {
        assertEquals(Delivery.QUIET, NotificationSettings(appRules = mapOf(line to AppRule.QUIET)).decide())
    }

    @Test
    fun `quiet hours span midnight`() {
        val settings = NotificationSettings(quietHours = sleep)
        assertEquals(Delivery.QUIET, settings.decide(minute = twoAm))
        assertEquals(Delivery.QUIET, settings.decide(minute = 23 * 60))
        assertEquals(Delivery.ALERT, settings.decide(minute = 7 * 60))
        assertEquals(Delivery.ALERT, settings.decide(minute = noon))
    }

    @Test
    fun `quiet hours within one day`() {
        val lunch = QuietHours(12 * 60, 13 * 60)
        assertTrue(lunch.contains(12 * 60 + 30))
        assertFalse(lunch.contains(13 * 60))
        assertFalse(lunch.contains(11 * 60 + 59))
    }

    @Test
    fun `a priority app still alerts during quiet hours`() {
        val settings = NotificationSettings(quietHours = sleep, appRules = mapOf(line to AppRule.PRIORITY))
        assertEquals(Delivery.ALERT, settings.decide(line, minute = twoAm))
        assertEquals(Delivery.QUIET, settings.decide(game, minute = twoAm))
    }

    @Test
    fun `the iPhone silent flag is followed only when the user asked for it`() {
        assertEquals(Delivery.ALERT, NotificationSettings().decide(silent = true))
        assertEquals(Delivery.QUIET, NotificationSettings(followIPhoneSilence = true).decide(silent = true))
        assertEquals(Delivery.ALERT, NotificationSettings(followIPhoneSilence = true).decide(silent = false))
    }

    @Test
    fun `calls ring during quiet hours unless the user turned that off`() {
        assertTrue(NotificationSettings(quietHours = sleep).allowsCall(twoAm))
        val noCalls = NotificationSettings(quietHours = sleep, callsDuringQuietHours = false)
        assertFalse(noCalls.allowsCall(twoAm))
        assertTrue(noCalls.allowsCall(noon))
    }

    @Test
    fun `privacy modes hide what they promise`() {
        val code = "您的驗證碼為 482913"
        fun shown(privacy: ContentPrivacy) = NotificationSettings(privacy = privacy).visible("銀行", code)

        assertEquals(VisibleText("銀行", code), shown(ContentPrivacy.SHOW_ALL))
        assertEquals(VisibleText("銀行", "您的驗證碼為 ••••••"), shown(ContentPrivacy.HIDE_CODES))
        // 隱藏內容時，寄件者也不能露出
        assertEquals(null, shown(ContentPrivacy.HIDE_CONTENT))
    }

    @Test
    fun `an app's own calls follow the rule for that app`() {
        fun rings(rule: AppRule, minute: Int) =
            NotificationSettings(quietHours = sleep, callsDuringQuietHours = false, appRules = mapOf("app" to rule))
                .ringsFor("app", minute)
        assertTrue(rings(AppRule.NORMAL, noon))
        assertFalse(rings(AppRule.NORMAL, twoAm))
        assertTrue("priority apps get through quiet hours", rings(AppRule.PRIORITY, twoAm))
        assertFalse(rings(AppRule.QUIET, noon))
        assertFalse(rings(AppRule.BLOCKED, noon))
    }
}
