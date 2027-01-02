package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.diagnostics.Moment

/**
 * 判斷「已連線，卻收不到 iPhone 的通知」。何時查證只在這裡決定。
 *
 * 「藍牙已連線」不等於「收得到」：2027-01-02 曾連線 14 小時都沒有事件，原因未確認。安靜很久多半只是沒有通知，
 * 單看時間分不出來，所以先問 iPhone（[LinkProbe]）。
 *
 * 間隔用包含睡眠的時間，但只在手錶本來就醒著時才會來問，不會為此叫醒手錶。只在主執行緒使用，只記時間與次數。
 */
internal class LinkCheck(private val now: () -> Moment = Moment::now) {

    enum class Step {
        /** 問 iPhone，結果交給 [onChecked]。 */
        CHECK
    }

    /** null 表示現在沒有訂閱。 */
    private var subscribedAt: Moment? = null
    private var lastEventAt: Moment? = null
    private var lastCheckAt: Moment? = null

    /** 連續幾次查證失敗。 */
    private var failures = 0

    fun onSubscribed() {
        subscribedAt = now()
        failures = 0
    }

    fun onLost() {
        subscribedAt = null
    }

    /** 收到 iPhone 的事件。 */
    fun onEvent() {
        lastEventAt = now()
        failures = 0
    }

    fun onChecked(result: LinkProbe.Result) {
        lastCheckAt = now()
        when (result) {
            LinkProbe.Result.PASSED -> failures = 0
            LinkProbe.Result.NOT_SUBSCRIBED, LinkProbe.Result.NO_ANSWER -> failures++
            LinkProbe.Result.UNKNOWN -> Unit
        }
    }

    /**
     * 現在該做什麼，null 表示不必做。
     *
     * @param isReading 還有通知在等內容。這時不查證，免得和它搶
     * @param isInCall 響鈴或通話中。藍牙操作要留給接聽與掛斷，所以延後。
     * 但掛斷的事件也可能收不到，不能因此永遠不查
     * @param isOpened 使用者剛打開 App
     */
    fun nextStep(isReading: Boolean, isInCall: Boolean = false, isOpened: Boolean = false): Step? {
        val since = subscribedAt ?: return null
        if (isInCall && !hasPassed(latest(since, lastEventAt), LONGEST_CALL_MS)) return null
        if (isReading) return null
        return if (isCheckDue(since, isOpened)) Step.CHECK else null
    }

    private fun isCheckDue(since: Moment, isOpened: Boolean): Boolean {
        val check = lastCheckAt
        if (failures == 1 && check != null) return hasPassed(check, CHECK_AGAIN_MS)
        return hasPassed(latest(since, lastEventAt, check), if (isOpened) OPENED_MS else QUIET_MS)
    }

    private fun latest(vararg moments: Moment?) = moments.filterNotNull().maxBy { it.elapsed }

    private fun hasPassed(since: Moment, ms: Long) = now().elapsed - since.elapsed >= ms

    private companion object {
        /** 多久沒有任何事件就查證一次。只要讀一項設定、問一個問題，不必重新連線。 */
        const val QUIET_MS = 30 * 60_000L

        /** 使用者打開 App 時也查，但不能每開一次就查一次。 */
        const val OPENED_MS = 5 * 60_000L

        /** 通話中這麼久沒有任何事件，就照常查證。 */
        const val LONGEST_CALL_MS = 2 * 60 * 60_000L

        /** 第一次失敗後隔多久再確認。訊號差或系統忙碌只有幾秒，隔開才不會被同一次短暫的狀況算成兩次。 */
        const val CHECK_AGAIN_MS = 2 * 60_000L
    }
}
