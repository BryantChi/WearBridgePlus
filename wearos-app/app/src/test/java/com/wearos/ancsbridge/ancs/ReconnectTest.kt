package com.wearos.ancsbridge.ancs

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.connectionLog
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.viewmodel.MainViewModel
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
import java.time.Duration

/**
 * 不裝 App 直接配對的 iPhone，斷線後怎麼找回來。
 *
 * 1.0.5 以前手錶只廣播，等 iPhone 自己連進來。小米 Watch 5 實測：更新或重新開機後等不到，
 * iPhone 就在旁邊，按「重新連線」也沒有任何動作。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class])
class ReconnectTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val state get() = AncsService.sharedConnectionState.value

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        iPhone = FakeIPhone(app)
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun send(action: String) {
        service.get().onStartCommand(Intent(action), 0, 0)
        idle()
    }

    /** 手錶重新開機，或更新 App 之後。 */
    private fun restart() {
        service.create()
        send(AncsService.ACTION_RECONNECT)
    }

    /** iPhone 不在旁邊：開機時試過一次，現在在背景等。 */
    private fun restartWithoutIPhone() {
        restart()
        idleFor(Duration.ofSeconds(20))
        assertWaiting()
    }

    private fun tapReconnect() {
        MainViewModel(app).reconnect()
        service.get().onStartCommand(shadowOf(app).nextStartedService, 0, 0)
        idle()
    }

    private fun assertConnected() = assertTrue("$state", state is ConnectionState.Connected)
    private fun assertWaiting() = assertEquals(ConnectionState.Disconnected(), state)

    /** iPhone 沒有連進來，由手錶去連。 */
    @Test
    fun `the watch reaches out by itself after a restart`() {
        restart()
        assertEquals(1, iPhone.attemptsTo(iPhone.paired))
        iPhone.accept()
        assertConnected()
    }

    @Test
    fun `tapping Reconnect starts connecting at once`() {
        restartWithoutIPhone()
        tapReconnect()
        assertTrue("$state", state is ConnectionState.Connecting)
        iPhone.accept()
        assertConnected()
    }

    @Test
    fun `Reconnect says so when the iPhone cannot be reached`() {
        restartWithoutIPhone()
        tapReconnect()
        idleFor(Duration.ofSeconds(20))
        assertWaiting()
        tapReconnect()
        iPhone.cannotBeReached()
        assertWaiting()
    }

    /** 背景在試的時候，畫面不能一直在「正在連線」和「尚未連上」之間跳動。 */
    @Test
    fun `the background keeps trying without changing the screen`() {
        restartWithoutIPhone()
        val attempts = iPhone.connectionAttempts
        while (iPhone.connectionAttempts < attempts + 3) {
            idleFor(Duration.ofSeconds(1))
            assertWaiting()
            assertTrue("${iPhone.openLinks} links left open", iPhone.openLinks <= 1)
        }
        iPhone.accept()
        assertConnected()
    }

    /**
     * 小米 Watch 5 實測：連續約 6 次沒有回應後，手錶的藍牙會卡住，要重新開機才會恢復。
     * iPhone 離開一整天時不能一直去連，只留下廣播；iPhone 回來會自己連進來。
     */
    @Test
    fun `an iPhone that stays away is only waited for`() {
        iPhone.onXiaomi()
        restartWithoutIPhone()
        idleFor(Duration.ofHours(24))
        assertTrue("${iPhone.connectionAttempts} attempts", iPhone.connectionAttempts <= 4)
        assertEquals(0, iPhone.openLinks)
        assertEquals(1, iPhone.advertisements)
        iPhone.linkIn()
        iPhone.accept()
        assertConnected()
    }

    /** 其他手錶不會卡住，而且不一定會等到 iPhone 自己連進來，所以要一直試，只是間隔拉長。 */
    @Test
    fun `other watches never give up but try rarely`() {
        restartWithoutIPhone()
        idleFor(Duration.ofHours(24))
        val attempts = iPhone.connectionAttempts
        idleFor(Duration.ofHours(1))
        val perHour = iPhone.connectionAttempts - attempts
        assertTrue("$perHour attempts per hour", perHour in 4..10)
        assertEquals(1, iPhone.openLinks)
        iPhone.accept()
        assertConnected()
    }

    /** 每次有陌生裝置連進來都去找 iPhone 的話，小米 Watch 5 的藍牙遲早會卡住。使用者按「重新連線」時才再試。 */
    @Test
    fun `a stranger who keeps linking in cannot wear out the watch`() {
        iPhone.onXiaomi()
        restartWithoutIPhone()
        idleFor(Duration.ofMinutes(5))
        val attempts = iPhone.connectionAttempts
        repeat(24 * 6) {
            iPhone.linkIn(iPhone.stranger)
            idleFor(Duration.ofMinutes(10))
        }
        assertTrue("${iPhone.connectionAttempts - attempts} attempts", iPhone.connectionAttempts - attempts in 1..5)
        assertEquals(0, iPhone.openLinks)

        tapReconnect()
        iPhone.accept()
        assertConnected()
    }

    /** 連上過就重新計算，否則用了幾天以後，手錶就不會再主動去連。 */
    @Test
    fun `the watch calls again after the iPhone was back for a while`() {
        iPhone.onXiaomi()
        restartWithoutIPhone()
        idleFor(Duration.ofHours(24))
        iPhone.linkIn()
        iPhone.accept()
        idleFor(Duration.ofMinutes(5))
        iPhone.dropLink()
        val attempts = iPhone.connectionAttempts
        idleFor(Duration.ofSeconds(15))
        assertEquals(attempts + 1, iPhone.connectionAttempts)
    }

    /** 使用者按「重新連線」多半是 iPhone 剛回到旁邊，差幾秒沒接上時，不能又等 15 分鐘。 */
    @Test
    fun `after tapping Reconnect the watch soon tries again`() {
        restartWithoutIPhone()
        idleFor(Duration.ofHours(24))
        tapReconnect()
        idleFor(Duration.ofSeconds(16))
        assertWaiting()
        val attempts = iPhone.connectionAttempts
        idleFor(Duration.ofSeconds(15))
        assertEquals(attempts + 1, iPhone.connectionAttempts)
    }

    /** 剛接通就斷線、正要重試的那半秒內，背景嘗試不能插進來，否則會永遠停在「正在連線」。 */
    @Test
    fun `a background attempt does not get in the way of a retry`() {
        restartWithoutIPhone()
        val attempts = iPhone.connectionAttempts
        idleFor(Duration.ofMillis(4800)) // 背景的第一次嘗試在開始等待的 10 秒後
        assertEquals(attempts, iPhone.connectionAttempts)
        iPhone.linkIn()
        iPhone.dropsRightAway()
        idleFor(Duration.ofMinutes(1))
        assertWaiting()
    }

    /** iPhone 接受連線後馬上又斷開。每次都立刻再連的話，會一直耗電。 */
    @Test
    fun `an iPhone that keeps hanging up is not called back every few seconds`() {
        restart()
        repeat(3600) {
            if (iPhone.openLinks > 0 && !iPhone.link.isConnected) {
                iPhone.accept()
                iPhone.dropLink()
            }
            idleFor(Duration.ofSeconds(1))
        }
        assertTrue("${iPhone.connectionAttempts} attempts in an hour", iPhone.connectionAttempts in 3..20)
    }

    /** 連入的位址查不到配對：可能是換了隨機位址的 iPhone。用配對時的位址去接，才能確認是它。 */
    @Test
    fun `an iPhone that links in under a new random address is connected as the paired one`() {
        restartWithoutIPhone()
        idleFor(Duration.ofMinutes(20))
        val attempts = iPhone.attemptsTo(iPhone.paired)
        iPhone.linkInUnderNewAddress()
        assertEquals(attempts + 1, iPhone.attemptsTo(iPhone.paired))
        iPhone.accept()
        assertConnected()
    }

    /** 手錶的名稱看得到，任何人都能連進來。背景接受它的話，陌生人的通知就會出現在手錶上。 */
    @Test
    fun `a stranger who links in is neither connected nor paired`() {
        restartWithoutIPhone()
        idleFor(Duration.ofMinutes(20))
        val attempts = iPhone.connectionAttempts
        repeat(10) {
            iPhone.linkInUnderNewAddress()
            idleFor(Duration.ofSeconds(70))
            assertWaiting()
        }
        assertEquals(0, iPhone.attemptsTo(iPhone.returning))
        // 每次連入都去找 iPhone 的話，陌生裝置反覆連入就會一直耗電
        val perLink = (iPhone.connectionAttempts - attempts) / 10.0
        assertTrue("$perLink attempts per link", perLink < 0.8)
    }

    /** 用配對時的位址接不上時，使用者剛按過「重新連線」就比照配對畫面，用連入的位址重新配對。 */
    @Test
    fun `after tapping Reconnect an iPhone under a new address is paired again`() {
        restartWithoutIPhone()
        tapReconnect()
        iPhone.linkInUnderNewAddress()
        assertEquals(0, iPhone.attemptsTo(iPhone.returning))
        idleFor(Duration.ofSeconds(10))
        assertEquals(1, iPhone.attemptsTo(iPhone.returning))
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Bonding)
    }

    /**
     * iPhone 顯示「已連線」，手錶卻沒有接手：連線被留在 GattServer 上，不會再通知一次。
     * 要先放掉它，iPhone 重新連進來時才接得到。
     */
    @Test
    fun `tapping Reconnect starts over when the link was left unused`() {
        restartWithoutIPhone()
        idleFor(Duration.ofMinutes(5))
        iPhone.linkInUnderNewAddress()
        idleFor(Duration.ofSeconds(20))
        val unused = openGattServers.single()
        tapReconnect()
        assertTrue("the unused link is dropped", shadowOf(unused).isClosed)
        assertEquals(1, openGattServers.size)
        assertEquals(1, iPhone.advertisements)
    }

    /** 連線已經存在，要馬上接上，不能等背景下一次嘗試。 */
    @Test
    fun `a paired iPhone that links in is connected right away`() {
        restartWithoutIPhone()
        idleFor(Duration.ofMinutes(20))
        val attempts = iPhone.connectionAttempts
        iPhone.linkIn()
        assertEquals(attempts + 1, iPhone.connectionAttempts)
        assertTrue("$state", state is ConnectionState.Connecting)
        iPhone.accept()
        assertConnected()
        assertEquals(1, iPhone.openLinks)
    }

    /** 1.0.6 實機失敗的原因之一：系統給的隨機位址標成公用位址，照著去連每次都沒有回應。 */
    @Test
    fun `the listed address is connected as the random address it is`() {
        iPhone.pairedOnXiaomi()
        restart()
        assertEquals(listOf(BluetoothDevice.ADDRESS_TYPE_RANDOM), iPhone.addressTypesTried)
        iPhone.accept()
        assertConnected()
    }

    /**
     * 其他手錶的清單裡可能是公用位址，開頭剛好和隨機位址一樣。標準 Android 會照 App 標的類型去連，
     * 標錯就連不到；不標時會用系統自己記錄的類型。
     */
    @Test
    fun `other watches keep the address type to themselves`() {
        iPhone.listedOnOtherWatch()
        restart()
        assertEquals(listOf(BluetoothDevice.ADDRESS_TYPE_PUBLIC), iPhone.addressTypesTried)
        iPhone.accept()
        assertConnected()
    }

    /** 1.0.6 實機失敗的另一個原因：重開藍牙後查不到這個位址的配對，就把 iPhone 忘掉了。 */
    @Test
    fun `the iPhone is still reached after a Bluetooth restart hides its address`() {
        iPhone.pairedOnXiaomi()
        iPhone.bluetoothRestartHidesTheAddress()
        restart()
        assertEquals(1, iPhone.attemptsTo(iPhone.listed))
        iPhone.accept()
        assertConnected()
    }

    /** 有 iPhone App 時走另一套重新連線，斷線後也要用標對類型的位址。 */
    @Test
    fun `with the iPhone app the hidden address is used too`() {
        ReconnectMode.set(app, ReconnectMode.AUTO_CONNECT)
        iPhone.pairedOnXiaomi()
        iPhone.bluetoothRestartHidesTheAddress()
        restart()
        iPhone.accept()
        assertConnected()
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(4))
        iPhone.accept()
        assertConnected()
    }

    /** 查不到配對不代表是陌生裝置：位址和配對時一樣，就每次都要接手，不能限制次數。 */
    @Test
    fun `an iPhone with a hidden address is taken over every time it links in`() {
        iPhone.pairedOnXiaomi()
        iPhone.bluetoothRestartHidesTheAddress()
        restartWithoutIPhone()
        repeat(5) {
            iPhone.linkIn()
            iPhone.accept()
            assertConnected()
            iPhone.dropLink()
        }
    }

    @Test
    fun `removing a pairing whose address is hidden forgets the iPhone`() {
        iPhone.pairedOnXiaomi()
        iPhone.bluetoothRestartHidesTheAddress()
        restart()
        iPhone.accept()
        iPhone.removePairing()
        idleFor(Duration.ofMinutes(5))
        assertEquals(ConnectionState.Idle, state)
        assertEquals(0, iPhone.openLinks)
        assertEquals(0, iPhone.advertisements)
    }

    /** 耳機也可能有 BLE 配對，不能因為它還在，就以為 iPhone 的配對還在。 */
    @Test
    fun `removing the pairing forgets the iPhone although headphones are still paired`() {
        iPhone.pairedOnXiaomi()
        iPhone.bluetoothRestartHidesTheAddress()
        iPhone.headphonesArePairedToo()
        restart()
        iPhone.accept()
        assertConnected()
        iPhone.removePairing()
        idleFor(Duration.ofMinutes(5))
        assertEquals(ConnectionState.Idle, state)
        assertEquals(0, iPhone.advertisements)
    }

    /** 接通後馬上斷線是常態，不是失敗。等到下一輪才重試的話，要多等好幾秒。 */
    @Test
    fun `a link that drops before it can be used is tried again at once`() {
        restart()
        repeat(3) {
            iPhone.dropsRightAway()
            assertTrue("$state", state is ConnectionState.Connecting)
            idleFor(Duration.ofMillis(500))
        }
        iPhone.accept()
        assertConnected()
    }

    /** 一直這樣的話就是真的有問題，不能沒完沒了。 */
    @Test
    fun `a link that keeps dropping right away is given up`() {
        restart()
        repeat(4) {
            iPhone.dropsRightAway()
            idleFor(Duration.ofMillis(500))
        }
        assertWaiting()
        assertEquals(4, iPhone.connectionAttempts)
    }

    /** 傳統藍牙那一份配對連不上 ANCS，要改用 BLE 的那一份。 */
    @Test
    fun `an iPhone that links in as its classic pairing is connected over BLE`() {
        iPhone.alsoPairedOverClassic()
        restartWithoutIPhone()
        idleFor(Duration.ofMinutes(20))
        iPhone.linkIn(iPhone.classic)
        assertEquals(0, iPhone.attemptsTo(iPhone.classic))
        iPhone.accept()
        assertConnected()
    }

    /** 出錯後留著連線的話，按「重新連線」會以為還連著，沒有任何動作。 */
    @Test
    fun `an unusable connection is not kept`() {
        iPhone.isAncsIncomplete = true
        restart()
        iPhone.accept()
        assertEquals(0, iPhone.openLinks)
        iPhone.isAncsIncomplete = false
        tapReconnect()
        iPhone.accept()
        assertConnected()
    }

    /** 藍牙關閉時什麼都做不了，但要說出來，不能像是按了沒反應。 */
    @Test
    fun `Reconnect says that Bluetooth is off`() {
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(false)
        restart()
        assertEquals(ConnectionState.Disconnected(app.getString(R.string.error_bluetooth_off)), state)
    }

    @Test
    fun `an iPhone paired again after its pairing was removed is waited for`() {
        restart()
        iPhone.accept()
        iPhone.dropLink()
        iPhone.removePairing()
        idleFor(Duration.ofMinutes(5))
        assertEquals(0, iPhone.advertisements)
        assertEquals(0, iPhone.openLinks)
        iPhone.pairAgain()
        send(AncsService.ACTION_RECONNECT)
        assertEquals(1, iPhone.advertisements)
    }

    /** 正式版沒有 Logcat 可看，要靠診斷頁分辨是哪一步失敗。 */
    @Test
    fun `the diagnostics tell which step fails`() {
        restart()
        iPhone.cannotBeReached()
        iPhone.linkInUnderNewAddress()
        val log = app.diagnostics.state.value.connectionLog.reversed()
        assertEquals(
            listOf(
                DiagnosticEvent.REACHED_OUT to 0, // 類型不明、公用位址、位址開頭 00
                DiagnosticEvent.CONNECT_FAILED to 133,
                DiagnosticEvent.UNLISTED_LINKED_IN to 1,
                DiagnosticEvent.REACHED_OUT to 0
            ),
            log.drop(1).map { it.event to it.code }
        )
    }

    private val unanswered
        get() = app.diagnostics.state.value.connectionLog.count { it.event == DiagnosticEvent.CONNECT_FAILED && it.code == null }

    @Test
    fun `the diagnostics tell when there is no answer at all`() {
        restartWithoutIPhone()
        assertEquals(1, unanswered)
        idleFor(Duration.ofMinutes(5))
        assertTrue("attempts in the background count too", unanswered > 1)
    }

    /** 手錶正在找 iPhone 時，iPhone 剛好連進來：重新要求一次就會馬上接上，不必等原本那次。 */
    @Test
    fun `an iPhone that links in while the watch is reaching out is connected right away`() {
        restart()
        iPhone.linkIn()
        assertEquals(2, iPhone.attemptsTo(iPhone.paired))
        assertEquals(1, iPhone.openLinks)
        iPhone.accept()
        assertConnected()
    }

    @Test
    fun `after Disconnect the watch stays quiet`() {
        restart()
        iPhone.accept()
        send(AncsService.ACTION_DISCONNECT)
        val attempts = iPhone.connectionAttempts
        idleFor(Duration.ofHours(1))
        assertEquals(attempts, iPhone.connectionAttempts)
        assertEquals(0, iPhone.advertisements)
        assertEquals(0, iPhone.openLinks)
    }

    /** 換成另一支 iPhone 時，背景不能搶著去連原本那支。 */
    @Test
    fun `the pairing screen pauses reaching out`() {
        restartWithoutIPhone()
        val screen = MainViewModel(app)
        screen.pairWithoutApp()
        idle()
        assertEquals(0, iPhone.openLinks)
        val attempts = iPhone.connectionAttempts
        idleFor(Duration.ofMinutes(1))
        assertEquals(attempts, iPhone.connectionAttempts)
        screen.stopScan()
        idleFor(Duration.ofMinutes(5))
        assertTrue(iPhone.connectionAttempts > attempts)
    }

    @Test
    fun `the watch reaches out soon after Bluetooth is turned back on`() {
        restartWithoutIPhone()
        idleFor(Duration.ofHours(3))
        sendBluetooth(BluetoothAdapter.STATE_OFF)
        val attempts = iPhone.connectionAttempts
        assertEquals(0, iPhone.openLinks)
        sendBluetooth(BluetoothAdapter.STATE_ON)
        idleFor(Duration.ofSeconds(12))
        assertEquals(attempts + 1, iPhone.connectionAttempts)
        iPhone.accept()
        assertConnected()
    }

    private fun sendBluetooth(state: Int) {
        app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, state))
        idle()
    }
}
