package com.wearos.ancsbridge.ancs

import android.content.Context
import androidx.core.content.edit
import com.wearos.ancsbridge.ble.PairedIPhone

/**
 * 分辨 iPhone 重新連上後送來的舊通知，哪些是斷線期間漏掉的。
 *
 * iPhone 每次連線都會把通知中心裡的通知全部重送一次，並換成新編號，所以只能看時間：
 * 比「上次處理到的最新一則」還新的，就是沒收過的。兩邊都是 iPhone 標示的時間，手錶的時鐘不準也沒關係。
 * 只保存這個時間，不保存通知內容。
 */
class MissedMessages(context: Context) {

    private val prefs = context.getSharedPreferences(PairedIPhone.PREFS_NAME, Context.MODE_PRIVATE)

    /** 比這個時間新的才是漏掉的。連線開始時決定，不會因為先收到新訊息而改變。 */
    private var since: Long? = null
    private var newest = 0L
    private var hasHandled = false

    /** 第一次連線沒有「上次」可以比較，iPhone 上的舊通知都不是漏掉的。 */
    val isPossible: Boolean get() = since != null

    fun onConnected(now: Long) {
        // 手錶時間曾經往回調的話，存的時間會在未來，之後的訊息就全都不算漏掉
        val last = prefs.getLong(KEY, 0).takeIf { it > 0 }?.coerceAtMost(now)
        // 訊息不一定照時間順序送到。程序沒有重啟過的話，重複的由 RedeliveryFilter 擋下，可以多往前看一點
        since = if (hasHandled) last?.minus(OUT_OF_ORDER_MS) else last
        newest = maxOf(newest, last ?: now)
        if (last == null) save()
    }

    fun isMissed(time: Long?): Boolean {
        val last = since ?: return false
        return time != null && time > last
    }

    fun onHandled(time: Long?, now: Long) {
        // 行事曆之類的通知，時間可能在未來
        newest = maxOf(newest, (time ?: return).coerceAtMost(now))
        hasHandled = true
    }

    /** 還有訊息沒處理完時不能呼叫：這時斷線的話，那些就再也找不回來。 */
    fun save() = prefs.edit { putLong(KEY, newest) }

    companion object {
        internal const val KEY = "last_message_time"
        private const val OUT_OF_ORDER_MS = 60_000L
    }
}
