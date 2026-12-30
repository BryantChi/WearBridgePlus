package com.wearos.ancsbridge.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.BatteryManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.text.format.DateFormat
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimePicker
import androidx.wear.compose.navigation.composable
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.diagnostics.CheckResult
import com.wearos.ancsbridge.diagnostics.DiagnosticEntry
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.DiagnosticsState
import com.wearos.ancsbridge.diagnostics.Moment
import com.wearos.ancsbridge.diagnostics.StartReason
import com.wearos.ancsbridge.diagnostics.SystemCheck
import com.wearos.ancsbridge.diagnostics.clockChangedBefore
import com.wearos.ancsbridge.diagnostics.runSystemChecks
import com.wearos.ancsbridge.diagnostics.sleptBefore
import com.wearos.ancsbridge.diagnostics.sleptBetween
import com.wearos.ancsbridge.health.sync.SyncStatus
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.notification.AppRule
import com.wearos.ancsbridge.notification.ContentPrivacy
import com.wearos.ancsbridge.notification.HistoryItem
import com.wearos.ancsbridge.notification.NotificationSettings
import com.wearos.ancsbridge.notification.QuietHours
import com.wearos.ancsbridge.notification.SeenApp
import com.wearos.ancsbridge.notification.VibrationStyle
import java.text.SimpleDateFormat
import java.time.LocalTime
import java.util.Date

internal const val SETTINGS_ROUTE = "settings"
private const val NOTIFICATIONS = "settings/notifications"
private const val APPS = "settings/apps"
private const val APP = "settings/app/{id}"
private const val QUIET = "settings/quiet"
private const val QUIET_START = "settings/quiet/start"
private const val QUIET_END = "settings/quiet/end"
private const val HISTORY = "settings/history"
private const val PRIVACY = "settings/privacy"
private const val DIAGNOSTICS = "settings/diagnostics"
private const val ABOUT = "settings/about"

private val DEFAULT_QUIET_HOURS = QuietHours(startMinute = 23 * 60, endMinute = 7 * 60)

/** 設定相關的所有頁面。資料來源都是 [AncsApplication]，與服務共用同一份。 */
@Suppress("LongMethod") // 每一頁一小段路由註冊，拆開反而看不出有哪些頁面
internal fun NavGraphBuilder.settingsScreens(nav: NavHostController) {
    composable(SETTINGS_ROUTE) { SettingsMenu(onOpen = nav::navigate) }
    composable(NOTIFICATIONS) {
        val app = app()
        val settings by app.notificationSettings.settings.collectAsState()
        NotificationSettingsScreen(
            settings = settings,
            onChange = app::changeNotificationSettings,
            onVibration = { style ->
                app.setVibration(style)
                // 選了就震一次，不用等下一則通知才知道是什麼感覺
                style.pattern?.let {
                    app.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createWaveform(it, -1))
                }
            }
        )
    }
    composable(APPS) {
        val store = app().notificationSettings
        val settings by store.settings.collectAsState()
        val apps by store.seenApps.collectAsState()
        AppListScreen(
            settings = settings,
            apps = apps,
            onBlockNewApps = { enabled -> store.update { it.copy(blockNewApps = enabled) } },
            onOpen = { nav.navigate(APP.replace("{id}", it)) }
        )
    }
    composable(APP) { entry ->
        val store = app().notificationSettings
        val settings by store.settings.collectAsState()
        val apps by store.seenApps.collectAsState()
        val id = entry.arguments?.getString("id").orEmpty()
        AppRuleScreen(
            name = apps.firstOrNull { it.id == id }?.name ?: id,
            rule = settings.ruleFor(id),
            onSelect = { store.setRule(id, it) }
        )
    }
    composable(QUIET) {
        val store = app().notificationSettings
        val settings by store.settings.collectAsState()
        QuietHoursScreen(
            settings = settings,
            onChange = { changed -> store.update { changed } },
            onEditStart = { nav.navigate(QUIET_START) },
            onEditEnd = { nav.navigate(QUIET_END) }
        )
    }
    composable(QUIET_START) {
        val store = app().notificationSettings
        val hours = store.settings.value.quietHours ?: DEFAULT_QUIET_HOURS
        MinutePicker(hours.startMinute) { minute ->
            store.update { it.copy(quietHours = hours.copy(startMinute = minute)) }
            nav.popBackStack()
        }
    }
    composable(QUIET_END) {
        val store = app().notificationSettings
        val hours = store.settings.value.quietHours ?: DEFAULT_QUIET_HOURS
        MinutePicker(hours.endMinute) { minute ->
            store.update { it.copy(quietHours = hours.copy(endMinute = minute)) }
            nav.popBackStack()
        }
    }
    composable(HISTORY) {
        val app = app()
        val items by app.history.items.collectAsState()
        val settings by app.notificationSettings.settings.collectAsState()
        HistoryScreen(items, enabled = settings.keepHistory, onClear = app.history::clear)
    }
    composable(PRIVACY) {
        val app = app()
        val context = LocalContext.current
        val isClearing by app.isClearing.collectAsState()
        val status by app.healthSync.status.collectAsState()
        PrivacyScreen(
            onClearData = app::clearAllData,
            onUnpair = { context.openSettings(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
            onPermissions = { context.openSettings(appDetailsIntent(context)) },
            isClearing = isClearing,
            isNotCleared = status == SyncStatus.NotCleared
        )
    }
    composable(DIAGNOSTICS) {
        val app = app()
        val state by app.diagnostics.state.collectAsState()
        val connection by AncsService.sharedConnectionState.collectAsState()
        // 停在這一頁時螢幕暗掉又亮起，畫面不會重建，「現在」與「已執行」要自己更新
        var now by remember(state) { mutableStateOf(Moment.now()) }
        LifecycleResumeEffect(Unit) {
            now = Moment.now()
            onPauseOrDispose {}
        }
        val battery = remember(state) {
            app.getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 1..100 }
        }
        DiagnosticsScreen(
            checks = remember(connection) { runSystemChecks(app, connection is ConnectionState.Connected) },
            state = state,
            batteryNow = battery,
            now = now
        )
    }
    composable(ABOUT) {
        val context = LocalContext.current
        val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
        AboutScreen(version)
    }
}

