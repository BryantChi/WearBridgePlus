package com.wearos.ancsbridge.update

import android.app.job.JobInfo
import android.app.job.JobScheduler
import com.wearos.ancsbridge.AncsApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdateJobTest {

    private val app get() = RuntimeEnvironment.getApplication() as AncsApplication
    private val job get() = app.getSystemService(JobScheduler::class.java).getPendingJob(UpdateJob.ID)

    /** 只在充電且連上 Wi-Fi 時檢查，不耗電，也不用到行動數據。 */
    @Test
    fun `the check runs daily while charging on Wi-Fi and survives a reboot`() {
        val job = job!!
        assertEquals(24 * 60 * 60 * 1000L, job.intervalMillis)
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
        assertTrue(job.isRequireCharging)
        assertTrue(job.isPersisted)
    }

    /** 重新排程會讓一天的計時從頭算；App 常常重啟的話就永遠輪不到檢查。 */
    @Test
    fun `restarting the app keeps the existing schedule`() {
        val scheduler = app.getSystemService(JobScheduler::class.java)
        val first = job
        UpdateJob.sync(app, UpdateMode.NOTIFY)
        assertTrue(first === job)
        assertEquals(1, scheduler.allPendingJobs.size)
    }

    @Test
    fun `switching the check off also removes the schedule`() {
        app.setUpdateMode(UpdateMode.OFF)
        assertNull(job)
        app.setUpdateMode(UpdateMode.AUTOMATIC)
        assertNotNull(job)
    }

    /** 指定套件名稱後，系統會拒絕安裝成別的 App。 */
    @Test
    fun `the installation may only replace this app`() {
        val apk = File(app.cacheDir, "test.apk").apply { writeBytes(ByteArray(100)) }
        val installer = app.packageManager.packageInstaller
        installApk(app, apk)
        assertEquals(app.packageName, installer.allSessions.single().appPackageName)
    }
}
