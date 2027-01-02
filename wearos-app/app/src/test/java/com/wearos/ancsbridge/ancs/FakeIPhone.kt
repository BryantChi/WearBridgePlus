package com.wearos.ancsbridge.ancs

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.Intent
import android.os.Looper
import com.wearos.ancsbridge.ams.musicService
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.ble.addressKind
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothGatt
import org.robolectric.shadows.ShadowBluetoothLeAdvertiser
import org.robolectric.shadows.ShadowBluetoothManager
import org.robolectric.shadows.ShadowBuild
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Locale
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

    /**
     * 配對完成後，系統配對清單裡的 BLE 位址。小米 Watch 5 實測，它仍是隨機位址（59 開頭），
     * 但清單把它標成公用位址；照著標示去連，永遠不會有回應。
     */
    val listed: BluetoothDevice = adapter.getRemoteDevice("59:11:22:33:CC:02")
    private val listedAsRandom = adapter.getRemoteLeDevice(listed.address, BluetoothDevice.ADDRESS_TYPE_RANDOM)

    /** iPhone 的固定位址：BLE 配對時順便產生的傳統藍牙配對。用它連不上 ANCS。 */
    val classic: BluetoothDevice = adapter.getRemoteDevice("00:11:22:33:CC:01")

    /**
     * 離開一陣子後回來時用的隨機位址，iPhone 約每 15 分鐘更換一次。
     * 手錶若沒有換算成固定位址，用它就查不到配對；陌生裝置連進來時看起來也一樣。
     */
    val returning: BluetoothDevice = adapter.getRemoteLeDevice("6C:11:22:33:CC:03", BluetoothDevice.ADDRESS_TYPE_RANDOM)

    /** 附近別人的手機。位址種類和 iPhone 一樣，只看位址分不出來。 */
    val stranger: BluetoothDevice = adapter.getRemoteDevice("4D:11:22:33:55:66")
    private val strangerAsRandom = adapter.getRemoteLeDevice(stranger.address, BluetoothDevice.ADDRESS_TYPE_RANDOM)

    var device: BluetoothDevice = paired
        private set

    /** 同一個位址，但系統沒有標明是隨機位址。 */
    private val unmarkedReturning = adapter.getRemoteDevice(returning.address)

    private var isXiaomi = false

    /** 重開藍牙後，系統用這個位址稱呼 iPhone；null 表示沒有換過。 */
    private var calledNow: BluetoothDevice? = null

    /**
     * 不會有結果的連線要求。小米 Watch 5 實測：同一支 iPhone 還連著時，用它的另一個位址去連，
     * 系統完全不回應，之後斷線了也一樣。
     */
    private val swallowed = mutableSetOf<BluetoothGatt>()

    /** 接得通，但接通後不會回應任何要求的位址。 */
    private val silent = mutableSetOf<String>()

    /** iPhone 重新開機、還沒解鎖前看不到 ANCS。 */
    var offersAncs = true
    var offersCompanion = false
    var offersMusic = false

    /** ANCS 服務少了必要的特徵值（characteristic）。 */
    var isAncsIncomplete = false

    private val source = characteristic(AncsConstants.NOTIFICATION_SOURCE_UUID)
    private val data = characteristic(AncsConstants.DATA_SOURCE_UUID)
    private val ancs = service(
        AncsConstants.ANCS_SERVICE_UUID, source, data, characteristic(AncsConstants.CONTROL_POINT_UUID)
    )
    private val withoutControlPoint = service(AncsConstants.ANCS_SERVICE_UUID, source, data)

    /** ANCS 服務只少了 Control Point。 */
    var lacksControlPoint = false
    private val offeredAncs get() = if (lacksControlPoint) withoutControlPoint else ancs
    private val quickReply = characteristic(AncsConstants.QUICK_REPLY_CHARACTERISTIC_UUID)
    private val callState = characteristic(AncsConstants.CALL_STATE_CHARACTERISTIC_UUID)
    private val companion = service(AncsConstants.COMPANION_SERVICE_UUID, quickReply, callState)
    private val music = musicService()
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
    val links: List<ShadowBluetoothGatt> get() = opened.map { shadowOf(it) }

    init {
        gattServers.clear()
        lastAdvertised = null
        advertiserAnswers = true
        unanswered = null
        listOf(
            paired, overLe, overClassic, listed, listedAsRandom, classic, returning, unmarkedReturning, stranger, strangerAsRandom
        ).forEach(::prepare)
        listOf(overLe, listed, listedAsRandom).forEach { shadowOf(it).setType(BluetoothDevice.DEVICE_TYPE_LE) }
        shadowOf(classic).setType(BluetoothDevice.DEVICE_TYPE_CLASSIC)
        shadowOf(paired).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setEnabled(true)
        shadowOf(adapter).setBondedDevices(setOf(paired))
    }

    private fun prepare(device: BluetoothDevice) {
        shadowOf(device).setName("iPhone")
        shadowOf(device).setCreatedBond(true)
        shadowOf(device).setGattConnectionInterceptor { gatt ->
            val isLinkedUnderOtherName = linkedIn != null && linkedIn?.address != device.address ||
                opened.any { shadowOf(it).isConnected && !shadowOf(it).isClosed && it.device.address != device.address }
            if (calledNow != null && isLinkedUnderOtherName) swallowed += gatt
            opened += gatt
            if (device.address !in silent) offerServices(shadowOf(gatt))
        }
    }

    /** 換成小米 Watch 5。 */
    fun onXiaomi() {
        isXiaomi = true
        ShadowBuild.setModel("Xiaomi Watch 5")
    }

    /** 在其他手錶上配對過，清單裡的位址開頭剛好和隨機位址一樣。 */
    fun listedOnOtherWatch() {
        device = listed
        shadowOf(listed).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(adapter).setBondedDevices(setOf(listed))
    }

    /** 在小米 Watch 5 上配對過。 */
    fun pairedOnXiaomi() {
        onXiaomi()
        device = listed
        shadowOf(paired).setBondState(BluetoothDevice.BOND_NONE)
        listOf(listed, listedAsRandom, classic).forEach { shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED) }
        shadowOf(adapter).setBondedDevices(linkedSetOf(listed, classic))
        PairedIPhone.remember(app, listed)
    }

    /**
     * 小米 Watch 5 實測：重開藍牙後，配對改掛在固定位址名下，而且沒有名稱。
     * 用配對時的位址查不到配對，但還是只有它連得到。
     */
    fun bluetoothRestartHidesTheAddress() {
        linkedIn = null // 藍牙一關，所有連線都斷了
        listOf(listed, listedAsRandom).forEach {
            shadowOf(it).setBondState(BluetoothDevice.BOND_NONE)
            shadowOf(it).setType(BluetoothDevice.DEVICE_TYPE_UNKNOWN)
            shadowOf(it).setCreatedBond(false) // 已經配對過，再要求配對會失敗
        }
        shadowOf(classic).setType(BluetoothDevice.DEVICE_TYPE_DUAL)
        shadowOf(classic).setName(null)
        shadowOf(adapter).setBondedDevices(setOf(classic))
    }

    /**
     * 小米 Watch 5 實測（2026-12-28）：手錶裡還留著舊的配對紀錄時，系統回報的配對位址是舊的那個。
     * 重開藍牙後，系統改用配對當時連線的位址稱呼 iPhone；舊的位址接得通，但之後的要求都沒有回應。
     */
    fun bluetoothRestartBringsBackTheLinkAddress() {
        bluetoothRestartHidesTheAddress()
        silent += listed.address
        listOf(overLe, overClassic).forEach {
            shadowOf(it).setBondState(BluetoothDevice.BOND_NONE)
            shadowOf(it).setCreatedBond(false)
        }
        calledNow = overLe
        device = overLe
    }

    /**
     * 小米 Watch 5 實測（2026-12-28）：重開藍牙後，系統改用一個 App 從沒見過的位址稱呼 iPhone。
     * - iPhone 用新的位址連進來
     * - 用記住的位址去連，接得通，但之後的要求都沒有回應；系統的接通廣播寫的是新的位址
     */
    fun bluetoothRestartGivesItANewAddress() {
        bluetoothRestartHidesTheAddress()
        listOf(overLe, overClassic, returning, unmarkedReturning).forEach {
            shadowOf(it).setBondState(BluetoothDevice.BOND_NONE)
            shadowOf(it).setCreatedBond(false) // 重新配對的話就會失敗
        }
        silent += device.address
        calledNow = returning
        device = returning
    }

    /**
     * 系統改用 [name] 稱呼 iPhone，而且 App 啟動前，iPhone 就已經連進手錶系統了。
     * App 收不到通知，只能自己去問系統（小米 Watch 5 實測，2026-12-29）。
     */
    fun isAlreadyLinkedToSystemAs(name: BluetoothDevice) {
        calledNow = name
        device = name
        linkedIn = name
        silent -= name.address
        isJoinedOnSystemBy(name)
    }

    /** 別人的裝置也連進了手錶系統。 */
    fun isJoinedOnSystemBy(visitor: BluetoothDevice) = shadowOf(app.getSystemService(BluetoothManager::class.java))
        .addDevice(BluetoothProfile.GATT, BluetoothProfile.STATE_CONNECTED, visitor)

    /** 1.0.6 在重開藍牙後會忘記 iPhone 的位址；系統的配對還在，但不一定有名稱。 */
    fun wasForgottenByOldVersion(name: String?) {
        PairedIPhone.forget(app)
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        shadowOf(classic).setName(name)
        silent += classic.address
    }

    /** 兩邊都同意了，系統也存下配對，但回報給 App 的是失敗。 */
    fun pairsAlthoughTheWatchSaysItFailed() {
        shadowOf(classic).setType(BluetoothDevice.DEVICE_TYPE_DUAL)
        shadowOf(adapter).setBondedDevices(setOf(classic))
        silent += classic.address
        calledNow = device
        refusePairing()
    }

    /** 不管用哪個位址，接通後都沒有回應。 */
    fun neverAnswers() {
        silent += listOf(paired, overLe, listed).map { it.address }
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
        shadowOf(adapter).setBondedDevices(adapter.bondedDevices + device)
        reportBond(device, BluetoothDevice.BOND_BONDED)
        idleFor(Duration.ofSeconds(1))
    }

    /** 真的被拒絕時，不會有另一個位址接著配對。App 要等一下才分得出來。 */
    fun refusePairing() {
        reportBond(device, BluetoothDevice.BOND_NONE)
        idleFor(Duration.ofSeconds(3))
    }

    /**
     * 小米 Watch 5 實測（1.0.2）：使用者同意後，系統結束隨機位址的配對，改對另一個位址繼續，
     * 同時多產生一份傳統藍牙配對。隨機位址收到的通知和「被拒絕」一模一樣。
     */
    fun movesToOtherAddress(announcedFirst: Boolean = false) {
        val end = { reportBond(device, BluetoothDevice.BOND_NONE) }
        shadowOf(device).setBondState(BluetoothDevice.BOND_NONE)
        if (!announcedFirst) end()
        startsPairingUnderOtherAddress()
        if (announcedFirst) end()
    }

    fun startsPairingUnderOtherAddress() = listOf(listed, classic).forEach {
        shadowOf(it).setBondState(BluetoothDevice.BOND_BONDING)
        reportBond(it, BluetoothDevice.BOND_BONDING, previous = BluetoothDevice.BOND_NONE)
    }

    /** 換到另一個位址後完成配對；傳統藍牙那一份先完成。 */
    fun finishesUnderOtherAddress() {
        listOf(classic, listed).forEach {
            shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED)
            shadowOf(adapter).setBondedDevices(adapter.bondedDevices + it)
            reportBond(it, BluetoothDevice.BOND_BONDED)
        }
        device = listed
        idleFor(Duration.ofSeconds(1))
    }

    fun failsUnderOtherAddress() = reportBond(listed, BluetoothDevice.BOND_NONE)

    /** 走完小米 Watch 5 的整個配對過程，直到重新連上。 */
    fun acceptPairingUnderOtherAddress() {
        movesToOtherAddress()
        idleFor(Duration.ofSeconds(3))
        finishesUnderOtherAddress()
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

    private val headphones: BluetoothDevice = adapter.getRemoteDevice("00:11:22:33:EA:12")

    /** 手錶還和耳機配對著；新的耳機除了傳統藍牙，也有 BLE 的配對。 */
    fun headphonesArePairedToo() {
        shadowOf(headphones).setType(BluetoothDevice.DEVICE_TYPE_DUAL)
        shadowOf(headphones).setBluetoothClass(
            ReflectionHelpers.callConstructor(
                BluetoothClass::class.java,
                ClassParameter.from(Int::class.javaPrimitiveType, BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES)
            )
        )
        shadowOf(adapter).setBondedDevices(adapter.bondedDevices + headphones)
    }

    /** iPhone 用新的隨機位址連進來。 */
    fun linkInUnderNewAddress() = linkIn(returning)

    /** 使用者在手錶的系統設定移除配對。 */
    fun removePairing() {
        val removed = adapter.bondedDevices.single { it != headphones }
        shadowOf(removed).setBondState(BluetoothDevice.BOND_NONE)
        shadowOf(adapter).setBondedDevices(adapter.bondedDevices - removed)
        reportBond(removed, BluetoothDevice.BOND_NONE, previous = BluetoothDevice.BOND_BONDED)
    }

    /** 從外面連進手錶、還沒斷線的裝置。 */
    private var linkedIn: BluetoothDevice? = null

    /** iPhone 主動連到手錶。系統只告訴 App 位址，沒有標明類型。 */
    fun linkIn(from: BluetoothDevice = device) {
        val visitor = adapter.getRemoteDevice(from.address)
        shadowOf(openGattServers.last()).notifyConnection(visitor)
        linkedIn = visitor
        reportLink(visitor)
        // 手錶放掉它時，系統會通知已經斷線
        val released = openGattServers.lastOrNull()?.let { shadowOf(it).isConnectionCancelled(visitor) } ?: true
        if (released) hangUp()
    }

    /** 連進手錶的那條連線斷了。 */
    fun hangUp() {
        val visitor = linkedIn ?: return
        linkedIn = null
        openGattServers.forEach { shadowOf(it).notifyDisconnection(visitor) }
        idle()
    }

    /** 系統的廣播：和某個裝置接通了。 */
    fun reportLink(device: BluetoothDevice) {
        app.sendBroadcast(
            Intent(BluetoothDevice.ACTION_ACL_CONNECTED)
                .putExtra(BluetoothDevice.EXTRA_DEVICE, device)
                .putExtra(BluetoothDevice.EXTRA_TRANSPORT, BluetoothDevice.TRANSPORT_LE)
        )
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

    /** 正在進行的廣播數量。 */
    val advertisements get() = shadowOf(adapter.bluetoothLeAdvertiser).advertisementRequestCount

    /** 最近一次廣播的主要封包。 */
    val advertised: AdvertiseData get() = checkNotNull(lastAdvertised)

    private fun offerServices(link: ShadowBluetoothGatt) {
        link.addDiscoverableService(unrelated)
        if (offersAncs) link.addDiscoverableService(if (isAncsIncomplete) service(AncsConstants.ANCS_SERVICE_UUID) else offeredAncs)
        if (offersCompanion) link.addDiscoverableService(companion)
        if (offersMusic) link.addDiscoverableService(music)
        listOf(source, data).forEach(link::allowCharacteristicNotification)
    }

    /**
     * 小米 Watch 5 實測：隨機位址標成公用位址時沒有回應；用固定位址接得通，但之後的要求沒有回應。
     * 其他手錶在沒有標成隨機位址時，會改用系統自己記錄的類型。
     */
    private val isReachable: Boolean
        get() = (gatt.device.address != classic.address || calledNow != null) &&
            (!isXiaomi || gatt.device.addressKind != 1 || gatt.device.addressType == BluetoothDevice.ADDRESS_TYPE_RANDOM)

    fun accept() {
        if (link.isConnected || !isReachable) return // 已經接通的連線不會再通知一次
        if (gatt in swallowed) return
        val name = calledNow ?: gatt.device
        val isNewLink = linkedIn?.address != name.address
        link.notifyConnection(gatt.device.address)
        if (isNewLink) reportLink(adapter.getRemoteDevice(name.address))
        idle()
    }

    fun dropLink() {
        link.notifyDisconnection(gatt.device.address)
        idle()
    }

    /** 小米 Watch 5 實測：接通後常常在幾毫秒內就斷線，還來不及讀取服務。 */
    fun dropsRightAway() {
        oldLinkStopsAnswering()
        accept()
        dropLink()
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

    /**
     * iPhone 的服務改變。Android 16 先清掉變動範圍內的通知登記，才告訴 App（bta_gattc_act.cc:1459）。
     * 服務重新加入後，iPhone 也不記得之前的訂閱。
     */
    fun changeServices(hasAncs: Boolean = true) {
        offersAncs = hasAncs
        listOf(ancs, withoutControlPoint).forEach(link::removeDiscoverableService)
        if (hasAncs) returnsAncsSilently()
        (link as ServiceGatt).forgetSubscriptions()
        link.gattCallback.onServiceChanged(gatt)
        idle()
    }

    /** 下次尋找服務時就看不到音樂控制。 */
    fun stopsOfferingMusic() {
        offersMusic = false
        link.removeDiscoverableService(music)
    }

    /** ANCS 又出現了，但手錶沒有收到通知。 */
    fun returnsAncsSilently() = link.addDiscoverableService(offeredAncs)

    fun notify(uid: Int, event: Int = AncsConstants.EVENT_ID_ADDED, category: Int = AncsConstants.CATEGORY_SOCIAL, flags: Int = 0) {
        change(source, event(uid, event, category, flags))
    }

    /** 送出後不等手錶處理，用來一次送很多則。 */
    fun push(uid: Int, category: Int, flags: Int) {
        if ((link as? ServiceGatt)?.isReceiving(source.uuid) == false) return
        link.gattCallback.onCharacteristicChanged(gatt, source, event(uid, AncsConstants.EVENT_ID_ADDED, category, flags))
    }

    private fun event(uid: Int, event: Int, category: Int, flags: Int) =
        byteArrayOf(event.toByte(), flags.toByte(), category.toByte(), 1, uid.toByte(), (uid shr 8).toByte(), 0, 0)

    /** 剛連上時，通知中心的所有通知一口氣送到，手錶來不及一則一則處理。 */
    fun notifyAllAtOnce(uids: IntRange, flags: Int) {
        uids.forEach {
            link.gattCallback.onCharacteristicChanged(
                gatt, source, event(it, AncsConstants.EVENT_ID_ADDED, AncsConstants.CATEGORY_SOCIAL, flags)
            )
        }
        idle()
    }

    fun remove(uid: Int, category: Int = AncsConstants.CATEGORY_SOCIAL) =
        notify(uid, AncsConstants.EVENT_ID_REMOVED, category)

    /** 回覆手錶讀取通知內容的請求。 */
    @Suppress("LongParameterList") // 對應 ANCS 的各個欄位
    fun answer(
        uid: Int, app: String, title: String, message: String, actions: List<String> = emptyList(), subtitle: String = "",
        time: Long? = null
    ) = change(
        data,
        byteArrayOf(AncsConstants.COMMAND_GET_NOTIFICATION_ATTRIBUTES.toByte(), uid.toByte(), (uid shr 8).toByte(), 0, 0) +
            attribute(AncsConstants.ATTR_APP_IDENTIFIER, app) + attribute(AncsConstants.ATTR_TITLE, title) +
            attribute(AncsConstants.ATTR_SUBTITLE, subtitle) + attribute(AncsConstants.ATTR_MESSAGE, message) +
            attribute(AncsConstants.ATTR_DATE, time?.let { SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).format(it) }.orEmpty()) +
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

    /** 手錶最近一次要求讀取的通知編號。 */
    val lastReadUid: Int?
        get() = link.latestWrittenBytes
            ?.takeIf { it.first().toInt() == AncsConstants.COMMAND_GET_NOTIFICATION_ATTRIBUTES }
            ?.let { (it[1].toInt() and 0xFF) or ((it[2].toInt() and 0xFF) shl 8) }

    val lastCommand: Int? get() = link.latestWrittenBytes?.firstOrNull()?.toInt()

    private fun change(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        if ((link as? StepwiseGatt)?.isSearching == true) return // 系統找不到特徵值，直接丟掉
        if ((link as? ServiceGatt)?.isReceiving(characteristic.uuid) == false) return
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

/** 記下廣播的內容；[advertiserAnswers] 為 false 時，要求廣播後沒有任何回覆。 */
@Implements(BluetoothLeAdvertiser::class)
class RecordingAdvertiser : ShadowBluetoothLeAdvertiser() {
    @RealObject
    private lateinit var real: BluetoothLeAdvertiser

    @Implementation
    fun startAdvertising(settings: AdvertiseSettings, data: AdvertiseData, scanResponse: AdvertiseData?, callback: AdvertiseCallback) {
        lastAdvertised = data
        if (!advertiserAnswers) {
            unanswered = callback
            return
        }
        Shadow.directlyOn<Unit, BluetoothLeAdvertiser>(
            real, BluetoothLeAdvertiser::class.java, "startAdvertising",
            ClassParameter.from(AdvertiseSettings::class.java, settings),
            ClassParameter.from(AdvertiseData::class.java, data),
            ClassParameter.from(AdvertiseData::class.java, scanResponse),
            ClassParameter.from(AdvertiseCallback::class.java, callback)
        )
    }
}

private var lastAdvertised: AdvertiseData? = null
internal var advertiserAnswers = true

/** 還沒回覆的廣播要求。 */
internal var unanswered: AdvertiseCallback? = null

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

/** 手錶上列出的訊息，依照顯示的先後。服務狀態、來電與系統產生的摘要不算。 */
internal val Application.messages: List<Notification>
    get() = getSystemService(NotificationManager::class.java).activeNotifications
        .filter { it.id >= 1000 && it.tag == null }.sortedBy { it.id }.map { it.notification }

internal val Notification.message get() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

internal fun idle() = shadowOf(Looper.getMainLooper()).idle()
internal fun idleFor(duration: Duration) = shadowOf(Looper.getMainLooper()).idleFor(duration)
