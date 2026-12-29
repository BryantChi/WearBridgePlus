package com.wearos.ancsbridge.diagnostics

import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** 開過幾次機、App 何時更新。和上次啟動比較，就知道這次是開機還是更新造成的，不必看會被調整的時鐘。 */
data class StartMarks(val bootCount: Int, val updatedAt: Long)

data class SavedLog(val marks: StartMarks? = null, val log: List<DiagnosticEntry> = emptyList())

/**
 * 把連線紀錄存成檔案。[scope] 一次只能執行一件工作，寫入才會依照先後順序，也不會卡住主執行緒。
 *
 * 讀寫失敗都不處理也不寫進 log：診斷資料少一段沒關係，不能因此影響連線。
 */
class DiagnosticsStore(
    private val file: File,
    private val scope: CoroutineScope,
    private val write: (File, String) -> Unit = ::writeAtomically
) {
    private var queue = newQueue()

    /** 第一筆馬上寫，因為更新 App 時系統會直接結束程序；接著休息一下，期間累積的只寫最後的樣子。 */
    private fun newQueue() = Channel<SavedLog>(Channel.CONFLATED).also { queue ->
        scope.launch {
            for (saved in queue) {
                persist(saved)
                delay(MIN_GAP_MS)
            }
        }
    }

    private fun persist(saved: SavedLog) {
        try {
            if (saved.log.isEmpty()) AtomicFile(file).delete() else write(file, encode(saved))
        } catch (_: IOException) {
            // 下一筆紀錄會再寫一次完整的內容
        }
    }

    fun load(): SavedLog = try {
        decode(String(AtomicFile(file).readFully(), Charsets.US_ASCII))
    } catch (_: IOException) {
        SavedLog() // 第一次使用，或檔案讀不到
    }

    fun save(saved: SavedLog) {
        queue.trySend(saved)
    }

    /** 換一個新的佇列：還沒寫的舊紀錄跟著丟掉，才不會在清除之後又寫回去。也不必等上一次寫入後的休息時間。 */
    fun clear() {
        queue.cancel()
        queue = newQueue()
        save(SavedLog())
    }

    private companion object {
        const val MIN_GAP_MS = 2_000L
    }
}

/** 寫到一半被中斷時，保留原本的檔案。 */
private fun writeAtomically(file: File, text: String) {
    val atomic = AtomicFile(file)
    var stream: FileOutputStream? = null
    try {
        stream = atomic.startWrite()
        stream.write(text.toByteArray(Charsets.US_ASCII))
        atomic.finishWrite(stream)
    } catch (e: IOException) {
        atomic.failWrite(stream)
        throw e
    }
}

// 每行都以 END 結尾，截到一半的數字才不會被當成完整的
private const val FORMAT = "1"
private const val NONE = "-"
private const val END = ";"

private fun line(vararg values: Any?) = values.joinToString(" ", postfix = " $END") { it?.toString() ?: NONE }

private fun fields(line: String, count: Int): List<Long?>? {
    val parts = line.split(' ')
    if (parts.size != count + 1 || parts.last() != END) return null
    return parts.dropLast(1).map { part -> if (part == NONE) null else part.toLongOrNull() ?: return null }
}

/** 新的在前，和畫面的順序相同；檔案若被截斷，留下的是最近的。 */
internal fun encode(saved: SavedLog): String =
    (listOf(line(FORMAT, saved.marks?.bootCount, saved.marks?.updatedAt)) + saved.log.map { entry ->
        with(entry) { line(event.id, at.time, at.elapsed, at.uptime, count, firstTime, code) }
    }).joinToString("\n")

internal fun decode(text: String): SavedLog {
    val lines = text.lines()
    val header = fields(lines.first(), 3)
    if (header == null || header[0] != FORMAT.toLong()) return SavedLog()
    val (_, bootCount, updatedAt) = header
    val marks = if (bootCount != null && updatedAt != null) StartMarks(bootCount.toInt(), updatedAt) else null
    return SavedLog(marks, lines.drop(1).mapNotNull(::entry))
}

/** 看不懂的一行就略過，其他的還是有用。只有最後的代碼可以沒有。 */
private fun entry(line: String): DiagnosticEntry? {
    val values = fields(line, 7) ?: return null
    val code = values.last()
    val required = values.dropLast(1).filterNotNull()
    val event = DiagnosticEvent.entries.firstOrNull { it.id != null && it.id.toLong() == required.firstOrNull() }
    if (event == null || required.size != 6) return null
    val at = Moment(time = required[1], elapsed = required[2], uptime = required[3])
    return DiagnosticEntry(event, at, code?.toInt(), count = required[4].toInt(), firstTime = required[5])
}
