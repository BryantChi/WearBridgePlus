package com.wearos.ancsbridge.ancs

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import com.wearos.ancsbridge.ble.BleConnectionManager

/**
 * Restarts AncsService after device boot or an app update if an iPhone has been paired before.
 */
class BootReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BootReceiver"

        /**
         * 尚未授權藍牙時不能啟動：connectedDevice 類型的前景服務會拋 SecurityException，
         * 變成每次開機都閃退。沒有配對過 iPhone 時也不必啟動，省電。
         */
        internal fun shouldStart(canConnect: Boolean, hasKnownIPhone: () -> Boolean): Boolean =
            canConnect && hasKnownIPhone()

        /** 更新 App 時系統會關閉服務，跟重新開機一樣要自己恢復，否則會悄悄停止收通知。 */
        internal fun isRestart(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (!isRestart(intent.action)) return

        val canConnect = context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        if (!shouldStart(canConnect) { BleConnectionManager.hasKnownIPhone(context) }) {
            Log.i(TAG, "No permission or no known iPhone, not starting")
            return
        }
        Log.i(TAG, "Restarting AncsService")
        context.startForegroundService(
            Intent(context, AncsService::class.java).setAction(AncsService.ACTION_RECONNECT)
        )
    }
}
