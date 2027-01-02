package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.diagnostics.Moment

/**
 * 判斷「已連線，卻收不到 iPhone 的通知」。何時查證、何時恢復、最多幾次、何時告訴使用者，都只在這裡決定。
 *
 * 「藍牙已連線」不等於「收得到」：2027-01-02 曾連線 14 小時都沒有事件，原因未確認。安靜很久多半只是沒有通知，
 * 單看時間分不出來，所以先問 iPhone（[LinkProbe]），問得出問題才恢復。
 *
 * 恢復的次數跨連線計算，訂閱成功不歸零。否則「訂閱成功卻收不到」會一直重來，小米 Watch 5 的藍牙會卡死。
 *
 * 間隔用包含睡眠的時間，但只在手錶本來就醒著時才會來問，不會為此叫醒手錶。只在主執行緒使用，只記時間與次數。
 */
@Suppress("TooManyFunctions") // 計時與次數都只在這裡管理，拆開就分不清哪一個算數
internal class LinkCheck(private val now: () -> Moment = Moment::now) {

    enum class Step {
        /** 問 iPhone，結果交給 [onChecked]。 */
        CHECK,

        /** 保底：查不出問題，但太久沒有新通知，重新訂閱一次。 */
        RENEW,

        /** 確定收不到。先在同一條連線上重新訂閱，不行才斷線重連。 */
        RESUBSCRIBE,
        RECONNECT
    }

    /** null 表示現在沒有訂閱。 */
    private var subscribedAt: Moment? = null
    private var lastEventAt: Moment? = null
    private var lastLiveAt: Moment? = null
    private var lastCheckAt: Moment? = null
    private var isCheckedSinceSubscribing = false

    /** 連續幾次查證失敗。中間問不出來的不算，也不會中斷。 */
    private var failures = 0

    /** 最近一次就是失敗，不是問不出來。 */
    private var isLastFailed = false
    private var recoveries = 0
    private var lastRecoveryAt: Moment? = null
    private var renewals = 0

    /** 恢復的次數用完了還是收不到，該告訴使用者了。 */
    var isFailing = false
        private set

    /** 事件收得到、內容卻讀不到。這時收到事件或問得到 App 都不代表好了，要真的讀到一則新的。 */
    private var isReadingBroken = false

    /** 提示是因為讀不到內容，不是因為收不到。兩種要看到的證明不一樣。 */
    private var isFailingToRead = false
    private var waitingSince: Moment? = null
    private var unreadSince: Moment? = null

    /** 放棄讀取的是哪幾則。同一則一直更新又讀不到，可能只是那一則的問題，只算一次。 */
    private val unread = HashSet<Long>()

    fun onSubscribed() {
        subscribedAt = now()
        isCheckedSinceSubscribing = false
        failures = 0
        waitingSince = null
        unreadSince = null
        unread.clear()
    }

    fun onLost() {
        subscribedAt = null
    }

    /** 收到 iPhone 的事件。重列的舊通知只證明剛訂閱時收得到，不能當成恢復了。 */
    fun onEvent(isPreExisting: Boolean) {
        lastEventAt = now()
        failures = 0
        if (!isLive(isPreExisting)) return
        lastLiveAt = lastEventAt
        renewals = 0
        onReceiving()
    }

    /** 收得到了。之前讀不到內容的話，次數要等真的讀到才歸零，否則「收得到、讀不到」會一直重新連線。 */
    private fun onReceiving() {
        if (!isReadingBroken) onRecovered() else if (!isFailingToRead) isFailing = false
    }

    /** iOS 剛連上時重送的舊通知，不一定標成舊的。 */
    private fun isLive(isPreExisting: Boolean): Boolean {
        val since = subscribedAt ?: return false
        return !isPreExisting && now().elapsed - since.elapsed >= RELISTING_MS
    }

    private fun onRecovered() {
        recoveries = 0
        isFailing = false
        isReadingBroken = false
    }

    /** 有一則要讀內容。[isFirst]：前面沒有別的在等。 */
    fun onWaiting(isFirst: Boolean) {
        if (isFirst) waitingSince = now()
    }

    fun onRead(isPreExisting: Boolean) {
        waitingSince = now()
        unreadSince = null
        unread.clear()
        // 重列的讀得到，就不必再請使用者處理。次數不歸零：可能每次都只有剛連上時讀得到
        if (isLive(isPreExisting)) onRecovered() else if (isFailingToRead) isFailing = false
    }

    /** 有一則試了幾次都讀不到，放棄了。 */
    fun onUnread(uid: Long) {
        if (unread.isEmpty()) unreadSince = now()
        unread += uid
    }

    fun onChecked(result: LinkProbe.Result) {
        lastCheckAt = now()
        isCheckedSinceSubscribing = true
        isLastFailed = result == LinkProbe.Result.NOT_SUBSCRIBED || result == LinkProbe.Result.NO_ANSWER
        if (isLastFailed) failures++
        if (result == LinkProbe.Result.PASSED) {
            failures = 0
            onReceiving()
        }
    }

