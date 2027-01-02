package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.model.AncsNotification
import kotlin.math.abs

/**
 * Recognises a notification the iPhone delivers again under a new uid.
 *
 * iOS re-adds some notifications without the PreExisting flag. The clearest case is the
 * Phone app's missed-call notification: every time a call ends it is removed and added
 * again, so the watch announced the same hours-old missed call after each call.
 *
 * Two notifications are the same one when app, title, subtitle, message and the iPhone's
 * own timestamp (to the second) all match. Only that timestamp makes the match safe, so a
 * notification without one is never treated as a redelivery.
 *
 * 例外是連續幾則真的相同的訊息，例如一次傳來五張照片：時間只到秒，內容也一樣，只有編號不同。
 * 它們幾乎同時收到，而且前一則還在 iPhone 上；重送的會隔一陣子才來，或先移除再新增。
 */
class RedeliveryFilter(
    // 連線時略過的舊通知也會記在這裡，要放得下整個通知中心：有人遇過一次重送 417 則
    private val capacity: Int = 1000
) {

    private val seen = LinkedHashSet<String>()

    /** 通話中的只記這一次工作階段：換了之後 iPhone 重列的要再列出來，那是用手錶掛斷的入口。 */
    private val ongoingCalls = HashSet<String>()

    private class Shown(val key: String, val receivedAt: Long)

    /** 這次連線顯示過、還在 iPhone 上的，依編號。連線時略過的不在這裡，它們再送來一定是重送。 */
    private val onIPhone = HashMap<Long, Shown>()

    /** 新的連線，之前的編號全部失效。 */
    fun onConnected() {
        onIPhone.clear()
        ongoingCalls.clear()
    }

    fun onRemoved(uid: Long) {
        onIPhone -= uid
    }

    /**
     * @param receivedAt 收到事件的時間（elapsedRealtime），不是讀到內容的時間。沒有就不看是不是連續幾則。
     * @return true if an identical one was already remembered, i.e. this is a redelivery.
     */
    fun isRedelivery(notification: AncsNotification, receivedAt: Long? = null): Boolean {
        val key = keyOf(notification)
        return (key in seen || key in ongoingCalls) && !(receivedAt != null && isOneOfSeveral(notification, key, receivedAt))
    }

    private fun isOneOfSeveral(notification: AncsNotification, key: String?, receivedAt: Long): Boolean =
        // 同一秒不會有兩通相同的電話。iPhone 卻會在通話後重新新增舊的未接來電，可能還沒移除就新增
        notification.categoryId !in CALLS &&
            notification.uid !in onIPhone && // 編號相同是同一則的更新
            onIPhone.values.any { it.key == key && abs(receivedAt - it.receivedAt) <= TOGETHER_MS }

    /**
     * Only once it is certain to be handled: whatever is remembered is never shown again.
     *
     * @param receivedAt 只有要顯示的才給，之後才能認出和它連續的幾則。
     */
    fun remember(notification: AncsNotification, receivedAt: Long? = null) {
        val key = keyOf(notification) ?: return
        if (notification.categoryId == AncsConstants.CATEGORY_ACTIVE_CALL) {
            ongoingCalls += key
            return
        }
        if (receivedAt != null) onIPhone[notification.uid] = Shown(key, receivedAt)
        if (seen.add(key) && seen.size > capacity) {
            val oldest = seen.iterator()
            oldest.next()
            oldest.remove()
        }
    }

    companion object {
        // 重送通常隔更久。一次傳來的照片實際隔多久還沒在手錶上量過
        private const val TOGETHER_MS = 3_000L

        private val CALLS = setOf(
            AncsConstants.CATEGORY_INCOMING_CALL, AncsConstants.CATEGORY_MISSED_CALL, AncsConstants.CATEGORY_ACTIVE_CALL
        )

        // Unit separator: cannot appear in notification text, so fields can't run together
        internal const val SEPARATOR = "\u001F"

        /** 完全相同才是同一則。沒有時間就不能比，是 null。只能放在記憶體。 */
        internal fun keyOf(notification: AncsNotification): String? {
            val date = notification.date
            if (date.isNullOrEmpty()) return null
            return listOf(
                notification.appIdentifier,
                notification.title,
                notification.subtitle.orEmpty(),
                notification.message,
                date
            ).joinToString(SEPARATOR)
        }
    }
}
