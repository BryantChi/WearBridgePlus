package com.wearos.ancsbridge.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.health.services.client.data.DataType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.composable
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.health.DailyMetric
import com.wearos.ancsbridge.health.DailyTotal
import com.wearos.ancsbridge.health.DatabaseCondition
import com.wearos.ancsbridge.health.HealthCapabilities
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.HealthUnavailableException
import com.wearos.ancsbridge.health.HeartRateReading
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.LiveWorkout
import com.wearos.ancsbridge.health.MAX_DAMAGED
import com.wearos.ancsbridge.health.Recording
import com.wearos.ancsbridge.health.SleepNight
import com.wearos.ancsbridge.health.StartResult
import com.wearos.ancsbridge.health.Workout
import com.wearos.ancsbridge.health.WorkoutPhase
import com.wearos.ancsbridge.health.WorkoutService
import com.wearos.ancsbridge.health.WorkoutType
import com.wearos.ancsbridge.health.sleepNights
import com.wearos.ancsbridge.health.sync.SyncSettings
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import kotlin.math.roundToInt

internal const val HEALTH_ROUTE = "health"
internal const val LIVE_WORKOUT_ROUTE = "health/live"
private const val HEART_RATE = "health/heart_rate"
private const val WORKOUT_TYPES = "health/workouts"
private const val WORKOUT_HISTORY = "health/history"
private const val WORKOUT_DETAIL = "health/history/{id}"
private const val SENSORS = "health/sensors"
private const val RECORDING = "health/recording"
private const val SLEEP = "health/sleep"
private const val SYNC = "health/sync"

private val LOCATION_PERMISSIONS =
    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

private fun Context.granted(permissions: Collection<String>): Set<String> =
    permissions.filter { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }.toSet()

@Suppress("LongMethod") // 每一頁一小段路由註冊，與 settingsScreens 相同
internal fun NavGraphBuilder.healthScreens(nav: NavHostController) {
    composable(HEALTH_ROUTE) { HealthRoute(onOpen = nav::navigate) }
    composable(RECORDING) { RecordingRoute() }
    composable(SLEEP) { SleepRoute() }
    composable(SYNC) { SyncRoute(onOpenRecording = { nav.navigate(RECORDING) }) }
    composable(HEART_RATE) {
        WithPermissions(listOf(Manifest.permission.BODY_SENSORS), R.string.heart_rate_title) {
            val provider = app().healthProvider
            HeartRateRoute(remember { provider.heartRate() })
        }
    }
    composable(WORKOUT_TYPES) {
        WorkoutTypeRoute(onStarted = {
            nav.navigate(LIVE_WORKOUT_ROUTE) { popUpTo(HEALTH_ROUTE) }
        })
    }
    composable(LIVE_WORKOUT_ROUTE) {
        val workouts = app().workouts
        val scope = rememberCoroutineScope()
        val live by workouts.live.collectAsState()
        val finished by workouts.finished.collectAsState()
        LaunchedEffect(live, finished) {
            val done = finished
            if (live == null && done != null) {
                nav.navigate(WORKOUT_DETAIL.replace("{id}", done.id)) { popUpTo(LIVE_WORKOUT_ROUTE) { inclusive = true } }
            }
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val now by produceState(System.currentTimeMillis()) {
            // 看不到畫面時不必每秒更新，省電
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    value = System.currentTimeMillis()
                    delay(1000)
                }
            }
        }
        live?.let {
            LiveWorkoutScreen(
                live = it,
                now = now,
                onPause = { scope.launch { workouts.pause() } },
                onResume = { scope.launch { workouts.resume() } },
                onEnd = { scope.launch { workouts.end() } }
            )
        }
    }
    composable(WORKOUT_HISTORY) {
        val items = fromHealthDatabase { finishedWorkouts() }
        items?.let { WorkoutHistoryScreen(it) { id -> nav.navigate(WORKOUT_DETAIL.replace("{id}", id)) } }
    }
    composable(WORKOUT_DETAIL) { entry ->
        val app = app()
        val id = entry.arguments?.getString("id").orEmpty()
        val finished by app.workouts.finished.collectAsState()
        val shown = fromHealthDatabase { workout(id)?.let { it to route(id).size } }
        shown?.let { (workout, points) ->
            WorkoutDetailScreen(workout, points, stoppedBySystem = finished?.id == id && finished?.stoppedBySystem == true) {
                app.onHealthThread { app.healthDatabase.deleteWorkout(id) }
                nav.popBackStack()
            }
        }
    }
    composable(SENSORS) {
        val app = app()
        // null 是還在查詢，failure 是查詢失敗，兩者要分開顯示
        val result by produceState<Result<HealthCapabilities>?>(null) {
            value = try {
                Result.success(app.healthProvider.capabilities())
            } catch (e: HealthUnavailableException) {
                Result.failure(e)
            }
        }
        val others = remember { manufacturerSensors(app) }
        result?.let { SensorsScreen(it.getOrNull(), others) }
    }
}

