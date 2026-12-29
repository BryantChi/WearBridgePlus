package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.notification.AppRule
import com.wearos.ancsbridge.viewmodel.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast
import java.time.Duration

private const val LINE = "jp.naver.line"
private const val WHATSAPP = "net.whatsapp.WhatsApp"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class])
class AncsServiceTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val iPhone: FakeIPhone
    private val service = Robolectric.buildService(AncsService::class.java)

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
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

    private fun start() {
        service.create()
        send(AncsService.ACTION_START)
        iPhone.accept()
    }

    private fun connect() {
        start()
        assertTrue("connected", AncsService.sharedConnectionState.value is ConnectionState.Connected)
    }

    private val notifications get() = shadowOf(app.getSystemService(NotificationManager::class.java))
    /** 手錶上列出的第幾則訊息。 */
    private fun shown(nth: Int): Notification? = app.messages.getOrNull(nth - 1)
    private val ringing: Notification? get() = notifications.getNotification(AncsService.NOTIFICATION_ID_CALL)
    private val Notification.text get() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    @Test
    fun `a message is read and shown with the name of its app`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals("晚上吃什麼？", shown(1)?.text)
        assertEquals("LINE", shown(1)?.extras?.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }

    /** 這種配對連不上 BLE，而且不會逾時：去連就會永遠停在「正在連線」，也看不到配對按鈕。 */
    @Test
    fun `an iPhone paired over classic Bluetooth only counts as not paired`() {
        iPhone.pairedOverClassicOnly()
        service.create()
        send(AncsService.ACTION_START)
        assertEquals(0, iPhone.connectionAttempts)
        assertEquals(ConnectionState.Idle, AncsService.sharedConnectionState.value)
        assertNull(PairedIPhone.find(app))
    }

    // region 不裝 App 直接配對

    private val state get() = AncsService.sharedConnectionState.value
    private val pairingFailed get() = ConnectionState.Error(app.getString(R.string.error_pairing_failed))

    /** 使用者在 iPhone 點選手錶，iPhone 連入，配對畫面把它交給服務。 */
    private fun linkInWithoutApp(prepare: () -> Unit = {}) {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_ADVERTISE)
        iPhone.notPairedYet()
        prepare()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        send(AncsService.ACTION_CONNECT) { putExtra(AncsService.EXTRA_DEVICE_ADDRESS, iPhone.device.address) }
        iPhone.accept()
    }

    /**
     * 小米 Watch 5 實測：未配對時就訂閱，藍牙堆疊只回覆失敗，不會自動開始配對。
     * 所以看得到 ANCS 也要先配對。
     */
    @Test
    fun `an iPhone that shows its notifications before pairing is paired first`() {
        linkInWithoutApp()
        assertTrue("$state", state is ConnectionState.Bonding)
        iPhone.acceptPairing()
        assertTrue("$state", state is ConnectionState.Connected)
    }

    @Test
    fun `pairing already started by the iPhone is waited for`() {
        linkInWithoutApp { iPhone.startsPairingItself() }
        assertTrue("$state", state is ConnectionState.Bonding)
    }

    @Test
    fun `a refused pairing says so`() {
        linkInWithoutApp()
        iPhone.refusePairing()
        assertEquals(pairingFailed, state)
    }

    /** 藍牙堆疊沒有回報結果時，不能永遠停在「請同意配對」。 */
    @Test
    fun `a pairing without any answer is given up`() {
        linkInWithoutApp()
        idleFor(Duration.ofMinutes(2))
        assertEquals(pairingFailed, state)
    }

    /** 「iPhone 已連線，請同意配對」只在等待時有意義；留到失敗後會讓人以為還在進行。 */
    @Test
    fun `the pairing hint is cleared once the connection starts`() {
        val viewModel = MainViewModel(app)
        viewModel.showPairWithoutAppPermissionDenied()
        assertNotEquals("", viewModel.scanStatus.value)
        linkInWithoutApp()
        assertEquals("", viewModel.scanStatus.value)
    }

    /** 背景廣播只接受已配對的 iPhone。還沒配對就廣播，會搶走 iPhone 重試的連線再忽略它。 */
    @Test
    fun `the background does not advertise before the first pairing`() {
        linkInWithoutApp()
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(1))
        assertEquals(0, iPhone.advertisements)
    }

    @Test
    fun `the background advertises for a paired iPhone that went away`() {
        linkInWithoutApp()
        iPhone.acceptPairing()
        assertEquals(0, iPhone.advertisements)
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(1))
        assertEquals(1, iPhone.advertisements)
    }

    /** 配對後系統改用另一個位址：重新開機後還是要等得到 iPhone。 */
    @Test
    fun `a paired iPhone is waited for after a restart even under another address`() {
        linkInWithoutApp()
        iPhone.acceptPairingUnderOtherAddress()
        service.destroy()
        idle()

        val restarted = Robolectric.buildService(AncsService::class.java).create()
        restarted.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        assertEquals(1, iPhone.advertisements)
        restarted.destroy()
    }

    private val adapter get() = app.getSystemService(BluetoothManager::class.java).adapter
    private val savedAddress get() = app.getSharedPreferences("wearbridge", 0).getString("paired_iphone_address", null)

    /** 連線時的隨機位址過一陣子就會換掉。記住它的話，重新開機後就再也找不到這支 iPhone。 */
    @Test
    fun `the paired iPhone is remembered under the address the watch lists it with`() {
        linkInWithoutApp()
        iPhone.acceptPairingUnderOtherAddress()
        assertEquals(iPhone.listed.address, savedAddress)
    }

    @Test
    fun `reconnecting uses the address the watch lists the iPhone with`() {
        linkInWithoutApp()
        iPhone.acceptPairingUnderOtherAddress()
        ReconnectMode.set(app, ReconnectMode.AUTO_CONNECT)
        val attempts = iPhone.connectionAttempts
        send(AncsService.ACTION_START)
        assertEquals("the working link was replaced", attempts, iPhone.connectionAttempts)
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(4))
        assertEquals(attempts + 1, iPhone.connectionAttempts)
    }

    /** 留著舊位址的話，App 會以為還有配對，在背景廣播並搶走 iPhone 重新配對的連線。 */
    @Test
    fun `removing the pairing on the watch forgets the iPhone`() {
        linkInWithoutApp()
        iPhone.acceptPairing()
        assertTrue(PairedIPhone.isKnown(app))
        iPhone.removePairing()
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(1))
        assertNull(savedAddress)
        assertEquals(ConnectionState.Idle, state)
        assertEquals(0, iPhone.advertisements)
    }

    /** App 沒有執行時移除配對，收不到通知；1.0.1 以前留下的舊位址也是這種情況。 */
    @Test
    fun `an iPhone that is no longer paired is forgotten at the next start`() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_ADVERTISE)
        iPhone.notPairedYet()
        app.getSharedPreferences("wearbridge", 0).edit().putString("paired_iphone_address", iPhone.device.address).commit()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        send(AncsService.ACTION_START)
        assertNull(savedAddress)
        assertEquals(0, iPhone.advertisements)
    }

    /** 藍牙關閉時系統回報的配對清單是空的，不代表配對被移除了。 */
    @Test
    fun `the iPhone is not forgotten while Bluetooth is off`() {
        connect()
        shadowOf(adapter).setEnabled(false)
        shadowOf(adapter).setBondedDevices(emptySet())
        send(AncsService.ACTION_START)
        assertEquals(iPhone.paired.address, savedAddress)
        assertTrue(PairedIPhone.isKnown(app))
    }

    // endregion

    // region 配對途中，系統換到另一個位址（小米 Watch 5 實測）

    /** 隨機位址收到「配對結束」，但配對其實在另一個位址上繼續。1.0.2 把它當成被拒絕而斷線。 */
    @Test
    fun `a pairing that moves to another address is followed to the end`() {
        linkInWithoutApp()
        iPhone.movesToOtherAddress()
        idleFor(Duration.ofSeconds(3))
        assertTrue("$state", state is ConnectionState.Bonding)

        iPhone.finishesUnderOtherAddress()
        assertEquals("saved without waiting for the first session", iPhone.listed.address, savedAddress)
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connected)
        assertEquals("ANCS is not available there", 0, shadowOf(iPhone.classic).bluetoothGatts.size)
    }

    @Test
    fun `the new address may be announced before the old one ends`() {
        linkInWithoutApp()
        iPhone.movesToOtherAddress(announcedFirst = true)
        idleFor(Duration.ofSeconds(5))
        iPhone.finishesUnderOtherAddress()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connected)
    }

    /** 兩份配對都沒有標明類型時，先完成的可能是傳統藍牙那一份，不能停在它上面。 */
    @Test
    fun `the BLE pairing wins even when the classic one is not labelled`() {
        linkInWithoutApp()
        shadowOf(iPhone.classic).setType(BluetoothDevice.DEVICE_TYPE_UNKNOWN)
        iPhone.acceptPairingUnderOtherAddress()
        assertTrue("$state", state is ConnectionState.Connected)
        assertEquals(iPhone.listed.address, savedAddress)
        assertEquals(0, shadowOf(iPhone.classic).bluetoothGatts.size)
    }

    /** iPhone 先開始配對時，手錶可能還沒讀到服務。這時再要求配對，會打斷正在進行的那一次。 */
    @Test
    fun `a pairing that already moved is not requested again`() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_ADVERTISE)
        iPhone.notPairedYet()
        iPhone.startsPairingItself()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        send(AncsService.ACTION_CONNECT) { putExtra(AncsService.EXTRA_DEVICE_ADDRESS, iPhone.device.address) }
        iPhone.movesToOtherAddress()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Bonding)
        iPhone.finishesUnderOtherAddress()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connected)
    }

    @Test
    fun `a moved pairing that never finishes is given up`() {
        linkInWithoutApp()
        iPhone.movesToOtherAddress()
        idleFor(Duration.ofSeconds(15))
        assertEquals(pairingFailed, state)
    }

    @Test
    fun `a moved pairing that fails says so right away`() {
        linkInWithoutApp()
        iPhone.movesToOtherAddress()
        iPhone.failsUnderOtherAddress()
        assertEquals(pairingFailed, state)
    }

    /** 換位址時連線也可能中斷。配對結果仍然有效，iPhone 會自己連回來。 */
    @Test
    fun `a link lost while the pairing moves does not lose the pairing`() {
        linkInWithoutApp()
        iPhone.movesToOtherAddress()
        iPhone.dropLink()
        assertTrue("$state", state is ConnectionState.Bonding)
        iPhone.finishesUnderOtherAddress()
        assertEquals(iPhone.listed.address, savedAddress)
        assertEquals(1, iPhone.advertisements)
        iPhone.linkIn()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connected)
    }

    /** 原位址不一定會收到「結束」。換位址後又斷線的話，就沒有別的通知可以等，不能一直停在配對中。 */
    @Test
    fun `a pairing that moved and lost its link is given up soon`() {
        linkInWithoutApp()
        iPhone.startsPairingUnderOtherAddress()
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(12))
        assertEquals(pairingFailed, state)
    }

    /** 1.0.2 實測，配對換位址後沿用原本的連線就訂閱得到。另外開新連線反而多一個會失敗的步驟。 */
    @Test
    fun `a pairing that moved goes on over the same connection`() {
        linkInWithoutApp()
        iPhone.movesToOtherAddress()
        iPhone.finishesUnderOtherAddress()
        assertTrue("$state", state is ConnectionState.Connected)
        assertEquals(1, iPhone.connectionAttempts)
        idleFor(Duration.ofMinutes(1))
        assertEquals("the working link was replaced", 1, iPhone.connectionAttempts)
    }

    /** 系統在最後一個使用者離開時切斷連線，會打斷剛完成的配對。 */
    @Test
    fun `the old connection is kept until the new one is requested`() {
        linkInWithoutApp()
        val old = iPhone.link
        var closedTooEarly: Boolean? = null
        iPhone.oldLinkStopsAnswering()
        shadowOf(iPhone.listed).setGattConnectionInterceptor { closedTooEarly = old.isClosed }
        iPhone.movesToOtherAddress()
        iPhone.finishesUnderOtherAddress()
        idleFor(Duration.ofSeconds(21))
        assertEquals(false, closedTooEarly)
        assertTrue("the old one is let go afterwards", old.isClosed)
    }

    /** 新舊位址都連不上時，要放掉舊連線、改等 iPhone 自己連回來，不能停在「正在配對」。 */
    @Test
    fun `an iPhone that cannot be reached under the new address is waited for`() {
        linkInWithoutApp()
        iPhone.oldLinkStopsAnswering()
        iPhone.movesToOtherAddress()
        iPhone.finishesUnderOtherAddress()
        assertEquals(0, iPhone.advertisements)
        idleFor(Duration.ofSeconds(32))
        assertEquals(1, iPhone.advertisements)
        iPhone.linkIn()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connected)
    }

    /** 第二次連線又跳出配對要求：已經配對過的位址，App 不能再要求配對。 */
    @Test
    fun `an iPhone that comes back is not paired again`() {
        linkInWithoutApp()
        iPhone.acceptPairingUnderOtherAddress()
        shadowOf(iPhone.listed).setCreatedBond(false) // 再要求配對的話會被拒絕，並顯示配對失敗
        iPhone.dropLink()
        iPhone.linkIn()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connected)
    }

    /** 配對時就記住位址了，但從來沒收過通知：不能當成「只是還沒解鎖」而一直等。 */
    @Test
    fun `a newly paired iPhone without notifications says so`() {
        linkInWithoutApp { iPhone.offersAncs = false }
        iPhone.acceptPairingUnderOtherAddress()
        repeat(20) {
            idleFor(Duration.ofSeconds(1))
            if (!iPhone.link.isConnected && !iPhone.link.isClosed) iPhone.accept()
        }
        assertEquals(ConnectionState.Error(app.getString(R.string.error_not_an_iphone)), state)
    }

    /** 等 iPhone 回到範圍內可能要很久，這段時間使用者可能會配對耳機。 */
    @Test
    fun `another device paired while waiting for the iPhone is left alone`() {
        connect()
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(4))
        assertTrue("$state", state is ConnectionState.Connecting)
        iPhone.anotherDevicePairs()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connected)
        assertEquals(iPhone.paired.address, savedAddress)
    }

    // endregion

    // region 手錶藍牙沒有回應

    private val bluetoothStuck get() = ConnectionState.Error(app.getString(R.string.error_bluetooth_stuck))

    /** 小米 Watch 5 的連線編號用完後，App 收不到任何回覆，只有重開藍牙才會恢復。 */
    @Test
    fun `a connection without any answer asks to restart Bluetooth`() {
        val screen = screenWithoutPairing()
        screen.pairWithoutApp()
        idle()
        iPhone.linkIn()
        shadowOf(app).nextStartedService.let { service.get().onStartCommand(it, 0, 0) }
        idleFor(Duration.ofSeconds(30))
        assertTrue("$state", state is ConnectionState.Connecting)
        idleFor(Duration.ofSeconds(15))
        assertEquals(bluetoothStuck, state)
        assertEquals("the next try starts clean", 0, openGattServers.size)
    }

    /** 自動重連會等到 iPhone 回到範圍內，等再久都不代表藍牙壞了。 */
    @Test
    fun `waiting for an iPhone out of range is not a Bluetooth problem`() {
        connect()
        iPhone.dropLink()
        repeat(600) {
            idleFor(Duration.ofSeconds(1))
            assertFalse("$state", state is ConnectionState.Error)
        }
    }

    @Test
    fun `a connection that succeeded is not interrupted later`() {
        linkInWithoutApp()
        iPhone.acceptPairing()
        idleFor(Duration.ofMinutes(2))
        assertTrue("$state", state is ConnectionState.Connected)
    }

    /** 系統已經回覆連不上，就不是藍牙沒有回應。 */
    @Test
    fun `an iPhone that cannot be reached is not a Bluetooth problem`() {
        val screen = screenWithoutPairing()
        screen.pairWithoutApp()
        idle()
        iPhone.linkIn()
        shadowOf(app).nextStartedService.let { service.get().onStartCommand(it, 0, 0) }
        idle()
        iPhone.cannotBeReached()
        idleFor(Duration.ofMinutes(1))
        assertEquals(ConnectionState.Disconnected(), state)
    }

    // endregion

    // region 記錄

    /** 配對時同一支 iPhone 會出現三個位址，記錄要分得出是哪一個，但不能留下完整位址。 */
    @Test
    fun `the log tells the addresses apart without revealing them`() {
        linkInWithoutApp()
        iPhone.acceptPairingUnderOtherAddress()
        val log = ShadowLog.getLogs().filter { it.tag == "BondStateReceiver" }.map { it.msg }
        assertEquals(
            listOf(
                "…AA:BB LE: BONDING -> NONE",
                "…CC:02 LE: NONE -> BONDING",
                "…CC:01 BR/EDR: NONE -> BONDING",
                "…CC:01 BR/EDR: BONDING -> BONDED",
                "…CC:02 LE: BONDING -> BONDED"
            ),
            log
        )
        val everything = ShadowLog.getLogs().joinToString("\n") { it.msg.orEmpty() }
        listOf(iPhone.listed, iPhone.classic).forEach { assertFalse(it.address in everything) }
        assertFalse("5A:11:22" in everything)
    }

    // endregion

    // region GattServer：同一時間只能有一個，否則 iPhone 會留在舊的連線上

    /** 從配對畫面開始走完整個流程。 */
    private fun pairFromScreen(viewModel: MainViewModel) {
        viewModel.pairWithoutApp()
        idle()
        iPhone.linkIn()
        shadowOf(app).nextStartedService.let { service.get().onStartCommand(it, 0, 0) }
        idle()
        iPhone.accept()
    }

    private fun screenWithoutPairing(): MainViewModel {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_ADVERTISE)
        iPhone.notPairedYet()
        service.create()
        idle()
        return MainViewModel(app)
    }

    @Test
    fun `a failed pairing closes its GattServer so that the next try starts clean`() {
        val screen = screenWithoutPairing()
        pairFromScreen(screen)
        assertEquals("the link must survive until the watch is connected", 1, openGattServers.size)
        iPhone.refusePairing()
        assertEquals(pairingFailed, state)
        assertEquals(0, openGattServers.size)

        pairFromScreen(screen)
        assertEquals(1, openGattServers.size)
        iPhone.acceptPairing()
        assertTrue("$state", state is ConnectionState.Connected)
    }

    @Test
    fun `leaving the pairing screen without an iPhone closes the GattServer`() {
        val screen = screenWithoutPairing()
        screen.pairWithoutApp()
        idle()
        assertEquals(1, openGattServers.size)
        screen.stopScan()
        idle()
        assertEquals(0, openGattServers.size)
    }

    /** 背景廣播會忽略沒配對過的 iPhone。它和配對畫面同時開著時，新的 iPhone 可能被背景那邊接走。 */
    @Test
    fun `the pairing screen pauses waiting for the other iPhone`() {
        linkInWithoutApp()
        iPhone.acceptPairing()
        iPhone.dropLink()
        idle()
        assertEquals(1, openGattServers.size)

        val screen = MainViewModel(app)
        screen.pairWithoutApp()
        idle()
        assertEquals(1, openGattServers.size)
        assertEquals(1, iPhone.advertisements)

        screen.stopScan()
        idle()
        assertEquals("waits for the paired iPhone again", 1, iPhone.advertisements)
        assertEquals(1, openGattServers.size)
    }

    // endregion

    // region 連線

    @Test
    fun `opening the app while connected does not start advertising`() {
        linkInWithoutApp()
        iPhone.acceptPairing()
        send(AncsService.ACTION_START)
        assertEquals(0, iPhone.advertisements)
    }

    // endregion

    // region 處理途中就失效的通知

    @Test
    fun `a message cleared on the iPhone while its text is being read is not shown`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.remove(uid = 1)
        iPhone.answer(1, LINE, "小明", "已收回")
        iPhone.answerAppName(LINE, "LINE")
        assertNull(shown(1))
    }

    @Test
    fun `a message cleared while the app name is being read is not shown`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "已收回")
        assertEquals("waiting for the app name", AncsConstants.COMMAND_GET_APP_ATTRIBUTES, iPhone.lastCommand)
        iPhone.remove(uid = 1)
        iPhone.answerAppName(LINE, "LINE")
        assertNull(shown(1))
    }

    /** 斷線後的編號已失效：按鈕不能用，iPhone 上清除時手錶也不會知道。 */
    @Test
    fun `a message still being read when the link drops is not shown`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "嗨")
        iPhone.dropLink()
        assertNull(shown(1))
    }

    @Test
    fun `the next message is still shown after one is cleared halfway`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.notify(uid = 2)
        iPhone.remove(uid = 1)
        iPhone.answer(1, LINE, "小明", "已收回")
        iPhone.answer(2, LINE, "小華", "嗨")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals(listOf("嗨"), app.messages.map { it.text })
    }

    @Test
    fun `a call that ended while the caller was being read does not ring again`() {
        connect()
        iPhone.notify(uid = 1, category = AncsConstants.CATEGORY_INCOMING_CALL)
        assertNotNull("rings before the caller is known", ringing)
        iPhone.remove(uid = 1, category = AncsConstants.CATEGORY_INCOMING_CALL)
        iPhone.answer(1, "com.apple.mobilephone", "小明", "")
        assertNull(ringing)
    }

    /** iPhone 上的 App 可能比 ANCS 更早回報通話結束。 */
    @Test
    fun `a call reported as ended by the iPhone app does not ring again`() {
        connect()
        iPhone.notify(uid = 1, category = AncsConstants.CATEGORY_INCOMING_CALL)
        iPhone.reportCall(AncsConstants.CALL_STATE_ENDED)
        assertNull(ringing)
        iPhone.answer(1, "com.apple.mobilephone", "小明", "")
        assertNull(ringing)
    }

    /** 進行中的通話通知不能滑掉；結束後才貼上去，就會一直留在錶面。 */
    @Test
    fun `a call in progress that already ended leaves nothing behind`() {
        connect()
        iPhone.notify(uid = 1, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        iPhone.answer(1, "com.apple.mobilephone", "小明", "")
        iPhone.remove(uid = 1, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        iPhone.answerAppName("com.apple.mobilephone", "電話")
        assertNull(shown(1))
    }

    // endregion

    // region App 規則與來電

    private fun whatsAppCall(uid: Int) {
        iPhone.notify(uid, flags = AncsConstants.EVENT_FLAG_POSITIVE_ACTION)
        iPhone.answer(uid, WHATSAPP, "小明", "Incoming voice call", actions = listOf("Answer"))
        iPhone.answerAppName(WHATSAPP, "WhatsApp")
    }

    @Test
    fun `a call from an app rings`() {
        connect()
        whatsAppCall(uid = 1)
        assertNotNull(ringing)
    }

    @Test
    fun `a call from an app set to Quiet is listed instead of ringing`() {
        app.notificationSettings.setRule(WHATSAPP, AppRule.QUIET)
        connect()
        whatsAppCall(uid = 1)
        assertNull(ringing)
        assertEquals(AncsApplication.CHANNEL_QUIET, shown(1)?.channelId)
    }

    // endregion

    // region 看不到 ANCS

    @Test
    fun `an iPhone that hides its notifications is not reconnected every two seconds`() {
        connect() // 記住這支 iPhone
        iPhone.offersAncs = false
        iPhone.dropLink()

        val before = iPhone.connectionAttempts
        repeat(600) {
            idleFor(Duration.ofSeconds(1))
            if (!iPhone.link.isConnected && !iPhone.link.isClosed) iPhone.accept()
        }
        val attempts = iPhone.connectionAttempts - before
        assertTrue("$attempts attempts in ten minutes", attempts in 3..25)
    }

    /** iPhone 重新開機後要解鎖才看得到 ANCS，可能是好幾個小時之後。 */
    @Test
    fun `notifications return as soon as the iPhone offers them again`() {
        connect()
        iPhone.offersAncs = false
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(4))
        iPhone.accept()
        assertTrue(AncsService.sharedConnectionState.value !is ConnectionState.Connected)

        iPhone.startOfferingAncs()
        assertTrue(AncsService.sharedConnectionState.value is ConnectionState.Connected)
    }

    @Test
    fun `a device that never had notifications is given up with an explanation`() {
        iPhone.offersAncs = false
        start()
        repeat(120) {
            idleFor(Duration.ofSeconds(1))
            if (!iPhone.link.isConnected && !iPhone.link.isClosed) iPhone.accept()
        }
        assertEquals(3, iPhone.connectionAttempts)
        assertEquals(
            ConnectionState.Error(app.getString(R.string.error_not_an_iphone)), AncsService.sharedConnectionState.value
        )
    }

    // endregion

    // region 快速回覆

    private fun reply() = send(AncsService.ACTION_SEND_QUICK_REPLY) {
        putExtra(AncsService.EXTRA_QUICK_REPLY_TEXT, "等等回電")
        putExtra("caller_name", "小明")
    }

    @Test
    fun `a quick reply waits for the Bluetooth link to be free`() {
        iPhone.offersCompanion = true
        connect()
        iPhone.link.setWriteCharacteristicResult(1)
        reply()
        iPhone.link.setWriteCharacteristicResult(0)
        idleFor(Duration.ofMillis(300)) // 再久就會輪到訂閱通話狀態，最後寫入的就不是回覆了
        assertEquals("小明|等等回電", iPhone.link.latestWrittenBytes?.decodeToString())
        assertNull(ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `a quick reply that cannot be sent says so`() {
        connect() // iPhone 上沒有開 WearBridge App
        reply()
        idleFor(Duration.ofSeconds(2))
        assertEquals(app.getString(R.string.action_failed), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `a quick reply refused by the iPhone says so`() {
        iPhone.offersCompanion = true
        connect()
        reply()
        assertNull(ShadowToast.getTextOfLatestToast())
        iPhone.rejectQuickReply()
        assertEquals(app.getString(R.string.action_failed), ShadowToast.getTextOfLatestToast())
    }

    // endregion
}
