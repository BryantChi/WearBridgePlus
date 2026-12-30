package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.model.AncsNotification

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
 */
class RedeliveryFilter(
    // 連線時略過的舊通知也會記在這裡，要放得下整個通知中心：有人遇過一次重送 417 則
    private val capacity: Int = 1000
) {

    private val seen = LinkedHashSet<String>()

    /** @return true if an identical one was already remembered, i.e. this is a redelivery. */
    fun isRedelivery(notification: AncsNotification): Boolean = keyOf(notification) in seen

    /** Only once it is certain to be handled: whatever is remembered is never shown again. */
    fun remember(notification: AncsNotification) {
        val key = keyOf(notification) ?: return
        if (seen.add(key) && seen.size > capacity) {
            val oldest = seen.iterator()
            oldest.next()
            oldest.remove()
        }
    }

    private fun keyOf(notification: AncsNotification): String? {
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

    private companion object {
        // Unit separator: cannot appear in notification text, so fields can't run together
        const val SEPARATOR = "\u001F"
    }
}
