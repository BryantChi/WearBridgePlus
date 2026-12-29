package com.wearos.ancsbridge.ancs

/**
 * 手錶上目前的通知與它們的時間。系統限制每個 App 的通知數量，放滿時移除最舊的。
 * 依時間而不是依顯示的順序：補收的舊訊息比較晚才顯示，不能擠掉剛收到的。
 */
class ShownNotifications(private val capacity: Int) {

    private val times = LinkedHashMap<Int, Long>()

    val ids: List<Int> get() = times.keys.toList()

    /** 已經放滿，而且全部都比 [time] 新。 */
    fun isFullOfNewerThan(time: Long): Boolean = times.size >= capacity && times.values.all { it > time }

    /** 記下一則，回傳為了騰出位置而要移除的通知。同一個編號再次顯示是更新，不佔新的位置。 */
    fun add(id: Int, time: Long): List<Int> {
        times.remove(id)
        val evicted = times.entries.sortedBy { it.value }.take((times.size - capacity + 1).coerceAtLeast(0)).map { it.key }
        evicted.forEach(times::remove)
        times[id] = time
        return evicted
    }

    fun remove(id: Int) {
        times.remove(id)
    }

    fun clear() = times.clear()
}
