package com.wearos.ancsbridge.notification

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class HistoryItem(
    val id: Int,
    val appName: String,
    val title: String,
    val message: String,
    val time: Long
)

/** 最近的通知。只放在記憶體、不寫入儲存空間，App 結束或手錶重新開機就會消失。 */
class NotificationHistory(private val capacity: Int = 50) {

    private val _items = MutableStateFlow<List<HistoryItem>>(emptyList())
    val items: StateFlow<List<HistoryItem>> = _items.asStateFlow()

    fun record(item: HistoryItem, enabled: Boolean) {
        if (!enabled) return clear()
        _items.value = (listOf(item) + _items.value.filter { it.id != item.id }).take(capacity)
    }

    /** 補收時清單放不下的，只有這裡看得到。照時間排進去；放不下時先去掉最舊的，不擠掉較新的。 */
    fun recordOlder(older: List<HistoryItem>, enabled: Boolean) {
        if (!enabled) return clear()
        val others = _items.value.filter { item -> older.none { it.id == item.id } }
        val kept = (others + older).sortedByDescending { it.time }.take(capacity).toSet()
        _items.value = older.filter { it in kept }.sortedByDescending { it.time }.fold(others.filter { it in kept }) { items, item ->
            val at = items.indexOfFirst { it.time < item.time }
            if (at < 0) items + item else items.take(at) + item + items.drop(at)
        }
    }

    fun clear() {
        _items.value = emptyList()
    }
}
