package com.wearos.ancsbridge.health

import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.SampleDataPoint
import com.wearos.ancsbridge.AncsApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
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
}
