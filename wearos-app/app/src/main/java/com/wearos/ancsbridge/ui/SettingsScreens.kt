package com.wearos.ancsbridge.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.items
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
import com.wearos.ancsbridge.notification.AppRule
import com.wearos.ancsbridge.notification.ContentPrivacy
import com.wearos.ancsbridge.notification.HistoryItem
import com.wearos.ancsbridge.notification.NotificationSettings
import com.wearos.ancsbridge.notification.QuietHours
import com.wearos.ancsbridge.notification.SeenApp
import com.wearos.ancsbridge.notification.VibrationStyle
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

internal fun appDetailsIntent(context: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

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

private fun <T> ScalingLazyListScope.choices(options: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) =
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
        secondaryLabel = description?.let { { Text(stringResource(it)) } },
        label = { Text(stringResource(label)) }
    )
}
