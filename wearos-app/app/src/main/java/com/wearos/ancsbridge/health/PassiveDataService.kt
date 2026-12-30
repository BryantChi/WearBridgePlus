package com.wearos.ancsbridge.health

import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.UserActivityInfo
import androidx.health.services.client.data.UserActivityState
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.health.sync.SyncSettings
import java.time.ZoneId

/** 系統有新的背景資料時會自行啟動這個服務，App 不需要一直執行。 */
class PassiveDataService : PassiveListenerService() {

    private val app get() = application as AncsApplication

    // 使用者剛關閉或清除資料時，可能還有一批在路上，所以每次都要確認開關
    private fun isOn(item: Recording) = item in app.backgroundRecording.enabled.value

    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        val boot = bootInstant()
        val zone = ZoneId.systemDefault()
        val totals = if (isOn(Recording.ACTIVITY)) dailyTotals(dataPoints, boot, zone) else emptyList()
        val beats = if (isOn(Recording.HEART_RATE)) heartRateSamples(dataPoints, boot) else emptyList()
        if (totals.isEmpty() && beats.isEmpty()) return
        // 存好之後才通知，否則同步會以為沒有新的資料
        app.onHealthThread(then = { if (beats.isNotEmpty()) app.healthSync.onNewData() }) {
            if (totals.isNotEmpty()) app.healthDatabase.saveDaily(totals)
            if (beats.isNotEmpty()) store(beats, zone.id)
        }
    }

    private fun store(beats: List<HeartRateSample>, zone: String) {
        val sync = SyncSettings(this)
        if (sync.isEnabled) {
            // 還沒傳就刪除的要計數，之後才能告訴使用者，不能無聲刪除
            sync.addExpired(app.healthDatabase.addBackgroundHeartRates(beats, zone, SyncSettings.KEEP_PENDING_MS))
        } else {
            app.healthDatabase.addBackgroundHeartRates(beats, zone)
        }
    }

    override fun onUserActivityInfoReceived(info: UserActivityInfo) {
        if (!isOn(Recording.SLEEP)) return
        val asleep = info.userActivityState == UserActivityState.USER_ACTIVITY_ASLEEP
        // 通知可能晚很多才到，要用狀態改變的時間，不能用收到的時間
        app.onHealthThread { app.healthDatabase.recordSleepState(asleep, info.stateChangeTime.toEpochMilli()) }
    }

    override fun onPermissionLost() = app.stopRecordingsWithoutPermission()
}
