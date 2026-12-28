package com.wearos.ancsbridge.ancs

import android.content.Context
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.core.graphics.drawable.IconCompat
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.notification.Avatar

/**
 * 一個圖示、它的顏色，以及使用它的 iPhone App（代碼以空白或換行分隔）。
 * [logo] 是本來就有好幾種顏色的標誌，例如 Gmail；其他標誌用 [color] 襯底、[icon] 畫成白色。
 */
internal class AppIcon(@DrawableRes val icon: Int, argb: Long, val ids: String, @DrawableRes val logo: Int? = null) {
    val color: Int = argb.toInt()
}

/**
 * Maps iOS app bundle IDs to bundled drawable icons.
 * Falls back to category-based generic icons, then to the first character of the app name.
 */
object AppIconMapper {

    private val apps = HashMap<String, AppIcon>().apply {
        for (entry in APP_ICONS) {
            for (id in entry.ids.split(Regex("\\s+"))) if (id.isNotEmpty()) put(id, entry)
        }
    }

    // Category-based fallback icons
    private val categoryIconMap = mapOf(
        AncsConstants.CATEGORY_INCOMING_CALL to R.drawable.ic_phone,
        AncsConstants.CATEGORY_MISSED_CALL to R.drawable.ic_phone,
        AncsConstants.CATEGORY_VOICEMAIL to R.drawable.ic_phone,
        AncsConstants.CATEGORY_SOCIAL to R.drawable.ic_social,
        AncsConstants.CATEGORY_SCHEDULE to R.drawable.ic_schedule,
        AncsConstants.CATEGORY_EMAIL to R.drawable.ic_email,
        AncsConstants.CATEGORY_NEWS to R.drawable.ic_news,
        AncsConstants.CATEGORY_HEALTH_FITNESS to R.drawable.ic_health,
        AncsConstants.CATEGORY_BUSINESS_FINANCE to R.drawable.ic_business,
        AncsConstants.CATEGORY_LOCATION to R.drawable.ic_location,
        AncsConstants.CATEGORY_ENTERTAINMENT to R.drawable.ic_entertainment,
    )

    /**
     * Get the icon resource ID for an app.
     */
    fun getIconResId(appIdentifier: String, categoryId: Int): Int {
        return apps[appIdentifier]?.icon
            ?: categoryIconMap[categoryId]
            ?: R.drawable.ic_notification_default
    }

    /**
     * 通知要用的圖示。iPhone 不會傳送 App 圖示，所以認不得、類別也不明的 App 改用名稱的第一個字，
     * 比每個都顯示同一個鈴鐺容易分辨。
     */
    fun getIcon(context: Context, appIdentifier: String, categoryId: Int, appName: String?): IconCompat {
        val resId = getIconResId(appIdentifier, categoryId)
        val letter = if (resId == R.drawable.ic_notification_default) appName?.let(Avatar::letterIcon) else null
        return letter ?: IconCompat.createWithResource(context, resId)
    }

    /** 品牌或用途的顏色；認不得的 App 也固定用同一個顏色。 */
    @ColorInt
    fun getColor(appIdentifier: String): Int = apps[appIdentifier]?.color ?: Avatar.colorFor(appIdentifier)

    /** 本來就有好幾種顏色的標誌；沒有時為 null。 */
    @DrawableRes
    fun getLogo(appIdentifier: String): Int? = apps[appIdentifier]?.logo
}
