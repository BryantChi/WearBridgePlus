package com.wearos.ancsbridge.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavGraphBuilder
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.composable
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.update.Release
import com.wearos.ancsbridge.update.UpdateMode
import com.wearos.ancsbridge.update.UpdateState

internal const val UPDATE_ROUTE = "settings/update"

internal fun NavGraphBuilder.updateScreen() = composable(UPDATE_ROUTE) {
    val app = app()
    val context = LocalContext.current
    val state by app.updater.state.collectAsState()
    val mode by app.updater.mode.collectAsState()
    var mayInstall by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        // 關掉自動檢查的人不希望 App 自己連網，要等他按下按鈕
        if (state == UpdateState.Idle && mode != UpdateMode.OFF) app.update { check() }
    }
    LifecycleResumeEffect(Unit) {
        mayInstall = context.packageManager.canRequestPackageInstalls()
        // 剛從系統設定允許安裝回來，直接接著下載，不用再按一次
        if (mayInstall && app.updater.state.value is UpdateState.NeedsPermission) app.update { downloadAndInstall() }
        onPauseOrDispose { }
    }
    UpdateScreen(
        installed = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() },
        state = state,
        mode = mode,
        mayInstall = mayInstall,
        onCheck = { app.update { check() } },
        onInstall = { app.update { downloadAndInstall() } },
        onAllow = {
            val source = Uri.fromParts("package", context.packageName, null)
            context.openSettings(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, source))
        },
        onWifi = { context.openSettings(Intent(Settings.ACTION_WIFI_SETTINGS)) },
        onMode = app::setUpdateMode
    )
}

@Composable
fun UpdateScreen(
    installed: String,
    state: UpdateState,
    mode: UpdateMode,
    mayInstall: Boolean,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
    onAllow: () -> Unit,
    onWifi: () -> Unit,
    onMode: (UpdateMode) -> Unit
) {
    WearList(stringResource(R.string.settings_update)) {
        item { ValueRow(stringResource(R.string.update_installed), installed) }
        when (state) {
            UpdateState.Idle -> action(R.string.update_check, onCheck)
            UpdateState.Checking -> message(R.string.update_checking)
            UpdateState.UpToDate -> {
                message(R.string.update_up_to_date)
                action(R.string.update_check, onCheck)
            }
            is UpdateState.Available -> {
                newVersion(state.release)
                action(R.string.update_install, onInstall)
            }
            is UpdateState.Downloading -> item {
                ListSubHeader { Text(stringResource(R.string.update_downloading, state.percent)) }
            }
            is UpdateState.Installing -> {
                message(R.string.update_installing)
                action(R.string.update_retry, onInstall)
            }
            is UpdateState.NeedsPermission -> permission(onAllow)
            is UpdateState.Failed -> {
                message(state.reason)
                action(R.string.update_retry, onCheck)
                if (state.reason == R.string.update_no_connection) {
                    item {
                        FilledTonalButton(onClick = onWifi, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.update_wifi))
                        }
                    }
                }
            }
        }

        subHeader(R.string.update_mode)
        choices(
            options = listOf(
                UpdateMode.AUTOMATIC to R.string.update_mode_automatic,
                UpdateMode.NOTIFY to R.string.update_mode_notify,
                UpdateMode.OFF to R.string.update_mode_off
            ),
            selected = mode,
            onSelect = onMode
        )
        // 需要權限的說明只出現一次，不和上面的重複
        if (mode == UpdateMode.AUTOMATIC && !mayInstall && state !is UpdateState.NeedsPermission) permission(onAllow)
        message(R.string.update_mode_note)
    }
}

private fun ScalingLazyListScope.newVersion(release: Release) {
    item { ListSubHeader { Text(stringResource(R.string.update_available, release.version.toString())) } }
    if (release.notes.isNotEmpty()) {
        item {
            Text(
                release.notes,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
            )
        }
    }
    item {
        ValueRow(stringResource(R.string.update_size), Formatter.formatShortFileSize(LocalContext.current, release.size))
    }
}

private fun ScalingLazyListScope.permission(onAllow: () -> Unit) {
    message(R.string.update_needs_permission)
    action(R.string.update_allow, onAllow)
}

private fun ScalingLazyListScope.action(label: Int, onClick: () -> Unit) = item {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(stringResource(label)) }
}