    /**
     * 現在該做什麼，null 表示不必做。回傳恢復或保底時就算用掉一次。
     *
     * @param waiting 哪幾則通知在等內容。這時不查證也不保底，免得和它搶
     * @param isInCall 響鈴或通話中。藍牙操作要留給接聽與掛斷，重新訂閱還會讓按鈕的編號失效，所以延後。
     * 但掛斷的事件也可能收不到，不能因此永遠不查
     * @param isOpened 使用者剛打開 App
     */
    fun nextStep(waiting: Set<Long>, isInCall: Boolean = false, isOpened: Boolean = false): Step? {
        val since = subscribedAt ?: return null
        if (isInCall && !hasPassed(latest(since, lastEventAt), LONGEST_CALL_MS)) return null
        if (isStuck(waiting)) {
            isReadingBroken = true
            return recover(isToRead = true)
        }
        if (waiting.isNotEmpty()) return null
        return when {
            isConfirmed() -> recover(isToRead = false)
            // 在查證之前：重新訂閱本來就會修好查得出來的問題。手錶醒得很短時一次只來得及做一件事，
            // 查證在前的話永遠輪不到保底
            isRenewalDue(since) -> Step.RENEW.also { renewals++ }
            isCheckDue(since, isOpened) -> Step.CHECK
            else -> null
        }
    }

    /** 一直沒有讀完任何一則。用醒著的時間：睡著時讀取也停住，不能一醒來就以為卡住了。 */
    private fun isStuck(waiting: Set<Long>): Boolean {
        fun Moment?.isLongAgo() = this != null && now().uptime - uptime >= STUCK_MS
        val isWaitingLong = waiting.isNotEmpty() && (waiting + unread).size >= UNREAD_TO_RECOVER && waitingSince.isLongAgo()
        return isWaitingLong || unread.size >= UNREAD_TO_RECOVER && unreadSince.isLongAgo()
    }

    /** 連續失敗，而且最近一次是在可以恢復之後查的。等了半小時的話，中途可能已經好了，不能照舊的結果斷線。 */
    private fun isConfirmed(): Boolean {
        val check = lastCheckAt ?: return false
        return failures >= FAILURES_TO_RECOVER && isLastFailed && check.elapsed >= recoverableAt
    }

    private val recoverableAt get() = (lastRecoveryAt?.elapsed ?: 0) + (RECOVERY_PAUSES_MS.getOrNull(recoveries) ?: 0)

    private fun isCheckDue(since: Moment, isOpened: Boolean): Boolean {
        val isInDoubt = recoveries > 0 || isFailing
        if (isInDoubt && !isCheckedSinceSubscribing) return hasPassed(since, RELISTING_MS)
        val check = lastCheckAt
        // 問不出來就回到平常的間隔，否則會每兩分鐘一直查下去
        if (isLastFailed && failures > 0 && check != null) {
            return if (failures < FAILURES_TO_RECOVER) hasPassed(check, CHECK_AGAIN_MS) else now().elapsed >= recoverableAt
        }
        return hasPassed(latest(since, lastEventAt, check), if (isOpened) OPENED_MS else QUIET_MS)
    }

    private fun isRenewalDue(since: Moment): Boolean {
        val pause = RENEWAL_PAUSES_MS.getOrNull(renewals) ?: return false
        return !isFailing && hasPassed(latest(since, lastLiveAt), pause)
    }

    private fun recover(isToRead: Boolean): Step? {
        if (recoveries >= RECOVERY_PAUSES_MS.size) {
            isFailing = true
            isFailingToRead = isToRead
            failures = 0
            return null
        }
        if (now().elapsed < recoverableAt) return null
        lastRecoveryAt = now()
        return if (recoveries++ == 0) Step.RESUBSCRIBE else Step.RECONNECT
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
        const val FAILURES_TO_RECOVER = 2

        /** 訂閱後這段時間內，iPhone 在重列舊通知。 */
        const val RELISTING_MS = 60_000L

        /** 第幾次恢復要和上一次隔多久。用完就不再試：每次都要重新連線，小米 Watch 5 可能會卡住。 */
        val RECOVERY_PAUSES_MS = listOf(0L, 0L, 30 * 60_000L)

        /** 保底。查證問不出「iPhone 會不會推送」，只能重新訂閱。每次都要把通知中心重讀一遍，所以只做兩次。 */
        val RENEWAL_PAUSES_MS = listOf(3 * 60 * 60_000L, 6 * 60 * 60_000L)

        /** 一則讀取失敗到放棄約 18 秒；大量補收時也一直有進展。 */
        const val STUCK_MS = 5 * 60_000L

        /** 要有幾則不同的。單獨一則讀不到，可能只是那一則的問題。 */
        const val UNREAD_TO_RECOVER = 2
    }
}
