package com.wearos.ancsbridge.health

import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.UserActivityInfo
import androidx.health.services.client.data.UserActivityState
import com.wearos.ancsbridge.AncsApplication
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
        app.onHealthThread {
            if (totals.isNotEmpty()) app.healthDatabase.saveDaily(totals)
            if (beats.isNotEmpty()) app.healthDatabase.addBackgroundHeartRates(beats, zone.id)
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
