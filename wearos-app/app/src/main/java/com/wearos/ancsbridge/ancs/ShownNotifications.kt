package com.wearos.ancsbridge.ancs

import android.app.NotificationManager
import android.content.Context
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

/**
 * 手錶上列出的 iPhone 通知。
 *
 * iPhone 每次連線都從頭編號，所以不能拿它的編號當手錶的通知 ID：重新連上後，新訊息會蓋掉還沒看的舊訊息，
 * iPhone 清除某一則時也會移除到別則。每一則都配發新的 ID，iPhone 的編號只在這次連線內用來對照。
 *
 * 列出了哪些直接問系統，不自己記：使用者滑掉、服務重新啟動，App 都不會收到通知。
 */
class ShownNotifications(
    context: Context,
    private val capacity: Int,
    private val group: MessageGroup
) {

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val unlisted = UnlistedNotice(context, group)
    private val ids = HashMap<Long, Int>()

    /** 已經要求移除的。系統還沒處理時它們仍查得到，不能再移除並多算一次。 */
    private val pushedOut = HashSet<Int>()

    // 系統自動併組時會用本 App 的名義多貼一則摘要，它有 tag，App 自己貼的沒有
    private val listed
        get() = manager.activeNotifications.filter { it.id >= FIRST_ID && it.tag == null && it.id !in pushedOut }

    /** 接在還留著的通知後面，服務重新啟動後也不會重複。 */
    private var nextId = (listed.maxOfOrNull { it.id } ?: (FIRST_ID - 1)) + 1

    init {
        // 服務停止期間，最後一則訊息可能已經不在了
        group.checkLater()
    }

    /** 新的連線，之前的 iPhone 編號全部失效。 */
    fun onConnected() = ids.clear()

    /** 同一次連線內，同一個編號再次顯示就是更新。 */
    fun idFor(uid: Long): Int = ids.getOrPut(uid) { nextId++ }

    /** 已經放滿，而且全部都比 [time] 新。 */
    fun isFullOfNewerThan(time: Long): Boolean = listed.let { all -> all.size >= capacity && all.all { it.rank > time } }

    /**
     * 系統限制每個 App 的通知數量，放滿時移除最舊的。
     * 依 [rank] 而不是依顯示的順序：補收的舊訊息比較晚才顯示，不能擠掉剛收到的。
     */
    private fun makeRoomFor(id: Int) {
        val others = listed.filter { it.id != id }
        val leaving = others.sortedBy { it.rank }.take((others.size - capacity + 1).coerceAtLeast(0))
        leaving.forEach { manager.cancel(it.id) }
        pushedOut += leaving.map { it.id }
        // 提醒過的使用者已經知道了。每來一則就算一次的話，數字會一直增加，看起來像漏收
        unlisted.add(leaving.count { it.notification.extras.getBoolean(MISSED) })
    }

    /**
     * @param alerts 會提醒的，放滿時當成現在才到的來比較，顯示的時間不變。iPhone 標示的可能早了幾小時，
     * 照它排的話，手錶才剛震動，下一則一到就被移除，使用者會找不到。
     * @param isMissed 斷線期間的，只列出來、沒有提醒。
     * @param isLast 後面沒有等著讀的。這時先更新卡片再貼訊息，跳出來的才會是訊息。
     */
    fun show(id: Int, builder: NotificationCompat.Builder, alerts: Boolean, isMissed: Boolean = false, isLast: Boolean = false) {
        pushedOut -= id
        makeRoomFor(id)
        if (isLast) updateUnlisted(isDone = true)
        group.add(id, builder)
        val notification = builder.build()
        val now = System.currentTimeMillis()
        // 行事曆的時間可能在未來，不能讓它一直排在新訊息前面
        notification.extras.putLong(RANK, if (alerts) now else minOf(notification.`when`, now))
        notification.extras.putBoolean(MISSED, isMissed)
        manager.notify(id, notification)
        group.checkLater()
    }

    /** 補收的這一則比清單上的都舊，放不下。 */
    fun skipMissed() = unlisted.add(1)

    fun updateUnlisted(isDone: Boolean) = unlisted.update(isDone) { listed.minOfOrNull { it.notification.`when` } }

    fun cancel(uid: Long) {
        ids.remove(uid)?.let(manager::cancel)
        group.checkLater()
    }

    fun cancelAll() {
        listed.forEach { manager.cancel(it.id) }
        unlisted.clear()
        group.checkLater()
    }

    /** 存在通知裡，服務重新啟動後也還在。沒有的是舊版貼的。 */
    private val StatusBarNotification.rank get() = notification.extras.getLong(RANK, notification.`when`)

    private companion object {
        const val RANK = "wearbridge.rank"
        const val MISSED = "wearbridge.missed"

        /** 更小的編號是服務狀態、來電、音樂等固定的通知。 */
        const val FIRST_ID = 1000
    }
}
