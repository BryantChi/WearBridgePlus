package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.model.AncsNotification

/**
 * iPhone 換了編號之後重列的，是手錶上的哪一則。認得出來，在 iPhone 清掉時手錶才會跟著移除。
 *
 * 內容完全相同（見 [RedeliveryFilter.keyOf]），而且兩邊都剛好只有一則才算。認錯比認不出來嚴重，分不清就不動。
 * 不先配對，要移除或更新時才對照：之後卡片可能被滑掉或擠掉，iPhone 也可能再送來一則一樣的。
 * 內容只放在記憶體，服務重新啟動後就認不出之前的。
 *
 * @param listed 手錶上列出的卡片
 */
internal class Relisted(
    private val listed: () -> Set<Int>, private val unlisted: UnlistedNotice, private val cancel: (id: Int) -> Unit
) {
    /** 每張卡片的內容。滑掉的也還在，用的時候要再看 [listed]。 */
    val cards = HashMap<Int, String>()

    /**
     * 換編號之前就在手錶上、而且只有一則的。之後才收到的已經有編號，不必對照。
     * 有兩則以上就整輪分不清：之後滑掉或擠掉一張，剩下的可能是 iPhone 上沒有的那一則。
     */
    private var before = emptySet<String>()

    /** 每個編號第一次讀到的，包括對應不到的。null 表示沒有時間，不能比。 */
    private val contents = HashMap<Long, String?>()

    /** 放棄讀取的。它的內容可能和別則一樣。 */
    private val unread = HashSet<Long>()

    /** 還沒全部讀完就清掉的。 */
    private val cleared = mutableListOf<Long>()
    private var isComplete = false

    /** 新的工作階段，之前的編號全部失效。 */
    fun onConnected() {
        cards.keys.retainAll(listed())
        before = (cards.values + unlisted.contents).groupingBy { it }.eachCount().filterValues { it == 1 }.keys
        contents.clear()
        unread.clear()
        cleared.clear()
        isComplete = false
    }

    fun onShown(id: Int, notification: AncsNotification) {
        val content = RedeliveryFilter.keyOf(notification)
        if (content != null) cards[id] = content else cards -= id
    }

    /**
     * 讀到內容就要呼叫，不論要不要顯示。之後更新的不算，手錶上的是原本的內容：
     * 原本對應不到的，更新後可能剛好和別張卡片一樣，那也不是同一則。
     */
    fun onRead(notification: AncsNotification) {
        unread -= notification.uid
        if (notification.uid !in contents) contents[notification.uid] = RedeliveryFilter.keyOf(notification)
    }

    fun onUnread(uid: Long) {
        if (!isComplete) unread += uid // 全部讀完之後才到的是新的
    }

    /** iPhone 清掉了。還沒全部讀完時，不知道後面有沒有一樣的，等 [onAllRead] 再判斷。 */
    fun onCleared(uid: Long) {
        unread -= uid
        if (isComplete) cancelOnly(uid) else cleared += uid
    }

    /** 重列的都讀完了。 */
    fun onAllRead() {
        isComplete = true
        cleared.forEach(::cancelOnly)
        cleared.clear()
    }

    private fun cancelOnly(uid: Long) {
        val content = contentOf(uid) ?: return
        val withSame = cardsWith(content)
        if (withSame.size + unlisted.count(content) != 1) return
        unlisted.remove(content)
        withSame.forEach { card ->
            cancel(card)
            cards -= card
        }
    }

    /** 重列的 [uid] 是手錶上的哪一張。 */
    fun cardFor(uid: Long): Int? {
        val content = contentOf(uid) ?: return null
        return cardsWith(content).singleOrNull()?.takeIf { unlisted.count(content) == 0 }
    }

    /** 確定 iPhone 上只有這一則是這個內容才回傳。已經清掉的也算一則。 */
    private fun contentOf(uid: Long): String? = contents[uid]?.takeIf { content ->
        content in before && isComplete && unread.isEmpty() && contents.values.count { it == content } == 1
    }

    /** 一次清掉幾百則時，不能每一則都去問系統列出了哪些。 */
    private fun cardsWith(content: String): Collection<Int> =
        cards.filterValues { it == content }.keys.let { if (it.isEmpty()) it else it intersect listed() }
}
