package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context

/** 位址最高兩個位元代表的種類（藍牙規格）。1 是會更換的隨機位址；3 可能是固定的隨機位址，也可能是公用位址。 */
internal val BluetoothDevice.addressKind: Int get() = address.substring(0, 2).toInt(16) shr 6

/** iPhone 平常使用的隨機位址，約每 15 分鐘更換一次。 */
internal val BluetoothDevice.hasChangingAddress: Boolean get() = addressKind == 1

/**
 * 連線時要標明的位址類型。系統給的裝置一律標成公用位址，
 * 而小米 Watch 5 會照著標示去找，標錯就找不到 iPhone。
 */
@SuppressLint("MissingPermission")
internal class AddressTypes(private val context: Context) {

    private var triesRandom = false

    /**
     * 還沒配對的 iPhone 要標明是隨機位址。系統看位址類型決定配對走 BLE 還是傳統藍牙，
     * 而連入的裝置與 getRemoteDevice() 一律標成固定位址。小米 Watch 5 因此用傳統藍牙配對：
     * 找不到這個位址，iPhone 也不會跳出配對要求，5 秒後就失敗。
     */
    fun forIncoming(device: BluetoothDevice): BluetoothDevice =
        if (device.bondState == BluetoothDevice.BOND_BONDED || !device.hasChangingAddress) device else asRandom(device)

    /**
     * 已配對的 iPhone 用的是固定位址，但不知道是公用的還是隨機的，所以每次輪流試。
     * 小米 Watch 5 實測，BLE 的固定位址和傳統藍牙的公用位址不同，可見是隨機的那一種，因此先試它。
     */
    fun forPaired(device: BluetoothDevice): BluetoothDevice {
        if (device.addressKind != 3) return device
        triesRandom = !triesRandom
        return if (triesRandom) asRandom(device) else device
    }

    private fun asRandom(device: BluetoothDevice): BluetoothDevice =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            .getRemoteLeDevice(device.address, BluetoothDevice.ADDRESS_TYPE_RANDOM)
}
