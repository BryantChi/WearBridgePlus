package com.wearos.ancsbridge.health

import androidx.annotation.StringRes
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.ExerciseType
import com.wearos.ancsbridge.R
import java.time.LocalDate

/** 手錶從午夜開始累計的數值。都是手錶自己量的，不是小米 App 裡的紀錄。 */
enum class DailyMetric(@StringRes val label: Int, val dataType: DataType<*, *>) {
    STEPS(R.string.health_steps, DataType.STEPS_DAILY),
    DISTANCE(R.string.health_distance, DataType.DISTANCE_DAILY),

    /** 包含基礎代謝的總熱量，不能當成「活動熱量」。 */
    CALORIES(R.string.health_calories, DataType.CALORIES_DAILY),
    FLOORS(R.string.health_floors, DataType.FLOORS_DAILY),
    ELEVATION(R.string.workout_elevation, DataType.ELEVATION_GAIN_DAILY)
}

data class DailyTotal(val date: LocalDate, val metric: DailyMetric, val value: Double, val measuredAt: Long)

enum class WorkoutType(@StringRes val label: Int, val exerciseType: ExerciseType, val usesLocation: Boolean = false) {
    OUTDOOR_RUN(R.string.workout_outdoor_run, ExerciseType.RUNNING, usesLocation = true),
    TREADMILL(R.string.workout_treadmill, ExerciseType.RUNNING_TREADMILL),
    WALK(R.string.workout_walk, ExerciseType.WALKING, usesLocation = true),
    HIKE(R.string.workout_hike, ExerciseType.HIKING, usesLocation = true),
    BIKE(R.string.workout_bike, ExerciseType.BIKING, usesLocation = true),
    POOL_SWIM(R.string.workout_pool_swim, ExerciseType.SWIMMING_POOL),
    OPEN_WATER_SWIM(R.string.workout_open_water_swim, ExerciseType.SWIMMING_OPEN_WATER, usesLocation = true),
    STRENGTH(R.string.workout_strength, ExerciseType.STRENGTH_TRAINING),
    YOGA(R.string.workout_yoga, ExerciseType.YOGA),
    HIIT(R.string.workout_hiit, ExerciseType.HIGH_INTENSITY_INTERVAL_TRAINING),
    OTHER(R.string.workout_other, ExerciseType.WORKOUT)
}

/**
 * 一次運動。時間都是 UTC 毫秒，另外記下當時的時區。
 * 沒有量到的數值是 null，畫面顯示「–」；0 代表真的量到 0。
 */
data class Workout(
    val id: String,
    val type: WorkoutType,
    val startedAt: Long,
    val updatedAt: Long,
    val zone: String,
    val endedAt: Long? = null,
    val activeMillis: Long = 0,
    val distanceMeters: Double? = null,
    val calories: Double? = null,
    val averageHeartRate: Double? = null,
    val maxHeartRate: Double? = null,
    val maxSpeed: Double? = null,
    val elevationGain: Double? = null,
    /** 手錶估算的最大攝氧量，單位 ml/kg/min */
    val vo2Max: Double? = null
)

data class HeartRateSample(val time: Long, val bpm: Double)

/** 背景心率傳到 iPhone 的進度。[code] 會存進資料庫，不能更改既有的數字。 */
enum class SyncState(val code: Int) { PENDING(0), CONFIRMED(1), REJECTED(2) }

/** 同一批的時區一定相同；null 是升級前的舊資料，不知道時區。 */
data class PendingHeartRates(val zone: String?, val samples: List<HeartRateSample>)

/** 資料庫現在能不能用。讀取失敗時只會回傳空的，畫面要靠這裡分辨「沒有資料」與「讀不到」。 */
enum class DatabaseCondition {
    OK,

    /** 打不開，或讀取失敗。 */
    UNREADABLE,

    /** 讀得到，但存不進去，例如磁碟已滿。 */
    NOT_WRITABLE
}

data class RoutePoint(val time: Long, val latitude: Double, val longitude: Double, val altitude: Double?)

/**
 * 這支手錶實際提供的項目，由系統回報，不用型號猜測。
 *
 * @param sleep 能否分辨睡著與醒著。Google 沒有要求每支手錶都要有
 * @param heartRate 能否在畫面開著時即時測量
 */
data class HealthCapabilities(
    val daily: Set<DailyMetric>,
    val sleep: Boolean,
    val backgroundHeartRate: Boolean,
    val heartRate: Boolean,
    val workouts: Map<WorkoutType, Set<DataType<*, *>>>
)

/** 向系統註冊的背景資料。 */
data class PassiveRequest(val metrics: Set<DailyMetric>, val sleep: Boolean, val heartRate: Boolean)
