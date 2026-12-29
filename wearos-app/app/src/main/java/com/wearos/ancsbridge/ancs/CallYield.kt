package com.wearos.ancsbridge.ancs

import android.os.SystemClock
import com.wearos.ancsbridge.ble.AncsConstants

/**
 * 健康資料要為哪些來電讓路，到什麼時候為止。只影響健康資料，來電畫面與震動不看這裡。
 *
 * 依通知編號各記一筆。不能只看服務的 activeCallUid：它只記得最後一則，一般訊息被當成來電時會蓋掉真的來電。
 */
internal class CallYield {

    private class Call(val isCertain: Boolean, val endsAt: Long)

    private val calls = mutableMapOf<Long, Call>()

    /** 手錶休眠時也會繼續算，也不受調整時間影響。 */
    private val now get() = SystemClock.elapsedRealtime()

    val isNeeded get() = calls.values.any { now < it.endsAt }

    /** 手錶顯示了來電或通話中。同一則再顯示時不重新計時。 */
    fun onShown(uid: Long, categoryId: Int) {
        if (uid !in calls) calls[uid] = call(categoryId)
    }

    /** iPhone 更新了通知。確定是來電的，換成別的類別（例如未接來電）就代表結束了。 */
    fun onUpdated(uid: Long, categoryId: Int) {
        val known = calls[uid] ?: return
        val updated = call(categoryId)
        if (updated.isCertain != known.isCertain) calls[uid] = if (updated.isCertain) updated else Call(false, endsAt = now)
    }

    fun onEnded(uid: Long) {
        calls -= uid
    }

    /** 斷線了：不會再收到移除，編號之後也會重新使用。 */
    fun clear() = calls.clear()

    private fun call(categoryId: Int): Call {
        val isCertain = categoryId == AncsConstants.CATEGORY_INCOMING_CALL || categoryId == AncsConstants.CATEGORY_ACTIVE_CALL
        return Call(isCertain, now + if (isCertain) CERTAIN_MS else GUESSED_MS)
    }

    private companion object {
        /** iPhone 一直沒有移除通知時的上限。更新後仍是來電，可能是接聽，也可能是未接，不多讀一次就分不出來。 */
        const val CERTAIN_MS = 4 * 60 * 60_000L

        /** 靠文字判斷的可能是一般訊息，它會一直留在通知中心。響鈴一般不到 1 分鐘，誤判時也只晚幾分鐘。 */
        const val GUESSED_MS = 5 * 60_000L
    }
}
