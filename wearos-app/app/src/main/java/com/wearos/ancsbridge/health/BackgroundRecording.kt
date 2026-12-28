package com.wearos.ancsbridge.health

import android.Manifest
import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.wearos.ancsbridge.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 可以在背景記錄的項目，各自獨立開關，預設全部關閉。
 *
 * @param permissions 依要求的順序排列。Android 規定背景感測器權限要在一般權限之後單獨要求
 */
enum class Recording(@StringRes val label: Int, @StringRes val description: Int, val permissions: List<String>) {
    ACTIVITY(R.string.recording_activity, R.string.recording_activity_desc, listOf(Manifest.permission.ACTIVITY_RECOGNITION)),
    SLEEP(R.string.recording_sleep, R.string.recording_sleep_desc, listOf(Manifest.permission.ACTIVITY_RECOGNITION)),
    HEART_RATE(
        R.string.recording_heart_rate, R.string.recording_heart_rate_desc,
        listOf(Manifest.permission.BODY_SENSORS, Manifest.permission.BODY_SENSORS_BACKGROUND)
    )
}

class BackgroundRecording(
    private val prefs: SharedPreferences,
    private val capabilities: suspend () -> HealthCapabilities,
    private val register: suspend (PassiveRequest) -> Unit,
    private val unregister: suspend () -> Unit
) {
    private val _enabled = MutableStateFlow(
        prefs.getStringSet(KEY, emptySet()).orEmpty()
            .mapNotNull { name -> Recording.entries.firstOrNull { it.name == name } }.toSet()
    )
    val enabled: StateFlow<Set<Recording>> = _enabled.asStateFlow()

    /** 一次只改一項。等系統回應的期間若同時改另一項，會用舊的清單把使用者剛關掉的又打開。 */
    private val changing = Mutex()

    /** @return 是否真的開始記錄。手錶不支援或註冊失敗時開關維持關閉，不假裝成功。 */
    suspend fun enable(item: Recording): Boolean = changing.withLock {
        val wanted = _enabled.value + item
        try {
            val supported = capabilities()
            if (!supported.supports(item)) return false
            register(supported.requestFor(wanted))
        } catch (_: HealthUnavailableException) {
            return false
        }
        save(wanted)
        true
    }

    /** @return 系統是否已經收到。沒有的話感測器可能還開著，要用 [restore] 重試。 */
    suspend fun disable(items: Set<Recording>): Boolean = changing.withLock {
        val remaining = _enabled.value - items
        if (remaining == _enabled.value) return true
        // 先記下已關閉：就算系統沒有回應，PassiveDataService 也會丟掉之後送來的資料
        save(remaining)
        prefs.edit { putBoolean(KEY_PENDING, true) }
        try {
            apply(remaining)
            true
        } catch (_: HealthUnavailableException) {
            false
        }
    }

    private suspend fun apply(items: Set<Recording>) {
        if (items.isEmpty()) unregister() else register(capabilities().requestFor(items))
        prefs.edit { remove(KEY_PENDING) }
    }

    /**
     * 讓系統的註冊與使用者的設定一致，App 啟動時執行。重新開機後系統會忘記註冊；
     * 上次關閉時系統若沒有回應，則要補做。剛開機時健康服務可能還沒準備好，所以要重試。
     */
    suspend fun restore() {
        repeat(RESTORE_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_DELAY_MS)
            changing.withLock {
                val wanted = _enabled.value
                if (wanted.isEmpty() && !prefs.getBoolean(KEY_PENDING, false)) return
                try {
                    return apply(wanted)
                } catch (_: HealthUnavailableException) {
                    // 等下一次重試；等待期間不佔著鎖，使用者仍可改設定
                }
            }
        }
    }

    private fun save(items: Set<Recording>) {
        prefs.edit { putStringSet(KEY, items.map { it.name }.toSet()) }
        _enabled.value = items
    }

    private companion object {
        const val KEY = "recordings"
        /** 上次的變更還沒送到系統 */
        const val KEY_PENDING = "recordings_pending"
        const val RESTORE_ATTEMPTS = 5
        const val RETRY_DELAY_MS = 15_000L
    }
}

internal fun HealthCapabilities.supports(item: Recording): Boolean = when (item) {
    Recording.ACTIVITY -> daily.isNotEmpty()
    Recording.SLEEP -> sleep
    Recording.HEART_RATE -> backgroundHeartRate
}

/** 系統只保留最後一次註冊，所以每次都要送出全部開啟中的項目。 */
private fun HealthCapabilities.requestFor(items: Set<Recording>) = PassiveRequest(
    metrics = if (Recording.ACTIVITY in items) daily else emptySet(),
    sleep = Recording.SLEEP in items && sleep,
    heartRate = Recording.HEART_RATE in items && backgroundHeartRate
)
