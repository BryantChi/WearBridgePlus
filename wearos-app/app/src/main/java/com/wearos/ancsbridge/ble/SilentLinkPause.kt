package com.wearos.ancsbridge.ble

import android.os.SystemClock

/**
 * 接通了，iPhone 卻一直不回應訂閱時，隔多久才再接一次。
 *
 * iPhone 就在旁邊，放掉後約 2 秒又會連回來，再等 20 秒沒有回應又放掉，一小時約 170 次，非常耗電。
 *
 * 只有剛發生沒有回應時才休息，平常斷線後的重新連線不受影響，即使次數還沒歸零。
 * 訂閱成功不算好了，[reset] 要等真的收到通知或查證成功才呼叫。
 */
class SilentLinkPause {

    private var silent = 0
    private var until = 0L

    val remainingMs: Long get() = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0)

    fun onSilent() {
        until = SystemClock.elapsedRealtime() + PAUSES_MS.getOrElse(silent++) { PAUSES_MS.last() }
    }

    /** 使用者按了「重新連線」，或藍牙重新開啟：馬上再試，但次數不歸零。 */
    fun skip() {
        until = 0
    }

    fun reset() {
        silent = 0
        until = 0
    }

    private companion object {
        /** 前兩次不等：偶爾一次沒有回應，或小米 Watch 5 的 iPhone 換了位址時，馬上再接通常就好。 */
        val PAUSES_MS = listOf(0L, 0L, 1L, 2L, 4L, 8L, 15L).map { it * 60_000 }
    }
}