@Composable
internal fun app(): AncsApplication = LocalContext.current.applicationContext as AncsApplication

@Composable
fun SettingsMenu(onOpen: (String) -> Unit) {
    val entries = listOf(
        R.string.settings_notifications to NOTIFICATIONS,
        R.string.settings_apps to APPS,
        R.string.settings_quiet_hours to QUIET,
        R.string.settings_history to HISTORY,
        R.string.settings_privacy to PRIVACY,
        R.string.settings_diagnostics to DIAGNOSTICS,
        R.string.settings_update to UPDATE_ROUTE,
        R.string.settings_about to ABOUT
    )
    WearList(stringResource(R.string.settings)) {
        items(entries) { (label, route) ->
            FilledTonalButton(
                onClick = { onOpen(route) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(label)) }
            )
        }
    }
}

@Composable
fun NotificationSettingsScreen(
    settings: NotificationSettings,
    onChange: (NotificationSettings) -> Unit,
    onVibration: (VibrationStyle) -> Unit
) {
    WearList(stringResource(R.string.settings_notifications)) {
        subHeader(R.string.privacy_title)
        choices(
            options = listOf(
                ContentPrivacy.SHOW_ALL to R.string.privacy_show_all,
                ContentPrivacy.HIDE_CODES to R.string.privacy_hide_codes,
                ContentPrivacy.HIDE_CONTENT to R.string.privacy_hide_content
            ),
            selected = settings.privacy,
            onSelect = { onChange(settings.copy(privacy = it)) }
        )
        message(R.string.privacy_calls_note)
        subHeader(R.string.vibration_title)
        choices(
            options = listOf(
                VibrationStyle.SYSTEM to R.string.vibration_system,
                VibrationStyle.SHORT to R.string.vibration_short,
                VibrationStyle.LONG to R.string.vibration_long,
                VibrationStyle.DOUBLE to R.string.vibration_double
            ),
            selected = settings.vibration,
            onSelect = onVibration
        )
        switch(R.string.follow_silence, R.string.follow_silence_desc, settings.followIPhoneSilence) {
            onChange(settings.copy(followIPhoneSilence = it))
        }
        switch(R.string.keep_history, R.string.keep_history_desc, settings.keepHistory) {
            onChange(settings.copy(keepHistory = it))
        }
    }
}

@Composable
fun AppListScreen(
    settings: NotificationSettings,
    apps: List<SeenApp>,
    onBlockNewApps: (Boolean) -> Unit,
    onOpen: (String) -> Unit
) {
    WearList(stringResource(R.string.settings_apps)) {
        switch(R.string.block_new_apps, R.string.block_new_apps_desc, settings.blockNewApps, onBlockNewApps)
        if (apps.isEmpty()) {
            message(R.string.apps_empty)
        }
        items(apps) { app ->
            FilledTonalButton(
                onClick = { onOpen(app.id) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(app.name, maxLines = 2) },
                secondaryLabel = { Text(stringResource(settings.ruleFor(app.id).label)) }
            )
        }
    }
}

