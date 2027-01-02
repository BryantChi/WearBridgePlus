package com.wearos.ancsbridge.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 只有固定的事件種類與數字代碼、沒有自由文字，因此通知內容不可能混進診斷資料。
 *
 * 有 [id] 的是連線相關事件，會列入紀錄並存檔；其餘只計次，否則很快就會把連線紀錄擠掉。
 * [id] 寫在檔案裡，更新後還要讀得回來，所以不能更改，也不能重複使用。
 */
enum class DiagnosticEvent(val id: Int? = null) {
    /** 代碼是 [StartReason]。 */
    SERVICE_STARTED(1),
    CONNECTED(2),
    DISCONNECTED(3),
    CONNECTION_ERROR(4),
    BLUETOOTH_OFF(5),
    BLUETOOTH_ON(6),
    /** 手錶主動去連 iPhone；代碼是裝置種類。 */
    REACHED_OUT(7),
    /** 還沒接通就失敗；代碼是藍牙狀態碼，沒有代碼表示一直沒有回應。 */
    CONNECT_FAILED(8),
    /** 已配對的 iPhone 連進來；代碼是裝置種類。 */
    LINKED_IN(9),
    /** 連進來的位址不在配對清單裡；代碼是裝置種類。 */
    UNLISTED_LINKED_IN(10),
    /** 無法廣播；代碼是系統的錯誤碼。 */
    ADVERTISE_FAILED(11),
    /** 系統確認開始廣播，等 iPhone 連進來。 */
    ADVERTISING(12),
    /** 同一段等待中，停掉再重新廣播也成功了（每分鐘一次）。 */
    ADVERTISING_AGAIN(13),
    /** 主動連線的次數用完，之後只靠廣播等 iPhone。 */
    STOPPED_REACHING_OUT(14),
    /** App 的程序上次怎麼結束的；代碼是 ApplicationExitInfo 的 REASON_*。 */
    PROCESS_ENDED(15),
    /** iPhone 說它的服務改變了，App 接著會重新訂閱。 */
    SERVICES_CHANGED(16),
    /** 已連線卻收不到，或太久沒有新通知，App 自己重新訂閱；代碼是 [RenewalReason]。 */
    RENEWED(17),
    /** 問 iPhone 還收不收得到，結果是收不到；代碼是 LinkProbe.Result 的。 */
    CHECK_FAILED(18),
    /** 自動恢復的次數用完，已經提示使用者。 */
    RECOVERY_GAVE_UP(19),
    NOTIFICATION_SHOWN,
    NOTIFICATION_FILTERED,
    NOTIFICATION_BACKLOG_SKIPPED,
    NOTIFICATION_READ_FAILED,
    INCOMING_CALL,
    ACTION_FAILED
}

/** [code] 寫在檔案裡，不能更改。 */
enum class RenewalReason(val code: Int) { SAME_LINK(1), NEW_LINK(2), SAFETY_NET(3) }

/** 最近一次的時間。三個一起看，才分得出是沒有收到、收到了沒處理完，還是真的沒有通知。 */
enum class LastTime { EVENT_RECEIVED, EVENT_HANDLED, CHECK_PASSED }

data class DiagnosticsState(
    /** 這次啟動之後的次數；[startedAt] 與 [batteryAtStart] 也只屬於這次啟動。 */
    val counts: Map<DiagnosticEvent, Int> = emptyMap(),
    /** 連線相關事件，新的在前，包括以前幾次啟動留下的。 */
    val log: List<DiagnosticEntry> = emptyList(),
    /** null 表示這個程序還沒有啟動過服務。 */
    val startedAt: Moment? = null,
    val batteryAtStart: Int? = null,
    /** 只有時間，只留在記憶體。 */
    val lastTimes: Map<LastTime, Long> = emptyMap()
) {
    fun count(event: DiagnosticEvent): Int = counts[event] ?: 0
}

