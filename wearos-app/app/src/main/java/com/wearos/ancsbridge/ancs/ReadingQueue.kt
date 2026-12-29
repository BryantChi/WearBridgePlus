package com.wearos.ancsbridge.ancs

import kotlinx.coroutines.channels.Channel

/**
 * 等著向 iPhone 讀取內容的通知。新的先讀，補收的舊通知有空才讀：重新連上時舊通知可能有上百則，
 * 不能讓剛收到的訊息排在後面。只能在同一個執行緒使用。
 */
class ReadingQueue<T> {
    private val new = ArrayDeque<T>()
    private val old = ArrayDeque<T>()
    private val added = Channel<Unit>(Channel.CONFLATED)

    fun add(item: T, isOld: Boolean) {
        (if (isOld) old else new).addLast(item)
        added.trySend(Unit)
    }

    suspend fun next(): T {
        while (true) {
            (new.removeFirstOrNull() ?: old.removeFirstOrNull())?.let { return it }
            added.receive()
        }
    }
}
