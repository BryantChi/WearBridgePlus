package com.wearos.ancsbridge.ancs

import android.os.SystemClock
import com.wearos.ancsbridge.diagnostics.Moment
import com.wearos.ancsbridge.model.AncsNotification
import com.wearos.ancsbridge.notification.HistoryItem

/**
 * 已經讀到、還沒列出的補收訊息。要讀到內容才知道時間，所以先留著，讀完再決定列出哪幾則，不必貼了又刪。
 *
 * 只放在記憶體。列出之前不能記成收過（[RedeliveryFilter] 與 [MissedMessages]）：
 * 程序這時被結束的話，下次連線還要補得回來。
 */
class MissedBatch {

    /**
     * @param receivedAt 收到事件的時間
     * @param historyItem 放不下時寫進通知紀錄的內容
     * @param show 列出這一則
     */
    class Message(
        val notification: AncsNotification, val receivedAt: Moment, val historyItem: () -> HistoryItem? = { null },
        val show: () -> Unit
    ) {
        /** 行事曆的時間可能在未來。補收的都是之前就有的，不能排在收到它之後才提醒的訊息前面。 */
        val time = minOf(AncsSession.parseDate(notification.date) ?: receivedAt.time, receivedAt.time)
    }

    private val messages = mutableListOf<Message>()
    private var since = 0L

    /** 只認得還在等的。已經列出的由 AncsService 自己的那一份負責。 */
    private var filter = RedeliveryFilter()

    fun isRedelivery(notification: AncsNotification, receivedAt: Long) = filter.isRedelivery(notification, receivedAt)

    fun add(message: Message) {
        if (messages.isEmpty()) since = SystemClock.elapsedRealtime()
        remove(message.notification.uid)
        messages += message
        filter.remember(message.notification, message.receivedAt.elapsed)
    }

    /** iPhone 移除了，或同一則已經有更新的內容。之後再送來的是新的一則，不能當成重送。 */
    fun remove(uid: Long) {
        if (!messages.removeAll { it.notification.uid == uid }) return
        filter = RedeliveryFilter()
        messages.forEach { filter.remember(it.notification, it.receivedAt.elapsed) }
    }

    /**
     * 可以列出的。每讀完一則都要呼叫：等到 [isDone]（全部讀完），或等了 [LONGEST_MS] 之後的第一次呼叫。
     *
     * 不用計時器。手錶睡著時計時會停住，而還沒讀完就表示後面還有要處理的，醒來後一定會再呼叫。
     * 睡著的時間也要算進去，所以用 elapsedRealtime。
     */
    fun take(isDone: Boolean): List<Message> {
        if (!isDone && SystemClock.elapsedRealtime() - since < LONGEST_MS) return emptyList()
        filter = RedeliveryFilter()
        return messages.toList().also { messages.clear() }
    }

    companion object {
        /** iPhone 上看過的舊通知也要逐則讀完才知道，通知很多時不能一直等。 */
        const val LONGEST_MS = 60_000L
    }
}
