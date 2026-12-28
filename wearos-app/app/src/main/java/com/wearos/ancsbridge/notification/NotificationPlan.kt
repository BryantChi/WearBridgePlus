package com.wearos.ancsbridge.notification

import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.model.AncsNotification

/** 一則通知實際要顯示的內容。通知的每個文字欄位都只能取自這裡，才不會漏掉隱私設定。 */
data class NotificationPlan(
    val channelId: String,
    val title: String,
    val text: String,
    /** 群組名稱；一對一的訊息為 null */
    val group: String? = null,
    /** 傳訊息的人；不是由人傳來的通知（例如刷卡通知）為 null。 */
    val sender: String? = null
)

// 鬧鐘、提醒事項和行事曆不論 iPhone 歸在哪一類，都放進行程頻道
private val SCHEDULE_APPS = setOf("com.apple.mobiletimer", "com.apple.reminders", "com.apple.mobilecal")

private val PERSONAL_CATEGORIES = setOf(
    AncsConstants.CATEGORY_INCOMING_CALL, AncsConstants.CATEGORY_MISSED_CALL, AncsConstants.CATEGORY_VOICEMAIL,
    AncsConstants.CATEGORY_SOCIAL, AncsConstants.CATEGORY_EMAIL, AncsConstants.CATEGORY_ACTIVE_CALL
)

// iPhone 把工作用的聊天 App 歸在「商業」，和銀行、股票同一類
private val WORK_CHAT_APPS = setOf("com.tinyspeck.chatlyio", "com.microsoft.skype.teams", "com.google.Dynamite")

fun planNotification(
    notification: AncsNotification,
    settings: NotificationSettings,
    delivery: Delivery,
    appLabel: String,
    hiddenText: String
): NotificationPlan {
    val channelId = channelFor(notification, settings, delivery)

    // 先遮住驗證碼，再整理文字：反過來做，被縮短的網址裡可能剛好有用來認出驗證碼的字眼
    val subtitle = notification.subtitle.orEmpty()
    val hasText = tidyText(notification.message).isNotEmpty()
    val visible = settings.visible(notification.title, if (hasText) notification.message else subtitle, context = subtitle)
        ?: return NotificationPlan(channelId, appLabel, hiddenText)

    // 副標題在聊天時是群組名稱，在郵件是主旨。沒有內文時它已經被當成內文，不再重複
    val shown = if (hasText) settings.visible(subtitle, notification.message, context = notification.title) else null
    val detail = tidyTitle(shown?.title.orEmpty())
    // 有些 App 的標題只是自己的名稱，真正的對象放在副標題
    val title = tidyTitle(visible.title).takeUnless { it.isEmpty() || it == appLabel } ?: detail.ifEmpty { appLabel }
    val text = withoutRepeatedTitle(tidyText(visible.message), title)
    val extra = detail.takeUnless { it.isEmpty() || it == title || it == appLabel }
    val isGroup = extra != null && isChat(notification)
    return NotificationPlan(
        channelId = channelId,
        title = title,
        // 不是群組名稱的話，放在標題會把寄件人擠掉，所以跟 iPhone 一樣當成內文的第一行
        text = if (extra == null || isGroup || text.startsWithPhrase(extra)) text else "$extra\n$text",
        group = extra.takeIf { isGroup },
        sender = title.takeIf { it != appLabel && isFromPerson(notification) }
    )
}

private fun channelFor(notification: AncsNotification, settings: NotificationSettings, delivery: Delivery): String {
    if (delivery == Delivery.QUIET) return AncsApplication.CHANNEL_QUIET
    val base = if (notification.appIdentifier in SCHEDULE_APPS) AncsApplication.CHANNEL_SCHEDULE
    else AncsApplication.channelForCategory(notification.categoryId)
    return AncsApplication.alertChannelId(base, settings.vibration)
}

/** Gmail 的內文開頭就是主旨。後面要有空白才算，否則「發票」和「發票已開立」會被當成重複。 */
private fun String.startsWithPhrase(phrase: String): Boolean =
    startsWith(phrase) && getOrNull(phrase.length)?.isWhitespace() != false

private fun isChat(notification: AncsNotification): Boolean =
    notification.categoryId == AncsConstants.CATEGORY_SOCIAL || notification.appIdentifier in WORK_CHAT_APPS

private fun isFromPerson(notification: AncsNotification): Boolean =
    notification.categoryId in PERSONAL_CATEGORIES || notification.appIdentifier in WORK_CHAT_APPS
