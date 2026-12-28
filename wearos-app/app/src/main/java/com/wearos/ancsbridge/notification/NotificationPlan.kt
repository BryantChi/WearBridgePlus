package com.wearos.ancsbridge.notification

import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.model.AncsNotification

/** 一則通知實際要顯示的內容。通知的每個文字欄位都只能取自這裡，才不會漏掉隱私設定。 */
data class NotificationPlan(
    val channelId: String,
    val title: String,
    val text: String,
    /** 顯示在訊息上方，例如「LINE · 大學同學」 */
    val conversationTitle: String,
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
    val channelId = if (delivery == Delivery.QUIET) {
        AncsApplication.CHANNEL_QUIET
    } else {
        val base = if (notification.appIdentifier in SCHEDULE_APPS) AncsApplication.CHANNEL_SCHEDULE
        else AncsApplication.channelForCategory(notification.categoryId)
        AncsApplication.alertChannelId(base, settings.vibration)
    }

    // 先遮住驗證碼，再整理文字：反過來做，被縮短的網址裡可能剛好有用來認出驗證碼的字眼
    val subtitle = notification.subtitle.orEmpty()
    val hasText = tidyText(notification.message).isNotEmpty()
    val visible = settings.visible(notification.title, if (hasText) notification.message else subtitle)
        ?: return NotificationPlan(channelId, appLabel, hiddenText, appLabel)

    // 副標題通常是群組名稱。沒有內文時它已經被當成內文，不再重複
    val group = if (hasText) tidyTitle(settings.visible(subtitle, notification.message)?.title.orEmpty()) else ""
    // 有些 App 的標題只是自己的名稱，真正的對象放在副標題
    val title = tidyTitle(visible.title).takeUnless { it.isEmpty() || it == appLabel } ?: group.ifEmpty { appLabel }
    return NotificationPlan(
        channelId = channelId,
        title = title,
        text = withoutRepeatedTitle(tidyText(visible.message), title),
        conversationTitle = if (group.isEmpty() || group == title || group == appLabel) appLabel else "$appLabel · $group",
        sender = title.takeIf { it != appLabel && isFromPerson(notification) }
    )
}

private fun isFromPerson(notification: AncsNotification): Boolean =
    notification.categoryId in PERSONAL_CATEGORIES || notification.appIdentifier in WORK_CHAT_APPS
