package com.wearos.ancsbridge.ui

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.health.DatabaseCondition
import com.wearos.ancsbridge.health.sync.StopReason
import com.wearos.ancsbridge.health.sync.SyncStatus
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date

private enum class Question { TURN_ON, TURN_OFF }

/** 開啟前一定要先看到會送出哪些資料。離開這一頁等於取消，所以正在問的問題不保存。 */
@Composable
fun HealthSyncScreen(page: SyncPage, onTurnOn: () -> Unit, onTurnOff: () -> Unit, onSyncNow: () -> Unit, onOpenRecording: () -> Unit) {
    var question by remember { mutableStateOf<Question?>(null) }
    // 問到一半開始清除資料：答案已經沒有意義，清除完也不能再跳出來
    LaunchedEffect(page.canChange) { if (!page.canChange) question = null }
    val cancel = { question = null }
    when (question.takeIf { page.canChange }) {
        Question.TURN_ON -> TurnOnScreen(page, onTurnOn = { cancel(); onTurnOn() }, onCancel = cancel)
        Question.TURN_OFF -> TurnOffScreen(page.pending, onTurnOff = { cancel(); onTurnOff() }, onCancel = cancel)
        null -> SyncStatusScreen(
            page,
            onSwitch = { on ->
                when {
                    on -> question = Question.TURN_ON
                    page.pending == 0 -> onTurnOff()
                    else -> question = Question.TURN_OFF
                }
            },
            onSyncNow = onSyncNow,
            onOpenRecording = onOpenRecording
        )
    }
}

/**
 * 同步頁顯示的內容。
 *
 * @param isIPhoneConnected 通知的連線。通知正常，卻沒有健康通道時，要請使用者打開 iPhone App
 * @param pending 還沒傳的筆數，null 代表讀不到，不能當成 0
 * @param oldest 還沒傳的資料中，最早那一筆的時間
 * @param expired 還沒傳就因為放太久而刪除的筆數
 * @param isRecording 背景心率有沒有在記錄
 * @param now 日期與現在不同年時要寫出年份
 */
data class SyncPage(
    val status: SyncStatus,
    val isClearing: Boolean = false,
    val isIPhoneConnected: Boolean = false,
    val pending: Int? = 0,
    val oldest: Long? = null,
    val condition: DatabaseCondition = DatabaseCondition.OK,
    val lastSuccess: Long? = null,
    val lastStop: StopReason? = null,
    val expired: Int = 0,
    val isRecording: Boolean = true,
    val now: Long
) {
    val canChange get() = !isClearing && status != SyncStatus.NotCleared
    val isOn get() = canChange && status != SyncStatus.Off
}

@Composable
private fun SyncStatusScreen(page: SyncPage, onSwitch: (Boolean) -> Unit, onSyncNow: () -> Unit, onOpenRecording: () -> Unit) {
    WearList(stringResource(R.string.sync_title)) {
        item {
            SwitchButton(
                checked = page.isOn,
                onCheckedChange = onSwitch,
                enabled = page.canChange,
                modifier = Modifier.fillMaxWidth(),
                secondaryLabel = { Text(stringResource(R.string.sync_switch_desc)) },
                label = { Text(stringResource(R.string.sync_switch)) }
            )
        }
        status(page)
        if (!page.isOn) return@WearList
        if (!page.isRecording) {
            message(R.string.sync_not_recording)
            item {
                FilledTonalButton(onClick = onOpenRecording, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.sync_open_recording))
                }
            }
        }
        // 正在同步時，狀態已經寫了還有幾筆
        if ((page.status as? SyncStatus.Syncing)?.remaining == null) {
            fact(R.string.sync_pending) {
                page.pending?.let { stringResource(R.string.sync_count, it) } ?: stringResource(R.string.sync_unreadable)
            }
        }
        fact(R.string.sync_last_success) {
            page.lastSuccess?.let { date(it, page.now, withTime = true) } ?: stringResource(R.string.sync_never)
        }
        item {
            Button(
                onClick = onSyncNow,
                enabled = page.status != SyncStatus.NotConnected && page.status !is SyncStatus.Syncing,
                modifier = Modifier.fillMaxWidth()
            ) { Text(stringResource(R.string.sync_now)) }
        }
        if (page.expired > 0) message { stringResource(R.string.sync_expired, page.expired) }
        message(R.string.sync_only_heart_rate)
    }
}

