package com.wearos.ancsbridge.ancs

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.ParcelUuid
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.connectionLog
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.viewmodel.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * 小米 Watch 5 的第一次配對，以及配對後的重新連線（2026-12-28 實測，並比對 iPhone 的藍牙記錄）。
 *
 * 流程和其他手錶一樣：手錶廣播，使用者在 iPhone「設定 → 藍牙」點選它，配對一次就完成。
 * 不同的是，系統會用好幾個位址稱呼同一支 iPhone，回報的配對結果也不一定正確。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, RecordingAdvertiser::class])
class XiaomiPairingTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private var service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val state get() = AncsService.sharedConnectionState.value

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        iPhone = FakeIPhone(app)
        iPhone.onXiaomi()
        iPhone.notPairedYet()
        service.create()
        idle()
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private val asksForNotifications
        get() = ParcelUuid(AncsConstants.ANCS_SERVICE_UUID) in iPhone.advertised.serviceSolicitationUuids

    private fun assertConnected() = assertTrue("$state", state is ConnectionState.Connected)

    private fun openPairingScreen() = MainViewModel(app).also {
        it.pairWithoutApp()
        idle()
    }

    /** 使用者在 iPhone 點選手錶；iPhone 連進來，接著兩邊跳出配對要求。 */
    private fun tapWatchOnIPhone() {
        openPairingScreen()
        iPhone.linkIn()
        service.get().onStartCommand(shadowOf(app).nextStartedService, 0, 0)
        idle()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Bonding)
    }

    /** 手錶重新開機，或更新 App 之後。 */
    private fun restart() {
        service.destroy()
        idle()
        service = Robolectric.buildService(AncsService::class.java).create()
        service.get().onStartCommand(Intent(AncsService.ACTION_RECONNECT), 0, 0)
        idle()
    }

    /** 配對兩次的話，iPhone 的清單會出現兩筆一樣的手錶。 */
    @Test
    fun `pairing once is enough`() {
        val screen = openPairingScreen()
        assertTrue(asksForNotifications)
        assertEquals(app.getString(R.string.advertise_instructions, app.advertiser.advertisedName), screen.scanStatus.value)
        screen.stopScan()
        tapWatchOnIPhone()
        iPhone.acceptPairing()
        assertConnected()
        assertEquals("the pairing link is kept", 1, iPhone.connectionAttempts)
        idleFor(Duration.ofMinutes(1))
        assertConnected()
        iPhone.notify(uid = 1)
        assertEquals(AncsConstants.COMMAND_GET_NOTIFICATION_ATTRIBUTES, iPhone.lastCommand)
    }

    /** 1.0.6 重開藍牙後連不回來的原因：iPhone 用配對當時的位址連進來，手錶卻只認得系統回報的那一個。 */
    @Test
    fun `an iPhone that comes back under the address it paired with is recognised`() {
        tapWatchOnIPhone()
        iPhone.acceptPairingUnderOtherAddress()
        assertConnected()
        iPhone.bluetoothRestartBringsBackTheLinkAddress()
        restart()
        iPhone.linkIn()
        iPhone.accept()
        assertConnected()
    }

    /** 藍牙關掉再打開。 */
    private fun restartBluetooth() {
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        listOf(false to BluetoothAdapter.STATE_OFF, true to BluetoothAdapter.STATE_ON).forEach { (isOn, state) ->
            shadowOf(adapter).setEnabled(isOn)
            app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, state))
            idle()
        }
    }

    private fun pairThenGetANewAddress() {
        tapWatchOnIPhone()
        iPhone.acceptPairing()
        assertConnected()
        iPhone.bluetoothRestartGivesItANewAddress()
    }

    /**
     * 2026-12-28 實測，1.0.6 和之前都連不回來的情況：重開藍牙後，iPhone 用 App 沒見過的位址連進來。
     * 使用者什麼都不用做，也不能要求重新配對。
     */
    @Test
    fun `an iPhone that comes back under an address never seen before is recognised`() {
        pairThenGetANewAddress()
        restartBluetooth()
        iPhone.linkIn() // 手錶要先放掉它，系統才會回應下面的要求
        iPhone.accept() // 手錶主動去連記住的位址，系統說接通的是新的位址
        idleFor(Duration.ofSeconds(1))
        iPhone.accept()
        assertConnected()
        assertEquals(1, iPhone.attemptsTo(iPhone.returning))

        // 從此直接用新的位址
        val before = iPhone.connectionAttempts
        restartBluetooth()
        iPhone.linkIn()
        iPhone.accept()
        assertConnected()
        assertEquals(before + 1, iPhone.connectionAttempts)
    }

    /** 手錶重新開機時會先主動去連，不必等 iPhone 連進來。 */
    @Test
    fun `the new address is also found when the watch reaches out first`() {
        pairThenGetANewAddress()
        restart()
        iPhone.accept()
        idleFor(Duration.ofSeconds(1)) // 要先放掉舊的連線再用新的位址去連，否則系統不會回應
        iPhone.accept()
        assertConnected()

        val before = iPhone.connectionAttempts
        restart()
        iPhone.accept()
        assertConnected()
        assertEquals(before + 1, iPhone.connectionAttempts)
    }

    /**
     * 2026-12-29 實測：iPhone 比 App 先連上時，用它的另一個位址去連，系統不會回應，
     * 每次要空等 15 秒以上，約 65 秒才連回來。兩個位址都記得，問系統目前是哪一個就好。
     */
    @Test
    fun `an iPhone that linked in before the app started is reached under its current address`() {
        val first = iPhone.device
        pairThenGetANewAddress()
        restart()
        iPhone.accept()
        idleFor(Duration.ofSeconds(1))
        iPhone.accept()
        assertConnected()

        val before = iPhone.connectionAttempts
        iPhone.isAlreadyLinkedToSystemAs(first)
        restart()
        iPhone.accept()
        assertConnected()
        assertEquals(before + 1, iPhone.connectionAttempts)
    }

    /** 小米 Watch 5 常在接通後十幾毫秒內就斷線；這時已經知道新的位址了。 */
    @Test
    fun `the new address is found even when the link drops right away`() {
        pairThenGetANewAddress()
        restart()
        iPhone.accept()
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(1))
        iPhone.accept()
        assertConnected()
    }

    /** 從 1.0.6 更新上來：位址已經被它忘掉，但配對還在。使用者不必操作，也不能要求重新配對。 */
    @Test
    fun `after updating from a version that forgot the address the iPhone is found again`() = isFoundAgain("iPhone")

    @Test
    fun `it is found again even when the system has no name for it`() = isFoundAgain(null)

    private fun isFoundAgain(name: String?) {
        pairThenGetANewAddress()
        iPhone.wasForgottenByOldVersion(name)
        restartBluetooth()
        iPhone.linkIn()
        iPhone.accept() // 用配對清單裡的固定位址去連，系統說接通的是新的位址
        idleFor(Duration.ofSeconds(1))
        iPhone.accept()
        assertConnected()

        restart()
        iPhone.accept()
        assertConnected()
    }

    /** 任何人都能連進手錶。同一時間有兩個裝置接通時分不出誰是 iPhone，採用錯的就會收到假通知。 */
    @Test
    fun `a stranger who links in at the same moment is not taken for the iPhone`() {
        pairThenGetANewAddress()
        restart()
        iPhone.accept()
        iPhone.reportLink(iPhone.stranger)
        idleFor(Duration.ofSeconds(1))
        assertEquals(0, iPhone.attemptsTo(iPhone.returning))
        assertEquals(0, iPhone.attemptsTo(iPhone.stranger))
    }

    /** iPhone 早就接通時，系統不會再廣播一次，這時唯一的廣播是別人的。 */
    @Test
    fun `a stranger who links in is not taken for an iPhone that was linked before`() {
        tapWatchOnIPhone()
        iPhone.acceptPairing()
        assertConnected()
        iPhone.isAlreadyLinkedToSystemAs(iPhone.device)
        restart()
        iPhone.accept()
        iPhone.reportLink(iPhone.stranger)
        idleFor(Duration.ofSeconds(1))
        assertEquals(0, iPhone.attemptsTo(iPhone.stranger))
        assertConnected()
    }

    @Test
    fun `a stranger who links in while the iPhone is away is never connected`() {
        iPhone.isJoinedOnSystemBy(iPhone.stranger)
        tapWatchOnIPhone()
        iPhone.acceptPairing()
        iPhone.dropLink()
        repeat(5) {
            iPhone.linkIn(iPhone.stranger)
            idleFor(Duration.ofMinutes(2))
        }
        assertEquals(0, iPhone.attemptsTo(iPhone.stranger))
        assertEquals(ConnectionState.Disconnected(), state)
    }

    /** 接通後沒有回應時，1.0.6 會永遠停在「正在連線」。 */
    @Test
    fun `a link that answers nothing is not waited for forever`() {
        tapWatchOnIPhone()
        iPhone.acceptPairing()
        iPhone.neverAnswers()
        restart()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connecting)
        idleFor(Duration.ofSeconds(16))
        assertEquals(ConnectionState.Disconnected(), state)
        assertEquals("the iPhone is waited for", 1, iPhone.advertisements)

        val attempts = iPhone.connectionAttempts
        repeat(60) {
            if (iPhone.openLinks > 0) iPhone.accept()
            idleFor(Duration.ofSeconds(16))
        }
        assertEquals(ConnectionState.Disconnected(), state)
        assertTrue("${iPhone.connectionAttempts - attempts} more attempts", iPhone.connectionAttempts - attempts <= 3)
    }

    /**
     * 實測：iPhone 顯示配對完成，手錶系統卻回報配對失敗。系統裡其實有這筆配對，
     * 所以 iPhone 連回來時，由系統確認是它，就能接上。
     */
    @Test
    fun `a pairing the watch wrongly reports as failed still works`() {
        tapWatchOnIPhone()
        iPhone.pairsAlthoughTheWatchSaysItFailed()
        assertEquals(ConnectionState.Error(app.getString(R.string.error_pairing_failed)), state)
        iPhone.hangUp()
        iPhone.linkIn()
        iPhone.accept()
        idleFor(Duration.ofSeconds(1))
        iPhone.accept()
        assertConnected()
    }

    /**
     * 使用者在手錶上拒絕了配對。對方可能是假冒的裝置：真的 iPhone 會擋下沒有配對的手錶，
     * 假冒的卻會照樣接受訂閱，所以「能訂閱」不能當成已經配對的證據。
     */
    @Test
    fun `a device whose pairing was refused stays out although it accepts subscriptions`() {
        tapWatchOnIPhone()
        iPhone.refusePairing()
        assertEquals(ConnectionState.Error(app.getString(R.string.error_pairing_failed)), state)
        assertEquals(0, iPhone.openLinks)
        idleFor(Duration.ofMinutes(1))
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 手錶上已經有 iPhone 的配對，也不能因此放過配對畫面上的其他裝置：一定要雙方確認配對碼。 */
    @Test
    fun `a stranger on the pairing screen must still be paired`() {
        iPhone.alsoPairedOverClassic()
        openPairingScreen()
        iPhone.linkIn(iPhone.stranger)
        service.get().onStartCommand(shadowOf(app).nextStartedService, 0, 0)
        idle()
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Bonding)
    }

    /** 藍牙關閉時系統回報沒有任何配對；畫面不能因此說「尚未配對 iPhone」。 */
    @Test
    fun `the iPhone still counts as paired while Bluetooth is off`() {
        val screen = MainViewModel(app)
        assertFalse(screen.hasBondedIPhone())
        tapWatchOnIPhone()
        iPhone.acceptPairing()
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setBondedDevices(emptySet())
        shadowOf(adapter).setEnabled(false)
        assertEquals(BluetoothAdapter.STATE_OFF, adapter.state)
        assertTrue(screen.hasBondedIPhone())
    }

    /** 小米 Watch 5 的藍牙卡住時，要求廣播後不會回覆成功，也不會回覆失敗。 */
    @Test
    fun `advertising without any answer is reported`() {
        advertiserAnswers = false
        val screen = openPairingScreen()
        assertTrue(screen.isScanning.value)
        idleFor(Duration.ofSeconds(6))
        assertFalse(screen.isScanning.value)
        assertEquals(app.getString(R.string.error_bluetooth_stuck), screen.scanStatus.value)
    }

    @Test
    fun `the diagnostics tell when advertising gets no answer`() {
        advertiserAnswers = false
        iPhone.pairAgain()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idleFor(Duration.ofSeconds(6))
        val log = app.diagnostics.state.value.connectionLog
        assertTrue("$log", log.any { it.event == DiagnosticEvent.ADVERTISE_FAILED && it.code == null })
    }
}
