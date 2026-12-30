package com.wearos.ancsbridge.health

import androidx.health.services.client.data.DataPoint
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import java.time.Instant

/** 不需要手錶的健康資料來源，由測試決定回應內容與時機。 */
internal class FakeHealthProvider : HealthProvider {
    var status = ExerciseStatus.NONE
    var failStart = false
    var beforeStart: suspend () -> Unit = {}
    var failEnd = false
    var requested: Set<DataType<*, *>>? = null
    val calls = mutableListOf<String>()

    /** 停止接收之後，系統仍把已經在路上的資料送來。 */
    var sendsAfterDetach = false
    private var listener: ((ExerciseSnapshot) -> Unit)? = null
    val isListening get() = listener != null

    override suspend fun capabilities() = HealthCapabilities(
        daily = emptySet(), sleep = false, backgroundHeartRate = false, heartRate = true,
        workouts = mapOf(WorkoutType.OUTDOOR_RUN to setOf(DataType.HEART_RATE_BPM, DataType.DISTANCE_TOTAL))
    )

    override suspend fun registerPassive(request: PassiveRequest) = Unit
    override suspend fun unregisterPassive() = Unit
    override suspend fun refreshPassive() = Unit
    override fun heartRate() = throw UnsupportedOperationException()
    override suspend fun exerciseStatus() = status

    override suspend fun startExercise(type: WorkoutType, dataTypes: Set<DataType<*, *>>, onUpdate: (ExerciseSnapshot) -> Unit) {
        calls += "start"
        beforeStart()
        if (failStart) throw HealthUnavailableException(null)
        requested = dataTypes
        listener = onUpdate
    }

    override suspend fun attachExercise(onUpdate: (ExerciseSnapshot) -> Unit) {
        calls += "attach"
        listener = onUpdate
    }

    override suspend fun detachExercise() { if (!sendsAfterDetach) listener = null }
    override suspend fun pauseExercise() { calls += "pause" }
    override suspend fun resumeExercise() { calls += "resume" }
    override suspend fun endExercise() {
        calls += "end"
        if (failEnd) throw HealthUnavailableException(null)
    }

    fun send(phase: WorkoutPhase, activeMillis: Long, vararg points: DataPoint<*>, stoppedBySystem: Boolean = false) =
        listener!!(ExerciseSnapshot(phase, activeMillis, DataPointContainer(points.toList()), Instant.EPOCH, stoppedBySystem))
}
