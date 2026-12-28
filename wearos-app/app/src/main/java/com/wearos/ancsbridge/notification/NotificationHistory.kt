package com.wearos.ancsbridge.notification

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class HistoryItem(
    val uid: Long,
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
        _items.value = (listOf(item) + _items.value.filter { it.uid != item.uid }).take(capacity)
    }

    fun clear() {
        _items.value = emptyList()
    }
}
