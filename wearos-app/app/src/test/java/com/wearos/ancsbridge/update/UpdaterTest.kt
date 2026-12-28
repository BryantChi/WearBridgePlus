package com.wearos.ancsbridge.update

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageInstaller
import com.wearos.ancsbridge.R
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdaterTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private val server = FakeReleaseServer()
    private val installed = mutableListOf<ByteArray>()
    private var mayInstall = true
    private var workoutRunning = false
    private var immediateResult: Int? = null
    private val updater: Updater = Updater(
        app,
        server.client,
        Dispatchers.Unconfined,
        install = { apk: File ->
            installed += apk.readBytes()
            immediateResult?.let { updater.onInstallResult(it, null) }
        },
        mayInstall = { mayInstall },
        isBusy = { workoutRunning }
    )
    private val state get() = updater.state.value
    private val reminder get() =
        shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(Updater.NOTIFICATION_ID)
    private fun failed(reason: Int) = UpdateState.Failed(reason)

    @After
    fun close() = server.close()

    private fun check() = runBlocking { updater.check() }
    private fun update() = runBlocking { updater.downloadAndInstall() }
    private fun daily() = runBlocking { updater.runDaily() }

    // region 檢查

    @Test
    fun `a newer version is offered with its notes`() {
        check()
        val release = (state as UpdateState.Available).release
        assertEquals("99.0.0", release.version.toString())
        assertEquals("修正配對問題", release.notes)
    }

    @Test
    fun `the installed version is up to date`() {
        server.tag = "v" + app.packageManager.getPackageInfo(app.packageName, 0).versionName
        check()
        assertEquals(UpdateState.UpToDate, state)
    }

    @Test
    fun `nothing published yet counts as up to date`() {
        server.tag = null
        check()
        assertEquals(UpdateState.UpToDate, state)
    }

    @Test
    fun `a Wi-Fi login page is not mistaken for a release`() {
        server.loginPage = true
        check()
        assertEquals(failed(R.string.update_no_connection), state)
    }

    @Test
    fun `files of an earlier update are removed once it is installed`() {
        check()
        update()
        server.tag = null
        check()
        assertTrue(File(app.cacheDir, "update").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `no connection says so`() {
        server.close()
        check()
        assertEquals(failed(R.string.update_no_connection), state)
    }

    // endregion

    // region 下載與安裝

    @Test
    fun `the downloaded file is handed to the system unchanged`() {
        check()
        update()
        assertArrayEquals(server.apk, installed.single())
        assertTrue("$state", state is UpdateState.Installing)
    }

    /** 手錶的 Wi-Fi 很容易斷，從頭下載會一直下載不完。 */
    @Test
    fun `a broken download continues where it stopped`() {
        server.brokenDownloads = 2
        check()
        update()
        assertArrayEquals(server.apk, installed.single())
        assertEquals(listOf("/download/app.apk", "/download/app.apk from 150000", "/download/app.apk from 225000"), server.requests.drop(1))
    }

    @Test(timeout = 30_000)
    fun `a server that sends nothing does not keep the app busy forever`() {
        server.emptyDownloads = true
        check()
        update()
        assertEquals(failed(R.string.update_no_connection), state)
    }

    @Test
    fun `a damaged download is not installed and is not kept`() {
        server.sha256 = "0".repeat(64)
        check()
        update()
        assertEquals(failed(R.string.update_damaged), state)
        assertTrue(installed.isEmpty())
        assertTrue(File(app.cacheDir, "update").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `without permission to install, nothing is downloaded`() {
        mayInstall = false
        check()
        update()
        assertTrue("$state", state is UpdateState.NeedsPermission)
        assertEquals(listOf("/latest"), server.requests)
    }

    /** 安裝會關閉 App，運動紀錄會中斷。 */
    @Test
    fun `nothing is installed while a workout is running`() {
        workoutRunning = true
        check()
        update()
        assertEquals(failed(R.string.update_workout_running), state)
        assertTrue(installed.isEmpty())
    }

    @Test
    fun `the system may ask the user to confirm`() {
        check()
        update()
        updater.onInstallResult(PackageInstaller.STATUS_PENDING_USER_ACTION, Intent("confirm"))
        assertEquals("confirm", shadowOf(app).nextStartedActivity.action)
    }

    @Test
    fun `cancelling the installation leaves the update available`() {
        check()
        update()
        updater.onInstallResult(PackageInstaller.STATUS_FAILURE_ABORTED, null)
        assertTrue("$state", state is UpdateState.Available)
    }

    /** 系統的回報有時比交出檔案的程式更早結束，漏掉的話畫面會一直停在「安裝中」。 */
    @Test
    fun `a result that arrives immediately is not lost`() {
        immediateResult = PackageInstaller.STATUS_FAILURE_ABORTED
        check()
        update()
        assertTrue("$state", state is UpdateState.Available)
    }

    /** 例如手錶上裝的是用另一把金鑰簽章的版本。 */
    @Test
    fun `a rejected installation is explained`() {
        check()
        update()
        updater.onInstallResult(PackageInstaller.STATUS_FAILURE_CONFLICT, null)
        assertEquals(failed(R.string.update_rejected), state)
    }

    // endregion

    // region 每天自動檢查

    @Test
    fun `by default a new version is announced but not downloaded`() {
        daily()
        assertNotNull(reminder)
        assertEquals(listOf("/latest"), server.requests)
        assertTrue(installed.isEmpty())
    }

    @Test
    fun `the same version is announced only once`() {
        daily()
        app.getSystemService(NotificationManager::class.java).cancelAll()
        daily()
        assertNull(reminder)
        server.tag = "v99.0.1"
        daily()
        assertNotNull(reminder)
    }

    /** App 在背景時系統不讓它開啟畫面，要改用通知請使用者來安裝。 */
    @Test
    fun `an automatic update that needs confirmation is announced`() {
        updater.setMode(UpdateMode.AUTOMATIC)
        daily()
        updater.onInstallResult(PackageInstaller.STATUS_PENDING_USER_ACTION, Intent("confirm"))
        assertNull(shadowOf(app).nextStartedActivity)
        assertNotNull(reminder)
        assertTrue("$state", state is UpdateState.Available)
    }

    @Test
    fun `automatic updates install by themselves`() {
        updater.setMode(UpdateMode.AUTOMATIC)
        daily()
        assertEquals(1, installed.size)
        assertNull(reminder)
    }

    /** 安裝會關閉 App，運動紀錄會中斷。 */
    @Test
    fun `automatic updates wait while a workout is running`() {
        updater.setMode(UpdateMode.AUTOMATIC)
        workoutRunning = true
        daily()
        assertTrue(installed.isEmpty())
        assertNotNull(reminder)
    }

    @Test
    fun `automatic updates without permission to install are announced instead`() {
        updater.setMode(UpdateMode.AUTOMATIC)
        mayInstall = false
        daily()
        assertTrue(installed.isEmpty())
        assertNotNull(reminder)
    }

    /** 拿離充電座時系統會中止自動檢查，之後要能重新開始。 */
    @Test
    fun `a stopped download can be started again`() {
        updater.setMode(UpdateMode.AUTOMATIC)
        runBlocking {
            val job = launch(start = CoroutineStart.LAZY) { updater.runDaily() }
            val stopper = launch(Dispatchers.Unconfined) {
                updater.state.first { it is UpdateState.Downloading }
                job.cancel()
            }
            joinAll(job, stopper)
        }
        assertTrue("$state", state is UpdateState.Available)
        assertTrue(installed.isEmpty())
        update()
        assertEquals(1, installed.size)
    }

    @Test
    fun `when switched off the app does not connect at all`() {
        updater.setMode(UpdateMode.OFF)
        daily()
        assertTrue(server.requests.isEmpty())
        assertNull(reminder)
    }

    /** 背景檢查失敗時使用者沒有在等結果，不必打擾。 */
    @Test
    fun `a failed daily check stays silent`() {
        server.close()
        daily()
        assertNull(reminder)
        assertEquals(UpdateState.Idle, state)
    }

    // endregion
}
