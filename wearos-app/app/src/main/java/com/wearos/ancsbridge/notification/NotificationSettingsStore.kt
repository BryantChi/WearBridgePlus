package com.wearos.ancsbridge.notification

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 曾經傳來通知的 App。只記錄 App 本身，不記錄通知內容。 */
data class SeenApp(val id: String, val name: String)

/** 通知設定的唯一來源。只在主執行緒使用（UI 與 AncsService 都是）。 */
class NotificationSettingsStore(private val prefs: SharedPreferences) {

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<NotificationSettings> = _settings.asStateFlow()

    private val _seenApps = MutableStateFlow(readSeenApps())
    val seenApps: StateFlow<List<SeenApp>> = _seenApps.asStateFlow()

    fun update(transform: (NotificationSettings) -> NotificationSettings) {
        val new = transform(_settings.value)
        write(new)
        _settings.value = new
    }

    fun setRule(appIdentifier: String, rule: AppRule) =
        update { it.copy(appRules = it.appRules + (appIdentifier to rule)) }

    fun recordApp(id: String, name: String) {
        if (id.isEmpty() || prefs.getString(APP_PREFIX + id, null) == name) return
        prefs.edit { putString(APP_PREFIX + id, name) }
        _seenApps.value = readSeenApps()
    }

    fun clear() {
        prefs.edit { clear() }
        _settings.value = readSettings()
        _seenApps.value = readSeenApps()
    }

    private fun write(settings: NotificationSettings) = prefs.edit {
        putBoolean(BLOCK_NEW_APPS, settings.blockNewApps)
        putBoolean(CALLS_IN_QUIET_HOURS, settings.callsDuringQuietHours)
        putBoolean(FOLLOW_SILENCE, settings.followIPhoneSilence)
        putBoolean(KEEP_HISTORY, settings.keepHistory)
        putString(PRIVACY, settings.privacy.name)
        putString(VIBRATION, settings.vibration.name)
        val quiet = settings.quietHours
        if (quiet == null) {
            remove(QUIET_START)
            remove(QUIET_END)
        } else {
            putInt(QUIET_START, quiet.startMinute)
            putInt(QUIET_END, quiet.endMinute)
        }
        settings.appRules.forEach { (app, rule) -> putString(RULE_PREFIX + app, rule.name) }
    }

    private fun readSettings(): NotificationSettings {
        val defaults = NotificationSettings()
        return NotificationSettings(
            blockNewApps = prefs.getBoolean(BLOCK_NEW_APPS, defaults.blockNewApps),
            appRules = stringsWithPrefix(RULE_PREFIX).mapValues { (_, name) -> enumOr(name, AppRule.NORMAL) },
            quietHours = if (prefs.contains(QUIET_START) && prefs.contains(QUIET_END)) {
                QuietHours(prefs.getInt(QUIET_START, 0), prefs.getInt(QUIET_END, 0))
            } else null,
            callsDuringQuietHours = prefs.getBoolean(CALLS_IN_QUIET_HOURS, defaults.callsDuringQuietHours),
            followIPhoneSilence = prefs.getBoolean(FOLLOW_SILENCE, defaults.followIPhoneSilence),
            privacy = enumOr(prefs.getString(PRIVACY, null), defaults.privacy),
            vibration = enumOr(prefs.getString(VIBRATION, null), defaults.vibration),
            keepHistory = prefs.getBoolean(KEEP_HISTORY, defaults.keepHistory)
        )
    }

    private fun readSeenApps(): List<SeenApp> =
        stringsWithPrefix(APP_PREFIX).map { (id, name) -> SeenApp(id, name) }.sortedBy { it.name.lowercase() }

    private fun stringsWithPrefix(prefix: String): Map<String, String> =
        prefs.all.filterKeys { it.startsWith(prefix) }
            .mapNotNull { (key, value) -> (value as? String)?.let { key.removePrefix(prefix) to it } }
            .toMap()

    /** 認不得的值（例如由較新版本寫入）一律用預設值，不讓 App 閃退。 */
    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: default

    companion object {
        const val PREFS_NAME = "notification_settings"
        private const val BLOCK_NEW_APPS = "block_new_apps"
        private const val CALLS_IN_QUIET_HOURS = "calls_in_quiet_hours"
        private const val FOLLOW_SILENCE = "follow_iphone_silence"
        private const val KEEP_HISTORY = "keep_history"
        private const val PRIVACY = "privacy"
        private const val VIBRATION = "vibration"
        private const val QUIET_START = "quiet_start"
        private const val QUIET_END = "quiet_end"
        private const val RULE_PREFIX = "rule:"
        private const val APP_PREFIX = "app:"
    }
}
