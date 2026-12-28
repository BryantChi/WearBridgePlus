package com.wearos.ancsbridge.health

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import androidx.health.services.client.ExerciseUpdateCallback
import androidx.health.services.client.HealthServices
import androidx.health.services.client.MeasureCallback
import androidx.health.services.client.clearPassiveListenerService
import androidx.health.services.client.clearUpdateCallback
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.DataTypeAvailability
import androidx.health.services.client.data.DeltaDataType
import androidx.health.services.client.data.ExerciseConfig
import androidx.health.services.client.data.ExerciseEndReason
import androidx.health.services.client.data.ExerciseLapSummary
import androidx.health.services.client.data.ExerciseState
import androidx.health.services.client.data.ExerciseTrackedStatus
import androidx.health.services.client.data.ExerciseUpdate
import androidx.health.services.client.data.ExerciseUpdate.ActiveDurationCheckpoint
import androidx.health.services.client.data.PassiveListenerConfig
import androidx.health.services.client.data.UserActivityState
import androidx.health.services.client.endExercise
import androidx.health.services.client.flush
import androidx.health.services.client.getCapabilities
import androidx.health.services.client.getCurrentExerciseInfo
import androidx.health.services.client.pauseExercise
import androidx.health.services.client.resumeExercise
import androidx.health.services.client.setPassiveListenerService
import androidx.health.services.client.startExercise
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.time.Duration
import java.time.Instant

/** 開機的時刻。Health Services 的資料點只記錄「開機後多久」。 */
internal fun bootInstant(): Instant = Instant.ofEpochMilli(System.currentTimeMillis() - SystemClock.elapsedRealtime())

/** 透過 Wear OS 的 Health Services 取得資料。全程只在手錶內部溝通。 */
class HealthServicesProvider(context: Context) : HealthProvider {

    private val client = HealthServices.getClient(context)
    private val exercise get() = client.exerciseClient
    private val passive get() = client.passiveMonitoringClient
    private val measure get() = client.measureClient

    private var updateCallback: ExerciseUpdateCallback? = null

    override suspend fun capabilities(): HealthCapabilities = healthCall {
        val background = passive.getCapabilities()
        val passiveTypes = background.supportedDataTypesPassiveMonitoring
        val workouts = exercise.getCapabilities().typeToCapabilities
        HealthCapabilities(
            daily = DailyMetric.entries.filter { it.dataType in passiveTypes }.toSet(),
            sleep = UserActivityState.USER_ACTIVITY_ASLEEP in background.supportedUserActivityStates,
            backgroundHeartRate = DataType.HEART_RATE_BPM in passiveTypes,
            heartRate = DataType.HEART_RATE_BPM in measure.getCapabilities().supportedDataTypesMeasure,
            workouts = WorkoutType.entries.mapNotNull { type ->
                workouts[type.exerciseType]?.let { type to it.supportedDataTypes }
            }.toMap()
        )
    }

    override suspend fun registerPassive(request: PassiveRequest) = healthCall {
        val types: Set<DataType<*, *>> = request.metrics.map { it.dataType }.toSet()
        val config = PassiveListenerConfig.builder()
            .setDataTypes(if (request.heartRate) types + DataType.HEART_RATE_BPM else types)
            .setShouldUserActivityInfoBeRequested(request.sleep)
            .build()
        passive.setPassiveListenerService(PassiveDataService::class.java, config)
        Unit
    }

    override suspend fun unregisterPassive() = healthCall {
        passive.clearPassiveListenerService()
        Unit
    }

    /** 請系統立刻送出累積的資料，不等下一次排程。 */
    override suspend fun refreshPassive() = healthCall {
        passive.flush()
        Unit
    }

    override fun heartRate(): Flow<HeartRateReading> = callbackFlow {
        val callback = object : MeasureCallback {
            override fun onAvailabilityChanged(dataType: DeltaDataType<*, *>, availability: Availability) {
                when (availability) {
                    DataTypeAvailability.UNAVAILABLE_DEVICE_OFF_BODY -> trySend(HeartRateReading.NotWorn)
                    DataTypeAvailability.ACQUIRING -> trySend(HeartRateReading.Measuring)
                }
            }

            override fun onDataReceived(data: DataPointContainer) {
                heartRateSamples(data, bootInstant()).lastOrNull()?.let { trySend(HeartRateReading.Value(it.bpm)) }
            }

            override fun onRegistrationFailed(throwable: Throwable) {
                close(HealthUnavailableException(throwable))
            }
        }
        trySend(HeartRateReading.Measuring)
        measure.registerMeasureCallback(DataType.HEART_RATE_BPM, callback)
        // 一定要解除註冊，否則離開畫面後心率感測器還會一直亮著
        awaitClose { measure.unregisterMeasureCallbackAsync(DataType.HEART_RATE_BPM, callback) }
    }

