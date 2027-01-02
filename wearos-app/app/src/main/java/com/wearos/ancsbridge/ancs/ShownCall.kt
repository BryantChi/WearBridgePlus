package com.wearos.ancsbridge.ancs

import android.os.SystemClock

/**
 * 正在手錶上顯示的一通電話。
 *
 * iPhone 的服務改變後，同一條連線會換成新的工作階段，同一通電話也換了編號，畫面上的按鈕卻還帶著舊的。
 * 舊的編號現在可能是別則通知，所以要先認出這通電話的新編號，才能送出操作。
 */
class ShownCall {

    private val earlier = HashSet<Pair<Long, Long>>()

    /** 目前工作階段裡的編號；沒有在顯示，或還不知道新編號時是 [NONE]。 */
    var uid = NONE
        private set

    /** 換了工作階段，正在等 iPhone 重列這通電話。 */
    var isAwaited = false
        private set
    private var awaitedSince = 0L

    val isShown get() = uid != NONE || isAwaited

    fun show(uid: Long) {
        if (uid == this.uid) return
        clear()
        this.uid = uid
    }

    fun clear() {
        earlier.clear()
        uid = NONE
        isAwaited = false
    }

    fun onSessionEnded(sessionId: Long) {
        if (uid == NONE) return
        earlier += sessionId to uid
        uid = NONE
        isAwaited = true
        awaitedSince = SystemClock.elapsedRealtime()
    }

    /** iPhone 重列了同一類的電話。@return false 表示沒有在等，或等太久了，那是另一通 */
    fun takeOver(uid: Long): Boolean {
        if (!isAwaited || SystemClock.elapsedRealtime() - awaitedSince >= LONGEST_MS) return false
        this.uid = uid
        isAwaited = false
        return true
    }

    /** 按鈕帶著的是這通電話先前的編號。 */
    fun wasCalled(uid: Long, sessionId: Long) = sessionId to uid in earlier

    companion object {
        const val NONE = -1L

        /** 重新訂閱通常幾秒就完成。當成同一通就不會響鈴，所以寧可短一點。 */
        private const val LONGEST_MS = 30_000L
    }
}
