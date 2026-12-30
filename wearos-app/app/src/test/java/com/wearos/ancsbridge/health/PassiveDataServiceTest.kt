package com.wearos.ancsbridge.health

import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.SampleDataPoint
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.health.sync.SyncSettings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.TimeZone

/** 支援背景心率的手錶。 */
internal class PassiveHeartRateApp : AncsApplication() {
    override fun createHealthProvider(): HealthProvider = object : HealthProvider by FakeHealthProvider() {
        override suspend fun capabilities() = HealthCapabilities(
            daily = emptySet(), sleep = false, backgroundHeartRate = true, heartRate = true, workouts = emptyMap()
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = PassiveHeartRateApp::class)
class PassiveDataServiceTest {

    private val app = RuntimeEnvironment.getApplication() as PassiveHeartRateApp
    private val service = Robolectric.buildService(PassiveDataService::class.java).get()
    private val originalZone = TimeZone.getDefault()

    @After
    fun restore() {
        TimeZone.setDefault(originalZone)
        app.healthDatabase.close()
    }

    @Test
    fun `the watch's time zone is stored with the heart rate`() {
        assertTrue(runBlocking { app.backgroundRecording.enable(Recording.HEART_RATE) })
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Taipei"))
        service.onNewDataPointsReceived(
            DataPointContainer(listOf(SampleDataPoint(DataType.HEART_RATE_BPM, 88.0, Duration.ofSeconds(1))))
        )
        // 資料庫的工作依序執行，輪到這一件時，前面的寫入已經完成
        val saved = runBlocking(app.healthDispatcher) { app.healthDatabase.nextPendingHeartRates(limit = 39) }
        assertEquals("Asia/Taipei", saved?.zone)
        assertEquals(listOf(88.0), saved?.samples?.map { it.bpm })
    }

    /** 開機後第 [day] 天量到一筆，數值就是天數。回傳目前保留的所有天數。 */
    private fun storedAfter(day: Long): List<Int> {
        service.onNewDataPointsReceived(
            DataPointContainer(listOf(SampleDataPoint(DataType.HEART_RATE_BPM, day.toDouble(), Duration.ofDays(day))))
        )
        return runBlocking(app.healthDispatcher) {
            app.healthDatabase.backgroundHeartRates(0, Long.MAX_VALUE).map { it.bpm.toInt() }
        }
    }

    @Test
    fun `with sync on unsent heart rates are kept for 90 days and then counted`() {
        assertTrue(runBlocking { app.backgroundRecording.enable(Recording.HEART_RATE) })
        val settings = SyncSettings(app)
        settings.enable()
        listOf(1L, 20, 32, 60).forEach(::storedAfter)
        assertEquals("older than 30 days, but not sent yet", listOf(1, 20, 32, 60, 80), storedAfter(80))
        assertEquals(0, settings.expiredCount)

        assertEquals(listOf(20, 32, 60, 80, 92), storedAfter(92))
        assertEquals(1, settings.expiredCount)
        assertEquals(listOf(32, 60, 80, 92, 111), storedAfter(111))
        assertEquals("added up", 2, settings.expiredCount)
    }

    @Test
    fun `with sync off nothing changes`() {
        assertTrue(runBlocking { app.backgroundRecording.enable(Recording.HEART_RATE) })
        listOf(1L, 20).forEach(::storedAfter)
        assertEquals("deleted after 30 days", listOf(20, 32), storedAfter(32))
        assertEquals("one write for each delivery", 3, app.healthDatabase.changes.value)

        val settings = SyncSettings(app)
        assertEquals("not counted", 0, settings.expiredCount)
        assertNull(settings.watchId)
        assertEquals("no file is created", emptyList<String>(), File(app.dataDir, "shared_prefs").list().orEmpty().filter { "sync" in it })
    }

    /** 與同步流程的判斷一致：沒有識別碼就傳不出去，不能照開啟時的規則多留 60 天。 */
    @Test
    fun `sync that is on without an identifier counts as off`() {
        assertTrue(runBlocking { app.backgroundRecording.enable(Recording.HEART_RATE) })
        app.getSharedPreferences("health_sync", 0).edit().putBoolean("enabled", true).commit()
        listOf(1L, 20).forEach(::storedAfter)
        assertEquals("deleted after 30 days", listOf(20, 32), storedAfter(32))
        assertEquals("not counted", 0, SyncSettings(app).expiredCount)
    }

    /** 使用者已經要求刪除，不能因為沒有成功反而多留 60 天。 */
    @Test
    fun `after clearing failed heart rates are still recorded and kept for 30 days`() {
        assertTrue(runBlocking { app.backgroundRecording.enable(Recording.HEART_RATE) })
        val settings = SyncSettings(app)
        settings.enable()
        storedAfter(1)
        settings.startClearing()
        storedAfter(20)
        assertEquals("deleted after 30 days", listOf(20, 32), storedAfter(32))
        assertEquals("not counted", 0, settings.expiredCount)
        assertTrue(settings.isNotCleared)
    }
}
