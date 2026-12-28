package com.wearos.ancsbridge.diagnostics

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ancs.AncsConnectionService
import com.wearos.ancsbridge.ble.BleConnectionManager

enum class CheckResult { OK, PROBLEM, UNAVAILABLE }

data class SystemCheck(val label: Int, val result: CheckResult)

/** 收不到通知時最常見的原因，逐項檢查。每次開啟診斷頁都重新讀取目前狀態。 */
fun runSystemChecks(context: Context, isConnected: Boolean): List<SystemCheck> {
    fun check(label: Int, ok: Boolean) = SystemCheck(label, if (ok) CheckResult.OK else CheckResult.PROBLEM)

    val notifications = context.getSystemService(NotificationManager::class.java)
    val canUseBluetooth = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED
    return listOf(
        check(R.string.diag_bluetooth, context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true),
        check(R.string.diag_bluetooth_permission, canUseBluetooth),
        check(R.string.diag_notification_permission, notifications.areNotificationsEnabled()),
        // Android 14 起，全螢幕顯示需要另外授權；沒有的話來電可能只出現在通知列表
        check(
            R.string.diag_full_screen,
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || notifications.canUseFullScreenIntent()
        ),
        // 少數手錶沒有這項系統功能，來電會改用通知加自製畫面，不算故障
        SystemCheck(
            R.string.diag_telecom,
            if (AncsConnectionService.isTelecomSupported(context)) CheckResult.OK else CheckResult.UNAVAILABLE
        ),
        check(R.string.diag_bonded, canUseBluetooth && BleConnectionManager.hasKnownIPhone(context)),
        check(R.string.diag_ancs, isConnected)
    )
}