private val AppRule.label: Int
    get() = when (this) {
        AppRule.NORMAL -> R.string.rule_normal
        AppRule.PRIORITY -> R.string.rule_priority
        AppRule.QUIET -> R.string.rule_quiet
        AppRule.BLOCKED -> R.string.rule_blocked
    }

@Composable
fun AppRuleScreen(name: String, rule: AppRule, onSelect: (AppRule) -> Unit) {
    val descriptions = mapOf(
        AppRule.PRIORITY to R.string.rule_priority_desc,
        AppRule.QUIET to R.string.rule_quiet_desc
    )
    WearList(name) {
        items(AppRule.entries) { option ->
            RadioButton(
                selected = option == rule,
                onSelect = { onSelect(option) },
                modifier = Modifier.fillMaxWidth(),
                secondaryLabel = descriptions[option]?.let { { Text(stringResource(it)) } },
                label = { Text(stringResource(option.label)) }
            )
        }
    }
}

@Composable
fun QuietHoursScreen(
    settings: NotificationSettings,
    onChange: (NotificationSettings) -> Unit,
    onEditStart: () -> Unit,
    onEditEnd: () -> Unit
) {
    val hours = settings.quietHours
    WearList(stringResource(R.string.settings_quiet_hours)) {
        switch(R.string.quiet_hours_enable, null, hours != null) { enabled ->
            onChange(settings.copy(quietHours = if (enabled) DEFAULT_QUIET_HOURS else null))
        }
        if (hours != null) {
            timeButton(R.string.quiet_hours_start, hours.startMinute, onEditStart)
            timeButton(R.string.quiet_hours_end, hours.endMinute, onEditEnd)
            switch(R.string.quiet_hours_calls, null, settings.callsDuringQuietHours) {
                onChange(settings.copy(callsDuringQuietHours = it))
            }
        }
    }
}

private fun ScalingLazyListScope.timeButton(label: Int, minuteOfDay: Int, onClick: () -> Unit) = item {
    FilledTonalButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(label)) },
        secondaryLabel = { Text("%02d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)) }
    )
}

@Composable
private fun MinutePicker(minuteOfDay: Int, onPicked: (Int) -> Unit) {
    TimePicker(
        initialTime = LocalTime.of(minuteOfDay / 60, minuteOfDay % 60),
        onTimePicked = { onPicked(it.hour * 60 + it.minute) }
    )
}

@Composable
fun HistoryScreen(items: List<HistoryItem>, enabled: Boolean, onClear: () -> Unit) {
    val timeFormat = DateFormat.getTimeFormat(LocalContext.current)
    WearList(stringResource(R.string.settings_history)) {
        if (!enabled) return@WearList message(R.string.history_off)
        if (items.isEmpty()) return@WearList message(R.string.history_empty)
        items(items) { item ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                Text(
                    "${item.appName} · ${timeFormat.format(Date(item.time))}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(item.title, style = MaterialTheme.typography.titleSmall)
                Text(item.message, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            FilledTonalButton(onClick = onClear, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.history_clear))
            }
        }
    }
}

@Composable
fun DiagnosticsScreen(checks: List<SystemCheck>, state: DiagnosticsState, batteryNow: Int?, now: Moment) {
    val timeFormat = rememberLogTimeFormat()
    WearList(stringResource(R.string.settings_diagnostics)) {
        subHeader(R.string.diag_checks)
        items(checks) { check ->
            val (text, color) = when (check.result) {
                CheckResult.OK -> R.string.diag_ok to ConnectedGreen
                CheckResult.PROBLEM -> R.string.diag_problem to MaterialTheme.colorScheme.error
                CheckResult.UNAVAILABLE -> R.string.diag_unavailable to MaterialTheme.colorScheme.onSurfaceVariant
            }
            ValueRow(stringResource(check.label), stringResource(text), color)
        }

        subHeader(R.string.diag_since_start)
        if (state.startedAt == null) message(R.string.diag_not_running) else sinceStart(state, state.startedAt, batteryNow, now)

        // 服務沒有在執行時也要列出：那正是要查「為什麼停了」的時候
        subHeader(R.string.diag_log)
        connectionLog(state, now, timeFormat)
    }
}

