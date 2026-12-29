package com.wearos.ancsbridge.ancs

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.wearos.ancsbridge.AncsApplication

/**
 * Receives notification action button presses (positive/negative)
 * and forwards them to AncsService for Control Point writing.
 * Also told when the user swipes a message away.
 */
class NotificationActionReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "NotifActionReceiver"
        const val ACTION_POSITIVE = "com.wearos.ancsbridge.ACTION_POSITIVE"
        const val ACTION_NEGATIVE = "com.wearos.ancsbridge.ACTION_NEGATIVE"
        private const val ACTION_DISMISSED = "com.wearos.ancsbridge.ACTION_DISMISSED"
        const val EXTRA_NOTIFICATION_UID = "notification_uid"
        const val EXTRA_SESSION_ID = "session_id"

        /**
         * Intent for a notification action button. It names this receiver explicitly:
         * the receiver is declared without an intent filter, so an implicit intent
         * (action + package only) matches nothing and the button silently does nothing.
         */
        fun intent(context: Context, action: String, notificationUid: Long, sessionId: Long): Intent =
            Intent(context, NotificationActionReceiver::class.java)
                .setAction(action)
                .putExtra(EXTRA_NOTIFICATION_UID, notificationUid)
                .putExtra(EXTRA_SESSION_ID, sessionId)

        /** 使用者滑掉訊息時由系統送出。 */
        fun dismissed(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, NotificationActionReceiver::class.java).setAction(ACTION_DISMISSED),
            PendingIntent.FLAG_IMMUTABLE
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_DISMISSED) {
            (context.applicationContext as AncsApplication).messageGroup.checkLater()
            return
        }

        val uid = intent.getLongExtra(EXTRA_NOTIFICATION_UID, -1)
        if (uid == -1L) {
            Log.w(TAG, "No notification UID in intent")
            return
        }

        val actionId = when (intent.action) {
            ACTION_POSITIVE -> 0
            ACTION_NEGATIVE -> 1
            else -> {
                Log.w(TAG, "Unknown action: ${intent.action}")
                return
            }
        }

        Log.d(TAG, "Notification action: uid=$uid actionId=$actionId")

        // Forward to service
        val serviceIntent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_PERFORM_NOTIFICATION_ACTION
            putExtra(EXTRA_NOTIFICATION_UID, uid)
            putExtra(EXTRA_SESSION_ID, intent.getLongExtra(EXTRA_SESSION_ID, -1))
            putExtra(AncsService.EXTRA_ACTION_ID, actionId)
        }
        context.startService(serviceIntent)
    }
}
