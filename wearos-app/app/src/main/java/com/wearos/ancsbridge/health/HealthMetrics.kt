package com.wearos.ancsbridge.health

import android.Manifest
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import java.time.Instant
import java.time.ZoneId

/**
 * 每一天、每個項目最新的累計值。系統可能隔好幾個小時才送出一批，裡面會同時有昨天和今天的資料。
 * 資料點的時間是「開機後多久」，要加上開機時刻才是真正的時間。
 */
internal fun dailyTotals(data: DataPointContainer, boot: Instant, zone: ZoneId): List<DailyTotal> =
    data.intervalDataPoints.mapNotNull { point ->
        val metric = DailyMetric.entries.firstOrNull { it.dataType == point.dataType } ?: return@mapNotNull null
        val value = (point.value as? Number)?.toDouble() ?: return@mapNotNull null
        DailyTotal(
            // 用開始時間決定日期：結束時間可能剛好落在隔天的 00:00
            date = point.getStartInstant(boot).atZone(zone).toLocalDate(),
            metric = metric,
            value = value,
            measuredAt = point.getEndInstant(boot).toEpochMilli()
        )
    }.groupBy { it.date to it.metric }.values.map { sameDay -> sameDay.maxBy { it.measuredAt } }

/** 每次更新只帶有變動的項目，沒帶到的要保留原本的值。 */
internal fun Workout.updatedWith(data: DataPointContainer, activeMillis: Long, now: Long): Workout {
    val heartRate = data.getData(DataType.HEART_RATE_BPM_STATS)
    return copy(
        updatedAt = now,
        activeMillis = activeMillis,
        distanceMeters = data.getData(DataType.DISTANCE_TOTAL)?.total ?: distanceMeters,
        calories = data.getData(DataType.CALORIES_TOTAL)?.total ?: calories,
        averageHeartRate = heartRate?.average ?: averageHeartRate,
        maxHeartRate = heartRate?.max ?: maxHeartRate,
        maxSpeed = data.getData(DataType.SPEED_STATS)?.max ?: maxSpeed,
        elevationGain = data.getData(DataType.ELEVATION_GAIN_TOTAL)?.total ?: elevationGain,
        vo2Max = data.getData(DataType.VO2_MAX).lastOrNull { it.value > 0 }?.value ?: vo2Max
    )
}

/** 感測器沒貼緊皮膚時會回報 0，那不是心率。 */
internal fun heartRateSamples(data: DataPointContainer, boot: Instant): List<HeartRateSample> =
    data.getData(DataType.HEART_RATE_BPM)
        .filter { it.value > 0 }
        .map { HeartRateSample(it.getTimeInstant(boot).toEpochMilli(), it.value) }

internal fun routePoints(data: DataPointContainer, boot: Instant): List<RoutePoint> =
    data.getData(DataType.LOCATION).map {
        RoutePoint(
            it.getTimeInstant(boot).toEpochMilli(),
            it.value.latitude,
            it.value.longitude,
            it.value.altitude.takeUnless(Double::isNaN)
        )
    }

private val ACTIVITY = setOf(Manifest.permission.ACTIVITY_RECOGNITION)
private val SENSORS = setOf(Manifest.permission.BODY_SENSORS)

private val WANTED: Map<DataType<*, *>, Set<String>> = mapOf(
    DataType.HEART_RATE_BPM to SENSORS,
    DataType.HEART_RATE_BPM_STATS to SENSORS,
    DataType.LOCATION to setOf(Manifest.permission.ACCESS_FINE_LOCATION),
    DataType.DISTANCE_TOTAL to ACTIVITY,
    DataType.CALORIES_TOTAL to ACTIVITY,
    DataType.SPEED_STATS to ACTIVITY,
    DataType.ELEVATION_GAIN_TOTAL to ACTIVITY,
    // 由心率與速度估算
    DataType.VO2_MAX to ACTIVITY + SENSORS
)

/** 只要求手錶支援、使用者也授權的項目；多要求一項，系統就會拒絕整個運動。 */
internal fun requestedDataTypes(type: WorkoutType, supported: Set<DataType<*, *>>, granted: Set<String>): Set<DataType<*, *>> =
    WANTED.filter { (dataType, permissions) ->
        when {
            dataType !in supported || !granted.containsAll(permissions) -> false
            dataType == DataType.LOCATION -> type.usesLocation
            // 游泳池的距離要先知道池長，用猜的會記錄錯誤的距離
            dataType == DataType.DISTANCE_TOTAL || dataType == DataType.SPEED_STATS -> type != WorkoutType.POOL_SWIM
            else -> true
        }
    }.keys
