package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.SharedPreferences

/** 記住配對的是哪一支 iPhone，並從系統的配對清單找出它。 */
@SuppressLint("MissingPermission")
object PairedIPhone {

    private const val PREFS_NAME = "wearbridge"
    private const val KEY_ADDRESS = "paired_iphone_address"
    private val NAMES = listOf("iPhone", "AncsBrid", "AppleToWe", "WearBrid")

    private val Context.prefs: SharedPreferences get() = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val Context.adapter: BluetoothAdapter?
        get() = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    /**
     * The bonded device that last gave us an ANCS session. Name matching alone misses
     * iPhones that were renamed, or that bonded without a name (paired from iPhone
     * Settings -> Bluetooth), so [find] returned null after a reboot.
     */
    fun saved(context: Context): BluetoothDevice? {
        val address = context.prefs.getString(KEY_ADDRESS, null) ?: return null
        return context.adapter?.bondedDevices?.firstOrNull { it.address == address }
    }

    /**
     * 只有傳統藍牙配對的 iPhone 不算：ANCS 走 BLE，少了 BLE 配對就認不出 iPhone 隨機更換的位址。
     * autoConnect 又不會逾時，去連它就會永遠停在「正在連線」。從手錶系統設定配對就可能是這種。
     */
    fun find(context: Context): BluetoothDevice? =
        saved(context) ?: context.adapter?.bondedDevices?.firstOrNull { device ->
            device.type != BluetoothDevice.DEVICE_TYPE_CLASSIC &&
                NAMES.any { device.name.orEmpty().contains(it, ignoreCase = true) }
        }

    /**
     * 目前有配對的 iPhone。藍牙關閉時系統回報的清單是空的，只能看有沒有記住的位址，
     * 否則開機時藍牙若是關的，就會誤判成沒配對過。
     */
    fun isKnown(context: Context): Boolean =
        if (context.adapter?.isEnabled == true) find(context) != null else context.prefs.contains(KEY_ADDRESS)

    fun remember(context: Context, device: BluetoothDevice) {
        // 已經記住的還在配對清單裡，就不要換成清單裡沒有的位址
        if (saved(context) != null && context.adapter?.bondedDevices.orEmpty().none { it.address == device.address }) return
        context.prefs.edit().putString(KEY_ADDRESS, device.address).apply()
    }

    /**
     * 配對在 App 沒有執行時被移除，就收不到通知，所以啟動時要再核對一次。
     * 藍牙關閉時系統回報的清單是空的，不能當成配對被移除。
     */
    fun forgetIfUnpaired(context: Context) {
        if (context.adapter?.isEnabled != true || saved(context) != null) return
        context.prefs.edit().remove(KEY_ADDRESS).apply()
    }

    /** 刪除記住的 iPhone 位址與重新連線方式。 */
    fun forget(context: Context) = context.prefs.edit().clear().apply()
}
