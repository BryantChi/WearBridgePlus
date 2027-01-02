package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** 向 iPhone 讀回某一項訂閱是不是還開著。 */
@SuppressLint("MissingPermission")
internal class SubscriptionReader(private val gatt: () -> BluetoothGatt?) {

    /** [OFF] 是讀取成功，而且內容就是關閉。其他都是 [UNKNOWN]：沒送出去、錯誤碼、沒有回答，或連線換了。 */
    enum class State { ON, OFF, UNKNOWN }

    private class Request(val uuid: UUID) {
        val answer = CompletableDeferred<State>()
    }

    /**
     * 已經送出、還沒有結果的。被系統拒絕、等著再試的不算：系統要等前一筆有結果才收下一筆
     * （BluetoothGatt 的 mDeviceBusy），所以那時到的是更早之前那一次的結果。
     */
    private var sent: Request? = null
    private var isAsking = false

    /** 系統忙碌時隔一下再試，讓音樂、來電操作先做。 */
    suspend fun read(characteristic: BluetoothGattCharacteristic): State {
        val link = gatt() ?: return State.UNKNOWN
        val descriptor = characteristic.getDescriptor(AncsConstants.CCCD_UUID) ?: return State.UNKNOWN
        if (isAsking) return State.UNKNOWN
        isAsking = true
        try {
            repeat(ATTEMPTS) { attempt ->
                if (attempt > 0) delay(RETRY_DELAY_MS)
                if (gatt() !== link) return State.UNKNOWN
                val request = Request(characteristic.uuid)
                sent = request // 結果可能比 readDescriptor 返回更早到
                if (!link.readDescriptor(descriptor)) {
                    sent = null
                } else {
                    val state = withTimeoutOrNull(TIMEOUT_MS) { request.answer.await() }
                    return state?.takeIf { gatt() === link } ?: State.UNKNOWN
                }
            }
            return State.UNKNOWN
        } finally {
            sent = null
            isAsking = false
        }
    }

    fun onRead(descriptor: BluetoothGattDescriptor, status: Int) {
        @Suppress("DEPRECATION")
        val value = descriptor.value
        val state = when {
            status != BluetoothGatt.GATT_SUCCESS -> State.UNKNOWN
            value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) -> State.ON
            value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE) -> State.OFF
            else -> State.UNKNOWN
        }
        sent?.takeIf { it.uuid == descriptor.characteristic.uuid }?.answer?.complete(state)
    }

    private companion object {
        const val ATTEMPTS = 5
        const val RETRY_DELAY_MS = 300L
        const val TIMEOUT_MS = 10_000L
    }
}
