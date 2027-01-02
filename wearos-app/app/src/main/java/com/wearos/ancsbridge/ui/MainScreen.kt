package com.wearos.ancsbridge.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PhoneIphone
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.viewmodel.MainViewModel

internal val ConnectedGreen = Color(0xFF34D399)

private object Routes {
    const val HOME = "home"
    const val PAIR = "pair"
}

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    updateRequested: Boolean,
    onUpdateShown: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    onPairWithoutApp: () -> Unit,
    onFixPermissions: () -> Unit
) {
    val navController = rememberSwipeDismissableNavController()
    LaunchedEffect(updateRequested) {
        if (!updateRequested) return@LaunchedEffect
        navController.navigate(UPDATE_ROUTE) { launchSingleTop = true } // 已經在更新頁時不再疊一頁
        onUpdateShown()
    }
    val connectionState by viewModel.connectionState.collectAsState()
    val isNotReceiving by AncsService.isNotReceiving.collectAsState()
    val missingPermissions by viewModel.missingPermissions.collectAsState()
    val liveWorkout by app().workouts.live.collectAsState()

    AppScaffold {
        SwipeDismissableNavHost(navController, startDestination = Routes.HOME) {
            composable(Routes.HOME) {
                HomeScreen(
                    connectionState = connectionState,
                    isNotReceiving = isNotReceiving,
                    // 每次連線狀態改變都重新查詢：配對是在別的畫面完成的
                    hasPairedIPhone = viewModel.hasBondedIPhone(),
                    missingPermissions = missingPermissions,
                    onFixPermissions = onFixPermissions,
                    onClearNotifications = viewModel::clearAllNotifications,
                    onDisconnect = onDisconnect,
                    onReconnect = onReconnect,
                    onPairNewDevice = { navController.navigate(Routes.PAIR) },
                    workoutRunning = liveWorkout != null,
                    onOpenHealth = { navController.navigate(if (liveWorkout != null) LIVE_WORKOUT_ROUTE else HEALTH_ROUTE) },
                    onOpenSettings = { navController.navigate(SETTINGS_ROUTE) }
                )
            }
            composable(Routes.PAIR) {
                val isScanning by viewModel.isScanning.collectAsState()
                val scanStatus by viewModel.scanStatus.collectAsState()
                LaunchedEffect(connectionState) {
                    if (connectionState is ConnectionState.Connected) navController.popBackStack(Routes.HOME, false)
                }
                PairNewDeviceScreen(
                    connectionState = connectionState,
                    isScanning = isScanning,
                    scanStatus = scanStatus,
                    onStartScan = viewModel::scanAndConnect,
                    onStopScan = viewModel::stopScan,
                    onPairWithoutApp = onPairWithoutApp
                )
            }
            healthScreens(navController)
            settingsScreens(navController)
            updateScreen()
        }
    }
}

/** 所有頁面共用的捲動清單：頁首、隨圓形螢幕縮放的項目、捲動指示器與旋轉錶冠。 */
@Composable
internal fun WearList(title: String, content: ScalingLazyListScope.() -> Unit) {
    val listState = rememberScalingLazyListState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            item { ListHeader { Text(title, textAlign = TextAlign.Center) } }
            content()
        }
    }
}

@Composable
internal fun StatusBlock(
    icon: ImageVector,
    title: String,
    detail: String? = null,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
        Spacer(Modifier.height(4.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (detail != null) {
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun BusyBlock(text: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(8.dp)) {
        CircularProgressIndicator(modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

@Composable
fun HomeScreen(
    connectionState: ConnectionState,
    isNotReceiving: Boolean,
    hasPairedIPhone: Boolean,
    missingPermissions: List<String>,
    onFixPermissions: () -> Unit,
    onClearNotifications: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit,
    onPairNewDevice: () -> Unit,
    workoutRunning: Boolean,
    onOpenHealth: () -> Unit,
    onOpenSettings: () -> Unit
) {
    WearList(stringResource(R.string.app_name)) {
        if (missingPermissions.isNotEmpty()) {
            item {
                StatusBlock(
                    Icons.Rounded.Warning,
                    title = stringResource(R.string.permission_needed),
                    detail = stringResource(
                        if (missingPermissions == listOf(android.Manifest.permission.POST_NOTIFICATIONS)) {
                            R.string.permission_notifications
                        } else R.string.permission_bluetooth
                    ),
                    tint = MaterialTheme.colorScheme.error
                )
            }
            item {
                Button(onClick = onFixPermissions, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.permission_grant))
                }
            }
        }

        when (connectionState) {
            is ConnectionState.Connected -> {
                item { ConnectedBlock(connectionState, isNotReceiving) }
                item {
                    FilledTonalButton(onClick = onClearNotifications, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.clear_notifications))
                    }
                }
                item {
                    Button(
                        onClick = onDisconnect,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer
                        )
                    ) {
                        Text(stringResource(R.string.disconnect))
                    }
                }
            }

            is ConnectionState.Connecting -> {
                item { BusyBlock(stringResource(R.string.connecting_to, connectionState.deviceName ?: "iPhone")) }
                // iPhone 那邊若已解除配對，連線會一直等下去；要能停下來，才看得到配對按鈕
                item {
                    FilledTonalButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.stop_connecting))
                    }
                }
            }

            is ConnectionState.Bonding -> item {
                BusyBlock(stringResource(R.string.pairing_with, connectionState.deviceName ?: "iPhone"))
            }

            else -> {
                item { NotConnectedBlock(connectionState, hasPairedIPhone) }
                if (hasPairedIPhone) {
                    item {
                        Button(onClick = onReconnect, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.reconnect))
                        }
                    }
                }
                item { PairButton(isPrimary = !hasPairedIPhone, onPairNewDevice) }
            }
        }

        item { HealthButton(workoutRunning, onOpenHealth) }

        item {
            FilledTonalButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.settings), modifier = Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
