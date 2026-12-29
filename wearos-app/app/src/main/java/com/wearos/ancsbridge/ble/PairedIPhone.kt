package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.SharedPreferences
import com.wearos.ancsbridge.ancs.MissedMessages

/** 記住配對的是哪一支 iPhone，並從系統的配對清單找出它。 */
@SuppressLint("MissingPermission")
object PairedIPhone {

    internal const val PREFS_NAME = "wearbridge"
    private const val KEY_ADDRESS = "paired_iphone_address"
    private const val KEY_OTHER_ADDRESS = "paired_iphone_other_address"
    private val ACCESSORIES = listOf(BluetoothClass.Device.Major.AUDIO_VIDEO, BluetoothClass.Device.Major.PERIPHERAL)
    private val NAMES = listOf("iPhone", "AncsBrid", "AppleToWe", "WearBrid")

    private val Context.prefs: SharedPreferences get() = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val Context.adapter: BluetoothAdapter?
        get() = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    /**
     * The bonded device that last gave us an ANCS session. Name matching alone misses
     * iPhones that were renamed, or that bonded without a name (paired from iPhone
     * Settings -> Bluetooth), so [find] returned null after a reboot.
     *
     * 小米 Watch 5 重開藍牙後，配對改掛在另一個位址名下，清單裡就沒有記住的這個位址，但仍然只有它連得到。
     * 所以只要還有 BLE 的配對，就當作它還在。
     */
    fun saved(context: Context): BluetoothDevice? {
        val address = context.prefs.getString(KEY_ADDRESS, null) ?: return null
        val adapter = context.adapter ?: return null
        return adapter.bondedDevices.orEmpty().firstOrNull { it.address == address }
            ?: adapter.getRemoteDevice(address).takeIf { isXiaomiWatch5 && it.hasChangingAddress && candidates(context).isNotEmpty() }
    }

    /** 可能是 iPhone 的 BLE 配對。重開藍牙後它可能沒有名稱，所以只能排除確定不是手機的：耳機、鍵盤也可能有 BLE 配對。 */
    private fun candidates(context: Context): List<BluetoothDevice> = context.adapter?.bondedDevices.orEmpty().filter {
        it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC && it.bluetoothClass?.majorDeviceClass !in ACCESSORIES
    }

    fun isSaved(context: Context, device: BluetoothDevice): Boolean = saved(context) != null && device.address in addresses(context)

    /**
     * 小米 Watch 5 重開藍牙後，可能改用另一個位址稱呼同一支 iPhone，所以記住最近兩個。
     * 沒見過的位址由 [LinkWatcher] 確認後才會加進來。
     */
    private fun addresses(context: Context): List<String> =
        listOfNotNull(context.prefs.getString(KEY_ADDRESS, null), context.prefs.getString(KEY_OTHER_ADDRESS, null))

    /**
     * 只有傳統藍牙配對的 iPhone 不算：ANCS 走 BLE，少了 BLE 配對就認不出 iPhone 隨機更換的位址。
     * autoConnect 又不會逾時，去連它就會永遠停在「正在連線」。從手錶系統設定配對就可能是這種。
     */
    fun find(context: Context): BluetoothDevice? {
        saved(context)?.let { return it }
        val named = context.adapter?.bondedDevices?.firstOrNull { device ->
            device.type != BluetoothDevice.DEVICE_TYPE_CLASSIC &&
                NAMES.any { device.name.orEmpty().contains(it, ignoreCase = true) }
        }
        if (named != null || !isXiaomiWatch5 || ReconnectMode.get(context) != ReconnectMode.ADVERTISE) return named
        // 1.0.6 在小米 Watch 5 重開藍牙後會忘掉位址，系統裡的那一筆又可能沒有名稱。以前用這個方式配對過，
        // 而且只有一筆可能是它時，就當作是它，更新後才不必重新配對
        return candidates(context).singleOrNull()?.takeIf { it.name.isNullOrBlank() }
    }

    /**
     * iPhone 正以記住的哪個位址和手錶系統接通；沒有接通時為 null。小米 Watch 5 上，iPhone 常在 App 啟動前就先
     * 連進手錶系統；這時用它的另一個位址去連，系統不會回應，要空等十幾秒才知道。
     */
    fun linkedToSystem(context: Context): BluetoothDevice? {
        if (!isXiaomiWatch5 || saved(context) == null) return null
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val known = addresses(context)
        return manager.getConnectedDevices(BluetoothProfile.GATT).firstOrNull { it.address in known }
    }

    /**
     * 目前有配對的 iPhone。藍牙關閉時系統回報的清單是空的，只能看有沒有記住的位址，
     * 否則開機時藍牙若是關的，就會誤判成沒配對過。
     */
    fun isKnown(context: Context): Boolean =
        if (context.adapter?.isEnabled == true) find(context) != null else context.prefs.contains(KEY_ADDRESS)

    /** [linkedAs] 是目前連線所用的位址，可能和配對清單裡的不同。 */
    fun remember(context: Context, device: BluetoothDevice, linkedAs: BluetoothDevice? = null) {
        val isListed = context.adapter?.bondedDevices.orEmpty().any { it.address == device.address }
        // 已經記住的還在配對清單裡，就不要換成清單裡沒有的位址。小米 Watch 5 的清單不可靠，以連得上的為準
        if (!isXiaomiWatch5 && !isListed && saved(context) != null) return
        val known = addresses(context)
        // 其他手錶會自己換算位址，不需要第二個；隨便記住的話，別人就能冒用它
        val other = linkedAs?.takeIf { isXiaomiWatch5 && it.hasChangingAddress }?.address?.takeIf { it != device.address }
            ?: known.firstOrNull { it != device.address }?.takeIf { device.address in known }
        context.prefs.edit().putString(KEY_ADDRESS, device.address).putString(KEY_OTHER_ADDRESS, other).apply()
    }

    /**
     * 配對在 App 沒有執行時被移除，就收不到通知，所以啟動時要再核對一次。
     * 藍牙關閉時系統回報的清單是空的，不能當成配對被移除。
     */
    fun forgetIfUnpaired(context: Context) {
        if (context.adapter?.isEnabled != true || saved(context) != null) return
        // 下次配對的可能是另一支 iPhone，不能拿這支收到哪裡去比
        context.prefs.edit().remove(KEY_ADDRESS).remove(KEY_OTHER_ADDRESS).remove(MissedMessages.KEY).apply()
    }

    /** 刪除記住的 iPhone 位址、重新連線方式與收到哪裡的紀錄。 */
    fun forget(context: Context) = context.prefs.edit().clear().apply()
}
