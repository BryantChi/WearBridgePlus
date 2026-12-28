package com.wearos.ancsbridge.ancs

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Looper
import com.wearos.ancsbridge.ble.AncsConstants
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowBluetoothGatt
import java.time.Duration
import java.util.UUID

/**
 * 依 ANCS 規格回應的假 iPhone，只模擬藍牙這一層。
 * 連線、訂閱、讀取、顯示都由真正的 AncsService 執行，測到的才是實際流程。
 */
class FakeIPhone(private val app: Application, private val address: String = "00:11:22:33:AA:BB") {

    private val adapter = app.getSystemService(BluetoothManager::class.java).adapter
    val device: BluetoothDevice = adapter.getRemoteDevice(address)

    /** iPhone 重新開機、還沒解鎖前看不到 ANCS。 */
    var offersAncs = true
    var offersCompanion = false

    private val source = characteristic(AncsConstants.NOTIFICATION_SOURCE_UUID)
    private val data = characteristic(AncsConstants.DATA_SOURCE_UUID)
    private val ancs = service(
        AncsConstants.ANCS_SERVICE_UUID, source, data, characteristic(AncsConstants.CONTROL_POINT_UUID)
    )
    private val quickReply = characteristic(AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID)
    private val callState = characteristic(AncsConstants.CALL_STATE_CHARACTERISTIC_UUID)
    private val companion = service(AncsConstants.COMPANION_SERVICE_UUID, quickReply, callState)
    private val unrelated = service(UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"))

    /** 手錶到目前為止嘗試連線的次數。 */
    val connectionAttempts get() = shadowOf(device).bluetoothGatts.size
    private val gatt: BluetoothGatt get() = shadowOf(device).bluetoothGatts.last()
    val link: ShadowBluetoothGatt get() = shadowOf(gatt)

    init {
        shadowOf(device).setName("iPhone")
        shadowOf(device).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setEnabled(true)
        shadowOf(adapter).setBondedDevices(setOf(device))
        shadowOf(device).setGattConnectionInterceptor { offerServices(shadowOf(it)) }
    }

    /** 從手錶系統設定配對時，可能只建立傳統藍牙的配對。 */
    fun pairedOverClassicOnly() = shadowOf(device).setType(BluetoothDevice.DEVICE_TYPE_CLASSIC)

    /** 從 iPhone 連入、還沒配對：看得到 ANCS，但不能訂閱。 */
    fun notPairedYet() {
        shadowOf(device).setBondState(BluetoothDevice.BOND_NONE)
        shadowOf(device).setCreatedBond(true)
        shadowOf(adapter).setBondedDevices(emptySet())
    }

    /** 使用者同意配對。系統可能改用 iPhone 的固定位址回報，和連線時的隨機位址不同。 */
    fun acceptPairing(reportedAs: BluetoothDevice = device) {
        shadowOf(reportedAs).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(reportedAs))
        reportBond(reportedAs, BluetoothDevice.BOND_BONDED)
        idleFor(Duration.ofSeconds(1))
    }

    fun refusePairing() = reportBond(device, BluetoothDevice.BOND_NONE)

    private fun reportBond(device: BluetoothDevice, state: Int) {
        app.sendBroadcast(
            Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                .putExtra(BluetoothDevice.EXTRA_DEVICE, device)
                .putExtra(BluetoothDevice.EXTRA_BOND_STATE, state)
                .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_BONDING)
        )
        idle()
    }

    /** 手錶開始廣播的次數。 */
    val advertisements get() = shadowOf(adapter.bluetoothLeAdvertiser).advertisementRequestCount

    private fun offerServices(link: ShadowBluetoothGatt) {
        link.addDiscoverableService(unrelated)
        if (offersAncs) link.addDiscoverableService(ancs)
        if (offersCompanion) link.addDiscoverableService(companion)
        listOf(source, data).forEach(link::allowCharacteristicNotification)
    }

    fun accept() {
        link.notifyConnection(address)
        idle()
    }

    fun dropLink() {
        link.notifyDisconnection(address)
        idle()
    }

    /** 服務清單改變時，iPhone 會主動通知已連線的裝置。 */
    fun startOfferingAncs() {
        offersAncs = true
        offerServices(link)
        link.gattCallback.onServiceChanged(gatt)
        idle()
    }

    fun notify(uid: Int, event: Int = AncsConstants.EVENT_ID_ADDED, category: Int = AncsConstants.CATEGORY_SOCIAL, flags: Int = 0) {
        change(source, byteArrayOf(event.toByte(), flags.toByte(), category.toByte(), 1, uid.toByte(), 0, 0, 0))
    }

    fun remove(uid: Int, category: Int = AncsConstants.CATEGORY_SOCIAL) =
        notify(uid, AncsConstants.EVENT_ID_REMOVED, category)

    /** 回覆手錶讀取通知內容的請求。 */
    fun answer(uid: Int, app: String, title: String, message: String, actions: List<String> = emptyList()) = change(
        data,
        byteArrayOf(AncsConstants.COMMAND_GET_NOTIFICATION_ATTRIBUTES.toByte(), uid.toByte(), 0, 0, 0) +
            attribute(AncsConstants.ATTR_APP_IDENTIFIER, app) + attribute(AncsConstants.ATTR_TITLE, title) +
            attribute(AncsConstants.ATTR_SUBTITLE, "") + attribute(AncsConstants.ATTR_MESSAGE, message) +
            attribute(AncsConstants.ATTR_DATE, "") +
            actions.flatMapIndexed { i, label ->
                attribute(AncsConstants.ATTR_POSITIVE_ACTION_LABEL + i, label).toList()
            }.toByteArray()
    )

    /** 回覆手錶查詢 App 名稱的請求。 */
    fun answerAppName(app: String, name: String) = change(
        data,
        byteArrayOf(AncsConstants.COMMAND_GET_APP_ATTRIBUTES.toByte()) + app.toByteArray() + 0 +
            attribute(AncsConstants.APP_ATTR_DISPLAY_NAME, name)
    )

    /** iPhone 上的 WearBridge App 回報通話狀態。 */
    fun reportCall(state: Byte) = change(callState, byteArrayOf(state))

    /** iPhone 收到快速回覆後回報錯誤，例如連線沒有加密。 */
    fun rejectQuickReply() {
        link.gattCallback.onCharacteristicWrite(gatt, quickReply, BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION)
        idle()
    }

    val lastCommand: Int? get() = link.latestWrittenBytes?.firstOrNull()?.toInt()

    private fun change(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        link.gattCallback.onCharacteristicChanged(gatt, characteristic, value)
        idle()
    }

    private fun attribute(id: Int, value: String): ByteArray {
        val bytes = value.toByteArray()
        return byteArrayOf(id.toByte(), bytes.size.toByte(), (bytes.size shr 8).toByte()) + bytes
    }

    private fun characteristic(uuid: UUID) = BluetoothGattCharacteristic(
        uuid,
        BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_WRITE,
        BluetoothGattCharacteristic.PERMISSION_WRITE
    ).apply {
        addDescriptor(BluetoothGattDescriptor(AncsConstants.CCCD_UUID, BluetoothGattDescriptor.PERMISSION_WRITE))
    }

    private fun service(uuid: UUID, vararg characteristics: BluetoothGattCharacteristic) =
        BluetoothGattService(uuid, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            characteristics.forEach(::addCharacteristic)
        }
}

internal fun idle() = shadowOf(Looper.getMainLooper()).idle()
internal fun idleFor(duration: Duration) = shadowOf(Looper.getMainLooper()).idleFor(duration)
