package com.wearos.ancsbridge.notification

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.isXiaomiWatch5
import com.wearos.ancsbridge.model.AncsEvent

/**
 * 螢幕暗著時，替系統補上訊息的震動。
 *
 * Wear OS 的通知震動由手錶廠商的系統介面負責。小米 Watch 5 實測：螢幕暗著時收到的訊息只會列出來、
 * 不會震動（來電正常），與頻道的震動設定無關，App 也沒有公開的方法能查出系統有沒有震。
 * 其他手錶與亮著的螢幕，系統都會自己震，所以只在這一種情況補。
 */
class DarkScreenVibration(private val context: Context) {

    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var lastAt: Long? = null

    fun onPosted(event: AncsEvent, channelId: String, style: VibrationStyle) {
        if (!isNewMessage(event) || !isMissedBySystem() || !mayAlert(channelId)) return
        // 後一次震動會打斷前一次，好幾則一起到時會變成一直震
        val now = SystemClock.elapsedRealtime()
        if (lastAt?.let { now - it < MIN_GAP_MS } == true) return
        lastAt = now
        vibrator.vibrate(
            VibrationEffect.createWaveform(style.pattern ?: DEFAULT_PATTERN, -1),
            // 用途標明是通知：系統才允許背景震動，並套用手錶的靜音與震動強度設定
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION)
        )
    }

    /**
     * 用事件種類判斷，不能看通知編號：重新連線後 iPhone 會重複使用編號。
     * 通話已經在 iPhone 上接聽，也不需要提醒。
     */
    private fun isNewMessage(event: AncsEvent) =
        event.isAdded && event.categoryId != AncsConstants.CATEGORY_ACTIVE_CALL

    /** 直接震動不會經過通知系統，勿擾模式和使用者關掉的頻道要自己檢查。 */
    private fun mayAlert(channelId: String): Boolean {
        val importance = notifications.getNotificationChannel(channelId)?.importance ?: return false
        return notifications.areNotificationsEnabled() &&
            importance >= NotificationManager.IMPORTANCE_DEFAULT &&
            notifications.currentInterruptionFilter <= NotificationManager.INTERRUPTION_FILTER_ALL
    }

    /**
     * 系統會漏掉震動的情況。充電時沒有戴在手上，本來就不該震；
     * 看有沒有接電源，不看「充電中」：充滿後仍然放在充電座上。
     */
    private fun isMissedBySystem(): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return isXiaomiWatch5 && !power.isInteractive && (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) == 0
    }

    private companion object {
        const val MIN_GAP_MS = 3_000L
        /** 與 Android 通知的預設節奏相同（AOSP 16 VibratorHelper）。 */
        val DEFAULT_PATTERN = longArrayOf(0, 250, 250, 250)
    }
}