/** 資料庫有變動、發現讀不到、恢復正常，或 [keys] 改變時重新讀取。第一次讀完之前是 null。 */
@Composable
private fun <T> fromHealthDatabase(vararg keys: Any?, read: HealthDatabase.() -> T): T? {
    val app = app()
    val version by app.healthDatabase.changes.collectAsState()
    val condition by app.healthDatabase.condition.collectAsState()
    val value by produceState<T?>(null, version, condition, *keys) {
        value = withContext(app.healthDispatcher) { app.healthDatabase.read() }
    }
    return value
}

/** 進入頁面時要求權限；拒絕後說明原因，並提供前往系統設定的按鈕。 */
@Composable
private fun WithPermissions(permissions: List<String>, @StringRes title: Int, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.granted(permissions).size == permissions.size) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = context.granted(permissions).size == permissions.size
    }
    LaunchedEffect(Unit) { if (!allowed) launcher.launch(permissions.toTypedArray()) }
    if (allowed) content() else WearList(stringResource(title)) { permissionNotice(context) }
}

private fun ScalingLazyListScope.permissionNotice(context: Context) {
    message(R.string.health_permission)
    item {
        Button(onClick = { context.openSettings(appDetailsIntent(context)) }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.permission_grant))
        }
    }
}

@Composable
internal fun HealthRoute(onOpen: (String) -> Unit) {
    val app = app()
    val enabled by app.backgroundRecording.enabled.collectAsState()
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now()
    val midnight = today.atStartOfDay(zone).toInstant().toEpochMilli()
    val totals = fromHealthDatabase { daily(today) }.orEmpty()
    val beats = fromHealthDatabase { backgroundHeartRates(midnight, Long.MAX_VALUE) }.orEmpty()
    val lastNight = fromHealthDatabase { sleepNights(from = today, zone) }?.maxByOrNull { it.asleepMillis }
    val notices = fromHealthDatabase {
        HealthNotices(
            pending = pendingHeartRateCount(),
            daysWithoutSync = SyncSettings(app).daysWithoutSuccess(System.currentTimeMillis()),
            condition = condition.value,
            damagedFiles = damagedFiles()
        )
    } ?: HealthNotices()
    LaunchedEffect(enabled) {
        if (enabled.isEmpty()) return@LaunchedEffect
        try {
            app.healthProvider.refreshPassive()
        } catch (_: HealthUnavailableException) {
            // 沒有新資料時，畫面仍會顯示已經存下的數值與更新時間
        }
    }
    HealthScreen(enabled, totals, beats, lastNight, notices, onOpen)
}

/**
 * 健康頁上需要使用者注意的事。
 *
 * @param pending 還沒傳到 iPhone 的筆數，null 代表讀不到
 * @param daysWithoutSync 連續幾天沒有同步成功，null 代表沒有開啟同步或算不出來
 * @param damagedFiles 保留了幾份損毀的紀錄
 */
data class HealthNotices(
    val pending: Int? = 0,
    val daysWithoutSync: Int? = null,
    val condition: DatabaseCondition = DatabaseCondition.OK,
    val damagedFiles: Int = 0
)

