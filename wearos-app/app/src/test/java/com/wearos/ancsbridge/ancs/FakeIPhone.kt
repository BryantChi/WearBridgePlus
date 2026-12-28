package com.wearos.ancsbridge.ancs

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.os.Looper
import com.wearos.ancsbridge.ble.AncsConstants
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBluetoothGatt
import org.robolectric.shadows.ShadowBluetoothManager
import java.time.Duration
import java.util.UUID

/**
 * 依 ANCS 規格回應的假 iPhone，只模擬藍牙這一層。
 * 連線、訂閱、讀取、顯示都由真正的 AncsService 執行，測到的才是實際流程。
 */
class FakeIPhone(private val app: Application) {

    private val adapter = app.getSystemService(BluetoothManager::class.java).adapter

    /** 配對後，系統配對清單裡的裝置。 */
    val paired: BluetoothDevice = adapter.getRemoteDevice("00:11:22:33:AA:BB")

    /** 配對前 iPhone 用的是隨機位址（5A 開頭：最高兩個位元是 01）。 */
    private val overLe = adapter.getRemoteLeDevice("5A:11:22:33:AA:BB", BluetoothDevice.ADDRESS_TYPE_RANDOM)

    /** 同一個位址，但 App 沒有標明是隨機位址。 */
    private val overClassic = adapter.getRemoteDevice(overLe.address)

    var device: BluetoothDevice = paired
        private set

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
    private val gatt: BluetoothGatt
        get() = (shadowOf(device).bluetoothGatts.ifEmpty { shadowOf(overClassic).bluetoothGatts }).last()
    val link: ShadowBluetoothGatt get() = shadowOf(gatt)

    init {
        gattServers.clear()
        listOf(paired, overLe, overClassic).forEach {
            shadowOf(it).setName("iPhone")
            shadowOf(it).setGattConnectionInterceptor { gatt -> offerServices(shadowOf(gatt)) }
        }
        shadowOf(paired).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setEnabled(true)
        shadowOf(adapter).setBondedDevices(setOf(paired))
    }

    /** 從手錶系統設定配對時，可能只建立傳統藍牙的配對。 */
    fun pairedOverClassicOnly() = shadowOf(device).setType(BluetoothDevice.DEVICE_TYPE_CLASSIC)

    /** 從 iPhone 連入、還沒配對：看得到 ANCS，但不能訂閱。 */
    fun notPairedYet() {
        device = overLe
        shadowOf(paired).setBondState(BluetoothDevice.BOND_NONE)
        listOf(overLe, overClassic).forEach { shadowOf(it).setCreatedBond(true) }
        shadowOf(adapter).setBondedDevices(emptySet())
    }

    /** iPhone 已經先開始配對；系統會拒絕手錶再要求一次。 */
    fun startsPairingItself() {
        shadowOf(overLe).setBondState(BluetoothDevice.BOND_BONDING)
        shadowOf(overLe).setCreatedBond(false)
    }

    /**
     * 使用者同意配對。系統可能改用 iPhone 的固定位址回報，和連線時的隨機位址不同。
     *
     * 小米 Watch 5 實測：App 沒有標明是隨機位址時，連線照樣成功，但配對會走傳統藍牙。
     * 傳統藍牙找不到這個位址，使用者根本看不到配對要求，5 秒後失敗。
     */
    fun acceptPairing(reportedAs: BluetoothDevice = device) {
        if (gatt.device.addressType != BluetoothDevice.ADDRESS_TYPE_RANDOM) return refusePairing()
        shadowOf(reportedAs).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(reportedAs))
        reportBond(reportedAs, BluetoothDevice.BOND_BONDED)
        idleFor(Duration.ofSeconds(1))
    }

    fun refusePairing() = reportBond(device, BluetoothDevice.BOND_NONE)

    /** 使用者在手錶的系統設定移除配對。 */
    fun removePairing() {
        val removed = adapter.bondedDevices.single()
        shadowOf(removed).setBondState(BluetoothDevice.BOND_NONE)
        shadowOf(adapter).setBondedDevices(emptySet())
        reportBond(removed, BluetoothDevice.BOND_NONE, previous = BluetoothDevice.BOND_BONDED)
    }

    /** iPhone 主動連到手錶。系統只告訴 App 位址，沒有標明類型。 */
    fun linkIn() {
        shadowOf(openGattServers.last()).notifyConnection(adapter.getRemoteDevice(device.address))
        idle()
    }

    private fun reportBond(device: BluetoothDevice, state: Int, previous: Int = BluetoothDevice.BOND_BONDING) {
        app.sendBroadcast(
            Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                .putExtra(BluetoothDevice.EXTRA_DEVICE, device)
                .putExtra(BluetoothDevice.EXTRA_BOND_STATE, state)
                .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, previous)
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
        link.notifyConnection(gatt.device.address)
        idle()
    }

    fun dropLink() {
        link.notifyDisconnection(gatt.device.address)
        idle()
    }

    /** 系統找不到 iPhone，回覆連線失敗。 */
    fun cannotBeReached() {
        link.gattCallback.onConnectionStateChange(gatt, 133, BluetoothProfile.STATE_DISCONNECTED)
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

/** 記下 App 開過的 GattServer，才能檢查有沒有忘記關。 */
@Implements(BluetoothManager::class)
class TrackingBluetoothManager : ShadowBluetoothManager() {
    @Implementation
    public override fun openGattServer(
        context: Context,
        callback: BluetoothGattServerCallback,
        transport: Int,
        eattSupport: Boolean
    ): BluetoothGattServer = super.openGattServer(context, callback, transport, eattSupport).also { gattServers += it }
}

private val gattServers = mutableListOf<BluetoothGattServer>()
internal val openGattServers get() = gattServers.filterNot { shadowOf(it).isClosed }

internal fun idle() = shadowOf(Looper.getMainLooper()).idle()
internal fun idleFor(duration: Duration) = shadowOf(Looper.getMainLooper()).idleFor(duration)
