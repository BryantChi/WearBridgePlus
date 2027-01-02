package com.wearos.ancsbridge.ancs

import android.Manifest
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.model.ConnectionState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowBluetoothGatt
import java.time.Duration
import java.util.UUID

/**
 * 同一次連線可能收到不只一次 MTU（單次傳輸上限）回報。小米 Watch 5 的記錄中，68 次連線有 6 次收到兩次，
 * 都在訂閱之前。重新尋找服務期間，系統會丟掉送來的通知，所以找到 ANCS 後就不能再找。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, StepwiseGatt::class])
class MtuReportTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val iPhone: FakeIPhone
    private val service = Robolectric.buildService(AncsService::class.java)
    private val link get() = iPhone.link as StepwiseGatt
    private val isConnected get() = AncsService.sharedConnectionState.value is ConnectionState.Connected

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        iPhone = FakeIPhone(app)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun send(action: String, extras: Intent.() -> Unit = {}) {
        service.get().onStartCommand(Intent(action).apply(extras), 0, 0)
        idle()
    }

    /** 接通了，但 MTU、尋找服務與訂閱都等測試一步一步放行。 */
    private fun linkUpStepByStep() {
        service.create()
        send(AncsService.ACTION_START)
        link.isStepwise = true
        iPhone.accept()
    }

    private fun connect() {
        linkUpStepByStep()
        link.reportMtu()
        link.finishSearch()
        finishSubscribing()
    }

    /** iPhone 依序確認每一筆訂閱。 */
    private fun finishSubscribing() {
        while (link.finishSubscription()) idle()
        assertTrue("${AncsService.sharedConnectionState.value}", isConnected)
    }

    private fun assertSubscribedOnce() {
        assertEquals(listOf(AncsConstants.DATA_SOURCE_UUID, AncsConstants.NOTIFICATION_SOURCE_UUID), link.subscribed)
    }

    private fun assertMessagesArrive() {
        iPhone.notify(uid = 1)
        iPhone.answer(1, "jp.naver.line", "小明", "晚上吃什麼？")
        iPhone.answerAppName("jp.naver.line", "LINE")
        assertEquals(listOf("晚上吃什麼？"), app.messages.map { it.message })
    }

    // region 找到 ANCS 之後

    @Test
    fun `messages keep arriving when the MTU is reported again after subscribing`() {
        connect()
        link.reportMtu()
        assertMessagesArrive()
        assertEquals(1, link.searches)
        assertSubscribedOnce()
    }

    /** 第一次尋找剛完成，Data Source 已送出、還沒確認。 */
    @Test
    fun `a report while the Data Source is being subscribed does not start over`() {
        linkUpStepByStep()
        link.reportMtu()
        link.finishSearch()
        link.reportMtu()
        finishSubscribing()
        assertMessagesArrive()
        assertEquals(1, link.searches)
        assertSubscribedOnce()
    }

    @Test
    fun `a report while the Notification Source is being subscribed does not start over`() {
        linkUpStepByStep()
        link.reportMtu()
        link.finishSearch()
        assertTrue(link.finishSubscription())
        link.reportMtu()
        finishSubscribing()
        assertMessagesArrive()
        assertEquals(1, link.searches)
        assertSubscribedOnce()
    }

    // endregion

    // region 找到 ANCS 之前：照舊尋找

    /** 小米 Watch 5 的記錄就是這樣：要求尋找兩次，緊接著只看到一次完成。 */
    @Test
    fun `two reports before subscribing with one search result still subscribe once`() {
        linkUpStepByStep()
        link.reportMtu(495)
        link.reportMtu(512)
        assertEquals(2, link.searches)
        link.finishSearch()
        finishSubscribing()
        assertMessagesArrive()
        assertSubscribedOnce()
    }

    @Test
    fun `two reports before subscribing with two search results still subscribe once`() {
        linkUpStepByStep()
        link.reportMtu(495)
        link.reportMtu(512)
        link.finishSearch()
        link.finishSearch()
        finishSubscribing()
        assertMessagesArrive()
        assertSubscribedOnce()
    }

    /** 第二次尋找的結果不能取消第一次開始的訂閱時限，否則訂閱沒有回應時會永遠停在「正在連線」。 */
    @Test
    fun `a second search result does not end the time limit of the subscription`() {
        linkUpStepByStep()
        val first = link
        link.reportMtu(495)
        link.reportMtu(512)
        link.finishSearch()
        link.finishSearch()
        idleFor(Duration.ofSeconds(25))
        assertTrue("還在用沒有回應的連線", first.isClosed)
    }

    @Test
    fun `a second report that failed still subscribes once`() {
        linkUpStepByStep()
        link.reportMtu(495)
        link.reportMtu(498, status = 1)
        assertEquals(2, link.searches)
        link.finishSearch()
        finishSubscribing()
        assertMessagesArrive()
        assertSubscribedOnce()
    }

    @Test
    fun `a new connection searches and subscribes again`() {
        connect()
        link.reportMtu()
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(4))
        link.isStepwise = true
        iPhone.accept()
        link.reportMtu()
        assertEquals(1, link.searches)
        link.finishSearch()
        finishSubscribing()
        assertMessagesArrive()
        assertSubscribedOnce()
    }

    /** iPhone 重新開機後，解鎖才看得到 ANCS。 */
    @Test
    fun `an iPhone without ANCS is searched again and recovers once unlocked`() {
        connect()
        iPhone.offersAncs = false
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(4))
        link.isStepwise = true
        iPhone.accept()
        link.reportMtu()
        link.finishSearch()
        link.reportMtu()
        assertEquals(2, link.searches)
        link.finishSearch()
        assertTrue(!isConnected)

        iPhone.startOfferingAncs()
        assertEquals(3, link.searches)
        link.finishSearch()
        finishSubscribing()
        assertMessagesArrive()
        assertSubscribedOnce()
    }

    /** 配對前就看得到 ANCS：不能先訂閱，配對後要重新尋找。 */
    @Test
    fun `pairing first and subscribing afterwards is unchanged`() {
        iPhone.notPairedYet()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        send(AncsService.ACTION_CONNECT) { putExtra(AncsService.EXTRA_DEVICE_ADDRESS, iPhone.device.address) }
        link.isStepwise = true
        iPhone.accept()
        link.reportMtu()
        link.finishSearch()
        assertTrue(AncsService.sharedConnectionState.value is ConnectionState.Bonding)
        assertEquals(emptyList<UUID>(), link.subscribed)

        iPhone.acceptPairing()
        assertEquals(2, link.searches)
        link.finishSearch()
        finishSubscribing()
        assertMessagesArrive()
        assertSubscribedOnce()
    }

    // endregion
}

