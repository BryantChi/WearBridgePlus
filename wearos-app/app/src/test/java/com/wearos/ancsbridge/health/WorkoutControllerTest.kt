package com.wearos.ancsbridge.health

import android.Manifest
import android.app.Application
import androidx.health.services.client.data.CumulativeDataPoint
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.SampleDataPoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WorkoutControllerTest {

    private val provider = FakeHealthProvider()
    private val database = HealthDatabase(RuntimeEnvironment.getApplication())
    private val granted = setOf(Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.BODY_SENSORS)

    @After
    fun close() = database.close()

    private fun TestScope.controller() = WorkoutController(
        provider, database, backgroundScope, StandardTestDispatcher(testScheduler), clock = { 1_000_000 + testScheduler.currentTime }
    )

    private fun distance(meters: Double) = CumulativeDataPoint(DataType.DISTANCE_TOTAL, meters, Instant.EPOCH, Instant.EPOCH)
    private fun beat(second: Long, bpm: Double) = SampleDataPoint(DataType.HEART_RATE_BPM, bpm, Duration.ofSeconds(second))

    @Test
    fun `a workout is recorded from start to finish`() = runTest {
        val controller = controller()
        assertEquals(StartResult.STARTED, controller.start(WorkoutType.OUTDOOR_RUN, granted))
        provider.send(WorkoutPhase.ACTIVE, 5_000, distance(20.0), beat(1, 101.0))
        runCurrent()
        assertEquals(101.0, controller.live.value!!.heartRate!!, 0.0)

        controller.end()
        provider.send(WorkoutPhase.ENDED, 60_000, distance(180.0), beat(2, 120.0))
        advanceTimeBy(1)
        runCurrent()

        assertNull(controller.live.value)
        val saved = database.finishedWorkouts().single()
        assertEquals(180.0, saved.distanceMeters!!, 0.0)
        assertEquals(60_000, saved.activeMillis)
        assertEquals(listOf(101.0, 120.0), database.heartRates(saved.id).map { it.bpm })
        assertEquals(FinishedWorkout(saved.id, stoppedBySystem = false), controller.finished.value)
        assertFalse("sensors must be released", provider.isListening)
    }

    /** ExerciseClient 同時只能有一個 App 使用：直接開始會中斷小米原廠正在記錄的運動。 */
    @Test
    fun `another app's workout is not stopped without asking`() = runTest {
        provider.status = ExerciseStatus.OTHER_APP
        val controller = controller()
        assertEquals(StartResult.OTHER_APP_ACTIVE, controller.start(WorkoutType.OUTDOOR_RUN, granted))
        assertEquals(emptyList<String>(), provider.calls)
        assertNull(controller.live.value)

        assertEquals(StartResult.STARTED, controller.start(WorkoutType.OUTDOOR_RUN, granted, replaceOtherApp = true))
        assertEquals(listOf("start"), provider.calls)
    }

    @Test
    fun `a failed start leaves no empty record behind`() = runTest {
        provider.failStart = true
        val controller = controller()
        assertEquals(StartResult.FAILED, controller.start(WorkoutType.OUTDOOR_RUN, granted))
        assertNull(controller.live.value)
        assertNull(database.unfinishedWorkout())
        assertEquals(emptyList<Workout>(), database.finishedWorkouts())
    }

    @Test
    fun `tapping start twice records one workout`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, granted)
        assertEquals(StartResult.FAILED, controller.start(WorkoutType.OUTDOOR_RUN, granted))
        assertEquals(listOf("start"), provider.calls)
    }

    @Test
    fun `progress is on disk while the workout is still running`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, granted)
        provider.send(WorkoutPhase.ACTIVE, 5_000, distance(20.0), beat(1, 101.0))
        runCurrent()
        advanceTimeBy(11_000)
        provider.send(WorkoutPhase.ACTIVE, 16_000, distance(60.0), beat(12, 110.0))
        runCurrent()
        val saved = database.unfinishedWorkout()!!
        assertEquals(60.0, saved.distanceMeters!!, 0.0)
        assertEquals("nothing measured between two writes is lost", 2, database.heartRates(saved.id).size)
    }

    @Test
    fun `a workout ended by the system is kept and marked`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, granted)
        provider.send(WorkoutPhase.ENDED, 9_000, distance(30.0), stoppedBySystem = true)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(30.0, database.finishedWorkouts().single().distanceMeters!!, 0.0)
        assertTrue(controller.finished.value!!.stoppedBySystem)
    }

    /** 只顯示「已結束」卻沒有真的停止，GPS 和心率感測器會一直開著。 */
    @Test
    fun `a workout that could not be ended stays open so the user can try again`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, granted)
        provider.send(WorkoutPhase.ACTIVE, 5_000, distance(20.0))
        provider.status = ExerciseStatus.OURS
        provider.failEnd = true
        controller.end()
        advanceTimeBy(30_000)
        runCurrent()
        assertEquals(WorkoutPhase.ACTIVE, controller.live.value?.phase)
        assertTrue(provider.isListening)

        provider.failEnd = false
        controller.end()
        provider.send(WorkoutPhase.ENDED, 40_000, distance(90.0))
        runCurrent()
        assertEquals(90.0, database.finishedWorkouts().single().distanceMeters!!, 0.0)
    }

    @Test
    fun `a workout the system already ended can still be closed`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, granted)
        provider.send(WorkoutPhase.ACTIVE, 5_000, distance(20.0))
        provider.status = ExerciseStatus.NONE
        provider.failEnd = true
        controller.end()
        advanceTimeBy(11_000)
        runCurrent()
        assertNull(controller.live.value)
        assertNotNull(database.finishedWorkouts().single().endedAt)
    }

    /** 開始要等手錶回應，使用者可能在這時離開畫面。 */
    @Test
    fun `leaving the screen while a workout is starting does not leave it half started`() = runTest {
        val answer = CompletableDeferred<Unit>()
        provider.beforeStart = { answer.await() }
        val controller = controller()
        val screen = launch { controller.start(WorkoutType.OUTDOOR_RUN, granted) }
        runCurrent()
        screen.cancel()
        runCurrent()
        answer.complete(Unit)
        runCurrent()
        assertTrue("the workout is being recorded", provider.isListening)
        assertNotNull(controller.live.value)
    }

    @Test
    fun `ending works even if the final update never arrives`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, granted)
        provider.send(WorkoutPhase.ACTIVE, 5_000, distance(20.0))
        controller.end()
        advanceTimeBy(11_000)
        runCurrent()
        assertNull(controller.live.value)
        assertNotNull(database.finishedWorkouts().single().endedAt)
    }

    @Test
    fun `after a crash a running workout is picked up again`() = runTest {
        database.saveWorkout(Workout("a", WorkoutType.OUTDOOR_RUN, 10, updatedAt = 500, zone = "Asia/Taipei", activeMillis = 400))
        provider.status = ExerciseStatus.OURS
        val controller = controller()
        controller.recover()
        assertEquals("a", controller.live.value?.workout?.id)
        assertEquals(listOf("attach"), provider.calls)
    }

    @Test
    fun `after a crash a workout that is over is closed at its last update`() = runTest {
        database.saveWorkout(Workout("a", WorkoutType.OUTDOOR_RUN, 10, updatedAt = 500, zone = "Asia/Taipei", activeMillis = 400))
        val controller = controller()
        controller.recover()
        assertNull(controller.live.value)
        assertEquals("the time after the crash was not exercise", 500L, database.finishedWorkouts().single().endedAt)
    }

    /** 「清除所有資料」之後，正在進行的運動不能又把自己寫回資料庫。 */
    @Test
    fun `discarding a running workout writes nothing afterwards`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, granted)
        provider.send(WorkoutPhase.ACTIVE, 5_000, distance(20.0), beat(1, 101.0))
        runCurrent()
        controller.discard()
        database.clear()
        advanceTimeBy(20_000)
        runCurrent()
        assertNull(controller.live.value)
        assertNull(database.unfinishedWorkout())
        assertEquals(emptyList<Workout>(), database.finishedWorkouts())
        assertFalse(provider.isListening)
    }
}
