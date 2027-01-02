package com.wearos.ancsbridge.ancs

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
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

    internal val relisted = Relisted({ listed.keys }, unlisted) {
        cancelId(it)
        group.checkLater()
    }

    /** 已經要求移除的。系統還沒處理時它們仍查得到，不能再移除並多算一次。 */
    private val pushedOut = HashSet<Int>()

    private class Posted(val notification: Notification, val at: Long)

    /**
     * 貼出後還沒在系統的清單上看到的。不算進去的話會少移除幾則，超過系統的上限後，新訊息會被直接丟掉。
     * 看到了就不再記，之後滑掉的才會馬上空出位置。
     */
    private val posted = HashMap<Int, Posted>()

    // 系統自動併組時會用本 App 的名義多貼一則摘要，它有 tag，App 自己貼的沒有
    private val visible: Map<Int, Notification>
        get() = manager.activeNotifications.filter { it.id >= FIRST_ID && it.tag == null && it.id !in pushedOut }
            .associate { it.id to it.notification }

    private val listed: Map<Int, Notification>
        get() {
            val visible = visible
            val now = SystemClock.uptimeMillis()
            posted.entries.removeAll { (id, new) ->
                // 排序時間相同才是同一份，更新還沒處理完時，看到的是舊的。
                // 被系統丟掉或馬上滑掉的永遠不會出現，不能一直佔著位置
                visible[id]?.rank == new.notification.rank || now - new.at >= MessageGroup.GIVE_UP_MS
            }
            return visible + posted.mapValues { it.value.notification }
        }

    /** 接在還留著的通知後面，服務重新啟動後也不會重複。 */
    private var nextId = (listed.keys.maxOrNull() ?: (FIRST_ID - 1)) + 1

    init {
        // 服務停止期間，最後一則訊息可能已經不在了；被系統結束時留下的通話也可能早就掛斷，它滑不掉
        cancelOngoing()
    }

    /** 新的連線，之前的 iPhone 編號全部失效。 */
    fun onConnected() {
        ids.clear()
        unlisted.onConnected()
        relisted.onConnected()
    }

    /** 同一次連線內，同一個編號再次顯示就是更新。重列過的，更新的是原本那一張。 */
    fun idFor(uid: Long): Int = ids.getOrPut(uid) { relisted.cardFor(uid) ?: nextId++ }

    /**
     * 系統限制每個 App 的通知數量，放滿時移除最舊的。
     * 依 [rank] 而不是依顯示的順序：補收的舊訊息比較晚才顯示，不能擠掉剛收到的。
     * 通話中的不移除，手錶上只有它能掛斷；但它一樣佔一個位置。
     */
    private fun makeRoomFor(ids: Set<Int>) {
        val others = (listed - ids).entries
        val leaving = others.filterNot { it.value.isOngoing }.sortedBy { it.value.rank }
            .take((others.size - capacity + ids.size).coerceAtLeast(0))
        leaving.forEach {
            manager.cancel(it.key)
            posted -= it.key
            pushedOut += it.key
        }
        // 提醒過的使用者已經知道了。每來一則就算一次的話，數字會一直增加，看起來像漏收
        val uids = this.ids.entries.associate { it.value to it.key }
        unlisted.add(
            leaving.filter { it.value.extras.getBoolean(MISSED) }.map { UnlistedNotice.Left(uids[it.key], relisted.cards[it.key]) }
        )
    }

    /**
     * @param alerts 會提醒的，放滿時當成現在才到的來比較，顯示的時間不變。iPhone 標示的可能早了幾小時，
     * 照它排的話，手錶才剛震動，下一則一到就被移除，使用者會找不到。
     * @param isMissed 斷線期間的，只列出來、沒有提醒。
     * @param isLast 後面沒有等著讀的。這時先更新卡片再貼訊息，跳出來的才會是訊息。
     */
    fun show(id: Int, builder: NotificationCompat.Builder, alerts: Boolean, isMissed: Boolean = false, isLast: Boolean = false) {
        pushedOut -= id
        makeRoomFor(setOf(id))
        if (isLast) updateUnlisted(isDone = true)
        group.add(id, builder)
        val notification = builder.build()
        val now = System.currentTimeMillis()
        // 行事曆的時間可能在未來，不能讓它一直排在新訊息前面
        // 提醒過的，安靜地更新後仍照提醒的時間排
        val quietRank = maxOf(minOf(notification.`when`, now), listed[id]?.rank ?: 0)
        notification.extras.putLong(RANK, if (alerts) now else quietRank)
        notification.extras.putBoolean(MISSED, isMissed)
        manager.notify(id, notification)
        posted[id] = Posted(notification, SystemClock.uptimeMillis())
        group.checkLater()
    }

    /**
     * 補收的 [missed] 裡放得下的，從舊到新。清單上比它們舊的先讓出位置，放不下的寫到卡片上，
     * 之後只要依序列出就好。剛提醒過的排在最新，不會被補收的擠掉。
     */
    fun choose(missed: List<MissedBatch.Message>): List<MissedBatch.Message> {
        if (missed.isEmpty()) return missed
        val others = listed - missed.mapNotNull { ids[it.notification.uid] }.toSet()
        val chosen = missed.sortedByDescending { it.time }.filterIndexed { newer, message ->
            newer + others.values.count { it.isOngoing || it.rank >= message.time } < capacity
        }
        makeRoomFor(chosen.map { idFor(it.notification.uid) }.toSet())
        unlisted.add(
            (missed - chosen.toSet()).map { UnlistedNotice.Left(it.notification.uid, RedeliveryFilter.keyOf(it.notification)) }
        )
        unlisted.update(isDone = true) { (others.values.map { it.`when` } + chosen.map { it.time }).min() }
        return chosen.reversed()
    }

    fun updateUnlisted(isDone: Boolean) = unlisted.update(isDone) { visible.values.minOfOrNull { it.`when` } }

    fun cancel(uid: Long) {
        ids.remove(uid)?.let(::cancelId)
        unlisted.remove(uid)
        relisted.onCleared(uid)
        group.checkLater()
    }

    /** 移除通話中的。 */
    fun cancelOngoing() {
        listed.filterValues { it.isOngoing }.keys.forEach(::cancelId)
        group.checkLater()
    }

    private fun cancelId(id: Int) {
        manager.cancel(id)
        posted -= id
    }

    fun cancelAll() {
        // 還看不到的可能是剛到的新訊息，不能一起清掉
        visible.keys.forEach(manager::cancel)
        unlisted.clear()
        group.checkLater()
    }

    /** 存在通知裡，服務重新啟動後也還在。沒有的是舊版貼的。 */
    private val Notification.rank get() = extras.getLong(RANK, `when`)

    /** 訊息都滑得掉，只有通話中的不行。 */
    private val Notification.isOngoing get() = flags and Notification.FLAG_ONGOING_EVENT != 0

    companion object {
        /**
         * 系統每個 App 最多 50 則，到了就直接丟掉新的，不留痕跡。另外最多有 8 則：服務狀態、說明卡、訊息的摘要、更新、
         * 運動、音樂、來電，與系統替沒有群組的自動多貼的摘要。同編號的更新處理到一半時會算兩次，所以再留 3 則的空間。
         */
        const val CAPACITY = 38

        private const val RANK = "wearbridge.rank"
        private const val MISSED = "wearbridge.missed"

        /** 更小的編號是服務狀態、來電、音樂等固定的通知。 */
        private const val FIRST_ID = 1000
    }
}