private fun ScalingLazyListScope.sinceStart(state: DiagnosticsState, startedAt: Moment, batteryNow: Int?, now: Moment) {
    item {
        // 不看時鐘的差：使用者可能調整過手錶的時間
        val minutes = ((now.elapsed - startedAt.elapsed) / 60_000).toInt()
        ValueRow(stringResource(R.string.diag_running), stringResource(R.string.diag_duration, minutes / 60, minutes % 60))
    }
    if (state.batteryAtStart != null && batteryNow != null) {
        item {
            ValueRow(
                stringResource(R.string.diag_battery),
                stringResource(R.string.diag_battery_change, state.batteryAtStart, batteryNow)
            )
        }
    }
    items(COUNTERS) { (label, event) -> ValueRow(stringResource(label), state.count(event).toString()) }
}

private fun ScalingLazyListScope.connectionLog(state: DiagnosticsState, now: Moment, timeFormat: SimpleDateFormat) {
    val log = state.log
    if (log.isEmpty()) return message(R.string.diag_log_empty)
    // 拍照回報時看得出是何時拍的；最後一筆之後一直在睡的話，也只有這裡看得到
    item {
        val slept = if (state.startedAt == null) null else sleptBetween(log.first().at, now)
        LogRow(stringResource(R.string.log_now), timeFormat.format(Date(now.time)), listOfNotNull(sleepNote(slept)))
    }
    itemsIndexed(log) { index, entry ->
        val label = CONNECTION_LABELS[entry.event] ?: return@itemsIndexed
        LogRow(
            label = labelWithCode(stringResource(label), entry),
            time = timeFormat.format(Date(entry.time)),
            notes = listOfNotNull(
                if (entry.count > 1) stringResource(R.string.log_count, entry.count) else null,
                if (entry.count > 1) stringResource(R.string.log_first, timeFormat.format(Date(entry.firstTime))) else null,
                sleepNote(log.sleptBefore(index)),
                if (log.clockChangedBefore(index)) stringResource(R.string.log_clock_changed) else null
            )
        )
    }
}

/** 紀錄可能跨好幾天，而且要算得出隔了幾秒。 */
@Composable
private fun rememberLogTimeFormat(): SimpleDateFormat {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    return remember(context, locale) {
        val fields = if (DateFormat.is24HourFormat(context)) "MMddHHmmss" else "MMddhmmss"
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, fields), locale)
    }
}

@Composable
private fun labelWithCode(label: String, entry: DiagnosticEntry): String = when {
    entry.event == DiagnosticEvent.SERVICE_STARTED -> {
        val reason = START_REASONS.entries.firstOrNull { it.key.code == entry.code }?.value ?: R.string.start_unknown
        stringResource(R.string.event_with_detail, label, stringResource(reason))
    }
    entry.code != null -> stringResource(R.string.event_with_code, label, entry.code)
    else -> label
}

/** 螢幕暗著時常常睡個幾秒，列出來只會干擾判讀。 */
@Composable
private fun sleepNote(sleptMs: Long?): String? {
    if (sleptMs == null || sleptMs < 10_000) return null
    val seconds = (sleptMs / 1_000).toInt()
    val duration = if (seconds < 3_600) {
        stringResource(R.string.diag_duration_short, seconds / 60, seconds % 60)
    } else {
        stringResource(R.string.diag_duration, seconds / 3_600, seconds / 60 % 60)
    }
    return stringResource(R.string.log_slept, duration)
}

