package com.wearos.ancsbridge.health

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BackgroundRecordingTest {

    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("test", Context.MODE_PRIVATE)
    private var failures = 0
    private var registered: PassiveRequest? = null
    private var capabilities = HealthCapabilities(
        daily = setOf(DailyMetric.STEPS, DailyMetric.FLOORS), sleep = true, backgroundHeartRate = true,
        heartRate = true, workouts = emptyMap()
    )

    private fun recording() = BackgroundRecording(
        prefs,
        capabilities = { capabilities },
        register = { request -> if (failures-- > 0) throw HealthUnavailableException(null) else registered = request },
        unregister = { if (failures-- > 0) throw HealthUnavailableException(null) else registered = null }
    )

    @Test
    fun `nothing is measured until the user turns it on`() = runTest {
        val recording = recording()
        recording.restore()
        assertEquals(emptySet<Recording>(), recording.enabled.value)
        assertNull(registered)
    }

    @Test
    fun `turning on activity measures only that, and only what the watch supports`() = runTest {
        assertTrue(recording().enable(Recording.ACTIVITY))
        assertEquals(PassiveRequest(setOf(DailyMetric.STEPS, DailyMetric.FLOORS), sleep = false, heartRate = false), registered)
        assertEquals("remembered", setOf(Recording.ACTIVITY), recording().enabled.value)
    }

    /** 系統只保留最後一次註冊：只送出新開啟的項目，原本的就會無聲停止。 */
    @Test
    fun `turning on sleep keeps activity running`() = runTest {
        val recording = recording()
        recording.enable(Recording.ACTIVITY)
        recording.enable(Recording.SLEEP)
        assertEquals(PassiveRequest(setOf(DailyMetric.STEPS, DailyMetric.FLOORS), sleep = true, heartRate = false), registered)

        recording.disable(setOf(Recording.ACTIVITY))
        assertEquals(PassiveRequest(emptySet(), sleep = true, heartRate = false), registered)
        recording.disable(setOf(Recording.SLEEP))
        assertNull("the last one off releases the sensors", registered)
    }

    @Test
    fun `a watch that cannot detect sleep says so`() = runTest {
        capabilities = capabilities.copy(sleep = false)
        val recording = recording()
        assertFalse(recording.enable(Recording.SLEEP))
        assertEquals(emptySet<Recording>(), recording.enabled.value)
        assertNull(registered)
    }

    @Test
    fun `a failure is reported and leaves the other items on`() = runTest {
        val recording = recording()
        recording.enable(Recording.ACTIVITY)
        failures = 1
        assertFalse(recording.enable(Recording.HEART_RATE))
        assertEquals(setOf(Recording.ACTIVITY), recording.enabled.value)
    }

    /** 開啟時要等系統回應。等待期間使用者關掉另一項，不能因為開啟完成而又被打開。 */
    @Test
    fun `an item turned off while another is being turned on stays off`() = runTest {
        recording().enable(Recording.HEART_RATE)
        val answer = CompletableDeferred<Unit>()
        val recording = BackgroundRecording(
            prefs,
            capabilities = { answer.await(); capabilities },
            register = { registered = it },
            unregister = { registered = null }
        )
        launch { recording.enable(Recording.SLEEP) }
        runCurrent()
        launch { recording.disable(setOf(Recording.HEART_RATE)) }
        runCurrent()
        answer.complete(Unit)
        testScheduler.advanceUntilIdle()

        assertEquals(setOf(Recording.SLEEP), recording.enabled.value)
        assertEquals(PassiveRequest(emptySet(), sleep = true, heartRate = false), registered)
    }

    /** 系統沒有收到取消，就會一直量測下去，只是資料被丟掉而已，仍然會耗電。 */
    @Test
    fun `switching off is tried again if the system did not answer`() = runTest {
        val recording = recording()
        recording.enable(Recording.SLEEP)
        failures = 1
        recording.disable(setOf(Recording.SLEEP))
        assertEquals("off for the user right away", emptySet<Recording>(), recording.enabled.value)

        recording().restore()
        assertNull("the sensors are released", registered)
    }

    /** 重新開機後註冊會消失，而 Health Services 剛開機時可能還沒準備好。 */
    @Test
    fun `after a restart it registers again, retrying while the service wakes up`() = runTest {
        recording().enable(Recording.SLEEP)
        registered = null
        failures = 2
        recording().restore()
        assertEquals(PassiveRequest(emptySet(), sleep = true, heartRate = false), registered)
    }
}
