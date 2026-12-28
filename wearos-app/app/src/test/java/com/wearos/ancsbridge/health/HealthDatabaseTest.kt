package com.wearos.ancsbridge.health

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthDatabaseTest {

    private val context get() = RuntimeEnvironment.getApplication()
    private val database = HealthDatabase(context)

    @After
    fun close() = database.close()

    private fun workout(id: String, startedAt: Long, endedAt: Long? = startedAt + 1000) =
        Workout(
            id = id, type = WorkoutType.OUTDOOR_RUN, startedAt = startedAt, updatedAt = startedAt,
            zone = "Asia/Taipei", endedAt = endedAt
        )

    @Test
    fun `a workout survives reopening the database unchanged`() {
        val saved = workout("a", 1_000).copy(
            activeMillis = 900, distanceMeters = 5012.5, calories = 321.0, averageHeartRate = 142.4,
            maxHeartRate = 171.0, maxSpeed = 4.2, elevationGain = 33.0, vo2Max = 42.5
        )
        database.saveWorkout(saved)
        HealthDatabase(context).use { assertEquals(saved, it.workout("a")) }
    }

    @Test
    fun `values the watch never measured stay unknown instead of becoming zero`() {
        database.saveWorkout(workout("a", 1_000))
        assertNull(database.workout("a")!!.distanceMeters)
        assertNull(database.workout("a")!!.averageHeartRate)
    }

    @Test
    fun `history lists finished workouts, newest first`() {
        database.saveWorkout(workout("old", 1_000))
        database.saveWorkout(workout("new", 9_000))
        database.saveWorkout(workout("running", 10_000, endedAt = null))
        assertEquals(listOf("new", "old"), database.finishedWorkouts().map { it.id })
        assertEquals("running", database.unfinishedWorkout()?.id)
    }

    @Test
    fun `the same sample delivered twice is stored once`() {
        database.saveWorkout(workout("a", 0))
        val beats = listOf(HeartRateSample(10, 120.0), HeartRateSample(20, 125.0))
        database.addSamples("a", beats, listOf(RoutePoint(10, 25.03, 121.56, null)))
        database.addSamples("a", beats, listOf(RoutePoint(10, 25.03, 121.56, null)))
        assertEquals(beats, database.heartRates("a"))
        assertEquals(1, database.route("a").size)
    }

    @Test
    fun `deleting a workout also deletes its heart rate and route`() {
        database.saveWorkout(workout("a", 0))
        database.saveWorkout(workout("b", 0))
        listOf("a", "b").forEach {
            database.addSamples(it, listOf(HeartRateSample(1, 99.0)), listOf(RoutePoint(1, 25.0, 121.0, 8.0)))
        }
        database.deleteWorkout("a")
        assertNull(database.workout("a"))
        assertEquals(emptyList<HeartRateSample>(), database.heartRates("a"))
        assertEquals(emptyList<RoutePoint>(), database.route("a"))
        assertEquals("other workouts are untouched", 1, database.route("b").size)
    }

    @Test
    fun `a late daily total cannot replace a newer one`() {
        val today = LocalDate.of(2026, 12, 28)
        database.saveDaily(listOf(DailyTotal(today, DailyMetric.STEPS, 5000.0, measuredAt = 200)))
        database.saveDaily(listOf(DailyTotal(today, DailyMetric.STEPS, 4000.0, measuredAt = 100)))
        assertEquals(5000.0, database.daily(today).single().value, 0.0)
    }

    @Test
    fun `days are kept apart`() {
        val today = LocalDate.of(2026, 12, 28)
        database.saveDaily(listOf(DailyTotal(today.minusDays(1), DailyMetric.STEPS, 9000.0, 100)))
        assertEquals(emptyList<DailyTotal>(), database.daily(today))
    }

    @Test
    fun `clearing removes everything`() {
        database.saveWorkout(workout("a", 0))
        database.addSamples("a", listOf(HeartRateSample(1, 99.0)), listOf(RoutePoint(1, 25.0, 121.0, 8.0)))
        val today = LocalDate.of(2026, 12, 28)
        database.saveDaily(listOf(DailyTotal(today, DailyMetric.STEPS, 1.0, 1)))
        database.clear()
        assertEquals(emptyList<Workout>(), database.finishedWorkouts())
        assertEquals(emptyList<HeartRateSample>(), database.heartRates("a"))
        assertEquals(emptyList<RoutePoint>(), database.route("a"))
        assertEquals(emptyList<DailyTotal>(), database.daily(today))
    }
}
