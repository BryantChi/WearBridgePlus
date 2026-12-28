package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice

/**
 * 記錄用的代號，例如「…16:85 LE」。配對時同一支 iPhone 會同時出現好幾個位址，不標明就分不出是哪一個。
 * 只留末兩段：足以對照系統的藍牙記錄，又不會把完整位址寫進 Logcat。
 */
@get:SuppressLint("MissingPermission")
internal val BluetoothDevice.logId: String
    get() = "…${address.takeLast(5)} " + when (type) {
        BluetoothDevice.DEVICE_TYPE_LE -> "LE"
        BluetoothDevice.DEVICE_TYPE_CLASSIC -> "BR/EDR"
        BluetoothDevice.DEVICE_TYPE_DUAL -> "DUAL"
        else -> "UNKNOWN"
    }
