package com.wearos.ancsbridge.health

import android.Manifest
import androidx.test.core.app.ActivityScenario
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ancs.idle
import com.wearos.ancsbridge.ui.MainActivity
import com.wearos.ancsbridge.ui.WATCH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 運動途中 App 被系統關閉，手錶仍在記錄。 */
internal class InterruptedWorkoutApp : AncsApplication() {
    val provider = FakeHealthProvider().apply { status = ExerciseStatus.OURS }
    override fun createHealthProvider(): HealthProvider = provider

    override fun onCreate() {
        healthDatabase.saveWorkout(Workout("a", WorkoutType.OUTDOOR_RUN, 10, updatedAt = 500, zone = "Asia/Taipei", activeMillis = 400))
        super.onCreate()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, application = InterruptedWorkoutApp::class)
class WorkoutRecoveryTest {

    private val app = RuntimeEnvironment.getApplication() as InterruptedWorkoutApp

    /** 資料庫在另一個執行緒讀寫，要等它完成。 */
    private fun eventually(condition: () -> Boolean): Boolean {
        repeat(100) {
            idle()
            if (condition()) return true
            Thread.sleep(20)
        }
        return false
    }

    private fun startedServices() = generateSequence { shadowOf(app).nextStartedService }.map { it.component?.className }.toList()

    @Test
    fun `a workout interrupted by a restart is picked up when the app starts`() {
        assertTrue(eventually { app.provider.isListening })
        assertEquals("a", app.workouts.live.value?.workout?.id)
    }

    /** 沒有前景服務，關掉螢幕後就收不到資料。 */
    @Test
    fun `the recovered workout is kept running in the foreground once the app is visible`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        eventually { app.provider.isListening }
        ActivityScenario.launch(MainActivity::class.java).use {
            idle()
            assertTrue(WorkoutService::class.java.name in startedServices())
        }
    }

    /** 權限已被收回時，系統不允許健康類型的前景服務，啟動會讓 App 閃退。 */
    @Test
    fun `without any sensor permission the service is not started`() {
        eventually { app.provider.isListening }
        ActivityScenario.launch(MainActivity::class.java).use {
            idle()
            assertFalse(WorkoutService::class.java.name in startedServices())
        }
    }
}
