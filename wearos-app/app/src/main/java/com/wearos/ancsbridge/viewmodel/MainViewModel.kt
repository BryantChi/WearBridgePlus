package com.wearos.ancsbridge.viewmodel

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ams.AmsMediaSession
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ancs.MessageGroup
import com.wearos.ancsbridge.ble.AdvertisingFailedException
import com.wearos.ancsbridge.ble.BleScanner
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.health.WorkoutService
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@SuppressLint("MissingPermission")
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private companion object {
        // Long enough to walk through iPhone Settings -> Bluetooth
        const val PAIRING_WINDOW_MS = 120_000L
    }

    private val scanner = BleScanner(application)
    private val advertiser = (application as AncsApplication).advertiser

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    // Observe the service's shared connection state directly
    val connectionState: StateFlow<ConnectionState> = AncsService.sharedConnectionState

    private val _scanStatus = MutableStateFlow("")
    val scanStatus: StateFlow<String> = _scanStatus.asStateFlow()

    init {
        // 開始連線後改由連線狀態說明進度；「iPhone 已連線，請同意配對」留著的話，失敗後會誤導使用者
        viewModelScope.launch {
            connectionState.collect { if (it is ConnectionState.Connecting && !_isScanning.value) _scanStatus.value = "" }
        }
    }

    private var scanJob: Job? = null

    private fun text(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private val _missingPermissions = MutableStateFlow(emptyList<String>())
    /** 必要但尚未取得的權限；畫面據此提示使用者，而不是默默地沒有作用。 */
    val missingPermissions: StateFlow<List<String>> = _missingPermissions.asStateFlow()

    fun setMissingPermissions(permissions: List<String>) {
        _missingPermissions.value = permissions
    }

    val isBluetoothEnabled: Boolean get() = scanner.isBluetoothEnabled

    /**
     * Scan for Apple devices for 5 seconds, then connect to the strongest signal.
     * No device list is rendered — the scan runs silently with status updates.
     */
    fun scanAndConnect() {
        if (_isScanning.value) return
        _isScanning.value = true
        _scanStatus.value = text(R.string.scan_looking)

        scanJob = viewModelScope.launch {
            // Phase 1: Scan for companion app (10 seconds)
            var found = false
            launch {
                delay(10_000)
                if (_isScanning.value && !found) {
                    _scanStatus.value = text(R.string.scan_not_found)
                    stopScan()
                }
            }

            try {
                scanner.scanForCompanion().collect { result ->
                    found = true
                    Log.i("MainViewModel", "Found companion rssi=${result.rssi}")
                    _scanStatus.value = text(R.string.scan_found)
                    stopScan()
                    ReconnectMode.set(getApplication(), ReconnectMode.AUTO_CONNECT)
                    connectToDevice(result.device.address)
                    return@collect
                }
            } catch (e: Exception) {
                _scanStatus.value = text(R.string.scan_error, e.message.orEmpty())
                _isScanning.value = false
            }
        }
    }

    /**
     * Pair with no companion app on the iPhone: the watch advertises as an ANCS accessory
     * (service solicitation), the user taps it in iPhone Settings -> Bluetooth, and the iPhone
     * connects to the watch. AncsService then attaches as GATT client, bonds and subscribes.
     * From then on the iPhone does the reconnecting ([ReconnectMode.ADVERTISE]).
     */
    fun pairWithoutApp() {
        if (_isScanning.value) return
        _isScanning.value = true
        scanJob = viewModelScope.launch {
            try {
                waitForIPhone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: AdvertisingFailedException) {
                val isStuck = e.errorCode == null
                giveUp(if (isStuck) text(R.string.error_bluetooth_stuck) else text(R.string.advertise_error, e.message.orEmpty()))
            } catch (e: Exception) {
                giveUp(text(R.string.advertise_error, e.message.orEmpty()))
            }
        }
    }

    private suspend fun waitForIPhone() {
        _scanStatus.value = text(R.string.advertise_instructions, advertiser.advertisedName)
        val device = withTimeoutOrNull(PAIRING_WINDOW_MS) { advertiser.advertise().first() }
            ?: return giveUp(text(R.string.advertise_timeout))
        Log.i("MainViewModel", "iPhone linked in")
        _scanStatus.value = text(R.string.advertise_connected)
        ReconnectMode.set(getApplication(), ReconnectMode.ADVERTISE)
        connectToDevice(device.address)
    }

    private fun giveUp(reason: String) {
        _isScanning.value = false
        _scanStatus.value = reason
    }

    fun showPairWithoutAppPermissionDenied() {
        _scanStatus.value = text(R.string.advertise_permission)
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _isScanning.value = false
    }

    fun connectToDevice(address: String) {
        stopScan()

        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_CONNECT
            putExtra(AncsService.EXTRA_DEVICE_ADDRESS, address)
        }
        context.startForegroundService(intent)
    }

    /**
     * Connect directly to a device by its Bluetooth MAC address.
     * Used when we know the iPhone's classic BT address from Settings.
     */
    fun connectByAddress(address: String) {
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_CONNECT
            putExtra(AncsService.EXTRA_DEVICE_ADDRESS, address)
        }
        context.startForegroundService(intent)
    }

    fun startService() {
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_START
        }
        context.startForegroundService(intent)
    }

    /** 使用者按了「重新連線」。 */
    fun reconnect() {
        val context = getApplication<Application>()
        context.startForegroundService(
            Intent(context, AncsService::class.java)
                .setAction(AncsService.ACTION_RECONNECT)
                .putExtra(AncsService.EXTRA_ASKED_BY_USER, true)
        )
    }

    fun stopService() {
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_STOP
        }
        context.startService(intent)
    }

    fun disconnect() {
        val context = getApplication<Application>()
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_DISCONNECT
        }
        context.startService(intent)
    }

    /** 尚未授權藍牙時視為沒有：查詢配對清單需要 BLUETOOTH_CONNECT，首次開啟時還沒取得。 */
    fun hasBondedIPhone(): Boolean {
        val context = getApplication<Application>()
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED && PairedIPhone.isKnown(context)
    }

    /**
     * Clear all WearBridge notifications from the watch.
     * Frees up slots so new notifications can come through.
     */
    fun clearAllNotifications() {
        val context = getApplication<Application>()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Cancel all except the foreground services and now-playing notifications.
        // The message summary leaves by itself: cancelling it takes a message along that just arrived.
        val keep = setOf(1, AmsMediaSession.NOTIFICATION_ID, WorkoutService.NOTIFICATION_ID, MessageGroup.NOTIFICATION_ID)
        nm.activeNotifications.forEach { sbn ->
            if (sbn.id !in keep) {
                nm.cancel(sbn.id)
            }
        }
        // Also tell the service to reset its tracking
        val intent = Intent(context, AncsService::class.java).apply {
            action = AncsService.ACTION_CLEAR_ALL
        }
        context.startService(intent)
    }

    override fun onCleared() {
        super.onCleared()
        stopScan() // iPhone 已經連入的話，GattServer 由服務接手，不能在這裡關
    }
}
