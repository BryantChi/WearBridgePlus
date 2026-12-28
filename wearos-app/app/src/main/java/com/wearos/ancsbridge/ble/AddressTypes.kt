package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Build

/** 位址最高兩個位元代表的種類（藍牙規格）。1 是會更換的隨機位址，但公用位址的開頭也可能剛好一樣。 */
internal val BluetoothDevice.addressKind: Int get() = address.substring(0, 2).toInt(16) shr 6

/** iPhone 平常使用的隨機位址，約每 15 分鐘更換一次。 */
internal val BluetoothDevice.hasChangingAddress: Boolean get() = addressKind == 1

/**
 * 小米 Watch 5 用自己的藍牙堆疊（vendor/vela），有幾個行為和標準 Android 不同（2026-12 實測）：
 * - 配對清單留著配對當時的隨機位址，卻標成公用位址；照著標示去連，永遠沒有回應
 * - 重開藍牙後，配對改掛在 iPhone 的固定位址名下，但還是只有原本那個位址連得到
 *
 * 只認這個型號：同品牌的其他手錶可能用標準的藍牙堆疊，套用反而會連不上。
 */
internal val isXiaomiWatch5: Boolean get() = Build.MODEL.startsWith("Xiaomi Watch 5")

/**
 * 標明是隨機位址。系統給的裝置（配對清單、連入的裝置、getRemoteDevice）一律標成公用位址。
 *
 * 還沒配對時一定要標：系統看類型決定配對走 BLE 還是傳統藍牙，標成公用位址就會走傳統藍牙，
 * iPhone 不會跳出配對要求，5 秒後失敗。已經配對的，標準 Android 沒標時會用自己的紀錄，標了反而會蓋掉它。
 */
@SuppressLint("MissingPermission")
internal fun BluetoothDevice.withAddressType(context: Context): BluetoothDevice {
    val isListed = bondState == BluetoothDevice.BOND_BONDED && !isXiaomiWatch5
    if (!hasChangingAddress || isListed) return this
    return (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        .getRemoteLeDevice(address, BluetoothDevice.ADDRESS_TYPE_RANDOM)
}
