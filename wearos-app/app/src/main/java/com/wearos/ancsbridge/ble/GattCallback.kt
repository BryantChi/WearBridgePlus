package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.util.Log

/**
 * BluetoothGattCallback implementation that routes ANCS characteristic changes
 * to the appropriate handlers.
 */
@SuppressLint("MissingPermission")
class GattCallback(
    private val onConnected: (BluetoothGatt) -> Unit,
    private val onDisconnected: (BluetoothGatt, Int) -> Unit,
    private val onServicesDiscoveredCallback: (BluetoothGatt, Int) -> Unit,
    private val onNotificationSourceChanged: (ByteArray) -> Unit,
    private val onDataSourceChanged: (ByteArray) -> Unit,
    private val onDescriptorWritten: (BluetoothGattDescriptor, Int) -> Unit,
    private val onCharacteristicWritten: (BluetoothGattCharacteristic, Int) -> Unit,
    private val onMtuChanged: (Int, Int) -> Unit,
    private val onCharacteristicReadCallback: ((BluetoothGattCharacteristic, ByteArray) -> Unit)? = null,
    private val onCallStateChanged: ((ByteArray) -> Unit)? = null,
    /** Characteristics that aren't ANCS/companion (uppercase UUID, value). Returns true if handled. */
    private val onOtherCharacteristicChanged: ((String, ByteArray) -> Boolean)? = null,
    private val onServicesChanged: ((BluetoothGatt) -> Unit)? = null
) : BluetoothGattCallback() {

    companion object {
        private const val TAG = "GattCallback"
    }

    /** 直接交給它，並帶著是哪一條連線：舊連線遲到的回報要擋下來。 */
    internal var health: HealthChannel? = null

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        Log.d(TAG, "Connection state changed: status=$status newState=$newState")
        when (newState) {
            BluetoothProfile.STATE_CONNECTED -> {
                Log.i(TAG, "Connected")
                onConnected(gatt)
            }
            BluetoothProfile.STATE_DISCONNECTED -> {
                Log.i(TAG, "Disconnected status=$status")
                onDisconnected(gatt, status)
            }
        }
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        Log.d(TAG, "Services discovered: status=$status count=${gatt.services.size}")
        if (status == BluetoothGatt.GATT_SUCCESS) {
            gatt.services.forEach { service ->
                Log.d(TAG, "  Service: ${service.uuid}")
            }
        }
        onServicesDiscoveredCallback(gatt, status)
    }

    override fun onServiceChanged(gatt: BluetoothGatt) {
        Log.i(TAG, "The iPhone's services changed")
        onServicesChanged?.invoke(gatt)
    }

    @Deprecated("Deprecated in Java")
    override fun onCharacteristicChanged(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic
    ) {
        val data = characteristic.value ?: return
        routeCharacteristicData(gatt, characteristic.uuid.toString().uppercase(), data)
    }

    override fun onCharacteristicChanged(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray
    ) {
        routeCharacteristicData(gatt, characteristic.uuid.toString().uppercase(), value)
    }

    private fun routeCharacteristicData(gatt: BluetoothGatt, uuid: String, data: ByteArray) {
        when (uuid) {
            AncsConstants.NOTIFICATION_SOURCE_UUID.toString().uppercase() -> {
                Log.d(TAG, "Notification Source: ${data.toHexString()}")
                onNotificationSourceChanged(data)
            }
            AncsConstants.DATA_SOURCE_UUID.toString().uppercase() -> {
                Log.d(TAG, "Data Source: ${data.size} bytes")
                onDataSourceChanged(data)
            }
            AncsConstants.CALL_STATE_CHARACTERISTIC_UUID.toString().uppercase() -> {
                Log.d(TAG, "Call State: ${data.toHexString()}")
                onCallStateChanged?.invoke(data)
            }
            AncsConstants.HEALTH_REPLY_UUID.toString().uppercase() -> health?.onReply(gatt, data)
            else -> {
                if (onOtherCharacteristicChanged?.invoke(uuid, data) != true) {
                    Log.d(TAG, "Unknown characteristic changed: $uuid")
                }
            }
        }
    }

    override fun onDescriptorWrite(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        status: Int
    ) {
        Log.d(TAG, "Descriptor written: ${descriptor.characteristic.uuid} status=$status")
        if (health?.onDescriptorWritten(gatt, descriptor, status) != true) onDescriptorWritten(descriptor, status)
    }

    @Deprecated("Deprecated in Java")
    override fun onCharacteristicWrite(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        status: Int
    ) {
        Log.d(TAG, "Characteristic written: ${characteristic.uuid} status=$status")
        onCharacteristicWritten(characteristic, status)
        health?.onWritten(gatt, characteristic.uuid, status)
    }

    @Deprecated("Deprecated in Java")
    override fun onCharacteristicRead(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        status: Int
    ) {
        if (status == BluetoothGatt.GATT_SUCCESS) {
            val value = characteristic.value ?: return
            Log.d(TAG, "Characteristic read: ${characteristic.uuid} (${value.size} bytes)")
            onCharacteristicReadCallback?.invoke(characteristic, value)
        }
    }

    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
        Log.d(TAG, "MTU changed: mtu=$mtu status=$status")
        health?.onMtuChanged(gatt, mtu, status)
        onMtuChanged(mtu, status)
    }

    private fun ByteArray.toHexString(): String =
        joinToString(" ") { "%02X".format(it) }
}
