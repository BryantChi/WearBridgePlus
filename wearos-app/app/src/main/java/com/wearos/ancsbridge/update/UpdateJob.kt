package com.wearos.ancsbridge.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.wearos.ancsbridge.AncsApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** 由系統每天執行一次的更新檢查。 */
class UpdateJob : JobService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            (application as AncsApplication).updater.runDaily()
            jobFinished(params, false)
        }
        return true
    }

    /** 拿離充電座或 Wi-Fi 斷線。下載到一半的檔案會留著，條件恢復後接著下載。 */
    override fun onStopJob(params: JobParameters): Boolean {
        scope.coroutineContext.cancelChildren()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ID = 1

        fun sync(context: Context, mode: UpdateMode) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (mode == UpdateMode.OFF) return scheduler.cancel(ID)
            // 重新排程會讓一天的計時從頭算起，App 常常重啟時就永遠輪不到檢查
            if (scheduler.getPendingJob(ID) != null) return
            scheduler.schedule(
                JobInfo.Builder(ID, ComponentName(context, UpdateJob::class.java))
                    .setPeriodic(TimeUnit.DAYS.toMillis(1))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED) // 有 eSIM 的手錶不用行動數據下載
                    .setRequiresCharging(true)
                    .setPersisted(true)
                    .build()
            )
        }
    }
}
