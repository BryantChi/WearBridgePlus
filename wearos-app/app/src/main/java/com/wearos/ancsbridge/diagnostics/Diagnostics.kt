package com.wearos.ancsbridge.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 只有固定的事件種類與數字代碼、沒有自由文字，因此通知內容不可能混進診斷資料。 */
enum class DiagnosticEvent {
    SERVICE_STARTED,
    CONNECTED,
    DISCONNECTED,
    CONNECTION_ERROR,
    BLUETOOTH_OFF,
    BLUETOOTH_ON,
    /** 手錶主動去連 iPhone；代碼是裝置種類。 */
    REACHED_OUT,
    /** 還沒接通就失敗；代碼是藍牙狀態碼，沒有代碼表示一直沒有回應。 */
    CONNECT_FAILED,
    /** 已配對的 iPhone 連進來；代碼是裝置種類。 */
    LINKED_IN,
    /** 連進來的位址不在配對清單裡；代碼是裝置種類。 */
    UNLISTED_LINKED_IN,
    /** 無法廣播；代碼是系統的錯誤碼。 */
    ADVERTISE_FAILED,
    NOTIFICATION_SHOWN,
    NOTIFICATION_FILTERED,
    NOTIFICATION_BACKLOG_SKIPPED,
    NOTIFICATION_READ_FAILED,
    INCOMING_CALL,
    ACTION_FAILED
}

data class DiagnosticEntry(val event: DiagnosticEvent, val time: Long, val code: Int? = null)

data class DiagnosticsState(
    val counts: Map<DiagnosticEvent, Int> = emptyMap(),
    /** 連線相關事件，新的在前。通知事件只計次，否則很快就會把連線紀錄擠掉 */
    val connectionLog: List<DiagnosticEntry> = emptyList(),
    val batteryAtStart: Int? = null
) {
    fun count(event: DiagnosticEvent): Int = counts[event] ?: 0
    val startedAt: Long? get() = connectionLog.lastOrNull { it.event == DiagnosticEvent.SERVICE_STARTED }?.time
}

class Diagnostics(private val capacity: Int = 40, private val clock: () -> Long = System::currentTimeMillis) {

    private val _state = MutableStateFlow(DiagnosticsState())
    val state: StateFlow<DiagnosticsState> = _state.asStateFlow()

    fun serviceStarted(batteryPercent: Int?) {
        _state.value = DiagnosticsState(batteryAtStart = batteryPercent)
        record(DiagnosticEvent.SERVICE_STARTED)
    }

    fun record(event: DiagnosticEvent, code: Int? = null) = _state.update { state ->
        state.copy(
            counts = state.counts + (event to state.count(event) + 1),
            connectionLog = if (event in CONNECTION_EVENTS) {
                trim(listOf(DiagnosticEntry(event, clock(), code)) + state.connectionLog.withoutRepeat(event, code))
            } else state.connectionLog
        )
    }

    /** 同一件事一直重複（例如無法廣播時每 15 秒重試）只留最近一次，才不會把前面的紀錄擠掉。 */
    private fun List<DiagnosticEntry>.withoutRepeat(event: DiagnosticEvent, code: Int?): List<DiagnosticEntry> {
        val last = firstOrNull()
        val isRepeat = last?.event == event && last.code == code && event != DiagnosticEvent.SERVICE_STARTED
        return if (isRepeat) drop(1) else this
    }

    /** 超過上限時保留最早的「服務啟動」，否則算不出已經執行多久。 */
    private fun trim(log: List<DiagnosticEntry>): List<DiagnosticEntry> =
        if (log.size <= capacity) log else log.take(capacity - 1) + log.last()

    private companion object {
        val CONNECTION_EVENTS = setOf(
            DiagnosticEvent.SERVICE_STARTED, DiagnosticEvent.CONNECTED, DiagnosticEvent.DISCONNECTED,
            DiagnosticEvent.CONNECTION_ERROR, DiagnosticEvent.BLUETOOTH_OFF, DiagnosticEvent.BLUETOOTH_ON,
            DiagnosticEvent.REACHED_OUT, DiagnosticEvent.CONNECT_FAILED, DiagnosticEvent.LINKED_IN,
            DiagnosticEvent.UNLISTED_LINKED_IN, DiagnosticEvent.ADVERTISE_FAILED
        )
    }
}
