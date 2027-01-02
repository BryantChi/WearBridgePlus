package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.LinkedList
import java.util.UUID

/** 依序訂閱特徵值：BLE 同一時間只能有一筆寫入，多送的會被直接拒絕，而且不會有回呼。 */
@SuppressLint("MissingPermission")
internal class SubscriptionQueue(
    private val scope: CoroutineScope,
    /** 系統一直拒絕寫入，放棄了這一項。 */
    private val onRefused: (UUID) -> Unit,
    private val gatt: () -> BluetoothGatt?
) {

    private companion object {
        const val TAG = "SubscriptionQueue"
        const val RETRY_DELAY_MS = 300L

        /** 約 30 秒，比訂閱與重新訂閱的時限長：通知的訂閱由它們決定何時放棄。 */
        const val MAX_REFUSALS = 100
    }

    /** [enables] 是 false 表示取消訂閱。 */
    class Entry(val uuid: UUID, val enables: Boolean, internal val descriptor: BluetoothGattDescriptor) {
        internal var refusals = 0
    }

    private val waiting = LinkedList<Entry>()
    private var writing: Entry? = null
    private var retry: Job? = null

    /**
     * @param isRequired 沒有它就收不到通知：系統沒有登記的話，不能照樣訂閱而看起來像成功
     * @return false 表示沒有送出訂閱
     */
    fun add(characteristic: BluetoothGattCharacteristic, isRequired: Boolean = false): Boolean {
        val gatt = gatt() ?: return false
        if (!gatt.setCharacteristicNotification(characteristic, true) && isRequired) {
            Log.e(TAG, "Not registered for ${characteristic.uuid}")
            return false
        }
        return enqueue(characteristic, enables = true)
    }

    /** 取消訂閱。只告訴 iPhone，系統裡的登記不變。 */
    fun remove(characteristic: BluetoothGattCharacteristic): Boolean = enqueue(characteristic, enables = false)

    private fun enqueue(characteristic: BluetoothGattCharacteristic, enables: Boolean): Boolean {
        val descriptor = characteristic.getDescriptor(AncsConstants.CCCD_UUID)
        if (descriptor == null) {
            Log.e(TAG, "CCCD not found for ${characteristic.uuid}")
            return false
        }
        waiting.add(Entry(characteristic.uuid, enables, descriptor))
        if (writing == null) next()
        return true
    }

    /**
     * 上一筆有結果了；要接著送下一筆時再呼叫 [next]。
     * @return 完成的那一筆。null 表示它是 [clear] 之前送出的，不能算數
     */
    fun onWritten(): Entry? = writing.also { writing = null }

    fun next() {
        val gatt = gatt() ?: return
        val entry = waiting.poll() ?: return
        writing = entry
        entry.descriptor.value =
            if (entry.enables) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        if (!gatt.writeDescriptor(entry.descriptor)) {
            // The stack is busy with another GATT operation (a read, an ANCS request), so
            // no callback will come and the queue would stall. Try again shortly.
            if (++entry.refusals >= MAX_REFUSALS) {
                Log.e(TAG, "writeDescriptor always rejected for ${entry.uuid}, skipping")
                writing = null
                return onRefused(entry.uuid)
            }
            Log.w(TAG, "writeDescriptor rejected for ${entry.uuid}, retrying")
            retry = scope.launch {
                delay(RETRY_DELAY_MS)
                if (gatt() === gatt) {
                    waiting.addFirst(entry)
                    writing = null
                    next()
                }
            }
        }
    }

    fun clear() {
        retry?.cancel()
        waiting.clear()
        writing = null
    }
}