    // 這些常數是公開介面；lint 誤判，因為函式庫把限制標在包住它們的 annotation class 上
    @SuppressLint("RestrictedApi", "WrongConstant")
    override suspend fun exerciseStatus(): ExerciseStatus = healthCall {
        when (exercise.getCurrentExerciseInfo().exerciseTrackedStatus) {
            ExerciseTrackedStatus.OWNED_EXERCISE_IN_PROGRESS -> ExerciseStatus.OURS
            ExerciseTrackedStatus.OTHER_APP_IN_PROGRESS -> ExerciseStatus.OTHER_APP
            else -> ExerciseStatus.NONE
        }
    }

    override suspend fun startExercise(
        type: WorkoutType,
        dataTypes: Set<DataType<*, *>>,
        onUpdate: (ExerciseSnapshot) -> Unit
    ) {
        try {
            attachExercise(onUpdate)
            healthCall {
                exercise.startExercise(
                    ExerciseConfig.builder(type.exerciseType)
                        .setDataTypes(dataTypes)
                        .setIsGpsEnabled(DataType.LOCATION in dataTypes)
                        .build()
                )
            }
        } catch (e: HealthUnavailableException) {
            detachExercise()
            throw e
        }
    }

    override suspend fun attachExercise(onUpdate: (ExerciseSnapshot) -> Unit) {
        val registered = CompletableDeferred<Unit>()
        val callback = object : ExerciseUpdateCallback {
            override fun onRegistered() {
                registered.complete(Unit)
            }

            override fun onRegistrationFailed(throwable: Throwable) {
                registered.completeExceptionally(HealthUnavailableException(throwable))
            }

            override fun onExerciseUpdateReceived(update: ExerciseUpdate) = onUpdate(update.toSnapshot())
            override fun onLapSummaryReceived(lapSummary: ExerciseLapSummary) = Unit
            override fun onAvailabilityChanged(dataType: DataType<*, *>, availability: Availability) = Unit
        }
        updateCallback = callback
        exercise.setUpdateCallback(callback)
        healthCall { registered.await() }
    }

    override suspend fun detachExercise() {
        val callback = updateCallback ?: return
        updateCallback = null
        try {
            healthCall { exercise.clearUpdateCallback(callback) }
        } catch (_: HealthUnavailableException) {
            // 服務已經不在，不會再送更新來
        }
    }

    override suspend fun pauseExercise() = healthCall {
        exercise.pauseExercise()
        Unit
    }

    override suspend fun resumeExercise() = healthCall {
        exercise.resumeExercise()
        Unit
    }

    override suspend fun endExercise() = healthCall {
        exercise.endExercise()
        Unit
    }

    @SuppressLint("RestrictedApi", "WrongConstant") // 理由同 exerciseStatus
    private fun ExerciseUpdate.toSnapshot() = ExerciseSnapshot(
        phase = phaseOf(exerciseStateInfo.state),
        activeMillis = activeMillis(activeDurationCheckpoint, exerciseStateInfo.state, Instant.now()),
        data = latestMetrics,
        boot = bootInstant(),
        stoppedBySystem = exerciseStateInfo.state.isEnded && exerciseStateInfo.endReason != ExerciseEndReason.USER_END
    )
}

/**
 * 實際運動時間，不含暫停。[ActiveDurationCheckpoint.activeDuration] 只是上次開始或暫停那一刻的累計值，
 * 運動進行中要再加上之後經過的時間，直接使用會永遠停在 0。
 */
internal fun activeMillis(checkpoint: ActiveDurationCheckpoint?, state: ExerciseState, now: Instant): Long {
    if (checkpoint == null) return 0
    val counted = checkpoint.activeDuration.toMillis()
    if (state.isPaused || state.isEnded) return counted
    return counted + Duration.between(checkpoint.time, now).toMillis().coerceAtLeast(0)
}

internal fun phaseOf(state: ExerciseState): WorkoutPhase = when {
    state.isEnded -> WorkoutPhase.ENDED
    state.isEnding -> WorkoutPhase.ENDING
    state.isPaused || state == ExerciseState.USER_PAUSING || state == ExerciseState.AUTO_PAUSING -> WorkoutPhase.PAUSED
    state == ExerciseState.PREPARING || state == ExerciseState.USER_STARTING -> WorkoutPhase.STARTING
    else -> WorkoutPhase.ACTIVE
}
