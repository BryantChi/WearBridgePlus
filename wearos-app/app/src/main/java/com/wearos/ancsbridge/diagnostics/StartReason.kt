package com.wearos.ancsbridge.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.wearos.ancsbridge.ancs.AncsService

/** 服務為什麼啟動。[code] 會存檔，不能更改。 */
enum class StartReason(val code: Int) {
    UNKNOWN(0),
    APP_OPENED(1),
    /** 使用者按了「重新連線」。 */
    RECONNECT(2),
    BOOT(3),
    UPDATE(4),
    /** 服務被結束後，系統依 START_STICKY 重新啟動。 */
    SYSTEM(5),
    PAIRING(6),
    /** 服務沒有在執行時，使用者按了通知按鈕等。 */
    OTHER(7)
}

/** 讀不到開機次數時為 null，之後就不判斷是開機還是更新。 */
fun readStartMarks(context: Context): StartMarks? {
    val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    if (bootCount < 0) return null
    return StartMarks(bootCount, context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime)
}

/** [before] 是上次啟動服務時的記號，[now] 是這次的。 */
fun startReason(intent: Intent?, before: StartMarks?, now: StartMarks?): StartReason {
    if (intent == null) return StartReason.SYSTEM
    return when (intent.action) {
        AncsService.ACTION_START -> StartReason.APP_OPENED
        AncsService.ACTION_CONNECT -> StartReason.PAIRING
        AncsService.ACTION_RECONNECT ->
            if (intent.getBooleanExtra(AncsService.EXTRA_ASKED_BY_USER, false)) StartReason.RECONNECT else bootOrUpdate(before, now)
        else -> StartReason.OTHER
    }
}

/** 開機與更新都由 BootReceiver 送出相同的要求，只能看哪一個記號變了。兩個都變或都沒變時不猜。 */
private fun bootOrUpdate(before: StartMarks?, now: StartMarks?): StartReason {
    if (before == null || now == null) return StartReason.UNKNOWN
    val isRebooted = before.bootCount != now.bootCount
    val isUpdated = before.updatedAt != now.updatedAt
    return when {
        isRebooted && !isUpdated -> StartReason.BOOT
        isUpdated && !isRebooted -> StartReason.UPDATE
        else -> StartReason.UNKNOWN
    }
}

/**
 * [since]（上次啟動服務）之後，程序第一次結束的時間與原因代碼（ApplicationExitInfo 的 REASON_*）。
 * 之後的程序可能只是為了檢查更新而啟動，和服務無關。系統另外附的說明文字不取，裡面可能有任何內容。
 */
@Suppress("TooGenericExceptionCaught") // 各家手錶的系統服務可能丟出不同的例外；查不到就不列，不能讓服務啟動失敗
fun lastExit(context: Context, since: Long): DiagnosticEntry? = try {
    context.getSystemService(ActivityManager::class.java)
        .getHistoricalProcessExitReasons(context.packageName, 0, 0)
        .filter { it.timestamp >= since }
        .minByOrNull { it.timestamp }
        ?.let { DiagnosticEntry(DiagnosticEvent.PROCESS_ENDED, Moment(it.timestamp, 0, 0), it.reason) }
} catch (_: RuntimeException) {
    null
}
