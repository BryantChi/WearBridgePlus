package com.wearos.ancsbridge.ancs

import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R

/**
 * 「還有幾則沒有列出」的卡片。補收的訊息超過清單上限時，較舊的會被擠掉，使用者要知道有這些。
 * 不能寫在群組摘要裡：Android 7 以上不顯示摘要的文字。
 *
 * 數字只存在卡片裡，不另外保存：使用者滑掉它、清除全部，或最後一則訊息離開時（見 [MessageGroup]），就從零開始。
 */
class UnlistedNotice(private val context: Context, private val group: MessageGroup) {

    private val manager = context.getSystemService(NotificationManager::class.java)

    /** 還沒寫到卡片上的，以及第一則是何時加進來的。 */
    private var waiting = 0
    private var waitingSince = 0L

    /**
     * 沒有列出的一則。
     * @param uid 這次工作階段的編號，換了就沒有了
     * @param content 用來認出重列的是不是這一則，只放在記憶體。null 表示認不出來，只算在數字裡
     */
    class Left(var uid: Long?, val content: String?)

    private val left = mutableListOf<Left>()

    private var posted = 0
    private var postedAt: Long? = null

    /** 剛貼的卡片可能還查不到，這時用自己記得的數字。 */
    private val number: Int
        get() = if (postedAt?.let { SystemClock.uptimeMillis() - it < MessageGroup.PROCESSED_MS } == true) {
            posted
        } else {
            manager.activeNotifications.find { it.id == NOTIFICATION_ID }?.notification?.extras?.getInt(NUMBER) ?: 0
        }

    fun add(added: List<Left>) {
        if (added.isEmpty()) return
        if (waiting == 0) {
            waitingSince = SystemClock.elapsedRealtime()
            if (number == 0) left.clear() // 使用者滑掉了卡片，數字從零開始
        }
        waiting += added.size
        left += added
    }

    /** iPhone 上已經清掉了，不必再去看。數字在下一次 [update] 才改。 */
    fun remove(uid: Long) {
        if (left.removeAll { it.uid == uid }) waiting--
    }

    fun remove(content: String) {
        if (left.removeAll { it.content == content }) waiting--
    }

    val contents: List<String> get() = left.mapNotNull { it.content }

    /** 沒有列出的有幾則是這個內容。 */
    fun count(content: String): Int = left.count { it.content == content }

    /** 之前的編號全部失效。 */
    fun onConnected() = left.forEach { it.uid = null }

    /**
     * 每讀完一則都要呼叫。一則一則更新沒有必要，也會用掉系統給 App 的更新次數，所以等到 [isDone]（全部讀完）才貼。
     * 不用計時器：手錶睡著時計時會停住，讀到訊息時卻一定醒著。新訊息一直來的話永遠讀不完，所以最多等 [MissedBatch.LONGEST_MS]。
     *
     * @param oldest 清單上最舊一則的時間，卡片排在它後面。null 表示清單是空的，只剩卡片沒有意義。
     */
    fun update(isDone: Boolean, oldest: () -> Long?) {
        if (waiting == 0 || !isDone && SystemClock.elapsedRealtime() - waitingSince < MissedBatch.LONGEST_MS) return
        val time = oldest()
        val total = number + waiting
        waiting = 0
        if (total <= 0) clear() else if (time != null) post(total, time - 1)
    }

    private fun post(number: Int, time: Long) {
        val text = context.getString(R.string.unlisted_text)
        val builder = NotificationCompat.Builder(context, AncsApplication.CHANNEL_QUIET)
            .setSmallIcon(R.drawable.ic_notification_default)
            .setContentTitle(context.getString(R.string.unlisted_title, number))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setWhen(time)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
        builder.extras.putInt(NUMBER, number)
        group.add(NOTIFICATION_ID, builder)
        // 交給摘要提醒，而摘要從不提醒，所以這張卡片一定是靜音的
        builder.setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
        manager.notify(NOTIFICATION_ID, builder.build())
        posted = number
        postedAt = SystemClock.uptimeMillis()
    }

    fun clear() {
        waiting = 0
        left.clear()
        postedAt = null
        manager.cancel(NOTIFICATION_ID)
    }

    companion object {
        const val NOTIFICATION_ID = 994
        private const val NUMBER = "wearbridge.unlisted"
    }
}