/**
 * 每一步的結果由測試決定何時送達。原本的 [ShadowBluetoothGatt] 會在要求的當下就完成，
 * 看不出「尋找服務途中」與「訂閱途中」發生的問題。
 */
@Implements(BluetoothGatt::class)
class StepwiseGatt : ShadowBluetoothGatt() {
    @RealObject
    private lateinit var real: BluetoothGatt

    var isStepwise = false

    /** 正在尋找服務。Android 14、15 一開始尋找就清空服務清單，這時送來的通知會被系統丟掉。 */
    var isSearching = false
        private set

    /** App 要求尋找服務的次數。 */
    var searches = 0
        private set

    private var results = 0

    /** App 要求訂閱的特徵值，依照先後。 */
    val subscribed = mutableListOf<UUID>()
    private val unconfirmed = ArrayDeque<BluetoothGattDescriptor>()

    fun reportMtu(mtu: Int = 512, status: Int = BluetoothGatt.GATT_SUCCESS) {
        gattCallback.onMtuChanged(real, mtu, status)
        idle()
    }

    fun finishSearch() {
        check(results < searches) { "App 沒有要求尋找服務" }
        results++
        isSearching = false
        super.discoverServices()
        idle()
    }

    /** @return 有沒有等待確認的訂閱 */
    fun finishSubscription(): Boolean {
        val descriptor = unconfirmed.removeFirstOrNull() ?: return false
        super.writeDescriptor(descriptor)
        return true
    }

    @Implementation
    public override fun requestMtu(mtu: Int): Boolean = isStepwise || super.requestMtu(mtu)

    @Implementation
    public override fun discoverServices(): Boolean {
        searches++
        if (!isStepwise) return super.discoverServices()
        isSearching = true
        return true
    }

    @Implementation
    public override fun getServices(): List<BluetoothGattService> = if (isSearching) emptyList() else super.getServices()

    @Implementation
    public override fun getService(uuid: UUID): BluetoothGattService? = if (isSearching) null else super.getService(uuid)

    @Implementation
    public override fun writeDescriptor(descriptor: BluetoothGattDescriptor): Boolean {
        if (!isStepwise) return super.writeDescriptor(descriptor)
        subscribed += descriptor.characteristic.uuid
        unconfirmed += descriptor
        return true
    }
}
