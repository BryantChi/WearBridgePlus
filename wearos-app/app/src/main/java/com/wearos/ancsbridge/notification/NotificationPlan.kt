package com.wearos.ancsbridge.notification

import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.model.AncsNotification

/** 一則通知實際要顯示的內容。通知的每個文字欄位都只能取自這裡，才不會漏掉隱私設定。 */
data class NotificationPlan(
    val channelId: String,
    val title: String,
    val text: String,
    /** 顯示在訊息上方，例如「LINE · 大學同學」 */
    val conversationTitle: String
)

// 鬧鐘、提醒事項和行事曆不論 iPhone 歸在哪一類，都放進行程頻道
private val SCHEDULE_APPS = setOf("com.apple.mobiletimer", "com.apple.reminders", "com.apple.mobilecal")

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

    val title = notification.title.ifEmpty { appLabel }
    val subtitle = notification.subtitle.orEmpty()
    val visible = settings.visible(title, notification.message.ifEmpty { subtitle })
        ?: return NotificationPlan(channelId, appLabel, hiddenText, appLabel)

    // 副標題通常是群組名稱。沒有內文時它已經被當成內文，不再重複
    val group = if (notification.message.isEmpty()) "" else settings.visible(subtitle, notification.message)?.title.orEmpty()
    return NotificationPlan(
        channelId = channelId,
        title = visible.title,
        text = visible.message,
        conversationTitle = if (group.isEmpty()) appLabel else "$appLabel · $group"
    )
}
