package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.UUID

/** ANCS 的三個特徵值：找出來、送出要求、轉交 iPhone 送來的。什麼時候訂閱由 [BleConnectionManager] 決定。 */
@SuppressLint("MissingPermission")
class AncsClient(private val gatt: () -> BluetoothGatt?) {

    internal companion object {
        /** Without these there is no ANCS session. */
        val REQUIRED = setOf(AncsConstants.DATA_SOURCE_UUID, AncsConstants.NOTIFICATION_SOURCE_UUID)
    }

    // 不設上限：剛連上時，iPhone 會把通知中心的上百則一口氣送來，放不下的會直接消失
    private val _notificationSourceEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = Int.MAX_VALUE)
    val notificationSourceEvents: SharedFlow<ByteArray> = _notificationSourceEvents.asSharedFlow()

    private val _dataSourceEvents = MutableSharedFlow<ByteArray>(extraBufferCapacity = Int.MAX_VALUE)
    val dataSourceEvents: SharedFlow<ByteArray> = _dataSourceEvents.asSharedFlow()

    /** iPhone 拒絕了一筆「讀取」請求（例如通知已不存在）；不包含接聽、清除等操作的失敗。 */
    private val _readRequestRejections = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val readRequestRejections: SharedFlow<Unit> = _readRequestRejections.asSharedFlow()
    private var lastControlPointCommand = -1

    internal var notificationSource: BluetoothGattCharacteristic? = null
        private set
    internal var dataSource: BluetoothGattCharacteristic? = null
        private set
    private var controlPoint: BluetoothGattCharacteristic? = null

    /** @return 三個都有。少了 Control Point 的話訂閱得到，但要不到任何內容 */
    internal fun find(service: BluetoothGattService): Boolean {
        notificationSource = service.getCharacteristic(AncsConstants.NOTIFICATION_SOURCE_UUID)
        controlPoint = service.getCharacteristic(AncsConstants.CONTROL_POINT_UUID)
        dataSource = service.getCharacteristic(AncsConstants.DATA_SOURCE_UUID)
        return notificationSource != null && dataSource != null && controlPoint != null
    }

    internal fun forget() {
        notificationSource = null
        controlPoint = null
        dataSource = null
    }

    internal fun onNotificationSource(data: ByteArray) {
        _notificationSourceEvents.tryEmit(data)
    }

    internal fun onDataSource(data: ByteArray) {
        _dataSourceEvents.tryEmit(data)
    }

    /**
     * Write to the ANCS Control Point characteristic.
     */
    fun writeControlPoint(data: ByteArray): Boolean {
        val gatt = gatt() ?: return false
        val char = controlPoint ?: return false

        char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        char.value = data
        // 被系統拒絕的寫入不會有 callback，所以只在成功送出時記錄
        return gatt.writeCharacteristic(char).also { sent ->
            if (sent) lastControlPointCommand = data[0].toInt()
        }
    }

    internal val subscriptionReader = SubscriptionReader(gatt)

    /** iPhone 上的通知訂閱是不是還開著。 */
    internal suspend fun readSubscription(): SubscriptionReader.State =
        notificationSource?.let { subscriptionReader.read(it) } ?: SubscriptionReader.State.UNKNOWN

    internal fun onWriteFailed(uuid: UUID) {
        if (uuid == AncsConstants.CONTROL_POINT_UUID &&
            lastControlPointCommand != AncsConstants.COMMAND_PERFORM_NOTIFICATION_ACTION
        ) {
            _readRequestRejections.tryEmit(Unit)
        }
    }
}
