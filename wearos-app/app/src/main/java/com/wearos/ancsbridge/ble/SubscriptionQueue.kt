package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.LinkedList

/** 依序訂閱特徵值：BLE 同一時間只能有一筆寫入，多送的會被直接拒絕，而且不會有回呼。 */
@SuppressLint("MissingPermission")
internal class SubscriptionQueue(private val scope: CoroutineScope, private val gatt: () -> BluetoothGatt?) {

    private companion object {
        const val TAG = "SubscriptionQueue"
        const val RETRY_DELAY_MS = 300L
    }

    private val waiting = LinkedList<Pair<BluetoothGattCharacteristic, BluetoothGattDescriptor>>()
    private var isWriting = false

    /** 沒有正在訂閱，也沒有在等的。 */
    val isIdle get() = !isWriting && waiting.isEmpty()

    fun add(characteristic: BluetoothGattCharacteristic) {
        val gatt = gatt() ?: return
        gatt.setCharacteristicNotification(characteristic, true)

        val descriptor = characteristic.getDescriptor(AncsConstants.CCCD_UUID)
        if (descriptor == null) {
            Log.e(TAG, "CCCD not found for ${characteristic.uuid}")
            return
        }

        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        waiting.add(characteristic to descriptor)
        if (!isWriting) next()
    }

    /** 上一筆有結果了；要接著送下一筆時再呼叫 [next]。 */
    fun onWritten() {
        isWriting = false
    }

    fun next() {
        val gatt = gatt() ?: return
        val entry = waiting.poll() ?: return
        isWriting = true
        if (!gatt.writeDescriptor(entry.second)) {
            // The stack is busy with another GATT operation (a read, an ANCS request), so
            // no callback will come and the queue would stall. Try again shortly.
            Log.w(TAG, "writeDescriptor rejected for ${entry.first.uuid}, retrying")
            scope.launch {
                delay(RETRY_DELAY_MS)
                if (gatt() === gatt) {
                    waiting.addFirst(entry)
                    isWriting = false
                    next()
                }
            }
        }
    }

    fun clear() {
        waiting.clear()
        isWriting = false
    }
}
