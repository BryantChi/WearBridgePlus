package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice

private val TRUNCATED_NAMES = listOf("AncsBrid", "AppleToWe", "WearBrid")

/** BLE advertised names are often truncated (e.g., "AncsBrid" instead of "iPhone"). */
internal fun isTruncatedBleName(name: String): Boolean = TRUNCATED_NAMES.any { name.startsWith(it, ignoreCase = true) }

/** 顯示用的名稱。 */
@get:SuppressLint("MissingPermission")
internal val BluetoothDevice.displayName: String
    get() = name?.takeUnless(::isTruncatedBleName) ?: "iPhone"