/** @param lastNight 今天醒來的睡眠中最長的一次 */
@Composable
fun HealthScreen(
    enabled: Set<Recording>,
    totals: List<DailyTotal>,
    heartRates: List<HeartRateSample>,
    lastNight: SleepNight?,
    notices: HealthNotices = HealthNotices(),
    onOpen: (String) -> Unit
) {
    val timeFormat = DateFormat.getTimeFormat(LocalContext.current)
    WearList(stringResource(R.string.health_title)) {
        attention(notices)
        val measuresToday = Recording.ACTIVITY in enabled || Recording.HEART_RATE in enabled
        when {
            enabled.isEmpty() -> message(R.string.health_nothing_enabled)
            // 資料庫有問題時，再等也不會有資料
            measuresToday && totals.isEmpty() && heartRates.isEmpty() && notices.condition == DatabaseCondition.OK ->
                message(R.string.health_waiting)
        }
        items(totals) { ValueRow(stringResource(it.metric.label), it.text()) }
        if (heartRates.isNotEmpty()) {
            row(R.string.health_heart_rate_today) {
                stringResource(
                    R.string.unit_bpm_range,
                    heartRates.minOf { it.bpm }.roundToInt(),
                    heartRates.maxOf { it.bpm }.roundToInt()
                )
            }
        }
        if (Recording.SLEEP in enabled) row(R.string.sleep_title) { lastNight?.let { hours(it.asleepMillis) } ?: "–" }
        (totals.map { it.measuredAt } + heartRates.map { it.time }).maxOrNull()?.let { time ->
            item {
                Text(
                    stringResource(R.string.health_updated, timeFormat.format(Date(time))),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(MENU) { (label, route) ->
            FilledTonalButton(
                onClick = { onOpen(route) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(label)) }
            )
        }
        if (notices.damagedFiles in 1 until MAX_DAMAGED) message(R.string.health_damaged)
    }
}

/** 之後會遺失資料的事放在最上面。 */
private fun ScalingLazyListScope.attention(notices: HealthNotices) {
    if (notices.damagedFiles >= MAX_DAMAGED) message(R.string.health_damaged_full)
    when (notices.condition) {
        DatabaseCondition.OK -> Unit
        DatabaseCondition.UNREADABLE -> message(R.string.health_unreadable)
        DatabaseCondition.NOT_WRITABLE -> message(R.string.health_not_writable)
    }
    val days = notices.daysWithoutSync ?: return
    val pending = notices.pending ?: return
    if (days >= DAYS_BEFORE_NOTICE && pending > 0) message { stringResource(R.string.health_not_synced, days, pending) }
}

/** iPhone App 每 7 天要重新安裝，滿 7 天沒有成功就很可能是到期了。 */
private const val DAYS_BEFORE_NOTICE = 7

@Composable
private fun SyncRoute(onOpenRecording: () -> Unit) {
    val app = app()
    val sync = app.healthSync
    val status by sync.status.collectAsState()
    val isClearing by app.isClearing.collectAsState()
    val connection by AncsService.sharedConnectionState.collectAsState()
    val enabled by app.backgroundRecording.enabled.collectAsState()
    // 上次成功與停止原因都是先存好才改變狀態，所以跟著狀態重新讀取就不會看到舊的
    val stored = fromHealthDatabase(status) {
        val settings = SyncSettings(app)
        SyncPage(
            status = status,
            pending = pendingHeartRateCount(),
            oldest = nextPendingHeartRates(limit = 1)?.samples?.firstOrNull()?.time,
            condition = condition.value,
            lastSuccess = settings.lastSuccess,
            lastStop = settings.lastStop,
            expired = settings.expiredCount,
            now = System.currentTimeMillis()
        )
    } ?: return
    HealthSyncScreen(
        page = stored.copy(
            // 開關與進度要馬上反應，不等資料庫
            status = status,
            isClearing = isClearing,
            isIPhoneConnected = connection is ConnectionState.Connected,
            isRecording = Recording.HEART_RATE in enabled
        ),
        onTurnOn = { sync.enable() },
        onTurnOff = sync::disable,
        onSyncNow = sync::syncNow,
        onOpenRecording = onOpenRecording
    )
}

@Composable
private fun RecordingRoute() {
    val app = app()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled by app.backgroundRecording.enabled.collectAsState()
    var notice by remember { mutableStateOf<Int?>(null) }
    var waiting by remember { mutableStateOf<Recording?>(null) }

    fun nextPermission(item: Recording) = item.permissions.firstOrNull { it !in context.granted(item.permissions) }

    fun enable(item: Recording) {
        waiting = null
        scope.launch { notice = if (app.backgroundRecording.enable(item)) null else R.string.recording_unsupported }
    }

    // 背景感測器權限必須在一般權限同意之後另外要求，一起要求時系統會直接忽略，所以一次只問一項
    var asking by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asking = null
        val item = waiting ?: return@rememberLauncherForActivityResult
        if (granted) {
            asking = nextPermission(item)
            if (asking == null) enable(item)
        } else {
            waiting = null
            notice = R.string.health_permission
        }
    }
    LaunchedEffect(asking) { asking?.let(launcher::launch) }
    RecordingScreen(enabled, notice) { item, on ->
        notice = null
        if (!on) return@RecordingScreen app.stopRecording(item)
        waiting = item
        asking = nextPermission(item)
        if (asking == null) enable(item)
    }
}

@Composable
fun RecordingScreen(enabled: Set<Recording>, @StringRes notice: Int?, onToggle: (Recording, Boolean) -> Unit) {
    val context = LocalContext.current
    WearList(stringResource(R.string.recording_title)) {
        when (notice) {
            null -> Unit
            R.string.health_permission -> permissionNotice(context)
            else -> message(notice)
        }
        Recording.entries.forEach { item -> switch(item.label, item.description, item in enabled) { onToggle(item, it) } }
        message(R.string.recording_note)
    }
}

@Composable
private fun SleepRoute() {
    val app = app()
    val enabled by app.backgroundRecording.enabled.collectAsState()
    val nights = fromHealthDatabase {
        sleepNights(from = LocalDate.now().minusDays(SLEEP_DAYS_SHOWN), ZoneId.systemDefault())
            .map { it to it.averageHeartRate(backgroundHeartRates(it.start, it.end)) }
    }
    nights?.let { SleepScreen(Recording.SLEEP in enabled, it) }
}

private const val SLEEP_DAYS_SHOWN = 14L

/** @param nights 每次睡眠與睡著時的平均心率（沒有量到是 null） */
@Composable
fun SleepScreen(enabled: Boolean, nights: List<Pair<SleepNight, Double?>>) {
    val context = LocalContext.current
    val timeFormat = DateFormat.getTimeFormat(context)
    val dateFormat = DateFormat.getMediumDateFormat(context)
    WearList(stringResource(R.string.sleep_title)) {
        if (nights.isEmpty()) message(if (enabled) R.string.sleep_empty else R.string.sleep_off)
        items(nights) { (night, heartRate) ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            ) {
                Text(
                    dateFormat.format(Date(night.end)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(hours(night.asleepMillis), style = MaterialTheme.typography.titleLarge)
                val details = buildList {
                    add("${timeFormat.format(Date(night.start))} – ${timeFormat.format(Date(night.end))}")
                    if (night.awakenings > 0) {
                        add(stringResource(R.string.sleep_awake, night.awakenings, (night.awakeMillis / 60_000).toInt()))
                    }
                    heartRate?.let { add(stringResource(R.string.sleep_heart_rate, it.roundToInt())) }
                }
                details.forEach { Text(it, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
            }
        }
        if (nights.isNotEmpty() || enabled) message(R.string.sleep_note)
    }
}

private val MENU = listOf(
    R.string.workout_start to WORKOUT_TYPES,
    R.string.workout_history to WORKOUT_HISTORY,
    R.string.sleep_title to SLEEP,
    R.string.sync_title to SYNC,
    R.string.heart_rate_title to HEART_RATE,
    R.string.recording_title to RECORDING,
    R.string.sensors_title to SENSORS
)

@Composable
private fun DailyTotal.text(): String = when (metric) {
    DailyMetric.STEPS, DailyMetric.FLOORS -> "%,d".format(value.roundToInt())
    DailyMetric.DISTANCE -> kilometers(value)
    DailyMetric.CALORIES -> stringResource(R.string.unit_kcal, value.roundToInt())
    DailyMetric.ELEVATION -> stringResource(R.string.unit_m, value.roundToInt())
}

@Composable
internal fun HeartRateRoute(readings: Flow<HeartRateReading>) {
    var lowest by remember { mutableStateOf<Int?>(null) }
    var highest by remember { mutableStateOf<Int?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reading by produceState<HeartRateReading?>(HeartRateReading.Measuring) {
        // 停止收集感測器才會關閉。按錶冠回到錶面時畫面還在記憶體裡，只靠離開頁面來停止並不夠
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                readings.collect { new ->
                    if (new is HeartRateReading.Value) {
                        val bpm = new.bpm.roundToInt()
                        lowest = minOf(lowest ?: bpm, bpm)
                        highest = maxOf(highest ?: bpm, bpm)
                    }
                    value = new
                }
            } catch (_: HealthUnavailableException) {
                value = null
            }
        }
    }
    HeartRateScreen(reading, lowest, highest)
}

/** @param reading null 代表手錶不提供心率 */
@Composable
fun HeartRateScreen(reading: HeartRateReading?, lowest: Int?, highest: Int?) {
    WearList(stringResource(R.string.heart_rate_title)) {
        when (reading) {
            null -> message(R.string.health_unavailable)
            HeartRateReading.Measuring -> message(R.string.heart_rate_measuring)
            HeartRateReading.NotWorn -> message(R.string.heart_rate_not_worn)
            is HeartRateReading.Value -> item {
                Text(reading.bpm.roundToInt().toString(), style = MaterialTheme.typography.displayLarge)
            }
        }
        if (lowest != null && highest != null) {
            item { Text(stringResource(R.string.heart_rate_range, lowest, highest), style = MaterialTheme.typography.bodySmall) }
        }
        message(R.string.heart_rate_note)
    }
}

@Composable
private fun WorkoutTypeRoute(onStarted: () -> Unit) {
    val app = app()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf<Int?>(null) }
    var conflict by remember { mutableStateOf<WorkoutType?>(null) }
    var waitingForPermission by remember { mutableStateOf<WorkoutType?>(null) }
    val types by produceState<List<WorkoutType>?>(null) {
        value = try {
            app.healthProvider.capabilities().workouts.keys.sorted()
        } catch (_: HealthUnavailableException) {
            emptyList()
        }
    }

    fun start(type: WorkoutType, replaceOtherApp: Boolean) {
        val granted = context.granted(WorkoutService.REQUIRED_PERMISSIONS + LOCATION_PERMISSIONS)
        if (WorkoutService.REQUIRED_PERMISSIONS.none { it in granted }) {
            notice = R.string.health_permission
            return
        }
        notice = R.string.workout_starting
        scope.launch {
            when (app.workouts.start(type, granted, replaceOtherApp)) {
                StartResult.STARTED -> onStarted()
                StartResult.OTHER_APP_ACTIVE -> {
                    notice = null
                    conflict = type
                }
                StartResult.FAILED -> notice = R.string.workout_failed
            }
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // 拒絕部分權限仍可開始，只是少了對應的資料
        waitingForPermission?.let { type -> start(type, replaceOtherApp = false) }
        waitingForPermission = null
    }
    types?.let { available ->
        WorkoutTypeScreen(available, conflict, if (available.isEmpty()) R.string.health_unavailable else notice) { type, replace ->
            val wanted = WorkoutService.REQUIRED_PERMISSIONS + if (type.usesLocation) LOCATION_PERMISSIONS else emptyList()
            if (replace || context.granted(wanted).size == wanted.size) {
                start(type, replace)
            } else {
                waitingForPermission = type
                launcher.launch(wanted.toTypedArray())
            }
        }
    }
}

/** @param conflict 使用者選了這項運動，但另一個 App 正在記錄 */
@Composable
fun WorkoutTypeScreen(
    types: List<WorkoutType>,
    conflict: WorkoutType?,
    @StringRes notice: Int?,
    onStart: (WorkoutType, Boolean) -> Unit
) {
    val context = LocalContext.current
    WearList(stringResource(R.string.workout_start)) {
        when (notice) {
            null -> Unit
            R.string.health_permission -> permissionNotice(context)
            else -> message(notice)
        }
        if (conflict != null) {
            message(R.string.workout_other_app)
            item {
                Button(onClick = { onStart(conflict, true) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.workout_replace))
                }
            }
        }
        items(types) { type ->
            FilledTonalButton(
                onClick = { onStart(type, false) },
                enabled = notice != R.string.workout_starting,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(type.label)) }
            )
        }
    }
}

