package com.wearos.ancsbridge

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.res.Configuration
import com.wearos.ancsbridge.ble.AncsConstants

class AncsApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    /** 切換手錶語言時，更新系統設定裡顯示的頻道名稱。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)

        // Delete ALL old channel versions so settings take effect.
        // Android caches channel settings permanently once created.
        val oldVersions = listOf("", "_v2", "_v3", "_v4", "_v5", "_v6")
        val channelNames = listOf(
            "ancs_service", "ancs_incoming_call", "ancs_messages",
            "ancs_email", "ancs_social", "ancs_schedule", "ancs_other"
        )
        for (v in oldVersions) {
            for (name in channelNames) {
                manager.deleteNotificationChannel("$name$v")
            }
        }

        fun channel(id: String, name: Int, description: Int, importance: Int) =
            NotificationChannel(id, getString(name), importance).also { it.description = getString(description) }

        val high = NotificationManager.IMPORTANCE_HIGH
        val low = NotificationManager.IMPORTANCE_LOW

        manager.createNotificationChannel(
            channel(CHANNEL_SERVICE, R.string.channel_service, R.string.channel_service_desc, low)
        )
        manager.createNotificationChannel(
            channel(CHANNEL_INCOMING_CALL, R.string.channel_calls, R.string.channel_calls_desc, high).apply {
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
        manager.createNotificationChannel(
            channel(CHANNEL_MEDIA, R.string.channel_media, R.string.channel_media_desc, low)
        )

        // Channels use system defaults for vibration and sound — this ensures
        // the app respects the user's watch-level vibration/sound settings and
        // gets proper heads-up/overlay display. No manual overrides.
        val alerting = listOf(
            Triple(CHANNEL_MESSAGES, R.string.channel_messages, R.string.channel_messages_desc),
            Triple(CHANNEL_EMAIL, R.string.channel_email, R.string.channel_email_desc),
            Triple(CHANNEL_SOCIAL, R.string.channel_social, R.string.channel_social_desc),
            Triple(CHANNEL_SCHEDULE, R.string.channel_schedule, R.string.channel_schedule_desc),
            Triple(CHANNEL_OTHER, R.string.channel_other, R.string.channel_other_desc)
        )
        for ((id, name, description) in alerting) {
            manager.createNotificationChannel(
                channel(id, name, description, high).apply {
                    if (id == CHANNEL_SCHEDULE) setBypassDnd(true)
                }
            )
        }
    }

    companion object {
        // Channel IDs are versioned — bump the suffix when changing channel settings
        // because Android caches channel settings permanently once created.
        private const val CHANNEL_VERSION = "v7"
        const val CHANNEL_SERVICE = "ancs_service_$CHANNEL_VERSION"
        const val CHANNEL_INCOMING_CALL = "ancs_incoming_call_$CHANNEL_VERSION"
        const val CHANNEL_MESSAGES = "ancs_messages_$CHANNEL_VERSION"
        const val CHANNEL_EMAIL = "ancs_email_$CHANNEL_VERSION"
        const val CHANNEL_SOCIAL = "ancs_social_$CHANNEL_VERSION"
        const val CHANNEL_SCHEDULE = "ancs_schedule_$CHANNEL_VERSION"
        const val CHANNEL_OTHER = "ancs_other_$CHANNEL_VERSION"
        const val CHANNEL_MEDIA = "ancs_media_$CHANNEL_VERSION"

        fun channelForCategory(categoryId: Int): String = when (categoryId) {
            AncsConstants.CATEGORY_INCOMING_CALL -> CHANNEL_INCOMING_CALL
            AncsConstants.CATEGORY_MISSED_CALL -> CHANNEL_MESSAGES
            AncsConstants.CATEGORY_VOICEMAIL -> CHANNEL_MESSAGES
            AncsConstants.CATEGORY_SOCIAL -> CHANNEL_SOCIAL
            AncsConstants.CATEGORY_SCHEDULE -> CHANNEL_SCHEDULE
            AncsConstants.CATEGORY_EMAIL -> CHANNEL_EMAIL
            AncsConstants.CATEGORY_NEWS -> CHANNEL_OTHER
            AncsConstants.CATEGORY_HEALTH_FITNESS -> CHANNEL_OTHER
            AncsConstants.CATEGORY_BUSINESS_FINANCE -> CHANNEL_OTHER
            AncsConstants.CATEGORY_LOCATION -> CHANNEL_OTHER
            AncsConstants.CATEGORY_ENTERTAINMENT -> CHANNEL_OTHER
            else -> CHANNEL_OTHER
        }
    }
}
