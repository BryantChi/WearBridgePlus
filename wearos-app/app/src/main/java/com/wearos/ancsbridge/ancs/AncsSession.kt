package com.wearos.ancsbridge.ancs

import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * 一次 ANCS 連線（從訂閱 Notification Source 到斷線為止）。
 *
 * Apple 規格明訂通知編號（NotificationUID）只在同一次連線內有效，
 * 因此跨連線保存的編號不能再拿來操作通知。
 *
 * @param isSameLink 在同一條連線上重新訂閱的，不是重新連線
 */
class AncsSession(private val startedAt: Long, previousId: Long = 0, val isSameLink: Boolean = false) {

    /** 工作階段的識別碼，會跟著通知按鈕一起保存。用開始時間，服務重啟後也不會重複；時鐘往回調時也不能和上一個相同。 */
    val id: Long = maxOf(startedAt, previousId + 1)

    /** 連線已經穩定一陣子，iPhone 重送的舊通知應該都到了。 */
    var isSettled = false

    /**
     * iOS 有時會在重連後重送舊通知，卻沒有標上 PreExisting。
     * 只有在連線後的短時間內，而且通知時間明顯早於連線時間，才視為重送的舊通知。
     * 沒有時間的通知一律顯示：多顯示一則，好過漏掉一則。
     *
     * @param now 收到事件的時間，不是讀到內容的時間：iPhone 停住不回答時，連線時送來的也會很晚才讀到。
     */
    fun isBacklog(notificationTime: Long?, now: Long): Boolean =
        now - startedAt < GRACE_PERIOD_MS &&
            notificationTime != null &&
            notificationTime < startedAt - CLOCK_TOLERANCE_MS

    private var hasOneFromBefore = false

    /**
     * 斷線期間來了好幾則時，連上後會一起送到，不一定標有 PreExisting。只有第一則要提醒，
     * 其餘的列出來就好，否則手錶會震個不停。[now] 同 [isBacklog]。
     */
    fun isAnotherFromBefore(notificationTime: Long?, now: Long): Boolean {
        if (now - startedAt >= GRACE_PERIOD_MS || notificationTime == null) return false
        if (notificationTime >= startedAt - ROUNDING_MS) return false
        return hasOneFromBefore.also { hasOneFromBefore = true }
    }

    fun accepts(sessionId: Long): Boolean = sessionId == id

    companion object {
        private const val GRACE_PERIOD_MS = 60_000L

        // 手錶與 iPhone 的時鐘可能有些微誤差
        private const val CLOCK_TOLERANCE_MS = 120_000L

        // iPhone 的時間只到秒；剛連上才傳來的訊息，不能因為幾秒的誤差就不提醒
        private const val ROUNDING_MS = 5_000L

        /** ANCS 的時間是 iPhone 當地時間，不含時區，以手錶的時區解讀。 */
        fun parseDate(date: String?, zone: TimeZone = TimeZone.getDefault()): Long? {
            if (date.isNullOrEmpty()) return null
            return try {
                SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = zone }.parse(date)?.time
            } catch (_: ParseException) {
                null
            }
        }
    }
}