private fun ConnectedBlock(connectionState: ConnectionState.Connected, isNotReceiving: Boolean) {
    if (isNotReceiving) {
        StatusBlock(
            Icons.Rounded.Warning,
            title = stringResource(R.string.not_receiving),
            detail = stringResource(R.string.not_receiving_hint),
            tint = MaterialTheme.colorScheme.error
        )
    } else {
        StatusBlock(
            Icons.Rounded.CheckCircle,
            title = connectionState.deviceName ?: "iPhone",
            detail = stringResource(R.string.notifications_active),
            tint = ConnectedGreen
        )
    }
}

@Composable
private fun NotConnectedBlock(connectionState: ConnectionState, hasPairedIPhone: Boolean) {
    val reason = (connectionState as? ConnectionState.Error)?.message
        ?: (connectionState as? ConnectionState.Disconnected)?.reason
    val (title, detail) = when {
        !hasPairedIPhone -> stringResource(R.string.no_iphone_paired) to stringResource(R.string.pair_prompt)
        reason != null -> reason to null
        // 手錶只知道還沒連上，不知道原因。以前寫「不在範圍內」，iPhone 就在旁邊時會誤導人
        else -> stringResource(R.string.iphone_not_connected) to stringResource(R.string.iphone_not_connected_hint)
    }
    StatusBlock(Icons.Rounded.PhoneIphone, title, detail = detail)
}

@Composable
private fun PairButton(isPrimary: Boolean, onClick: () -> Unit) {
    val content: @Composable () -> Unit = {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp))
        Text(stringResource(R.string.pair_new_device))
    }
    if (isPrimary) {
        Button(onClick, Modifier.fillMaxWidth()) { content() }
    } else {
        FilledTonalButton(onClick, Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
private fun HealthButton(workoutRunning: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.FavoriteBorder, contentDescription = null, modifier = Modifier.size(20.dp))
        Text(
            stringResource(if (workoutRunning) R.string.workout_return else R.string.health_title),
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

@Composable
fun PairNewDeviceScreen(
    connectionState: ConnectionState,
    isScanning: Boolean,
    scanStatus: String,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onPairWithoutApp: () -> Unit
) {
    WearList(stringResource(R.string.pair_new_device)) {
        when (connectionState) {
            is ConnectionState.Connecting -> item {
                BusyBlock(stringResource(R.string.connecting_to, connectionState.deviceName ?: "iPhone"))
            }

            is ConnectionState.Bonding -> item { BusyBlock(stringResource(R.string.accept_pairing)) }

            else -> {
                if (isScanning) {
                    item { BusyBlock(scanStatus) }
                } else {
                    item {
                        Text(
                            // 開始連線時會清掉 scanStatus，所以有內容就一定比連線錯誤新
                            scanStatus.ifEmpty {
                                (connectionState as? ConnectionState.Error)?.message
                                    ?: stringResource(R.string.pair_instructions)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                item {
                    Button(
                        onClick = if (isScanning) onStopScan else onStartScan,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(if (isScanning) R.string.stop_scanning else R.string.start_scanning))
                    }
                }
                // No companion app: the watch advertises and the iPhone pairs from Settings
                if (!isScanning) {
                    item {
                        FilledTonalButton(onClick = onPairWithoutApp, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.pair_without_app))
                        }
                    }
                }
            }
        }
    }
}
