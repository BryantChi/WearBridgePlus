package com.wearos.ancsbridge.health.sync

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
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
    val isEnabled: Boolean get() = prefs.getBoolean(ENABLED, false) && prefs.contains(WATCH_ID) && !isNotCleared

    /** 使用者要求清除，但還沒有完成。App 重新啟動後仍然知道，直到 [clear] 成功為止。 */
    val isNotCleared: Boolean get() = prefs.getBoolean(NOT_CLEARED, false)

    /** 亂數，與手錶的序號無關。iPhone 用它避免重複寫入，所以產生後不能換。從沒開啟過同步時是 null。 */
    val watchId: UUID? get() = prefs.getString(WATCH_ID, null)?.let(UUID::fromString)

    /** 上次把待傳資料全部傳完的時間。從來沒有過時是 null。全部傳完也代表先前停止的原因解決了，所以一起忘記 [lastStop]。 */
    var lastSuccess: Long?
        get() = time(LAST_SUCCESS)
        set(value) = editUnlessClearing {
            if (value == null) remove(LAST_SUCCESS) else putLong(LAST_SUCCESS, value)
            remove(LAST_STOP)
        }

    /**
     * 最近一次停止的原因，全部傳完或關閉同步後是 null。一斷線，狀態就只剩「沒有連線」，要靠這裡才能告訴使用者該怎麼辦。
     * 不認得的名稱（由更新的版本寫入）當成沒有。
     */
    var lastStop: StopReason?
        get() = prefs.getString(LAST_STOP, null)?.let { name -> StopReason.entries.firstOrNull { it.name == name } }
        set(value) = editUnlessClearing { putString(LAST_STOP, value?.name) }

    /** 這一次開啟同步的時間，關閉時是 null。 */
    val enabledAt: Long? get() = time(ENABLED_AT)

    /** 還沒同步就因為超過保留期限而刪除的筆數，累計到清除為止。 */
    val expiredCount: Int get() = prefs.getInt(EXPIRED, 0)

    /** 已經開啟時，[enabledAt] 不變。 */
    fun enable(now: Long = System.currentTimeMillis()) = editUnlessClearing {
        if (!isEnabled) putLong(ENABLED_AT, now)
        if (watchId == null) putString(WATCH_ID, UUID.randomUUID().toString())
        putBoolean(ENABLED, true)
    }

    fun disable() = prefs.edit {
        remove(ENABLED)
        remove(ENABLED_AT)
        remove(LAST_STOP)
    }

    /**
     * 已經連續幾天沒有同步成功。從上次成功和這次開啟中較晚的那個算起，否則關閉很久之後再開啟，會馬上說好幾天沒有成功。
     *
     * @return 沒有開啟，或手錶的時間被往前調過而算不出來時是 null
     */
    fun daysWithoutSuccess(now: Long): Int? {
        val enabled = enabledAt ?: return null
        val since = maxOf(enabled, lastSuccess ?: enabled)
        return if (since > now) null else ((now - since) / DAY_MS).toInt()
    }

    private fun time(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0) else null

    /** 先讀再寫，所以只在健康資料的執行緒呼叫，才不會漏算。 */
    fun addExpired(count: Int) {
        if (count > 0) editUnlessClearing { putInt(EXPIRED, expiredCount + count) }
    }

    /** 清除開始時，背景執行緒可能正要寫入累計。鎖住才不會剛確認過沒有記號，寫入時卻已經有了。 */
    private fun editUnlessClearing(action: SharedPreferences.Editor.() -> Unit) = synchronized(prefs) {
        if (!isNotCleared) prefs.edit(action = action)
    }

    /** 忘記所有設定，只留下「沒有清除完成」的記號。馬上生效，但稍後才寫入檔案，見 [save]。 */
    fun startClearing() = synchronized(prefs) {
        prefs.edit {
            clear()
            putBoolean(NOT_CLEARED, true)
        }
    }

    /**
     * 等到先前的改變都寫進檔案，所以不能在主執行緒呼叫。
     *
     * @return 是否真的寫進去了
     */
    @SuppressLint("UseKtx") // KTX 的寫法不會告訴呼叫端有沒有寫成功
    fun save(): Boolean = prefs.edit().commit()

    /**
     * 回到初始狀態，包括開關、識別碼與沒有清除完成的記號。會等到寫進檔案，所以不能在主執行緒呼叫。
     *
     * @return 是否真的清掉了。沒有的話，仍然是沒有清除完成
     */
    fun clear(): Boolean {
        val isSaved = prefs.edit().clear().commit()
        // 寫不進檔案時，記憶體裡的內容還是會清空，要把記號補回去才會和檔案一致
        if (!isSaved) startClearing()
        return isSaved
    }

    companion object {
        /** 開啟同步時，待傳的心率保留多久。iPhone App 每 7 天要重新安裝，可能很久沒有開啟。 */
        const val KEEP_PENDING_MS = 90 * 24 * 3_600_000L

        private const val DAY_MS = 24 * 3_600_000L
        private const val ENABLED = "enabled"
        private const val ENABLED_AT = "enabled_at"
        private const val WATCH_ID = "watch_id"
        private const val LAST_SUCCESS = "last_success"
        private const val LAST_STOP = "last_stop"
        private const val EXPIRED = "expired"
        private const val NOT_CLEARED = "not_cleared"
    }
}
