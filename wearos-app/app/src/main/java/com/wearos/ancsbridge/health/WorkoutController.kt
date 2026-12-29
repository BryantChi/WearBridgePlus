package com.wearos.ancsbridge.health

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.UUID

/**
 * @param measuredAt 收到這份資料的時間，畫面用它推算目前經過多久
 * @param endFailed 使用者按了結束，但手錶仍在記錄
 */
data class LiveWorkout(
    val workout: Workout,
    val phase: WorkoutPhase,
    val heartRate: Double?,
    val measuredAt: Long,
    val endFailed: Boolean = false
)

data class FinishedWorkout(val id: String, val stoppedBySystem: Boolean)

enum class StartResult { STARTED, OTHER_APP_ACTIVE, FAILED }

/**
 * 運動紀錄的狀態與寫入。所有方法都在主執行緒呼叫，資料庫寫入交給 [io] 依序執行。
 *
 * @param scope 要活得比畫面久：使用者中途離開畫面時，不能讓開始或結束只做一半
 * @param io 必須一次只跑一件工作，寫入順序才不會顛倒
 */
@Suppress("TooManyFunctions") // 一次運動從開始、復原到結束的所有步驟共用同一份狀態
class WorkoutController(
    private val provider: HealthProvider,
    private val database: HealthDatabase,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val _live = MutableStateFlow<LiveWorkout?>(null)
    val live: StateFlow<LiveWorkout?> = _live.asStateFlow()

    private val _finished = MutableStateFlow<FinishedWorkout?>(null)
    val finished: StateFlow<FinishedWorkout?> = _finished.asStateFlow()

    private val pendingBeats = mutableListOf<HeartRateSample>()
    private val pendingRoute = mutableListOf<RoutePoint>()
    private var lastWriteAt = 0L
    private var endFallback: Job? = null
    private var isStarting = false

    /** 由 [scope] 執行，呼叫端只是等結果。 */
    private suspend fun <T> detached(block: suspend () -> T): T = scope.async { block() }.await()

    suspend fun start(type: WorkoutType, granted: Set<String>, replaceOtherApp: Boolean = false): StartResult = detached {
        // 連按兩次不能建立兩筆
        if (isStarting || _live.value != null) return@detached StartResult.FAILED
        isStarting = true
        try {
            begin(type, granted, replaceOtherApp)
        } finally {
            isStarting = false
        }
    }

    private suspend fun begin(type: WorkoutType, granted: Set<String>, replaceOtherApp: Boolean): StartResult {
        val now = clock()
        val workout = Workout(UUID.randomUUID().toString(), type, startedAt = now, updatedAt = now, zone = ZoneId.systemDefault().id)
        return try {
            if (!replaceOtherApp && provider.exerciseStatus() == ExerciseStatus.OTHER_APP) return StartResult.OTHER_APP_ACTIVE
            val supported = provider.capabilities().workouts[type] ?: throw HealthUnavailableException(null)
            // 存不進去就不要開始，否則使用者運動完才發現沒有紀錄
            if (!withContext(io) { database.saveWorkout(workout) }) return StartResult.FAILED
            _finished.value = null
            _live.value = LiveWorkout(workout, WorkoutPhase.STARTING, heartRate = null, measuredAt = now)
            provider.startExercise(type, requestedDataTypes(type, supported, granted), ::onUpdate)
            StartResult.STARTED
        } catch (_: HealthUnavailableException) {
            _live.value = null
            withContext(io) { database.deleteWorkout(workout.id) }
            StartResult.FAILED
        }
    }

    suspend fun pause() = detached { ignoreUnavailable { provider.pauseExercise() } }

    suspend fun resume() = detached { ignoreUnavailable { provider.resumeExercise() } }

    suspend fun end() = detached {
        val before = _live.value
        if (before == null || before.phase == WorkoutPhase.ENDING) return@detached
        _live.value = before.copy(phase = WorkoutPhase.ENDING, endFailed = false)
        try {
            provider.endExercise()
        } catch (_: HealthUnavailableException) {
            if (isStillRunning()) {
                // 不能假裝結束了：GPS 和心率感測器會一直開著。恢復按鈕讓使用者再試一次
                _live.update { it?.copy(phase = before.phase, endFailed = true) }
                return@detached
            }
        }
        if (_live.value == null) return@detached
        // 正常情況由最後一次更新收尾，它帶有完整的總計；沒等到就用手上的資料結束
        endFallback = scope.launch {
            delay(END_TIMEOUT_MS)
            finish(stoppedBySystem = false)
        }
    }

    /** 連狀態都查不到時視為已停止：沒有 App 接收更新，系統最多五分鐘後會自行結束運動。 */
    private suspend fun isStillRunning(): Boolean = try {
        provider.exerciseStatus() == ExerciseStatus.OURS
    } catch (_: HealthUnavailableException) {
        false
    }

    /** 停止量測並丟棄還沒寫入的資料。清除所有資料時使用，之後不能再有任何寫入。 */
    suspend fun discard() {
        if (_live.value == null) return
        endFallback?.cancel()
        _live.value = null
        pendingBeats.clear()
        pendingRoute.clear()
        ignoreUnavailable { provider.endExercise() }
        ignoreUnavailable { provider.detachExercise() }
    }

    /** App 重新啟動時處理上次沒有結束的運動：還在進行就接續，已經停止就用最後更新的時間結束。 */
    suspend fun recover() {
        if (_live.value != null) return
        val workout = withContext(io) { database.unfinishedWorkout() } ?: return
        try {
            if (provider.exerciseStatus() == ExerciseStatus.OURS) {
                _live.value = LiveWorkout(workout, WorkoutPhase.ACTIVE, heartRate = null, measuredAt = workout.updatedAt)
                provider.attachExercise(::onUpdate)
                return
            }
        } catch (_: HealthUnavailableException) {
            _live.value = null
        }
        withContext(io) { database.saveWorkout(workout.copy(endedAt = workout.updatedAt)) }
    }

    private fun onUpdate(snapshot: ExerciseSnapshot) {
        val current = _live.value ?: return
        val now = clock()
        val beats = heartRateSamples(snapshot.data, snapshot.boot)
        pendingBeats += beats
        pendingRoute += routePoints(snapshot.data, snapshot.boot)
        val ended = snapshot.phase == WorkoutPhase.ENDED
        _live.value = LiveWorkout(
            workout = current.workout.updatedWith(snapshot.data, snapshot.activeMillis, now),
            // 使用者已經按了結束，遲到的「進行中」不能讓按鈕又跳回來
            phase = if (current.phase == WorkoutPhase.ENDING && !ended) current.phase else snapshot.phase,
            heartRate = beats.lastOrNull()?.bpm ?: current.heartRate,
            measuredAt = now,
            endFailed = current.endFailed
        )
        when {
            ended -> finish(snapshot.stoppedBySystem)
            // 每秒都寫入會多耗電；最多遺失最後 10 秒
            now - lastWriteAt >= WRITE_INTERVAL_MS || snapshot.phase != current.phase -> write(_live.value!!.workout)
        }
    }

    private fun finish(stoppedBySystem: Boolean) {
        val current = _live.value ?: return
        endFallback?.cancel()
        _live.value = null
        val workout = current.workout.copy(endedAt = clock())
        scope.launch {
            write(workout).join()
            _finished.value = FinishedWorkout(workout.id, stoppedBySystem)
            ignoreUnavailable { provider.detachExercise() }
        }
    }

    private fun write(workout: Workout): Job {
        val beats = pendingBeats.toList().also { pendingBeats.clear() }
        val route = pendingRoute.toList().also { pendingRoute.clear() }
        lastWriteAt = clock()
        return scope.launch(io) {
            // 發現檔案損毀的那一次會失敗，再試一次就會存進新的資料庫。重做不會重複，所以整組一起重試
            if (!save(workout, beats, route)) save(workout, beats, route)
        }
    }

    /** 運動存不進去時仍然要存心率與路線：磁碟已滿時可能還放得下，而先前存過的那筆運動還在。 */
    private fun save(workout: Workout, beats: List<HeartRateSample>, route: List<RoutePoint>): Boolean {
        val saved = database.saveWorkout(workout)
        val added = beats.isEmpty() && route.isEmpty() || database.addSamples(workout.id, beats, route)
        return saved && added
    }

    private suspend fun ignoreUnavailable(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: HealthUnavailableException) {
            // 狀態以 Health Services 回報的為準；送不出去時畫面維持原狀，使用者可以再按一次
        }
    }

    private companion object {
        const val WRITE_INTERVAL_MS = 10_000L
        const val END_TIMEOUT_MS = 10_000L
    }
}
