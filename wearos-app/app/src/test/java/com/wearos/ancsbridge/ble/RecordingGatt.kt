package com.wearos.ancsbridge.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import android.os.DeadObjectException
import android.os.SystemClock
import com.wearos.ancsbridge.ams.AmsConstants
import org.robolectric.annotation.Filter
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowBluetoothGatt
import java.util.UUID

/** 手錶對 iPhone 做過的藍牙操作，依照先後。測試之間不會自動清空，要先呼叫 [reset]。 */
internal object Bluetooth {
    val operations = mutableListOf<String>()

    /** 每一次要求寫入的時間（開機後的毫秒）與內容，包括當場被拒絕的。 */
    val attempts = mutableListOf<Pair<Long, String>>()

    fun attempt(what: String, uuid: UUID) {
        attempts += SystemClock.elapsedRealtime() to "$what ${nameOf(uuid)}"
    }

    /** 系統正在忙，寫入會當場被拒絕，而且沒有回報。 */
    var isBusy = false

    /** 寫入後先不回報結果，由 [report] 決定何時回報。和真的系統一樣，回報以前不接受下一筆。 */
    var holdsResults = false
    private val held = ArrayDeque<(Int) -> Unit>()

    /** 每次連線回報的 MTU 與狀態碼。小米 Watch 5 可能回報兩次；null 代表照要求的大小回報一次。 */
    var mtuReports: List<Pair<Int, Int>>? = null

    /** iPhone 對健康服務的訂閱怎麼回覆。 */
    var healthSubscriptionResult = BluetoothGatt.GATT_SUCCESS

    /**
     * 系統的藍牙程序當掉。新版的寫入函式會丟出例外，舊版只返回 false（AOSP 14～16 的 BluetoothGatt.java）。
     * 只有健康通道用新版，所以只對它丟出。
     */
    var healthWritesThrow = false

    /** 和系統丟出的型別相同，換成更明確的型別就測不出有沒有攔截到。 */
    private val crash = RuntimeException(DeadObjectException())

    fun throwIfCrashed(uuid: UUID) {
        val isHealth = uuid == AncsConstants.HEALTH_UPLOAD_UUID || uuid == AncsConstants.HEALTH_REPLY_UUID
        if (healthWritesThrow && isHealth) throw crash
    }

    /** 送到健康服務的內容。 */
    val uploads = mutableListOf<ByteArray>()

    fun reset() {
        operations.clear()
        attempts.clear()
        uploads.clear()
        held.clear()
        isBusy = false
        holdsResults = false
        reportsOwnDisconnect = true
        healthWritesThrow = false
        mtuReports = null
        healthSubscriptionResult = BluetoothGatt.GATT_SUCCESS
    }

    fun hold(result: (Int) -> Unit) {
        isBusy = true
        held += result
    }

    /** 主動斷線後會不會回報。真的系統在關閉連線後就不再回報。 */
    var reportsOwnDisconnect = true

    /** 回報最早那一筆還沒有結果的寫入。[staysBusy]：系統接著又在忙別的。 */
    fun report(status: Int = BluetoothGatt.GATT_SUCCESS, staysBusy: Boolean = false) {
        isBusy = staysBusy
        held.removeFirst()(status)
    }

    private val names = mapOf(
        AncsConstants.NOTIFICATION_SOURCE_UUID to "notification source",
        AncsConstants.DATA_SOURCE_UUID to "data source",
        AncsConstants.CONTROL_POINT_UUID to "control point",
        AncsConstants.CALL_STATE_CHARACTERISTIC_UUID to "call state",
        AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID to "quick reply",
        AncsConstants.HEALTH_UPLOAD_UUID to "health upload",
        AncsConstants.HEALTH_REPLY_UUID to "health reply",
        AmsConstants.REMOTE_COMMAND_UUID to "remote command",
        AmsConstants.ENTITY_UPDATE_UUID to "entity update"
    )

    fun nameOf(uuid: UUID) = names[uuid] ?: uuid.toString()
}

/** 記下每一個會用到藍牙的操作，其餘和 Robolectric 內建的相同。 */
@Implements(BluetoothGatt::class)
class RecordingGatt : ShadowBluetoothGatt() {

    @RealObject
    private lateinit var real: BluetoothGatt

    private fun record(operation: String) {
        Bluetooth.operations += operation
    }

    @Implementation
    override fun requestMtu(mtu: Int): Boolean {
        record("mtu $mtu")
        val reports = Bluetooth.mtuReports ?: return super.requestMtu(mtu)
        reports.forEach { (size, status) -> gattCallback.onMtuChanged(real, size, status) }
        return true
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
        Bluetooth.attempt("subscribe", descriptor.characteristic.uuid)
        Bluetooth.throwIfCrashed(descriptor.characteristic.uuid)
        if (Bluetooth.isBusy) return false
        record("subscribe ${Bluetooth.nameOf(descriptor.characteristic.uuid)}")
        if (Bluetooth.holdsResults) {
            Bluetooth.hold { gattCallback.onDescriptorWrite(real, descriptor, it) }
            return true
        }
        if (descriptor.characteristic.uuid == AncsConstants.HEALTH_REPLY_UUID) {
            gattCallback.onDescriptorWrite(real, descriptor, Bluetooth.healthSubscriptionResult)
            return true
        }
        return super.writeDescriptor(descriptor)
    }

    @Implementation
    override fun readCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean {
        record("read ${Bluetooth.nameOf(characteristic.uuid)}")
        return super.readCharacteristic(characteristic)
    }

    @Implementation
    override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean {
        Bluetooth.attempt("write", characteristic.uuid)
        if (Bluetooth.isBusy) return false
        record("write ${Bluetooth.nameOf(characteristic.uuid)} type ${characteristic.writeType}")
        return super.writeCharacteristic(characteristic)
    }

    @Implementation
    override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic, value: ByteArray, writeType: Int): Int {
        Bluetooth.attempt("write", characteristic.uuid)
        Bluetooth.throwIfCrashed(characteristic.uuid)
        if (Bluetooth.isBusy) return BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY
        record("write ${Bluetooth.nameOf(characteristic.uuid)} type $writeType")
        if (characteristic.uuid == AncsConstants.HEALTH_UPLOAD_UUID) Bluetooth.uploads += value
        if (Bluetooth.holdsResults) {
            Bluetooth.hold { gattCallback.onCharacteristicWrite(real, characteristic, it) }
            return BluetoothStatusCodes.SUCCESS
        }
        return super.writeCharacteristic(characteristic, value, writeType)
    }

    @Filter(order = Filter.Order.AFTER)
    override fun disconnect() {
        record("disconnect")
        if (Bluetooth.reportsOwnDisconnect) super.disconnect()
    }

    @Filter(order = Filter.Order.AFTER)
    override fun close() {
        record("close")
        super.close()
    }
}
