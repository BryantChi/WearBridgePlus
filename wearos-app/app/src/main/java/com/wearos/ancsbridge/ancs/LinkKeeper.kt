package com.wearos.ancsbridge.ancs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 手錶醒著時定期看一次收不收得到通知，照 [LinkCheck] 的決定去做。只在主執行緒使用。 */
internal class LinkKeeper(
    private val scope: CoroutineScope,
    private val probe: LinkProbe,
    private val isInCall: () -> Boolean,
    /** 還有通知在等內容。 */
    private val isReading: () -> Boolean
) {
    private val check = LinkCheck()
    private var checking: Job? = null

    /** 一直執行到取消為止。delay 在手錶睡著時停住，所以不會叫醒手錶。 */
    suspend fun watch() {
        while (true) {
            look()
            delay(LOOK_EVERY_MS)
        }
    }

    /** [isOpened]：使用者剛打開 App。 */
    fun look(isOpened: Boolean = false) {
        if (checking?.isActive == true) return
        if (check.nextStep(isReading(), isInCall(), isOpened) == LinkCheck.Step.CHECK) {
            checking = scope.launch { check.onChecked(probe.check()) }
        }
    }

    fun onSubscribed() = check.onSubscribed()

    fun onLost() {
        checking?.cancel()
        check.onLost()
    }

    /** 收到事件就是最好的證明，不必再問，也不能和接下來的讀取搶。 */
    fun onEvent() {
        checking?.cancel()
        check.onEvent()
    }

    private companion object {
        const val LOOK_EVERY_MS = 60_000L
    }
}
