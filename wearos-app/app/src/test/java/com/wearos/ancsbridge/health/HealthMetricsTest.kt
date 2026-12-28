package com.wearos.ancsbridge.health

import android.Manifest
import android.app.Application
import androidx.health.services.client.data.CumulativeDataPoint
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.ExerciseState
import androidx.health.services.client.data.ExerciseUpdate.ActiveDurationCheckpoint
import androidx.health.services.client.data.IntervalDataPoint
import androidx.health.services.client.data.LocationData
import androidx.health.services.client.data.SampleDataPoint
import androidx.health.services.client.data.StatisticalDataPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthMetricsTest {

    private val boot = Instant.parse("2026-12-28T00:00:00Z")
    private val taipei = ZoneId.of("Asia/Taipei")
    private val workout = Workout("a", WorkoutType.OUTDOOR_RUN, startedAt = 0, updatedAt = 0, zone = taipei.id)

    private fun steps(value: Long, startHours: Long, endHours: Long) =
        IntervalDataPoint(DataType.STEPS_DAILY, value, Duration.ofHours(startHours), Duration.ofHours(endHours))

    @Test
    fun `daily totals belong to the local day they started on`() {
        // 台北 12/29 00:00 = UTC 12/28 16:00，開機後第 16 小時
        val totals = dailyTotals(DataPointContainer(listOf(steps(120, 16, 17))), boot, taipei)
        assertEquals(LocalDate.of(2026, 12, 29), totals.single().date)
        assertEquals(120.0, totals.single().value, 0.0)
        assertEquals(boot.plus(Duration.ofHours(17)).toEpochMilli(), totals.single().measuredAt)
    }

    @Test
    fun `only the latest total of a batch is kept`() {
        val totals = dailyTotals(DataPointContainer(listOf(steps(300, 16, 19), steps(120, 16, 17))), boot, taipei)
        assertEquals(300.0, totals.single().value, 0.0)
    }

    /** 手錶整晚沒有送資料，隔天早上一次送來兩天的累計：前一天最後的總數不能丟掉。 */
    @Test
    fun `a batch that spans midnight keeps the total of both days`() {
        val totals = dailyTotals(DataPointContainer(listOf(steps(9_000, 1, 15), steps(40, 16, 17))), boot, taipei)
        assertEquals(
            mapOf(LocalDate.of(2026, 12, 28) to 9_000.0, LocalDate.of(2026, 12, 29) to 40.0),
            totals.associate { it.date to it.value }
        )
    }

    /** Health Services 只給「上次開始或暫停時」的累計值，進行中要自己加上之後的時間。 */
    @Test
    fun `active time keeps growing between pauses`() {
        val resumedAt = boot.plusSeconds(600)
        val checkpoint = ActiveDurationCheckpoint(resumedAt, Duration.ofMinutes(5))
        val now = resumedAt.plusSeconds(90)
        assertEquals(Duration.ofSeconds(390).toMillis(), activeMillis(checkpoint, ExerciseState.ACTIVE, now))
        assertEquals("paused", Duration.ofMinutes(5).toMillis(), activeMillis(checkpoint, ExerciseState.USER_PAUSED, now))
        assertEquals("ended", Duration.ofMinutes(5).toMillis(), activeMillis(checkpoint, ExerciseState.ENDED, now))
        assertEquals("not started", 0, activeMillis(null, ExerciseState.USER_STARTING, now))
    }

    @Test
    fun `an update without a metric keeps the previous value`() {
        val first = workout.updatedWith(
            DataPointContainer(listOf(CumulativeDataPoint(DataType.DISTANCE_TOTAL, 1500.0, boot, boot))), activeMillis = 10, now = 20
        )
        val second = first.updatedWith(
            DataPointContainer(listOf(StatisticalDataPoint(DataType.HEART_RATE_BPM_STATS, 90.0, 170.0, 141.0, boot, boot))),
            activeMillis = 30, now = 40
        )
        assertEquals(1500.0, second.distanceMeters!!, 0.0)
        assertEquals(141.0, second.averageHeartRate!!, 0.0)
        assertEquals(170.0, second.maxHeartRate!!, 0.0)
        assertEquals(30, second.activeMillis)
        assertEquals(40, second.updatedAt)
        assertNull("not measured", second.calories)
    }

    @Test
    fun `heart rate of zero means no contact and is not data`() {
        val data = DataPointContainer(
            listOf(
                SampleDataPoint(DataType.HEART_RATE_BPM, 0.0, Duration.ofSeconds(1)),
                SampleDataPoint(DataType.HEART_RATE_BPM, 88.0, Duration.ofSeconds(2))
            )
        )
        assertEquals(listOf(HeartRateSample(boot.plusSeconds(2).toEpochMilli(), 88.0)), heartRateSamples(data, boot))
    }

    @Test
    fun `a route point without altitude is not given one`() {
        val data = DataPointContainer(
            listOf(SampleDataPoint(DataType.LOCATION, LocationData(25.03, 121.56), Duration.ofSeconds(1)))
        )
        assertNull(routePoints(data, boot).single().altitude)
    }

    @Test
    fun `only data the watch supports and the user allowed is requested`() {
        val supported = setOf(DataType.HEART_RATE_BPM, DataType.LOCATION, DataType.DISTANCE_TOTAL, DataType.CALORIES_TOTAL)
        val all = setOf(
            Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.BODY_SENSORS, Manifest.permission.ACCESS_FINE_LOCATION
        )
        assertEquals(supported, requestedDataTypes(WorkoutType.OUTDOOR_RUN, supported, all))
        assertEquals(
            setOf(DataType.LOCATION, DataType.DISTANCE_TOTAL, DataType.CALORIES_TOTAL),
            requestedDataTypes(WorkoutType.OUTDOOR_RUN, supported, all - Manifest.permission.BODY_SENSORS)
        )
        assertEquals(
            setOf(DataType.HEART_RATE_BPM),
            requestedDataTypes(WorkoutType.OUTDOOR_RUN, supported, setOf(Manifest.permission.BODY_SENSORS))
        )
    }

    /** VO2 Max 同時需要活動與心率；少一項權限還要求，系統會拒絕整個運動。 */
    @Test
    fun `VO2 max is requested only with both permissions`() {
        val supported = setOf(DataType.VO2_MAX)
        val both = setOf(Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.BODY_SENSORS)
        assertEquals(supported, requestedDataTypes(WorkoutType.OUTDOOR_RUN, supported, both))
        both.forEach {
            assertEquals(emptySet<DataType<*, *>>(), requestedDataTypes(WorkoutType.OUTDOOR_RUN, supported, setOf(it)))
        }
    }

    @Test
    fun `VO2 max keeps the last estimate and ignores zero`() {
        fun vo2(value: Double, second: Long) = SampleDataPoint(DataType.VO2_MAX, value, Duration.ofSeconds(second))
        val updated = workout.updatedWith(DataPointContainer(listOf(vo2(41.0, 1), vo2(42.5, 2), vo2(0.0, 3))), 0, 0)
        assertEquals(42.5, updated.vo2Max!!, 0.0)
        assertNull(workout.updatedWith(DataPointContainer(listOf(vo2(0.0, 1))), 0, 0).vo2Max)
    }

    @Test
    fun `indoor workouts never ask for the location`() {
        val supported = setOf(DataType.LOCATION, DataType.HEART_RATE_BPM)
        val all = setOf(Manifest.permission.BODY_SENSORS, Manifest.permission.ACCESS_FINE_LOCATION)
        assertEquals(setOf(DataType.HEART_RATE_BPM), requestedDataTypes(WorkoutType.TREADMILL, supported, all))
    }

    /** 游泳池的距離要先知道池長，否則函式庫會直接丟出例外。 */
    @Test
    fun `pool swimming does not ask for a distance it cannot calculate`() {
        val supported = setOf(DataType.DISTANCE_TOTAL, DataType.CALORIES_TOTAL)
        assertEquals(
            setOf(DataType.CALORIES_TOTAL),
            requestedDataTypes(WorkoutType.POOL_SWIM, supported, setOf(Manifest.permission.ACTIVITY_RECOGNITION))
        )
    }
}