@Composable
fun LiveWorkoutScreen(live: LiveWorkout, now: Long, onPause: () -> Unit, onResume: () -> Unit, onEnd: () -> Unit) {
    val workout = live.workout
    // Health Services 不一定每秒更新，畫面自行補上經過的時間；暫停時不補
    val elapsed = workout.activeMillis + if (live.phase == WorkoutPhase.ACTIVE) (now - live.measuredAt).coerceAtLeast(0) else 0
    WearList(stringResource(workout.type.label)) {
        item { Text(duration(elapsed), style = MaterialTheme.typography.displayMedium) }
        when (live.phase) {
            WorkoutPhase.STARTING -> message(R.string.workout_starting)
            WorkoutPhase.PAUSED -> message(R.string.workout_paused)
            WorkoutPhase.ENDING, WorkoutPhase.ENDED -> message(R.string.workout_ending)
            WorkoutPhase.ACTIVE -> Unit
        }
        if (live.endFailed) message(R.string.workout_end_failed)
        measurements(live)
        when (live.phase) {
            WorkoutPhase.ACTIVE -> item {
                FilledTonalButton(onClick = onPause, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.workout_pause)) }
            }
            WorkoutPhase.PAUSED -> item {
                Button(onClick = onResume, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.workout_resume)) }
            }
            else -> Unit
        }
        if (live.phase == WorkoutPhase.ACTIVE || live.phase == WorkoutPhase.PAUSED) {
            confirmButton(R.string.workout_end, R.string.workout_end_confirm, onEnd)
        }
    }
}

