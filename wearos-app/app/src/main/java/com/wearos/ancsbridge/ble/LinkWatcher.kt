package com.wearos.ancsbridge.ble

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 看系統說接通的是哪個位址，找出 iPhone 現在的位址。
 *
 * 小米 Watch 5 重開藍牙後，可能改用一個 App 沒見過的位址稱呼同一支 iPhone（2026-12-28 實測）。iPhone 用新的位址
 * 連進來；用記住的位址主動去連雖然接得通，要求卻送不到。要改用新的位址才行。
 *
 * 不能看到陌生的位址就採用，否則任何人連進來都能送假通知到手錶上。能採用的根據是：手錶主動去連「記住的位址」，
 * 接通時系統的廣播寫的卻是另一個位址。系統是用配對時交換的金鑰找到 iPhone 的，別人沒有金鑰，冒充不了。
 */
class LinkWatcher(
    private val scope: CoroutineScope,
    private val onNewAddress: (old: BluetoothDevice, new: BluetoothDevice) -> Unit
) : BroadcastReceiver() {

    companion object {
        private const val TAG = "LinkWatcher"
        // 系統的廣播和 App 收到的接通通知只差約 10 毫秒，但先後不一定。要比剛接通就斷線時的重試
        // （BleConnectionManager 的 QUICK_RETRY_DELAY_MS）短，重試才會用新的位址
        private const val GRACE_MS = 300L

        val intentFilter = IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED)
    }

    /** 手錶主動去連的位址。接手連進來的裝置時，系統沒有替我們找過 iPhone，不能當作根據。 */
    private var reachingOutTo: String? = null
    private val linked = mutableListOf<BluetoothDevice>()

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        if (intent.getIntExtra(BluetoothDevice.EXTRA_TRANSPORT, 0) != BluetoothDevice.TRANSPORT_LE) return
        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.let { linked += it }
    }

    /** 手錶要主動去連記住的 [device]；null 表示不是主動去找，而是接手連進來的裝置。 */
    fun reachOutTo(device: BluetoothDevice?) {
        reachingOutTo = device?.address
    }

    /** 每次要求連線時呼叫：從現在開始記。換成連別的裝置，就不再是主動去找 iPhone。 */
    fun onConnecting(device: BluetoothDevice) {
        linked.clear()
        if (device.address != reachingOutTo) reachingOutTo = null
    }

    /** [device] 接通了。 */
    fun onReached(device: BluetoothDevice) {
        if (!isXiaomiWatch5 || device.address != reachingOutTo) return
        scope.launch {
            delay(GRACE_MS)
            // 同時還有別的裝置接通時，分不出誰是 iPhone，寧可不採用
            val new = linked.distinctBy { it.address }.singleOrNull()
            if (new == null || new.address == device.address || !new.hasChangingAddress) return@launch
            if (device.address != reachingOutTo) return@launch // 等的時候已經改連別的裝置
            Log.i(TAG, "${device.logId} is now called ${new.logId}")
            onNewAddress(device, new)
        }
    }
}
