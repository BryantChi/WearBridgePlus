package com.wearos.ancsbridge.notification

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NotificationSettingsStoreTest {

    private val prefs = RuntimeEnvironment.getApplication()
        .getSharedPreferences(NotificationSettingsStore.PREFS_NAME, Context.MODE_PRIVATE)

    private fun store() = NotificationSettingsStore(prefs)

    @Test
    fun `a fresh install uses the defaults`() {
        assertEquals(NotificationSettings(), store().settings.value)
    }

    @Test
    fun `every setting survives a restart`() {
        val changed = NotificationSettings(
            blockNewApps = true,
            appRules = mapOf("jp.naver.line" to AppRule.PRIORITY, "com.example.game" to AppRule.BLOCKED),
            quietHours = QuietHours(23 * 60, 7 * 60),
            callsDuringQuietHours = false,
            followIPhoneSilence = true,
            privacy = ContentPrivacy.HIDE_CONTENT,
            vibration = VibrationStyle.DOUBLE,
            keepHistory = true
        )
        store().update { changed }
        assertEquals(changed, store().settings.value)

        store().update { it.copy(quietHours = null) }
        assertEquals(null, store().settings.value.quietHours)
    }

    @Test
    fun `a value from a newer version falls back instead of crashing`() {
        prefs.edit().putString("privacy", "SOMETHING_NEW").putString("rule:jp.naver.line", "???").commit()
        assertEquals(ContentPrivacy.HIDE_CODES, store().settings.value.privacy)
        assertEquals(AppRule.NORMAL, store().settings.value.ruleFor("jp.naver.line"))
    }

    @Test
    fun `apps that sent notifications are remembered by name`() {
        val store = store()
        store.recordApp("jp.naver.line", "line")
        store.recordApp("com.apple.MobileSMS", "訊息")
        store.recordApp("jp.naver.line", "LINE")
        assertEquals(
            listOf(SeenApp("jp.naver.line", "LINE"), SeenApp("com.apple.MobileSMS", "訊息")),
            store().seenApps.value
        )
    }

    @Test
    fun `clearing leaves nothing behind, on screen or on disk`() {
        val store = store()
        store.recordApp("jp.naver.line", "LINE")
        store.update { it.copy(blockNewApps = true, appRules = mapOf("jp.naver.line" to AppRule.BLOCKED)) }

        store.clear()

        assertEquals(NotificationSettings(), store.settings.value)
        assertEquals(emptyList<SeenApp>(), store.seenApps.value)
        assertEquals(emptyMap<String, Any>(), prefs.all)
    }
}
