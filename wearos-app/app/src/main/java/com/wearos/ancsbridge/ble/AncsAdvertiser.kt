package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow

/** 系統無法開始廣播；[errorCode] 見 [AdvertiseCallback]。 */
class AdvertisingFailedException(val errorCode: Int) : Exception("Advertising failed: $errorCode")

/**
 * Advertises the watch as an ANCS Notification Consumer (ANCS service solicitation),
 * the pairing flow Apple specifies for accessories. The watch then shows up in the
 * iPhone's Settings → Bluetooth list; tapping it makes the iPhone connect to the watch.
 *
 * The GATT server only exists to hold the iPhone's incoming link and report it. Once an iPhone
 * linked in, it stays open after advertising stops so the link survives until AncsService
 * attaches its GATT client.
 *
 * 配對畫面與背景服務共用一個（見 [com.wearos.ancsbridge.AncsApplication.advertiser]）：各開各的 GattServer 時，
 * iPhone 連入會同時通知每一個，配對失敗後也會留在沒關掉的那個連線上，重試時就等不到它。
 */
@SuppressLint("MissingPermission")
class AncsAdvertiser(private val context: Context) {

    companion object {
        private const val TAG = "AncsAdvertiser"
    }

    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private var gattServer: BluetoothGattServer? = null

    private val _isPairing = MutableStateFlow(false)

    /** 配對畫面正在等 iPhone 連入。從 iPhone 連入到服務接手（[handOver]）之前也算。 */
    val isPairing: StateFlow<Boolean> = _isPairing.asStateFlow()

    fun handOver() {
        _isPairing.value = false
    }

    /** The name the iPhone will list the watch under. */
    val advertisedName: String get() = bluetoothManager.adapter?.name ?: "this watch"

    /**
     * Advertise until cancelled, emitting each device that connects to the watch.
     * [background] trades reconnect latency for battery while waiting for a bonded iPhone.
     */
    fun advertise(background: Boolean = false): Flow<BluetoothDevice> = callbackFlow {
        val advertiser = bluetoothManager.adapter?.bluetoothLeAdvertiser
        if (advertiser == null) {
            close(IllegalStateException("Bluetooth is not enabled"))
            return@callbackFlow
        }

        if (!background) _isPairing.value = true
        gattServer?.close()
        var linkedIn = false
        val server = bluetoothManager.openGattServer(context, object : BluetoothGattServerCallback() {
            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                Log.i(TAG, "Incoming link ${device.logId} status=$status newState=$newState")
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    linkedIn = true
                    trySend(device)
                }
            }
        })
        gattServer = server

        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.i(TAG, "Advertising with ANCS solicitation")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.e(TAG, "Advertising failed: $errorCode")
                close(AdvertisingFailedException(errorCode))
            }
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                if (background) AdvertiseSettings.ADVERTISE_MODE_BALANCED
                else AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
            )
            .setTxPowerLevel(
                if (background) AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM
                else AdvertiseSettings.ADVERTISE_TX_POWER_HIGH
            )
            .setConnectable(true)
            .build()

        // 128-bit solicitation (18 bytes) + flags fills most of the 31-byte packet,
        // so the name goes in the scan response that iOS requests while listing devices
        val data = AdvertiseData.Builder()
            .addServiceSolicitationUuid(ParcelUuid(AncsConstants.ANCS_SERVICE_UUID))
            .build()
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        advertiser.startAdvertising(settings, data, scanResponse, callback)

        awaitClose {
            Log.d(TAG, "Stopping advertising")
            advertiser.stopAdvertising(callback)
            if (!linkedIn) {
                if (!background) handOver()
                if (gattServer === server) this@AncsAdvertiser.close() // 只寫 close() 會變成關閉這個 Flow
            }
        }
    }

    /** 放掉連入的 iPhone。 */
    fun close() {
        gattServer?.close()
        gattServer = null
    }
}
