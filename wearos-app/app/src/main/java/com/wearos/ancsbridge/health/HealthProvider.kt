package com.wearos.ancsbridge.health

import androidx.health.services.client.HealthServicesException
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withTimeout
import java.time.Instant
import java.util.concurrent.ExecutionException

/** 手錶沒有健康資料服務、權限被收回，或服務沒有回應。 */
class HealthUnavailableException(cause: Throwable?) : Exception(cause)

enum class ExerciseStatus { NONE, OURS, OTHER_APP }

enum class WorkoutPhase { STARTING, ACTIVE, PAUSED, ENDING, ENDED }

/** @param stoppedBySystem 不是使用者按結束，而是系統或其他 App 停止了運動 */
class ExerciseSnapshot(
    val phase: WorkoutPhase,
    val activeMillis: Long,
    val data: DataPointContainer,
    val boot: Instant,
    val stoppedBySystem: Boolean = false
)

sealed interface HeartRateReading {
    data object Measuring : HeartRateReading
    data object NotWorn : HeartRateReading
    data class Value(val bpm: Double) : HeartRateReading
}

/** 感測器資料的來源。與系統服務隔開，規則才能在電腦上測試，日後也能換成其他來源。 */
@Suppress("TooManyFunctions") // 對應 Health Services 的三組功能，由同一個來源提供
interface HealthProvider {
    suspend fun capabilities(): HealthCapabilities

    /** 取代先前的註冊，不是加入：系統每個 App 只保留一份。 */
    suspend fun registerPassive(request: PassiveRequest)
    suspend fun unregisterPassive()
    suspend fun refreshPassive()

    /** 收集期間才會開啟感測器，停止收集就關閉。 */
    fun heartRate(): Flow<HeartRateReading>

    suspend fun exerciseStatus(): ExerciseStatus
    suspend fun startExercise(type: WorkoutType, dataTypes: Set<DataType<*, *>>, onUpdate: (ExerciseSnapshot) -> Unit)
    suspend fun attachExercise(onUpdate: (ExerciseSnapshot) -> Unit)
    suspend fun detachExercise()
    suspend fun pauseExercise()
    suspend fun resumeExercise()
    suspend fun endExercise()
}

private const val CALL_TIMEOUT_MS = 10_000L

/**
 * 呼叫 Health Services，失敗一律轉成 [HealthUnavailableException]。
 *
 * 連不上服務時，函式庫丟的是 CancellationException。在協程裡它代表「正常取消」，
 * 不處理的話協程會無聲結束，畫面永遠停在讀取中。
 */
@Suppress("ThrowsCount") // 每一種失敗都要轉換，合併會誤吞真正的取消
internal suspend fun <T> healthCall(block: suspend () -> T): T = try {
    withTimeout(CALL_TIMEOUT_MS) { block() }
} catch (e: CancellationException) {
    currentCoroutineContext().ensureActive() // 真的是使用者離開畫面時，照常取消
    throw HealthUnavailableException(e)
} catch (e: HealthServicesException) {
    throw HealthUnavailableException(e)
} catch (e: SecurityException) {
    throw HealthUnavailableException(e)
} catch (e: ExecutionException) {
    throw HealthUnavailableException(e)
}
