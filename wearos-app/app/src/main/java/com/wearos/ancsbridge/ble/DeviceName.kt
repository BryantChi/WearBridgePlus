package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import java.util.UUID

private val TRUNCATED_NAMES = listOf("AncsBrid", "AppleToWe", "WearBrid")

/** BLE advertised names are often truncated (e.g., "AncsBrid" instead of "iPhone"). */
internal fun isTruncatedBleName(name: String): Boolean = TRUNCATED_NAMES.any { name.startsWith(it, ignoreCase = true) }

/** 顯示用的名稱。 */
@get:SuppressLint("MissingPermission")
internal val BluetoothDevice.displayName: String
    get() = name?.takeUnless(::isTruncatedBleName) ?: "iPhone"

/**
 * The real device name from the GAP (Generic Access Profile) service.
 * The Device Name characteristic (0x2A00) contains the actual iPhone name
 * (e.g., "Karthik's iPhone Max") rather than the truncated BLE advertising name.
 */
@SuppressLint("MissingPermission")
internal class GapDeviceName(private val gatt: () -> BluetoothGatt?) {

    private companion object {
        val SERVICE: UUID = UUID.fromString("00001800-0000-1000-8000-00805f9b34fb")
        val DEVICE_NAME: UUID = UUID.fromString("00002A00-0000-1000-8000-00805f9b34fb")
    }

    /** Cached: the next connection shows it right away. */
    var known: String? = null
        private set

    fun read() {
        val gatt = gatt() ?: return
        val characteristic = gatt.getService(SERVICE)?.getCharacteristic(DEVICE_NAME) ?: return
        gatt.readCharacteristic(characteristic)
    }

    /** @return the name, or null if this was another characteristic or the name is no use */
    fun onRead(uuid: UUID, value: ByteArray): String? {
        if (uuid != DEVICE_NAME) return null
        val name = String(value, Charsets.UTF_8)
        if (name.isBlank() || isTruncatedBleName(name)) return null
        known = name
        return name
    }
}
