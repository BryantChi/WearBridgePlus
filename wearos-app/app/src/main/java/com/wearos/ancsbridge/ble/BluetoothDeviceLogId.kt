package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.os.Build

/**
 * 記錄用的代號，例如「…CC:02 LE」。配對時同一支 iPhone 會同時出現好幾個位址，不標明就分不出是哪一個。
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

/**
 * 診斷頁用的三位數代碼，看得出是哪一種位址，但無法得知位址本身：
 * 百位是裝置類型（1 傳統藍牙、2 BLE、3 兩者皆可、0 不明），
 * 十位是系統標示的位址類型（0 公用、1 隨機、9 不明），
 * 個位是位址最高兩個位元（1 會更換的隨機位址、3 可能是固定的隨機位址）。
 */
@get:SuppressLint("MissingPermission")
internal val BluetoothDevice.kindCode: Int
    get() {
        val addressType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) addressType else -1
        return type * 100 + (if (addressType in 0..1) addressType else 9) * 10 + addressKind
    }
