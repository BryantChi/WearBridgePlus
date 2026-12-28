package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.util.Log
import java.util.UUID

/** iPhone 上的 WearBridge App 提供的服務。沒有裝 App 時每一項都不做事。 */
@SuppressLint("MissingPermission")
internal class CompanionClient(private val subscriptions: SubscriptionQueue, private val gatt: () -> BluetoothGatt?) {

    private companion object {
        const val TAG = "CompanionClient"
    }

    /**
     * Read the companion app's status characteristic to notify the iPhone app
     * that the watch has connected. This triggers didReceiveRead on the iOS side.
     */
    fun readStatus() {
        val gatt = gatt() ?: return
        val companionServiceUuid = AncsConstants.COMPANION_SERVICE_UUID
        val statusCharUuid = UUID.fromString("A0E3D5B2-4C6F-4E8A-9B2D-7F1E3A5C8D0B")
        val service = gatt.getService(companionServiceUuid)
        if (service != null) {
            val char = service.getCharacteristic(statusCharUuid)
            if (char != null) {
                gatt.readCharacteristic(char)
                Log.i(TAG, "Reading companion status characteristic to notify iPhone app")
            } else {
                Log.d(TAG, "Companion status characteristic not found")
            }
        } else {
            Log.d(TAG, "Companion service not found — iPhone companion app may not be running")
        }
    }

    /**
     * Subscribe to the call state characteristic from the iOS companion app.
     * When enabled, the companion pushes real-time call state (ringing/active/ended).
     */
    fun subscribeToCallState() {
        val gatt = gatt() ?: return
        val service = gatt.getService(AncsConstants.COMPANION_SERVICE_UUID) ?: run {
            Log.d(TAG, "subscribeToCallState: companion service not found")
            return
        }
        val char = service.getCharacteristic(AncsConstants.CALL_STATE_CHARACTERISTIC_UUID) ?: run {
            Log.d(TAG, "subscribeToCallState: call state characteristic not found")
            return
        }
        subscriptions.add(char)
        Log.i(TAG, "Subscribing to call state characteristic")
    }

    /**
     * Write quick reply payload to the iPhone companion app via BLE.
     * Format: "callerName|replyMessage"
     *
     * @return whether the write was sent; false while another GATT operation is in flight
     */
    fun writeQuickReply(payload: String): Boolean {
        val gatt = gatt() ?: run {
            Log.e(TAG, "writeQuickReply: no GATT connection")
            return false
        }
        val service = gatt.getService(AncsConstants.COMPANION_SERVICE_UUID) ?: run {
            Log.e(TAG, "writeQuickReply: companion service not found")
            return false
        }
        val char = service.getCharacteristic(AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID) ?: run {
            Log.e(TAG, "writeQuickReply: quick reply characteristic not found")
            return false
        }
        val data = payload.toByteArray(Charsets.UTF_8)
        char.value = data
        char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val success = gatt.writeCharacteristic(char)
        Log.i(TAG, "writeQuickReply: wrote ${data.size} bytes, success=$success")
        return success
    }
}