/** 只在主執行緒使用。[store] 為 null 時只留在記憶體。 */
class Diagnostics(
    private val capacity: Int = 100,
    private val store: DiagnosticsStore? = null,
    private val clock: () -> Moment = Moment::now
) {

    private val saved = store?.load() ?: SavedLog()
    private var isNewProcess = true

    /** 這次與上次啟動服務時的記號，用來分辨是開機還是更新。 */
    var marks: StartMarks? = null
        private set
    var previousMarks: StartMarks? = saved.marks
        private set
    private var savedAt = 0L

    private val _state = MutableStateFlow(DiagnosticsState(log = saved.log.take(capacity)))
    val state: StateFlow<DiagnosticsState> = _state.asStateFlow()

    /** [endedSince]：指定的時間之後，程序是怎麼結束的。只在新的程序裡查一次。 */
    fun serviceStarted(batteryPercent: Int?, marks: StartMarks? = null, endedSince: (Long) -> DiagnosticEntry? = { null }) {
        previousMarks = this.marks ?: previousMarks
        this.marks = marks
        val at = clock()
        val log = _state.value.log
        val lastStart = log.firstOrNull { it.event == DiagnosticEvent.SERVICE_STARTED } ?: log.lastOrNull()
        val ended = if (isNewProcess) lastStart?.let { endedSince(it.time) } else null
        isNewProcess = false
        _state.value = DiagnosticsState(log = listOfNotNull(ended) + log, startedAt = at, batteryAtStart = batteryPercent)
        record(DiagnosticEvent.SERVICE_STARTED, null, at)
    }

    /** 服務收到第一個要求時才知道原因，那時「服務啟動」已經列出來了。 */
    fun startedBecause(reason: StartReason) {
        val state = _state.value
        val start = state.log.indexOfFirst { it.event == DiagnosticEvent.SERVICE_STARTED }
        if (start < 0) return
        _state.value = state.copy(log = state.log.mapIndexed { i, entry -> if (i == start) entry.copy(code = reason.code) else entry })
        save(clock())
    }

    fun happened(kind: LastTime) {
        _state.value = _state.value.run { copy(lastTimes = lastTimes + (kind to clock().time)) }
    }

    fun record(event: DiagnosticEvent, code: Int? = null) = record(event, code, clock())

    private fun record(event: DiagnosticEvent, code: Int?, at: Moment) {
        val state = _state.value
        val counted = state.copy(counts = state.counts + (event to state.count(event) + 1))
        if (event.id == null) {
            _state.value = counted
            return
        }
        val repeated = repeatIndex(state.log, event, code)
        _state.value = counted.copy(
            log = if (repeated == null) {
                trim(listOf(DiagnosticEntry(event, at, code)) + state.log)
            } else {
                val earlier = state.log[repeated]
                listOf(earlier.copy(at = at, count = earlier.count + 1)) + state.log.filterIndexed { i, _ -> i != repeated }
            }
        )
        // 新的事件馬上寫；重複的只是次數與時間變了，隔一段時間寫一次就好，否則斷線一整天會一直寫
        if (repeated == null || at.elapsed - savedAt >= REPEAT_SAVE_MS) save(at)
    }

    private fun save(at: Moment) {
        savedAt = at.elapsed
        store?.save(SavedLog(marks, _state.value.log))
    }

    /** 計數與執行時間說的是正在執行的服務，不是留下來的紀錄，所以不受影響。 */
    fun clear() {
        _state.value = _state.value.copy(log = emptyList())
        store?.clear()
    }

    /** 超過上限時丟掉最舊的，但保留這次的「服務啟動」，否則看不出這次是怎麼啟動的。 */
    private fun trim(log: List<DiagnosticEntry>): List<DiagnosticEntry> {
        val kept = log.take(capacity)
        val start = log.firstOrNull { it.event == DiagnosticEvent.SERVICE_STARTED }
        return if (start == null || start in kept) kept else kept.dropLast(1) + start
    }

    private companion object {
        const val REPEAT_SAVE_MS = 15 * 60_000L
    }
}
