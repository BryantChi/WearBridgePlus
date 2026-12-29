package com.wearos.ancsbridge.health.sync

import android.content.Context
import androidx.core.content.edit
import java.util.UUID

/**
 * 健康同步的設定與累計。放在 App 專屬空間，不進系統備份，也不會轉移到新手錶。
 *
 * 內容不快取在物件裡：背景服務與同步流程可能各建立一份，其中一份改了，另一份要馬上看得到。
 */
class SyncSettings(context: Context) {

    private val prefs = context.getSharedPreferences("health_sync", Context.MODE_PRIVATE)

    /** 預設關閉。關閉時不送出任何資料，心率的保留天數也不變。沒有識別碼就無法同步，也當成關閉，再開啟一次會補上。 */
    val isEnabled: Boolean get() = prefs.getBoolean(ENABLED, false) && prefs.contains(WATCH_ID)

    /** 亂數，與手錶的序號無關。iPhone 用它避免重複寫入，所以產生後不能換。從沒開啟過同步時是 null。 */
    val watchId: UUID? get() = prefs.getString(WATCH_ID, null)?.let(UUID::fromString)

    /** 上次把待傳資料全部傳完的時間。從來沒有過時是 null。 */
    var lastSuccess: Long?
        get() = if (prefs.contains(LAST_SUCCESS)) prefs.getLong(LAST_SUCCESS, 0) else null
        set(value) = prefs.edit { if (value == null) remove(LAST_SUCCESS) else putLong(LAST_SUCCESS, value) }

    /** 還沒同步就因為超過保留期限而刪除的筆數，累計到清除為止。 */
    val expiredCount: Int get() = prefs.getInt(EXPIRED, 0)

    fun enable() = prefs.edit {
        if (watchId == null) putString(WATCH_ID, UUID.randomUUID().toString())
        putBoolean(ENABLED, true)
    }

    fun disable() = prefs.edit { remove(ENABLED) }

    /** 先讀再寫，所以只在健康資料的執行緒呼叫，才不會漏算。 */
    fun addExpired(count: Int) {
        if (count > 0) prefs.edit { putInt(EXPIRED, expiredCount + count) }
    }

    /** 回到初始狀態，包括開關與識別碼。 */
    fun clear() = prefs.edit { clear() }

    companion object {
        /** 開啟同步時，待傳的心率保留多久。iPhone App 每 7 天要重新安裝，可能很久沒有開啟。 */
        const val KEEP_PENDING_MS = 90 * 24 * 3_600_000L

        private const val ENABLED = "enabled"
        private const val WATCH_ID = "watch_id"
        private const val LAST_SUCCESS = "last_success"
        private const val EXPIRED = "expired"
    }
}
