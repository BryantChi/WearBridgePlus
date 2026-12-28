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

    /** 配對完成後，系統配對清單裡的固定位址。 */
    val fixed: BluetoothDevice = adapter.getRemoteDevice("00:11:22:33:16:85")

    /** BLE 配對時順便產生的傳統藍牙配對，連不上 ANCS。 */
    val classic: BluetoothDevice = adapter.getRemoteDevice("00:11:22:33:F3:D6")

    /**
     * 離開一陣子後回來時用的隨機位址，iPhone 約每 15 分鐘更換一次。
     * 手錶若沒有換算成固定位址，用它就查不到配對；陌生裝置連進來時看起來也一樣。
     */
    val returning: BluetoothDevice = adapter.getRemoteLeDevice("6C:11:22:33:7E:01", BluetoothDevice.ADDRESS_TYPE_RANDOM)

    var device: BluetoothDevice = paired
        private set

    /** iPhone 重新開機、還沒解鎖前看不到 ANCS。 */
    var offersAncs = true
    var offersCompanion = false

    /** ANCS 服務少了必要的特徵值（characteristic）。 */
    var isAncsIncomplete = false

    private val source = characteristic(AncsConstants.NOTIFICATION_SOURCE_UUID)
    private val data = characteristic(AncsConstants.DATA_SOURCE_UUID)
    private val ancs = service(
        AncsConstants.ANCS_SERVICE_UUID, source, data, characteristic(AncsConstants.CONTROL_POINT_UUID)
    )
    private val quickReply = characteristic(AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID)
    private val callState = characteristic(AncsConstants.CALL_STATE_CHARACTERISTIC_UUID)
    private val companion = service(AncsConstants.COMPANION_SERVICE_UUID, quickReply, callState)
    private val unrelated = service(UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb"))

    /** 手錶開過的連線，依照先後順序。 */
    private val opened = mutableListOf<BluetoothGatt>()

    /** 手錶到目前為止嘗試連線的次數。 */
    val connectionAttempts get() = opened.size
    fun attemptsTo(target: BluetoothDevice) = opened.count { it.device.address == target.address }

    /** 手錶還沒關掉的連線。正常最多只有一個。 */
    val openLinks get() = opened.count { !shadowOf(it).isClosed }
    private val gatt: BluetoothGatt get() = opened.lastOrNull { !shadowOf(it).isClosed } ?: opened.last()
    val link: ShadowBluetoothGatt get() = shadowOf(gatt)

    init {
        gattServers.clear()
        listOf(paired, overLe, overClassic, fixed, classic, returning).forEach(::prepare)
        listOf(overLe, fixed).forEach { shadowOf(it).setType(BluetoothDevice.DEVICE_TYPE_LE) }
        shadowOf(classic).setType(BluetoothDevice.DEVICE_TYPE_CLASSIC)
        shadowOf(paired).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setEnabled(true)
        shadowOf(adapter).setBondedDevices(setOf(paired))
    }

    private fun prepare(device: BluetoothDevice) {
        shadowOf(device).setName("iPhone")
        shadowOf(device).setCreatedBond(true)
        shadowOf(device).setGattConnectionInterceptor { gatt ->
            opened += gatt
            offerServices(shadowOf(gatt))
        }
    }

    /**
     * 小米 Watch 5 實測，iPhone 的 BLE 固定位址和傳統藍牙位址不同，可見是隨機產生的那一種
     * （最高兩個位元 11），但配對清單沒有標明。
     */
    fun pairedUnderRandomFixedAddress(): BluetoothDevice {
        val asRandom = adapter.getRemoteLeDevice("D4:11:22:33:16:85", BluetoothDevice.ADDRESS_TYPE_RANDOM)
        val asListed = adapter.getRemoteDevice(asRandom.address)
        listOf(asListed, asRandom).forEach {
            prepare(it)
            shadowOf(it).setType(BluetoothDevice.DEVICE_TYPE_LE)
            shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED)
        }
        shadowOf(adapter).setBondedDevices(setOf(asListed))
        device = asListed
        return asListed
    }

    /** 手錶依序用哪一種位址類型去連。 */
    val addressTypesTried get() = opened.map { it.device.addressType }

    /** 除了 BLE 的配對，還有一份傳統藍牙的配對。 */
    fun alsoPairedOverClassic() {
        shadowOf(classic).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(classic, paired))
    }

    /** 重新配對。 */
    fun pairAgain() {
        shadowOf(paired).setBondState(BluetoothDevice.BOND_BONDED)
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
     * 使用者同意配對，系統沿用連線時的位址。
     *
     * 小米 Watch 5 實測：App 沒有標明是隨機位址時，連線照樣成功，但配對會走傳統藍牙。
     * 傳統藍牙找不到這個位址，使用者根本看不到配對要求，5 秒後失敗。
     */
    fun acceptPairing() {
        if (gatt.device.addressType != BluetoothDevice.ADDRESS_TYPE_RANDOM) return refusePairing()
        shadowOf(device).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(device))
        reportBond(device, BluetoothDevice.BOND_BONDED)
        idleFor(Duration.ofSeconds(1))
    }

    /** 真的被拒絕時，不會有另一個位址接著配對。App 要等一下才分得出來。 */
    fun refusePairing() {
        reportBond(device, BluetoothDevice.BOND_NONE)
        idleFor(Duration.ofSeconds(3))
    }

    /**
     * 小米 Watch 5 實測（1.0.2）：使用者同意後，系統結束隨機位址的配對，改對固定位址繼續，
     * 同時多產生一份傳統藍牙配對。隨機位址收到的通知和「被拒絕」一模一樣。
     */
    fun movesToFixedAddress(announcedFirst: Boolean = false) {
        val end = { reportBond(device, BluetoothDevice.BOND_NONE) }
        shadowOf(device).setBondState(BluetoothDevice.BOND_NONE)
        if (!announcedFirst) end()
        startsPairingUnderFixedAddress()
        if (announcedFirst) end()
    }

    fun startsPairingUnderFixedAddress() = listOf(fixed, classic).forEach {
        shadowOf(it).setBondState(BluetoothDevice.BOND_BONDING)
        reportBond(it, BluetoothDevice.BOND_BONDING, previous = BluetoothDevice.BOND_NONE)
    }

    /** 換到固定位址後完成配對；傳統藍牙那一份先完成。 */
    fun finishesUnderFixedAddress() {
        listOf(classic, fixed).forEach {
            shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED)
            shadowOf(adapter).setBondedDevices(adapter.bondedDevices + it)
            reportBond(it, BluetoothDevice.BOND_BONDED)
        }
        device = fixed
        idleFor(Duration.ofSeconds(1))
    }

    fun failsUnderFixedAddress() = reportBond(fixed, BluetoothDevice.BOND_NONE)

    /** 走完小米 Watch 5 的整個配對過程，直到重新連上。 */
    fun acceptPairingUnderFixedAddress() {
        movesToFixedAddress()
        idleFor(Duration.ofSeconds(3))
        finishesUnderFixedAddress()
        accept()
    }

    /** 其他裝置（例如耳機）和手錶配對。 */
    fun anotherDevicePairs() {
        val other = adapter.getRemoteDevice("00:11:22:33:EE:FF")
        shadowOf(other).setType(BluetoothDevice.DEVICE_TYPE_LE)
        reportBond(other, BluetoothDevice.BOND_BONDING, previous = BluetoothDevice.BOND_NONE)
        shadowOf(adapter).setBondedDevices(adapter.bondedDevices + other)
        reportBond(other, BluetoothDevice.BOND_BONDED)
        idleFor(Duration.ofSeconds(1))
    }

    /** iPhone 用新的隨機位址連進來。 */
    fun linkInUnderNewAddress() = linkIn(returning)

    /** 使用者在手錶的系統設定移除配對。 */
    fun removePairing() {
        val removed = adapter.bondedDevices.single()
        shadowOf(removed).setBondState(BluetoothDevice.BOND_NONE)
        shadowOf(adapter).setBondedDevices(emptySet())
        reportBond(removed, BluetoothDevice.BOND_NONE, previous = BluetoothDevice.BOND_BONDED)
    }

    /** iPhone 主動連到手錶。系統只告訴 App 位址，沒有標明類型。 */
    fun linkIn(from: BluetoothDevice = device) {
        shadowOf(openGattServers.last()).notifyConnection(adapter.getRemoteDevice(from.address))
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
        if (offersAncs) link.addDiscoverableService(if (isAncsIncomplete) service(AncsConstants.ANCS_SERVICE_UUID) else ancs)
        if (offersCompanion) link.addDiscoverableService(companion)
        listOf(source, data).forEach(link::allowCharacteristicNotification)
    }

    fun accept() {
        if (link.isConnected) return // 已經接通的連線不會再通知一次
        link.notifyConnection(gatt.device.address)
        idle()
    }

    fun dropLink() {
        link.notifyDisconnection(gatt.device.address)
        idle()
    }

    /** 配對換位址後，原本的連線不再回應。 */
    fun oldLinkStopsAnswering() = listOf(unrelated, ancs).forEach(link::removeDiscoverableService)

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