/** 圓形畫面很窄，名稱與時間並排會各折成好幾行，所以上下排列。 */
@Composable
private fun LogRow(label: String, time: String, notes: List<String>) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        notes.forEach {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private val COUNTERS = listOf(
    R.string.diag_shown to DiagnosticEvent.NOTIFICATION_SHOWN,
    R.string.diag_filtered to DiagnosticEvent.NOTIFICATION_FILTERED,
    R.string.diag_backlog to DiagnosticEvent.NOTIFICATION_BACKLOG_SKIPPED,
    R.string.diag_read_failed to DiagnosticEvent.NOTIFICATION_READ_FAILED,
    R.string.diag_calls to DiagnosticEvent.INCOMING_CALL,
    R.string.diag_action_failed to DiagnosticEvent.ACTION_FAILED,
    R.string.diag_health_refused to DiagnosticEvent.HEALTH_MESSAGE_REFUSED
)

internal val START_REASONS = mapOf(
    StartReason.UNKNOWN to R.string.start_unknown,
    StartReason.APP_OPENED to R.string.start_app_opened,
    StartReason.RECONNECT to R.string.start_reconnect,
    StartReason.BOOT to R.string.start_boot,
    StartReason.UPDATE to R.string.start_update,
    StartReason.SYSTEM to R.string.start_system,
    StartReason.PAIRING to R.string.start_pairing,
    StartReason.OTHER to R.string.start_other
)

internal val CONNECTION_LABELS = mapOf(
    DiagnosticEvent.SERVICE_STARTED to R.string.event_service_started,
    DiagnosticEvent.CONNECTED to R.string.event_connected,
    DiagnosticEvent.DISCONNECTED to R.string.event_disconnected,
    DiagnosticEvent.CONNECTION_ERROR to R.string.event_error,
    DiagnosticEvent.BLUETOOTH_OFF to R.string.event_bluetooth_off,
    DiagnosticEvent.BLUETOOTH_ON to R.string.event_bluetooth_on,
    DiagnosticEvent.REACHED_OUT to R.string.event_reached_out,
    DiagnosticEvent.CONNECT_FAILED to R.string.event_connect_failed,
    DiagnosticEvent.LINKED_IN to R.string.event_linked_in,
    DiagnosticEvent.UNLISTED_LINKED_IN to R.string.event_unlisted_linked_in,
    DiagnosticEvent.ADVERTISE_FAILED to R.string.event_advertise_failed,
    DiagnosticEvent.ADVERTISING to R.string.event_advertising,
    DiagnosticEvent.ADVERTISING_AGAIN to R.string.event_advertising_again,
    DiagnosticEvent.STOPPED_REACHING_OUT to R.string.event_stopped_reaching_out,
    DiagnosticEvent.PROCESS_ENDED to R.string.event_process_ended
)

/** 部分手錶拿掉了某些系統設定頁，打不開時要告訴使用者，不能閃退。 */
internal fun Context.openSettings(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.settings_not_available, Toast.LENGTH_LONG).show()
    }
}

internal fun appDetailsIntent(context: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

private enum class ClearStep { IDLE, CONFIRM, DONE }

/** @param isNotCleared 上次沒有清除完成，資料可能還在 */
@Composable
fun PrivacyScreen(
    onClearData: () -> Unit,
    onUnpair: () -> Unit,
    onPermissions: () -> Unit,
    isClearing: Boolean = false,
    isNotCleared: Boolean = false
) {
    var step by remember { mutableStateOf(ClearStep.IDLE) }
    // 清除途中離開再回來，結束時一樣要說已清除
    LaunchedEffect(isClearing) { if (isClearing) step = ClearStep.DONE }
    val hasFailed = isNotCleared && !isClearing
    // 沒有完成時可以再試一次，仍然要按兩下
    val shown = if (hasFailed && step == ClearStep.DONE) ClearStep.IDLE else step
    WearList(stringResource(R.string.settings_privacy)) {
        if (hasFailed) message(R.string.clear_data_failed)
        message(R.string.about_privacy)
        item {
            val label = when {
                isClearing -> R.string.clear_data_running
                shown == ClearStep.IDLE -> R.string.clear_data
                shown == ClearStep.CONFIRM -> R.string.clear_data_confirm
                else -> R.string.clear_data_done
            }
            Button(
                onClick = {
                    if (shown == ClearStep.CONFIRM) onClearData()
                    step = if (shown == ClearStep.IDLE) ClearStep.CONFIRM else ClearStep.DONE
                },
                enabled = !isClearing && shown != ClearStep.DONE,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
            ) { Text(stringResource(label)) }
        }
        message(R.string.clear_data_desc)
        item {
            FilledTonalButton(onClick = onUnpair, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.unpair))
            }
        }
        item {
            FilledTonalButton(onClick = onPermissions, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.manage_permissions))
            }
        }
    }
}

@Composable
fun AboutScreen(version: String) {
    WearList(stringResource(R.string.settings_about)) {
        listOf(R.string.about_privacy, R.string.about_license).forEach { message(it) }
        item {
            Text(
                stringResource(R.string.about_version, version),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun ValueRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = valueColor,
            textAlign = TextAlign.End,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
}

internal fun ScalingLazyListScope.subHeader(label: Int) = item { ListSubHeader { Text(stringResource(label)) } }

internal fun ScalingLazyListScope.message(text: Int) = item {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(8.dp)
    )
}

internal fun <T> ScalingLazyListScope.choices(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) =
    items(options) { (option, label) ->
        RadioButton(
            selected = option == selected,
            onSelect = { onSelect(option) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(label)) }
        )
    }

internal fun ScalingLazyListScope.switch(
    label: Int,
    description: Int?,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) = item {
    SwitchButton(
        checked = checked,
        onCheckedChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        // 預設最多 2 行，保留天數這類說明會被截掉
        secondaryLabel = description?.let { { Text(stringResource(it), maxLines = Int.MAX_VALUE) } },
        label = { Text(stringResource(label)) }
    )
}
