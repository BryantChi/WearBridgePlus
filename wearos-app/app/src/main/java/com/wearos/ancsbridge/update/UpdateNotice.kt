package com.wearos.ancsbridge.update

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.edit
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ui.MainActivity

private const val KEY_ANNOUNCED = "announced"

/** 「有新版本」的通知，點了會打開更新頁。 */
internal class UpdateNotice(private val context: Context, private val prefs: SharedPreferences) {

    private val manager = context.getSystemService(NotificationManager::class.java)

    /** 同一個版本只提醒一次，使用者滑掉之後不會每天再跳出來。 */
    fun show(release: Release) {
        val version = release.version.toString()
        if (prefs.getString(KEY_ANNOUNCED, null) == version) return
        prefs.edit { putString(KEY_ANNOUNCED, version) }
        val open = PendingIntent.getActivity(
            context,
            Updater.NOTIFICATION_ID,
            Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_SHOW_UPDATE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        manager.notify(
            Updater.NOTIFICATION_ID,
            Notification.Builder(context, AncsApplication.CHANNEL_QUIET)
                .setSmallIcon(R.drawable.ic_notification_default)
                .setContentTitle(context.getString(R.string.update_available, version))
                .setContentText(context.getString(R.string.update_notification))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
        )
    }

    fun cancel() = manager.cancel(Updater.NOTIFICATION_ID)
}
