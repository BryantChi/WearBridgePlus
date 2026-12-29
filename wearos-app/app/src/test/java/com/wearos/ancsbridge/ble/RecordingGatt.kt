package com.wearos.ancsbridge.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import com.wearos.ancsbridge.ams.AmsConstants
import org.robolectric.annotation.Filter
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBluetoothGatt
import java.util.UUID

/** 手錶對 iPhone 做過的藍牙操作，依照先後。測試之間不會自動清空，要先呼叫 [reset]。 */
internal object Bluetooth {
    val operations = mutableListOf<String>()

    /** 系統正在忙，寫入會當場被拒絕，而且沒有回報。 */
    var isBusy = false

    fun reset() {
        operations.clear()
        isBusy = false
    }

    private val names = mapOf(
        AncsConstants.NOTIFICATION_SOURCE_UUID to "notification source",
        AncsConstants.DATA_SOURCE_UUID to "data source",
        AncsConstants.CONTROL_POINT_UUID to "control point",
        AncsConstants.CALL_STATE_CHARACTERISTIC_UUID to "call state",
        AmsConstants.REMOTE_COMMAND_UUID to "remote command",
        AmsConstants.ENTITY_UPDATE_UUID to "entity update"
    )

    fun nameOf(uuid: UUID) = names[uuid] ?: uuid.toString()
}

/** 記下每一個會用到藍牙的操作，其餘和 Robolectric 內建的相同。 */
@Implements(BluetoothGatt::class)
class RecordingGatt : ShadowBluetoothGatt() {

    private fun record(operation: String) {
        Bluetooth.operations += operation
    }

    @Implementation
    override fun requestMtu(mtu: Int): Boolean {
        record("mtu $mtu")
        return super.requestMtu(mtu)
    }

    @Implementation
    override fun discoverServices(): Boolean {
        record("discover")
        return super.discoverServices()
    }

    @Implementation
    override fun requestConnectionPriority(priority: Int): Boolean {
        record("priority $priority")
        return super.requestConnectionPriority(priority)
    }

    @Implementation
    override fun setCharacteristicNotification(characteristic: BluetoothGattCharacteristic, enable: Boolean): Boolean {
        record("register ${Bluetooth.nameOf(characteristic.uuid)}")
        return super.setCharacteristicNotification(characteristic, enable)
    }

    @Implementation
    override fun writeDescriptor(descriptor: BluetoothGattDescriptor): Boolean {
        if (Bluetooth.isBusy) return false
        record("subscribe ${Bluetooth.nameOf(descriptor.characteristic.uuid)}")
        return super.writeDescriptor(descriptor)
    }

    @Implementation
    override fun readCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean {
        record("read ${Bluetooth.nameOf(characteristic.uuid)}")
        return super.readCharacteristic(characteristic)
    }

    @Implementation
    override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean {
        if (Bluetooth.isBusy) return false
        record("write ${Bluetooth.nameOf(characteristic.uuid)} type ${characteristic.writeType}")
        return super.writeCharacteristic(characteristic)
    }

    @Implementation
    override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic, value: ByteArray, writeType: Int): Int {
        if (Bluetooth.isBusy) return BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY
        record("write ${Bluetooth.nameOf(characteristic.uuid)} type $writeType")
        return super.writeCharacteristic(characteristic, value, writeType)
    }

    @Filter(order = Filter.Order.AFTER)
    override fun disconnect() {
        record("disconnect")
        super.disconnect()
    }

    @Filter(order = Filter.Order.AFTER)
    override fun close() {
        record("close")
        super.close()
    }
}
