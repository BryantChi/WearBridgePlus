package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.model.AncsEvent
import com.wearos.ancsbridge.model.AncsNotification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

/**
 * 向 iPhone 讀取通知內容與 App 名稱，一次只允許一筆請求。
 *
 * ANCS 的回應沒有請求編號，只能靠「同時間只有一筆」來對應。這裡會等到回應收齊、
 * iPhone 回報錯誤、斷線或逾時，才送出下一筆，所以慢的回應不會混進別則通知，
 * 快的回應也不必多等固定時間。
 *
 * 所有方法都必須在同一個執行緒呼叫（AncsService 使用主執行緒）。
 */
class AncsRequester(
    private val responseTimeoutMs: Long = 5_000,
    private val writeControlPoint: suspend (ByteArray) -> Boolean
) {
    /** 等待中的請求：餵入 Data Source 資料，回應收齊時回傳結果，否則回傳 null。 */
    private class Pending(val result: CompletableDeferred<Any?>, val onData: (ByteArray) -> Any?)

    private val mutex = Mutex()
    private var pending: Pending? = null
    private val assembler = DataSourceAssembler()
    private val appNames = mutableMapOf<String, String>()

    /**
     * 問過而且有回答的 App，最近回答的在前。跨連線保留：App 的識別碼不像通知編號，重新連線後仍然有效，
     * 而且剛連上就收不到時，這次連線一個 App 都還沒見過。
     */
    val answeredApps: List<String> get() = answered.toList().asReversed()
    private val answered = LinkedHashSet<String>()

    enum class Answer { ANSWERED, SILENT, REJECTED, NOT_ASKED }

    suspend fun fetchNotification(event: AncsEvent): AncsNotification? {
        val attributes = buildList {
            add(AncsConstants.ATTR_APP_IDENTIFIER)
            add(AncsConstants.ATTR_TITLE)
            add(AncsConstants.ATTR_SUBTITLE)
            add(AncsConstants.ATTR_MESSAGE)
            add(AncsConstants.ATTR_DATE)
            if (event.hasPositiveAction) add(AncsConstants.ATTR_POSITIVE_ACTION_LABEL)
            if (event.hasNegativeAction) add(AncsConstants.ATTR_NEGATIVE_ACTION_LABEL)
        }
        val command = ControlPointWriter.buildGetNotificationAttributes(
            uid = event.notificationUid,
            hasPositiveAction = event.hasPositiveAction,
            hasNegativeAction = event.hasNegativeAction
        )
        return request(
            command,
            prepare = {
                assembler.expectNotificationAttributes(
                    uid = event.notificationUid,
                    requestedAttributes = attributes,
                    category = event.categoryId,
                    flags = event.eventFlags
                )
            },
            onData = assembler::onDataReceived
        ) as AncsNotification?
    }

    /** iPhone 上顯示的 App 名稱（會跟著 iPhone 的語言）。讀不到時回傳 null，下次會再問一次。 */
    suspend fun fetchAppName(appIdentifier: String): String? {
        appNames[appIdentifier]?.let { return it }
        askAppName(appIdentifier)
        return appNames[appIdentifier]
    }

    /** 一定去問 iPhone，不用記住的名稱：要知道的是它現在會不會回答。 */
    suspend fun ask(appIdentifier: String): Answer = askAppName(appIdentifier)

    private suspend fun askAppName(appIdentifier: String): Answer {
        val response = AppNameResponse(appIdentifier)
        var answer = Answer.NOT_ASKED
        val name = request(
            ControlPointWriter.buildGetAppAttributes(appIdentifier),
            prepare = {},
            onData = response::onDataReceived,
            onEnd = { answer = it }
        ) as String?
        if (name == null) return answer
        answered -= appIdentifier
        answered += appIdentifier
        if (name.isNotBlank()) appNames[appIdentifier] = name
        return answer
    }

    fun onDataSource(data: ByteArray) {
        val current = pending ?: return
        current.onData(data)?.let { current.result.complete(it) }
    }

    /** iPhone 拒絕了讀取請求（例如通知已被滑掉）。依規格，之後不會再有這筆的資料。 */
    fun onRequestRejected() {
        pending?.result?.complete(null)
    }

    /** 斷線後不會再有回應，等待中的請求立即結束。 */
    fun onLinkLost() {
        pending?.result?.complete(null)
    }

    private suspend fun request(
        command: ByteArray,
        prepare: () -> Unit,
        onData: (ByteArray) -> Any?,
        onEnd: (Answer) -> Unit = {}
    ): Any? = mutex.withLock {
        prepare()
        val current = Pending(CompletableDeferred(), onData)
        // 必須在寫入之前就緒：回應可能比寫入完成的 callback 更早到
        pending = current
        try {
            if (!writeControlPoint(command)) return@withLock null
            val value = withTimeoutOrNull(responseTimeoutMs) { current.result.await() }
            onEnd(
                when {
                    value != null -> Answer.ANSWERED
                    current.result.isCompleted -> Answer.REJECTED
                    else -> Answer.SILENT
                }
            )
            value
        } finally {
            pending = null
            assembler.reset()
        }
    }
}

/**
 * GetAppAttributes 的回應：
 * `[CommandID = 1] [AppIdentifier，以 NULL 結尾] [AttrID = 0] [長度，2 bytes LE] [顯示名稱]`
 */
internal class AppNameResponse(appIdentifier: String) {
    private val header = byteArrayOf(AncsConstants.COMMAND_GET_APP_ATTRIBUTES.toByte()) +
        appIdentifier.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
    private val buffer = ByteArrayOutputStream()

    fun onDataReceived(data: ByteArray): String? {
        buffer.write(data)
        val bytes = buffer.toByteArray()
        val compared = minOf(bytes.size, header.size)
        if (!bytes.copyOf(compared).contentEquals(header.copyOf(compared))) {
            buffer.reset() // 不是這筆請求的回應
            return null
        }
        val lengthAt = header.size + 1
        if (bytes.size < lengthAt + 2) return null
        val length = (bytes[lengthAt].toInt() and 0xFF) or ((bytes[lengthAt + 1].toInt() and 0xFF) shl 8)
        val start = lengthAt + 2
        if (bytes.size < start + length) return null
        return decodeUtf8Prefix(bytes.copyOfRange(start, start + length))
    }
}
