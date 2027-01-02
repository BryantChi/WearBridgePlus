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

    /** 已經送出、還沒有結果的。被系統拒絕、等著重試的不算，那時到的結果是更早之前送出的。 */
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
        if (writing == null && retry == null) next()
        return true
    }

    /**
     * 上一筆有結果了；要接著送下一筆時再呼叫 [next]。
     *
     * 同一個特徵值前後兩輪都會寫，只核對它分不出來。但系統要等前一筆有結果才收下一筆（BluetoothGatt 的
     * mDeviceBusy），所以新的一筆既然已經送出，更早的結果一定都到過了。
     *
     * @return 完成的那一筆。null 表示它是 [clear] 之前送出的，不能算數
     */
    fun onWritten(uuid: UUID): Entry? = writing?.takeIf { it.uuid == uuid }?.also { writing = null }

    fun next() {
        val gatt = gatt() ?: return
        if (retry != null) return
        val entry = waiting.poll() ?: return
        writing = entry // 結果可能比 writeDescriptor 返回更早到
        entry.descriptor.value =
            if (entry.enables) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
        if (!gatt.writeDescriptor(entry.descriptor)) {
            writing = null
            // The stack is busy with another GATT operation (a read, an ANCS request), so
            // no callback will come and the queue would stall. Try again shortly.
            if (++entry.refusals >= MAX_REFUSALS) {
                Log.e(TAG, "writeDescriptor always rejected for ${entry.uuid}, skipping")
                return onRefused(entry.uuid)
            }
            Log.w(TAG, "writeDescriptor rejected for ${entry.uuid}, retrying")
            retry = scope.launch {
                delay(RETRY_DELAY_MS)
                retry = null
                if (gatt() === gatt) {
                    waiting.addFirst(entry)
                    next()
                }
            }
        }
    }

    fun clear() {
        retry?.cancel()
        retry = null
        waiting.clear()
        writing = null
    }
}
