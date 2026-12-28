package com.wearos.ancsbridge.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.edit
import com.wearos.ancsbridge.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.File
import java.io.IOException

/** 每天的自動檢查找到新版本時要怎麼做。 */
enum class UpdateMode { AUTOMATIC, NOTIFY, OFF }

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val percent: Int) : UpdateState

    /** 檔案已交給系統；裝好時系統會關閉這個 App，所以沒有「安裝完成」的狀態。 */
    data class Installing(val release: Release) : UpdateState
    data class NeedsPermission(val release: Release) : UpdateState
    data class Failed(val reason: Int) : UpdateState
}

/**
 * 檢查、下載並安裝新版本。除了讀寫檔案與網路，所有方法都在主執行緒上呼叫。
 *
 * 檔案由系統把關：套件名稱、簽章金鑰不同，或版本比較舊的安裝檔，系統都會拒絕。
 */
class Updater(
    private val context: Context,
    private val server: ReleaseServer,
    private val io: CoroutineDispatcher,
    private val install: (File) -> Unit,
    private val mayInstall: () -> Boolean,
    private val isBusy: () -> Boolean
) {
    private val prefs = context.getSharedPreferences("update", Context.MODE_PRIVATE)
    private val download = ApkDownload(server, File(context.cacheDir, "update"), io)
    private val notice = UpdateNotice(context, prefs)

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state = _state.asStateFlow()

    private val _mode = MutableStateFlow(
        UpdateMode.entries.firstOrNull { it.name == prefs.getString(KEY_MODE, null) } ?: UpdateMode.NOTIFY
    )
    val mode = _mode.asStateFlow()

    /** 目前這次更新是每天的自動檢查發起的，沒有人看著畫面。 */
    private var unattended = false

    fun setMode(mode: UpdateMode) {
        prefs.edit { putString(KEY_MODE, mode.name) }
        _mode.value = mode
    }

    suspend fun check() {
        if (isWorking()) return
        unattended = false
        lookForUpdate()
    }

    suspend fun downloadAndInstall() {
        val release = when (val now = state.value) {
            is UpdateState.Available -> now.release
            is UpdateState.NeedsPermission -> now.release
            is UpdateState.Installing -> now.release
            else -> return
        }
        unattended = false
        notice.cancel()
        update(release)
    }

    suspend fun runDaily() {
        if (mode.value == UpdateMode.OFF || isWorking()) return
        unattended = true
        lookForUpdate()
        val release = (state.value as? UpdateState.Available)?.release
        when {
            release == null -> if (state.value is UpdateState.Failed) _state.value = UpdateState.Idle
            mode.value == UpdateMode.AUTOMATIC && !isBusy() && mayInstall() -> {
                update(release)
                // 沒有人在等結果，明天會再試；打開更新頁時看到的是「有新版本」而不是昨晚的錯誤
                if (state.value is UpdateState.Failed) _state.value = UpdateState.Available(release)
            }
            else -> notice.show(release)
        }
    }

    /** 系統回報安裝結果。安裝成功時 App 已經被關閉，通常收不到。 */
    fun onInstallResult(status: Int, confirm: Intent?) {
        val release = (state.value as? UpdateState.Installing)?.release ?: return
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> if (unattended || confirm == null) {
                // App 在背景時系統不讓它開啟畫面，改請使用者自己來按安裝
                _state.value = UpdateState.Available(release)
                notice.show(release)
            } else {
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> _state.value = UpdateState.UpToDate
            PackageInstaller.STATUS_FAILURE_ABORTED -> _state.value = UpdateState.Available(release)
            PackageInstaller.STATUS_FAILURE_STORAGE -> _state.value = UpdateState.Failed(R.string.update_no_space)
            else -> _state.value = UpdateState.Failed(R.string.update_rejected)
        }
    }

    /** 恢復成剛安裝時的樣子。 */
    fun clear() {
        prefs.edit { clear() }
        _mode.value = UpdateMode.NOTIFY
        download.deleteAll()
    }

    private fun isWorking() = state.value is UpdateState.Checking || state.value is UpdateState.Downloading

    private suspend fun lookForUpdate() {
        work(UpdateState.Checking, ifStopped = UpdateState.Idle) {
            val latest = context.withWifi { withContext(io) { server.latest() } }
            if (latest != null && latest.version > context.installedVersion()) {
                UpdateState.Available(latest)
            } else {
                download.clear()
                notice.cancel()
                UpdateState.UpToDate
            }
        }
    }

    private suspend fun work(started: UpdateState, ifStopped: UpdateState, block: suspend () -> UpdateState) {
        _state.value = started
        _state.value = try {
            block()
        } catch (_: IOException) {
            UpdateState.Failed(R.string.update_no_connection)
        } catch (_: JSONException) {
            // 需要登入的 Wi-Fi 會用自己的網頁回應所有連線
            UpdateState.Failed(R.string.update_no_connection)
        } catch (e: CancellationException) {
            // 自動檢查到一半拿離充電座時會被中止，要回到可以重新開始的狀態
            _state.value = ifStopped
            throw e
        }
    }

    private suspend fun update(release: Release) {
        if (isBusy()) {
            _state.value = UpdateState.Failed(R.string.update_workout_running)
            return
        }
        // 先問權限再下載，否則等了幾分鐘才發現不能安裝
        if (!mayInstall()) {
            _state.value = UpdateState.NeedsPermission(release)
            return
        }
        work(UpdateState.Downloading(release, 0), ifStopped = UpdateState.Available(release)) {
            val apk = context.withWifi {
                download.fetch(release) { percent -> _state.value = UpdateState.Downloading(release, percent) }
            } ?: return@work UpdateState.Failed(R.string.update_damaged)
            // 系統可能馬上回報結果，所以要先改狀態再交出檔案，之後也不能蓋掉回報的結果
            _state.value = UpdateState.Installing(release)
            try {
                withContext(io) { install(apk) }
                _state.value
            } catch (_: IOException) {
                // 到這一步已經不用網路，寫不進去就是空間不夠
                UpdateState.Failed(R.string.update_no_space)
            }
        }
    }

    companion object {
        const val NOTIFICATION_ID = 996
        private const val KEY_MODE = "mode"
    }
}

private fun Context.installedVersion(): AppVersion {
    val name = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
    return AppVersion.parse(name) ?: AppVersion(emptyList())
}