/** 狀態與下一步。 */
private fun ScalingLazyListScope.status(page: SyncPage) {
    if (page.isClearing) return message(R.string.sync_clearing)
    when (val status = page.status) {
        SyncStatus.Off -> message(R.string.sync_off)
        SyncStatus.NotCleared -> message(R.string.sync_not_cleared)
        SyncStatus.NotConnected -> notConnected(page.isIPhoneConnected)
        SyncStatus.Waiting -> waiting()
        is SyncStatus.Syncing -> headline {
            status.remaining?.let { stringResource(R.string.sync_syncing, it) } ?: stringResource(R.string.sync_preparing)
        }
        is SyncStatus.Completed -> completed(page, status.rejected)
        is SyncStatus.Stopped -> {
            headline(status.reason.title)
            status.reason.advice?.let { message(it) }
        }
    }
    if (page.isOn && page.status !is SyncStatus.Stopped) page.lastStop?.let(::lastStop)
}

private fun ScalingLazyListScope.notConnected(isIPhoneConnected: Boolean) {
    headline(if (isIPhoneConnected) R.string.sync_app_not_found else R.string.sync_not_connected)
    message(if (isIPhoneConnected) R.string.sync_app_not_found_desc else R.string.sync_not_connected_desc)
}

/** 傳完之後又存入新的心率時，狀態不會變；資料庫有問題時也不知道是不是真的都傳完了。 */
private fun ScalingLazyListScope.completed(page: SyncPage, rejected: Int) {
    if (page.pending != 0 || page.condition != DatabaseCondition.OK) return waiting()
    headline(R.string.sync_completed)
    if (rejected > 0) message { stringResource(R.string.sync_rejected, rejected) }
}

private fun ScalingLazyListScope.waiting() {
    headline(R.string.sync_waiting)
    message(R.string.sync_waiting_desc)
}

/** 斷線或重新連線之後，上次停止的原因仍然要看得到。 */
private fun ScalingLazyListScope.lastStop(reason: StopReason) = message {
    val title = stringResource(reason.title)
    reason.advice?.let { stringResource(R.string.sync_last_stop_with_advice, title, stringResource(it)) }
        ?: stringResource(R.string.sync_last_stop, title)
}

private val StopReason.title: Int
    @StringRes get() = when (this) {
        StopReason.UPDATE_IPHONE_APP -> R.string.sync_stop_update_iphone
        StopReason.UPDATE_WATCH_APP -> R.string.sync_stop_update_watch
        StopReason.WATCH_NOT_APPROVED -> R.string.sync_stop_not_approved
        StopReason.HEALTH_UNAVAILABLE -> R.string.sync_stop_no_health
        StopReason.PERMISSION_NOT_ASKED -> R.string.sync_stop_not_asked
        StopReason.PERMISSION_DENIED -> R.string.sync_stop_denied
        StopReason.CLOCK_SKEW -> R.string.sync_stop_clock
        StopReason.BAD_MESSAGE -> R.string.sync_stop_bad_message
        StopReason.NO_RESPONSE -> R.string.sync_stop_no_response
        StopReason.TEMPORARY -> R.string.sync_stop_temporary
        StopReason.LIMIT_TOO_SMALL -> R.string.sync_stop_limit
        StopReason.DATABASE -> R.string.sync_stop_database
    }

