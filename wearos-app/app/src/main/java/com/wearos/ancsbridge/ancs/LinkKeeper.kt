package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.Diagnostics
import com.wearos.ancsbridge.diagnostics.LastTime
import com.wearos.ancsbridge.diagnostics.RenewalReason
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 手錶醒著時定期看一次收不收得到通知，照 [LinkCheck] 的決定去做。只在主執行緒使用。 */
@Suppress("TooManyFunctions") // 一種事件一個，逐一轉給 LinkCheck
internal class LinkKeeper(
    private val scope: CoroutineScope,
    private val probe: LinkProbe,
    private val isInCall: () -> Boolean,
    /** 哪幾則通知在等內容。 */
    private val waiting: () -> Set<Long>,
    /** 重新訂閱。true：斷線重新連線；false：在同一條連線上。 */
    private val renew: (isNewLink: Boolean) -> Unit,
    private val diagnostics: () -> Diagnostics
) {
    private val check = LinkCheck()
    private var checking: Job? = null

    /** 能試的都試過了還是收不到，要請使用者處理。 */
    private val _isFailing = MutableStateFlow(false)
    val isFailing: StateFlow<Boolean> = _isFailing.asStateFlow()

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
        when (check.nextStep(waiting(), isInCall(), isOpened)) {
            LinkCheck.Step.CHECK -> checking = scope.launch { onChecked(probe.check()) }
            LinkCheck.Step.RENEW -> renewBecause(RenewalReason.SAFETY_NET)
            LinkCheck.Step.RESUBSCRIBE -> renewBecause(RenewalReason.SAME_LINK)
            LinkCheck.Step.RECONNECT -> renewBecause(RenewalReason.NEW_LINK)
            null -> Unit
        }
        update {} // 恢復的次數可能剛好用完
    }

    private fun renewBecause(reason: RenewalReason) {
        diagnostics().record(DiagnosticEvent.RENEWED, reason.code)
        renew(reason == RenewalReason.NEW_LINK)
    }

    private fun onChecked(result: LinkProbe.Result) {
        if (result.code != null) diagnostics().record(DiagnosticEvent.CHECK_FAILED, result.code)
        if (result == LinkProbe.Result.PASSED) diagnostics().happened(LastTime.CHECK_PASSED)
        update { onChecked(result) }
        // 馬上決定下一步。等下一次再看的話，手錶可能先睡著，晚好幾十分鐘
        checking = null
        look()
    }

    fun onSubscribed() = update { onSubscribed() }

    fun onLost() {
        checking?.cancel()
        update { onLost() }
    }

    /** 收到事件就是最好的證明，不必再問，也不能和接下來的讀取搶。 */
    fun onEvent(isPreExisting: Boolean) {
        checking?.cancel()
        diagnostics().happened(LastTime.EVENT_RECEIVED)
        update { onEvent(isPreExisting) }
    }

    fun onWaiting(isFirst: Boolean) = update { onWaiting(isFirst) }

    fun onRead(isPreExisting: Boolean) = update { onRead(isPreExisting) }

    fun onUnread(uid: Long) = update { onUnread(uid) }

    private inline fun update(change: LinkCheck.() -> Unit) {
        check.change()
        if (check.isFailing && !_isFailing.value) diagnostics().record(DiagnosticEvent.RECOVERY_GAVE_UP)
        _isFailing.value = check.isFailing
    }

    private companion object {
        const val LOOK_EVERY_MS = 60_000L
    }
}
