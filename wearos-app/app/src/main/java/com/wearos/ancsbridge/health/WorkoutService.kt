package com.wearos.ancsbridge.health

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ui.MainActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** 運動期間讓 App 留在前景，螢幕關閉後仍能收到感測器資料。運動結束就自行停止。 */
class WorkoutService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val live = (application as AncsApplication).workouts.live
        val type = live.value?.workout?.type
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(type), foregroundTypes())
        } catch (_: SecurityException) {
            // 權限剛好被收回。系統會自行結束運動，紀錄由 WorkoutController 收尾
            stopSelf()
            return START_NOT_STICKY
        }
        lifecycleScope.launch {
            live.first { it == null }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun foregroundTypes(): Int {
        val health = ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        return if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) health or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else health
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun notification(type: WorkoutType?): Notification {
        val title = getString(type?.label ?: R.string.workout_other)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, AncsApplication.CHANNEL_WORKOUT)
            .setSmallIcon(R.drawable.ic_fitness)
            .setContentTitle(title)
            .setContentText(getString(R.string.workout_recording))
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setContentIntent(open)
            .setOngoing(true)
        OngoingActivity.Builder(this, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_fitness)
            .setTouchIntent(open)
            .setStatus(Status.Builder().addTemplate(title).build())
            .build()
            .apply(this)
        return builder.build()
    }

    companion object {
        /** 要小於 1000：1000 以上是 iPhone 通知使用的編號，重疊會互相覆蓋。 */
        const val NOTIFICATION_ID = 997

        /** Android 14 以上，沒有任何一項感測器權限就不能啟動健康類型的前景服務，硬要啟動會閃退。 */
        val REQUIRED_PERMISSIONS = listOf(Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.BODY_SENSORS)

        fun start(context: Context) {
            if (REQUIRED_PERMISSIONS.none { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) return
            ContextCompat.startForegroundService(context, Intent(context, WorkoutService::class.java))
        }
    }
}
