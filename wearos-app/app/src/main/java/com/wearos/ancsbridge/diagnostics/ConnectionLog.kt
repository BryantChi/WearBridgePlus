package com.wearos.ancsbridge.diagnostics

import android.os.SystemClock
import kotlin.math.abs

/**
 * 同一瞬間的三種時間。手錶深度睡眠時 [elapsed] 照走、[uptime] 停住，兩者的差就是睡了多久；
 * App 的等待用的是 [uptime]，所以睡著時會跟著停住。[time] 給人看，使用者可能會改時間，不能拿來算間隔。
 * [elapsed] 與 [uptime] 在手錶重新開機後歸零。
 */
data class Moment(val time: Long, val elapsed: Long, val uptime: Long) {
    companion object {
        fun now() = Moment(System.currentTimeMillis(), SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
    }
}

/** 重複的事件合併成一筆：[at] 是最近一次，[firstTime] 是第一次。 */
data class DiagnosticEntry(
    val event: DiagnosticEvent,
    val at: Moment,
    val code: Int? = null,
    val count: Int = 1,
    val firstTime: Long = at.time
) {
    val time: Long get() = at.time
}

private const val MAX_SAME = 5
private const val CLOCK_TOLERANCE_MS = 30_000L

/** 這些事件之後是新的一段經過，前後的重複事件不能合併。 */
private val MILESTONES = setOf(
    DiagnosticEvent.SERVICE_STARTED, DiagnosticEvent.CONNECTED, DiagnosticEvent.DISCONNECTED,
    DiagnosticEvent.BLUETOOTH_OFF, DiagnosticEvent.BLUETOOTH_ON
)

/**
 * 新的事件要併入 [log] 的哪一筆；null 表示要另外列一筆。
 *
 * 連續相同的一定合併（例如無法廣播時一直重試）。中間隔著別的事件時，前 [MAX_SAME] 次分開列，才看得出每次主動連線
 * 相隔多久；之後就合併，否則陌生裝置反覆連入、其他手錶整天每 15 分鐘找一次，會把斷線當時的紀錄擠掉。
 * 重新廣播每分鐘都有一次，而且只看次數與最後時間，所以同一段等待一律合併。
 */
internal fun repeatIndex(log: List<DiagnosticEntry>, event: DiagnosticEvent, code: Int?): Int? {
    fun isSame(entry: DiagnosticEntry) = entry.event == event && entry.code == code
    if (event == DiagnosticEvent.SERVICE_STARTED) return null
    if (log.firstOrNull()?.let(::isSame) == true) return 0
    val same = log.takeWhile { it.event !in MILESTONES }.withIndex().filter { isSame(it.value) }
    val newest = same.firstOrNull()?.index ?: return null
    val isSameWait = event == DiagnosticEvent.ADVERTISING_AGAIN && log.take(newest).none { it.event == DiagnosticEvent.ADVERTISING }
    return if (isSameWait || same.size >= MAX_SAME) newest else null
}

/** 第 [index] 筆和前一筆，兩者都在同一次啟動之內；否則為 null，因為開機後時鐘歸零，不能相減。 */
private fun List<DiagnosticEntry>.withPrevious(index: Int): Pair<Moment, Moment>? {
    val entry = this[index]
    val previous = getOrNull(index + 1) ?: return null
    val isUnrelated = entry.event == DiagnosticEvent.SERVICE_STARTED || entry.event == DiagnosticEvent.PROCESS_ENDED ||
        previous.event == DiagnosticEvent.PROCESS_ENDED || entry.at.elapsed < previous.at.elapsed
    return if (isUnrelated) null else previous.at to entry.at
}

/** 從前一筆到第 [index] 筆之間，手錶深度睡眠了幾毫秒；算不出來時為 null。清單是新的在前。 */
fun List<DiagnosticEntry>.sleptBefore(index: Int): Long? =
    withPrevious(index)?.let { (previous, at) -> sleptBetween(previous, at) }

fun sleptBetween(from: Moment, to: Moment): Long = ((to.elapsed - from.elapsed) - (to.uptime - from.uptime)).coerceAtLeast(0)

/** 從前一筆到第 [index] 筆之間，手錶的時間被調整過，顯示的時間不能直接相減。系統自動校時差一點點不算。 */
fun List<DiagnosticEntry>.clockChangedBefore(index: Int): Boolean =
    withPrevious(index)?.let { (previous, at) ->
        abs((at.time - previous.time) - (at.elapsed - previous.elapsed)) > CLOCK_TOLERANCE_MS
    } == true
