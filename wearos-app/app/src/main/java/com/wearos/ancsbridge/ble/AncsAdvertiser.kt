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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 系統無法開始廣播；[errorCode] 見 [AdvertiseCallback]，沒有代碼表示系統一直沒有回覆。 */
class AdvertisingFailedException(val errorCode: Int?) : Exception("Advertising failed: $errorCode")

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
        // 正常不到 1 秒就有回覆
        private const val START_TIMEOUT_MS = 5_000L
        private const val RELEASE_TIMEOUT_MS = 3_000L
    }

    private val bluetoothManager =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private var gattServer: BluetoothGattServer? = null

    /** 目前連進手錶的裝置。 */
    private val linkedIn = MutableStateFlow<BluetoothDevice?>(null)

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
     * [onStarted]：系統確認已經開始廣播。只供記錄。
     */
    fun advertise(background: Boolean = false, onStarted: () -> Unit = {}): Flow<BluetoothDevice> = callbackFlow {
        val advertiser = bluetoothManager.adapter?.bluetoothLeAdvertiser
        if (advertiser == null) {
            close(IllegalStateException("Bluetooth is not enabled"))
            return@callbackFlow
        }

        if (!background) _isPairing.value = true
        gattServer?.close()
        var wasLinked = false
        linkedIn.value = null
        val server = bluetoothManager.openGattServer(context, object : BluetoothGattServerCallback() {
            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                Log.i(TAG, "Incoming link ${device.logId} status=$status newState=$newState")
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    wasLinked = true
                    linkedIn.value = device
                    trySend(device)
                } else if (linkedIn.value?.address == device.address) {
                    linkedIn.value = null
                }
            }
        })
        gattServer = server

        // 小米 Watch 5 的藍牙卡住時，不會回覆成功也不會回覆失敗，畫面就一直停在「等 iPhone」
        val startTimeout = launch {
            delay(START_TIMEOUT_MS)
            close(AdvertisingFailedException(null))
        }

        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                Log.i(TAG, "Advertising started")
                startTimeout.cancel()
                if (isActive) onStarted() // 停止之後才送達的回覆不算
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
        val solicitation = AdvertiseData.Builder()
            .addServiceSolicitationUuid(ParcelUuid(AncsConstants.ANCS_SERVICE_UUID))
            .build()
        val name = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        advertiser.startAdvertising(settings, solicitation, name, callback)

        awaitClose {
            Log.d(TAG, "Stopping advertising")
            advertiser.stopAdvertising(callback)
            if (!wasLinked) {
                if (!background) handOver()
                if (gattServer === server) this@AncsAdvertiser.close() // 只寫 close() 會變成關閉這個 Flow
            }
        }
    }

    /** 請連進來的 [device] 離開，並等它真的斷線。 */
    suspend fun release(device: BluetoothDevice) {
        gattServer?.cancelConnection(device)
        withTimeoutOrNull(RELEASE_TIMEOUT_MS) { linkedIn.first { it == null } }
    }

    /** 放掉連入的 iPhone。 */
    fun close() {
        gattServer?.close()
        gattServer = null
    }
}
