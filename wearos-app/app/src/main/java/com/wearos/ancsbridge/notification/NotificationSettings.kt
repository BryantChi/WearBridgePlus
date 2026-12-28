package com.wearos.ancsbridge.notification

/** 使用者對單一 App 的設定。 */
enum class AppRule {
    NORMAL,
    /** 靜音時段內仍然提醒 */
    PRIORITY,
    /** 只放進通知列表，不震動也不彈出 */
    QUIET,
    BLOCKED
}

/** 依隱藏程度由少到多排列，順序有意義：用來判斷使用者是不是改得更嚴格。 */
enum class ContentPrivacy {
    SHOW_ALL,
    /** 遮住驗證碼，其他文字照常顯示 */
    HIDE_CODES,
    /** 只顯示哪個 App 有新通知，寄件者和內文都不顯示 */
    HIDE_CONTENT
}

/** 震動節奏，單位毫秒，依序為「等待、震動、等待、震動…」；null 表示使用手錶的系統設定。 */
enum class VibrationStyle(val pattern: LongArray?) {
    SYSTEM(null),
    SHORT(longArrayOf(0, 80)),
    LONG(longArrayOf(0, 600)),
    DOUBLE(longArrayOf(0, 150, 120, 150))
}

enum class Delivery { ALERT, QUIET, DROP }

/** 每天固定的靜音時段，以「當天第幾分鐘」表示，包含開始、不包含結束；可以跨過午夜。 */
data class QuietHours(val startMinute: Int, val endMinute: Int) {
    fun contains(minuteOfDay: Int): Boolean =
        if (startMinute <= endMinute) minuteOfDay in startMinute until endMinute
        else minuteOfDay >= startMinute || minuteOfDay < endMinute
}

data class VisibleText(val title: String, val message: String)

data class NotificationSettings(
    /** 白名單模式：沒設定過的 App 一律不顯示 */
    val blockNewApps: Boolean = false,
    /** key 是 iOS 的 bundle ID，例如 jp.naver.line */
    val appRules: Map<String, AppRule> = emptyMap(),
    val quietHours: QuietHours? = null,
    val callsDuringQuietHours: Boolean = true,
    /**
     * iPhone 標示為「靜音」的通知不提醒。預設關閉：iOS 在哪些情況會加上這個標記，
     * Apple 沒有說明，貿然啟用可能讓重要通知沒有提醒。
     */
    val followIPhoneSilence: Boolean = false,
    val privacy: ContentPrivacy = ContentPrivacy.HIDE_CODES,
    val vibration: VibrationStyle = VibrationStyle.SYSTEM,
    val keepHistory: Boolean = false
) {
    fun ruleFor(appIdentifier: String): AppRule =
        appRules[appIdentifier] ?: if (blockNewApps) AppRule.BLOCKED else AppRule.NORMAL

    fun delivery(appIdentifier: String, isSilentOnIPhone: Boolean, minuteOfDay: Int): Delivery =
        when (ruleFor(appIdentifier)) {
            AppRule.BLOCKED -> Delivery.DROP
            AppRule.QUIET -> Delivery.QUIET
            AppRule.PRIORITY -> Delivery.ALERT
            AppRule.NORMAL -> {
                val quiet = quietHours?.contains(minuteOfDay) == true || (followIPhoneSilence && isSilentOnIPhone)
                if (quiet) Delivery.QUIET else Delivery.ALERT
            }
        }

    fun allowsCall(minuteOfDay: Int): Boolean =
        callsDuringQuietHours || quietHours?.contains(minuteOfDay) != true

    /** App 自己的來電（例如 WhatsApp）要不要響鈴。 */
    fun ringsFor(appIdentifier: String, minuteOfDay: Int): Boolean = when (ruleFor(appIdentifier)) {
        AppRule.BLOCKED, AppRule.QUIET -> false
        AppRule.PRIORITY -> true
        AppRule.NORMAL -> allowsCall(minuteOfDay)
    }

    /**
     * 可以顯示的文字；null 表示標題和內文都要隱藏。
     * [context] 是同一則通知的其他文字：「驗證碼」三個字可能只出現在那裡。
     */
    fun visible(title: String, message: String, context: String = ""): VisibleText? = when (privacy) {
        ContentPrivacy.SHOW_ALL -> VisibleText(title, message)
        ContentPrivacy.HIDE_CODES -> VisibleText(
            title = VerificationCodes.mask(title, context = "$message\n$context"),
            message = VerificationCodes.mask(message, context = "$title\n$context")
        )
        ContentPrivacy.HIDE_CONTENT -> null
    }
}