private fun ScalingLazyListScope.measurements(live: LiveWorkout) {
    live.heartRate?.let { row(R.string.heart_rate_title) { beats(it) } }
    live.workout.distanceMeters?.let { row(R.string.health_distance) { kilometers(it) } }
    live.workout.calories?.let { row(R.string.health_calories) { stringResource(R.string.unit_kcal, it.roundToInt()) } }
}

@Composable
fun WorkoutHistoryScreen(workouts: List<Workout>, onOpen: (String) -> Unit) {
    val dateFormat = DateFormat.getMediumDateFormat(LocalContext.current)
    WearList(stringResource(R.string.workout_history)) {
        if (workouts.isEmpty()) message(R.string.workout_history_empty)
        items(workouts) { workout ->
            FilledTonalButton(
                onClick = { onOpen(workout.id) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(workout.type.label)) },
                secondaryLabel = { Text("${dateFormat.format(Date(workout.startedAt))} · ${duration(workout.activeMillis)}") }
            )
        }
    }
}

/** 沒有量到的項目不列出，避免 0 被當成真的數值。 */
@Composable
fun WorkoutDetailScreen(workout: Workout, routePoints: Int, stoppedBySystem: Boolean, onDelete: () -> Unit) {
    val context = LocalContext.current
    val started = Date(workout.startedAt)
    WearList(stringResource(workout.type.label)) {
        item {
            Text(
                "${DateFormat.getMediumDateFormat(context).format(started)} ${DateFormat.getTimeFormat(context).format(started)}",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        if (stoppedBySystem) message(R.string.workout_stopped_by_system)
        row(R.string.workout_time) { duration(workout.activeMillis) }
        workout.distanceMeters?.let { meters ->
            row(R.string.health_distance) { kilometers(meters) }
            if (meters > 0 && workout.activeMillis > 0) {
                if (workout.type == WorkoutType.BIKE) {
                    row(R.string.workout_speed) { speed(meters / (workout.activeMillis / 1000.0)) }
                } else {
                    row(R.string.workout_pace) {
                        stringResource(R.string.unit_pace, duration((workout.activeMillis / (meters / 1000)).toLong()))
                    }
                }
            }
        }
        workout.maxSpeed?.let { row(R.string.workout_speed_max) { speed(it) } }
        workout.calories?.let { row(R.string.health_calories) { stringResource(R.string.unit_kcal, it.roundToInt()) } }
        workout.averageHeartRate?.let { row(R.string.workout_heart_rate_avg) { beats(it) } }
        workout.maxHeartRate?.let { row(R.string.workout_heart_rate_max) { beats(it) } }
        workout.elevationGain?.let { row(R.string.workout_elevation) { stringResource(R.string.unit_m, it.roundToInt()) } }
        workout.vo2Max?.let { row(R.string.workout_vo2_max) { stringResource(R.string.unit_vo2, "%.1f".format(it)) } }
        if (routePoints > 0) row(R.string.workout_route) { "%,d".format(routePoints) }
        row(R.string.workout_source) { stringResource(R.string.workout_source_value) }
        confirmButton(R.string.workout_delete, R.string.workout_delete_confirm, onDelete)
    }
}

/** 廠商自訂、不在 Android 標準清單裡的感測器。血氧之類的硬體若有公開，會出現在這裡。 */
private fun manufacturerSensors(context: Context): List<String> =
    context.getSystemService(SensorManager::class.java).getSensorList(Sensor.TYPE_ALL)
        .filter { it.type >= Sensor.TYPE_DEVICE_PRIVATE_BASE }
        .map { it.name }.distinct().sorted()

/** @param capabilities null 代表手錶沒有健康資料服務 */
@Composable
fun SensorsScreen(capabilities: HealthCapabilities?, otherSensors: List<String>) {
    WearList(stringResource(R.string.sensors_title)) {
        if (capabilities == null) return@WearList message(R.string.health_unavailable)
        message(R.string.sensors_note)
        support(R.string.heart_rate_title, capabilities.heartRate)
        support(R.string.sensors_background_heart_rate, capabilities.backgroundHeartRate)
        support(R.string.sensors_sleep, capabilities.sleep)
        DailyMetric.entries.forEach { support(it.label, it in capabilities.daily) }
        subHeader(R.string.workout_start)
        WorkoutType.entries.forEach { type ->
            val data = capabilities.workouts[type]
            if (data != null && DataType.LOCATION in data) {
                row(type.label) { stringResource(R.string.sensors_yes) + " · " + stringResource(R.string.sensors_route) }
            } else {
                support(type.label, data != null)
            }
        }
        if (otherSensors.isNotEmpty()) {
            subHeader(R.string.sensors_other)
            message(R.string.sensors_other_note)
            items(otherSensors) { Text(it, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center) }
        }
    }
}

private fun ScalingLazyListScope.support(@StringRes label: Int, supported: Boolean) = item {
    ValueRow(
        stringResource(label),
        stringResource(if (supported) R.string.sensors_yes else R.string.sensors_no),
        if (supported) ConnectedGreen else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun ScalingLazyListScope.row(@StringRes label: Int, value: @Composable () -> String) =
    item { ValueRow(stringResource(label), value()) }

/** 不能復原的操作要按兩次。 */
private fun ScalingLazyListScope.confirmButton(@StringRes label: Int, @StringRes confirm: Int, onConfirmed: () -> Unit) = item {
    var asked by remember { mutableStateOf(false) }
    Button(
        onClick = { if (asked) onConfirmed() else asked = true },
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        )
    ) { Text(stringResource(if (asked) confirm else label)) }
}

@Composable
private fun hours(millis: Long): String {
    val minutes = (millis / 60_000).toInt()
    return stringResource(R.string.duration_hours, minutes / 60, minutes % 60)
}

@Composable
private fun kilometers(meters: Double) = stringResource(R.string.unit_km, "%.2f".format(meters / 1000))

@Composable
private fun speed(metersPerSecond: Double) = stringResource(R.string.unit_kmh, "%.1f".format(metersPerSecond * 3.6))

@Composable
private fun beats(bpm: Double) = stringResource(R.string.unit_bpm, bpm.roundToInt())

private fun duration(millis: Long): String {
    val seconds = millis / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}