/** 使用者的下一步。這支 iPhone 不能用 Apple 健康時，沒有事情可以做。 */
private val StopReason.advice: Int?
    @StringRes get() = when (this) {
        StopReason.UPDATE_IPHONE_APP -> R.string.sync_stop_update_iphone_desc
        StopReason.UPDATE_WATCH_APP -> R.string.sync_stop_update_watch_desc
        StopReason.WATCH_NOT_APPROVED -> R.string.sync_stop_not_approved_desc
        StopReason.HEALTH_UNAVAILABLE -> null
        StopReason.PERMISSION_NOT_ASKED -> R.string.sync_stop_not_asked_desc
        StopReason.PERMISSION_DENIED -> R.string.sync_stop_denied_desc
        StopReason.CLOCK_SKEW -> R.string.sync_stop_clock_desc
        StopReason.BAD_MESSAGE -> R.string.sync_stop_bad_message_desc
        StopReason.NO_RESPONSE -> R.string.sync_stop_no_response_desc
        StopReason.TEMPORARY -> R.string.sync_stop_temporary_desc
        StopReason.LIMIT_TOO_SMALL -> R.string.sync_stop_limit_desc
        StopReason.DATABASE -> R.string.sync_stop_database_desc
    }

@Composable
internal fun TurnOnScreen(page: SyncPage, onTurnOn: () -> Unit, onCancel: () -> Unit) {
    WearList(stringResource(R.string.sync_turn_on_title)) {
        message(R.string.sync_turn_on_effect)
        when {
            page.pending == 0 -> message(R.string.sync_turn_on_nothing)
            page.pending == null || page.oldest == null -> message(R.string.sync_turn_on_unreadable)
            else -> message { stringResource(R.string.sync_turn_on_existing, page.pending, date(page.oldest, page.now)) }
        }
        message(R.string.sync_turn_on_delete)
        item {
            Button(onClick = onTurnOn, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sync_turn_on)) }
        }
        cancelButton(onCancel)
    }
}

/** @param pending null 代表讀不到 */
@Composable
internal fun TurnOffScreen(pending: Int?, onTurnOff: () -> Unit, onCancel: () -> Unit) {
    WearList(stringResource(R.string.sync_turn_off_title)) {
        message {
            pending?.let { stringResource(R.string.sync_turn_off_pending, it) } ?: stringResource(R.string.sync_turn_off_unreadable)
        }
        item {
            Button(
                onClick = onTurnOff,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                )
            ) { Text(stringResource(R.string.sync_turn_off)) }
        }
        cancelButton(onCancel)
    }
}

private fun ScalingLazyListScope.cancelButton(onCancel: () -> Unit) = item {
    FilledTonalButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sync_cancel)) }
}

private fun ScalingLazyListScope.headline(@StringRes text: Int) = headline { stringResource(text) }

private fun ScalingLazyListScope.headline(text: @Composable () -> String) = item {
    Text(
        text(),
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

/** 帶有筆數等參數的說明，樣式與 [message] 相同。 */
internal fun ScalingLazyListScope.message(text: @Composable () -> String) = item {
    Text(
        text(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(8.dp)
    )
}

/** 這裡的值可能是一句話或日期。小螢幕加上大字級時一行放不下，值要換到下一行，不能把名稱擠成一行一個字母。 */
private fun ScalingLazyListScope.fact(@StringRes label: Int, value: @Composable () -> String) = item {
    FlowRow(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 8.dp))
        Text(value(), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * 月與日，和 [now] 不同年時加上年份：手錶時間調錯過的話，最早的一筆可能差了好幾年。
 */
@Composable
private fun date(at: Long, now: Long, withTime: Boolean = false): String {
    val locale = LocalConfiguration.current.locales[0]
    val zone = ZoneId.systemDefault()
    val isThisYear = Instant.ofEpochMilli(at).atZone(zone).year == Instant.ofEpochMilli(now).atZone(zone).year
    val time = if (!withTime) "" else if (DateFormat.is24HourFormat(LocalContext.current)) "Hm" else "hm"
    val pattern = DateFormat.getBestDateTimePattern(locale, (if (isThisYear) "MMMd" else "yMMMd") + time)
    return SimpleDateFormat(pattern, locale).format(Date(at))
}
