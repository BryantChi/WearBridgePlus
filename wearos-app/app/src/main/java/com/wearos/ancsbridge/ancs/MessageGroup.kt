package com.wearos.ancsbridge.ancs

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R

/**
 * 訊息所屬的通知群組。
 *
 * Android 16 起，群組沒有摘要（代表整個群組的通知）的話，系統會在 3 秒後強制併組，並把訊息重貼一次，
 * 小米 Watch 5 就對同一則再提醒一次。所以所有訊息放在同一個群組，由 App 自己貼摘要。
 * 不設群組也不行：從第 2 則起，系統會在提醒之前就併組並靜音。
 *
 * 較舊的 Android 不會強制併組，維持每則各自一組。
 *
 * 服務、通知按鈕的接收器與畫面共用同一個，只在主執行緒使用。
 */
class MessageGroup(private val context: Context) {

    private val needsSummary = Build.VERSION.SDK_INT >= ANDROID_16
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable(::removeLoneSummary)
    private var removedAt: Long? = null
    private var postedAt: Long? = null
    private var messageAt: Long? = null
    private var changedAt: Long? = null

    /** 貼出訊息之前呼叫。 */
    fun add(id: Int, builder: NotificationCompat.Builder) {
        builder.setGroup(groupOf(id)).setDeleteIntent(NotificationActionReceiver.dismissed(context))
        if (!needsSummary) {
            builder.setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_ALL)
            return
        }
        postSummaryIfMissing()
        messageAt = SystemClock.uptimeMillis()
        // 交給摘要提醒的話，系統會把訊息靜音
        builder.setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
    }

    /** 較舊的 Android 各自一組，系統才不會自動併組並靜音。 */
    private fun groupOf(id: Int) = if (needsSummary) GROUP else "${GROUP}_$id"

    /**
     * 最後一則訊息消失後，摘要不會自己離開，清單會留下一張空的卡片；3 秒後系統還會把它併組，
     * 改成一般通知。所以訊息有任何變動，或可能有變動時，都呼叫這裡。
     *
     * 不能當場決定：貼出與取消都要等系統處理，馬上查詢會漏掉剛貼出的，也會看到剛取消的。
     * 而取消摘要時，系統會連同群組裡的訊息一起取消，剛到的那一則就無聲無息地消失了。
     * 所以每次變動都重新計時，等到安靜下來才檢查；剛貼過訊息時要等得更久，見 [PROCESSED_MS]。
     *
     * 「還有幾則沒有列出」的卡片也一樣，不能在訊息都離開後單獨留下。
     */
    fun checkLater() {
        changedAt = SystemClock.uptimeMillis()
        handler.removeCallbacks(check)
        val untilProcessed = messageAt?.let { it + PROCESSED_MS - SystemClock.uptimeMillis() } ?: 0
        handler.postDelayed(check, maxOf(SETTLE_MS, untilProcessed))
    }

    private fun removeLoneSummary() {
        val listed = manager.activeNotifications.filter { it.tag == null }
        if (needsSummary && listed.none { it.id == NOTIFICATION_ID }) {
            // 摘要比訊息先貼，連它都看不到，代表系統可能還沒處理，不能當成沒有訊息。
            // 訊息也可能在系統恢復前就被清除，那時不會再有變動，所以自己再看幾次
            if (isWithin(GIVE_UP_MS, postedAt)) checkLater()
            return
        }
        val others = setOf(NOTIFICATION_ID, UnlistedNotice.NOTIFICATION_ID)
        if (listed.any { it.id !in others && it.notification.group == groupOf(it.id) }) {
            // 訊息的移除可能還在排隊
            if (isWithin(PROCESSED_MS, changedAt)) handler.postDelayed(check, SETTLE_MS)
            return
        }
        manager.cancel(UnlistedNotice.NOTIFICATION_ID)
        manager.cancel(NOTIFICATION_ID)
        removedAt = SystemClock.uptimeMillis()
    }

    /** 重貼可能多提醒一次，所以只貼一次；也要比訊息先貼，跳出來的才會是訊息。 */
    private fun postSummaryIfMissing() {
        // 剛貼的還不在清單上，或清單上還是被它取代的那一則。這時再取消一次，會取消到新的摘要，連帶取消訊息
        if (isWithin(PROCESSED_MS, postedAt)) return
        val listed = manager.activeNotifications.find { it.id == NOTIFICATION_ID && it.tag == null }
        // 剛取消的摘要可能還在清單上，不能算數
        if (listed != null && !isWithin(PROCESSED_MS, removedAt)) {
            if (listed.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            // 已經被系統改成一般通知。直接重貼的話，系統會再拿掉它的摘要身分，所以要先取消。
            // 它不再是摘要，取消時不會連帶取消訊息
            manager.cancel(NOTIFICATION_ID)
        }
        val summary = NotificationCompat.Builder(context, AncsApplication.CHANNEL_QUIET)
            .setSmallIcon(R.drawable.ic_notification_default)
            .setContentTitle(context.getString(R.string.app_name))
            .setGroup(GROUP)
            .setGroupSummary(true)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            .setOnlyAlertOnce(true)
            // 和系統自動產生的摘要一樣
            .setLocalOnly(true)
        manager.notify(NOTIFICATION_ID, summary.build())
        postedAt = SystemClock.uptimeMillis()
    }

    private fun isWithin(period: Long, time: Long?) = time != null && SystemClock.uptimeMillis() - time < period

    companion object {
        const val NOTIFICATION_ID = 995
        private const val GROUP = "ancs"
        private const val ANDROID_16 = 36 // 目前的 compileSdk 還沒有這個常數

        /**
         * 訊息消失後多久檢查。要趕在系統 3 秒後處理落單的摘要之前，
         * 點開通知到畫面出現也要時間，所以不能太接近 3 秒。
         */
        private const val SETTLE_MS = 1_000L

        /**
         * 貼出或取消之後，過多久才能相信清單。系統的主執行緒忙碌時，剛貼的完全查不到，
         * 小米 Watch 5 的記錄裡最久 1.51 秒。超過 2 秒是已知的極限：清單上還有舊的摘要、
         * 沒有別的訊息時，新訊息仍可能連同摘要一起被取消。清除最後一則時卡住這麼久，
         * 則會留下空的卡片，到下一次變動才清掉。
         */
        const val PROCESSED_MS = 2_000L

        /** 貼出這麼久摘要還沒列出就不再等，避免一直耗電。 */
        private const val GIVE_UP_MS = 10_000L
    }
}
