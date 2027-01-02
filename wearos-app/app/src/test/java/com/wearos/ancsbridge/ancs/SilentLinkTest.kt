package com.wearos.ancsbridge.ancs

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.SystemClock
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.model.ConnectionState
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
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/**
 * iPhone 就在旁邊、一接就通，卻一直不回應訂閱。放掉後它約 2 秒又會連回來，不休息的話一小時約 170 次。
 * 休息只用在這種情況，平常斷線後的重新連線不能變慢。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, ServiceGatt::class, RecordingAdvertiser::class])
class SilentLinkTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private var isStarted = false
    private var service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val link get() = iPhone.link as ServiceGatt
    private val isConnected get() = AncsService.sharedConnectionState.value is ConnectionState.Connected

    /** 每次接通時 iPhone 的樣子。 */
    private var onLink: (ServiceGatt) -> Unit = {}
    private var downFor = 0
    private var isNear = true

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        iPhone = FakeIPhone(app)
        iPhone.pairedOnXiaomi()
    }

    /** 停掉服務；之後 [start] 會是全新的一個。 */
    @After
    fun stop() {
        if (!isStarted) return
        isStarted = false
        service.destroy()
        idle()
        service = Robolectric.buildService(AncsService::class.java)
    }

    private fun send(intent: Intent) {
        service.get().onStartCommand(intent, 0, 0)
        idle()
    }

    private fun start(mode: ReconnectMode) {
        ReconnectMode.set(app, mode)
        isStarted = true
        service.create()
        send(Intent(AncsService.ACTION_START))
    }

    /** 過了 [seconds] 秒。iPhone 在旁邊，斷線 2 秒後就連回來；手錶要有在等它才接得上。 */
    private fun pass(seconds: Int, each: (Int) -> Unit = {}) = repeat(seconds) {
        each(it)
        idleFor(Duration.ofSeconds(1))
        downFor = if (link.isConnected && !link.isClosed) 0 else downFor + 1
        if (downFor >= 2 && isNear) {
            if (link.isClosed && openGattServers.isNotEmpty()) iPhone.linkIn()
            onLink(link)
            if (link.isWaiting) iPhone.accept()
        }
    }

    /** 一小時內接通幾次。 */
    private fun linksInAnHour(mode: ReconnectMode, each: (Int) -> Unit = {}): Int {
        start(mode)
        pass(3600, each)
        return iPhone.connectionAttempts
    }

    private fun assertRests(name: String, links: Int) {
        println("RESULT|$name|一小時向系統要求連線 $links 次")
        assertTrue("$name：$links", links in 5..12)
    }

    private val neverSubscribes: (ServiceGatt) -> Unit = { it.answersSubscriptions = false }

    @Test
    fun `a subscription that never gets an answer is tried less and less often`() {
        onLink = neverSubscribes
        assertRests("不裝 App，訂閱一直沒有回應", linksInAnHour(ReconnectMode.ADVERTISE))
    }

    @Test
    fun `with the iPhone app too`() {
        onLink = neverSubscribes
        assertRests("裝了 iPhone App，訂閱一直沒有回應", linksInAnHour(ReconnectMode.AUTO_CONNECT))
    }

    /** 服務改變之後才變成這樣，尋找服務也沒有回應。 */
    @Test
    fun `a search that never gets an answer too`() {
        val links = linksInAnHour(ReconnectMode.ADVERTISE) {
            if (it == 70) {
                onLink = { link -> link.answersSearches = false }
                link.answersSearches = false
                iPhone.changeServices()
            }
        }
        assertRests("不裝 App，服務改變後尋找一直沒有回應", links)
    }

    /** iPhone 都有回應，所以不必斷線，只是越等越久才重新訂閱。 */
    @Test
    fun `endless service changes do not reconnect`() {
        val links = linksInAnHour(ReconnectMode.ADVERTISE) { if (it % 5 == 0) iPhone.changeServices() }
        println("RESULT|每 5 秒服務改變一次|一小時向系統要求連線 $links 次，尋找服務 ${link.searches} 次")
        assertEquals(1, links)
        assertTrue("${link.searches}", link.searches <= 70)
    }

    private val closed get() = iPhone.links.count { it.isClosed }

    /** 沒有回應 [times] 次之後好了，這時還沒有新通知、也還沒查證。 */
    private fun recoverAfterSilence(mode: ReconnectMode, times: Int) {
        onLink = neverSubscribes
        start(mode)
        val before = closed
        while (closed - before < times) pass(1)
        onLink = {}
        while (!isConnected) pass(1)
        pass(70)
    }

    private fun secondsToReconnect(): Int {
        iPhone.dropLink()
        idle()
        return secondsUntilConnected()
    }

    private fun secondsUntilConnected(): Int {
        var seconds = 0
        while (!isConnected) {
            pass(1)
            seconds++
        }
        return seconds
    }

    /** 已經沒有回應 5 次，正在等 4 分鐘。使用者自己動手時，不能還要他等。 */
    private fun assertTriesAtOnce(mode: ReconnectMode, action: () -> Unit) {
        recoverAfterSilence(mode, 0)
        onLink = neverSubscribes
        iPhone.dropLink()
        val before = closed
        while (closed - before < 5) pass(1)
        onLink = {}
        pass(20)
        assertFalse("前提：還在等", isConnected)
        action()
        assertTrue(secondsUntilConnected() <= 20)
        stop()
    }

    private fun turnBluetooth(state: Int) {
        app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, state))
        idle()
    }

    @Test
    fun `tapping Reconnect does not wait`() = ReconnectMode.entries.forEach { mode ->
        assertTriesAtOnce(mode) {
            send(Intent(AncsService.ACTION_RECONNECT).putExtra(AncsService.EXTRA_ASKED_BY_USER, true))
        }
    }

    /** 按的時候 iPhone 還沒回到旁邊，馬上試的那一次會落空。 */
    @Test
    fun `tapping Reconnect helps an iPhone that comes back a little later`() = ReconnectMode.entries.forEach { mode ->
        assertTriesAtOnce(mode) {
            isNear = false
            send(Intent(AncsService.ACTION_RECONNECT).putExtra(AncsService.EXTRA_ASKED_BY_USER, true))
            pass(25)
            isNear = true
        }
    }

    @Test
    fun `turning Bluetooth on again does not wait`() = ReconnectMode.entries.forEach { mode ->
        assertTriesAtOnce(mode) {
            turnBluetooth(BluetoothAdapter.STATE_OFF)
            turnBluetooth(BluetoothAdapter.STATE_ON)
        }
    }

    /**
     * 一覺睡過了休息的時間。計時器在睡著時停住，只等一次的話，醒來後還要再醒著那麼久才會繼續，
     * 這段期間連廣播都沒有，iPhone 在旁邊也連不進來。
     */
    private fun secondsAfterSleep(mode: ReconnectMode): Int {
        restFor(15, mode)
        pass(5)
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(16))
        return secondsUntilConnected().also { stop() }
    }

    /** 已經沒有回應很多次，剛開始休息 [minutes] 分鐘，最長是 15 分鐘。iPhone 這時就好了。 */
    private fun restFor(minutes: Int, mode: ReconnectMode) {
        recoverAfterSilence(mode, 0)
        onLink = neverSubscribes
        iPhone.dropLink()
        val pause = ReflectionHelpers.getField<BleConnectionManager>(service.get(), "connectionManager").silentLinkPause
        while (pause.remainingMs < minutes * 60_000 - 5_000) pass(1)
        onLink = {}
    }

    @Test
    fun `sleeping through the pause is enough`() {
        val seconds = ReconnectMode.entries.associateWith(::secondsAfterSleep)
        assertTrue("醒來後又等了 $seconds 秒", seconds.values.all { it <= 10 })
    }

    /** 醒著時還是要等滿，不能因為一直看而提早。 */
    @Test
    fun `the pause is not cut short`() = ReconnectMode.entries.forEach { mode ->
        restFor(15, mode)
        val links = iPhone.connectionAttempts
        pass(14 * 60)
        assertEquals("$mode", links, iPhone.connectionAttempts)
        assertTrue("$mode", secondsUntilConnected() <= 80)
        stop()
    }

    /** 休息剛開始 iPhone 就好了，實際上幾分鐘後才連上。醒著的比例照 2027-01-02 的手錶：864 分裡的 87 分。 */
    private fun minutesUntilConnected(awakeSeconds: Int, wasAwakeFor: Int = 0): Double {
        val nap = Duration.ofSeconds(napAfter(awakeSeconds))
        val start = SystemClock.elapsedRealtime()
        var awake = wasAwakeFor
        while (!isConnected) {
            if (++awake % awakeSeconds == 0) ShadowSystemClock.simulateDeepSleep(nap)
            pass(1)
        }
        return (SystemClock.elapsedRealtime() - start) / 60_000.0
    }

    private fun napAfter(awakeSeconds: Int) = awakeSeconds * (864L - 87) / 87

    @Test
    fun `how long fifteen minutes are when the watch mostly sleeps`() {
        val tooLong = mutableListOf<String>()
        // 休息可能從剛醒來開始，也可能從快要睡著時開始
        val cases = ReconnectMode.entries.flatMap { mode ->
            listOf(3, 30, 900).flatMap { listOf(Triple(mode, it, 0), Triple(mode, it, it - 1)) }
        }
        for ((mode, awakeSeconds, wasAwakeFor) in cases) {
            restFor(15, mode)
            val minutes = minutesUntilConnected(awakeSeconds, wasAwakeFor)
            val case = "$mode|每次醒 $awakeSeconds 秒、睡 ${napAfter(awakeSeconds)} 秒|已醒 $wasAwakeFor 秒|${"%.1f".format(minutes)} 分"
            println("RESULT|休息 15 分鐘|$case")
            if (minutes > 16 + napAfter(awakeSeconds) / 60) tooLong += case
            stop()
        }
        assertEquals(emptyList<String>(), tooLong)
    }

    /** 休息多久照沒有回應的次數，不會因為手錶睡著而變長。 */
    @Test
    fun `an iPhone that recovers as the pause begins is back when it ends`() {
        for (mode in ReconnectMode.entries) for (pause in listOf(8, 15)) {
            restFor(pause, mode)
            val minutes = minutesUntilConnected(awakeSeconds = 6)
            println("RESULT|休息剛開始就好了|$mode|休息 $pause 分鐘|${"%.1f".format(minutes)} 分後連上")
            assertTrue("$mode $minutes", minutes in pause - 0.5..pause + 1.5)
            stop()
        }
    }

    /** 收到新通知才算好了，之後再發生時從頭算。 */
    @Test
    fun `a new notification starts the count over`() {
        for ((isNotified, retries) in listOf(false to 1, true to 3)) {
            recoverAfterSilence(ReconnectMode.ADVERTISE, 4)
            if (isNotified) iPhone.notify(1)
            onLink = neverSubscribes
            iPhone.dropLink()
            val before = closed
            pass(100)
            assertEquals("收到新通知：$isNotified", retries, closed - before)
            onLink = {}
            stop()
        }
    }

    /** 次數還沒歸零，但平常的斷線要和從來沒有發生過一樣快。 */
    private fun assertOrdinaryReconnectionIsFast(mode: ReconnectMode) {
        recoverAfterSilence(mode, 0)
        val usual = secondsToReconnect()
        stop()
        recoverAfterSilence(mode, 5)
        val afterSilence = secondsToReconnect()
        println("RESULT|$mode 平常斷線|沒發生過 $usual 秒連回，沒有回應 5 次之後 $afterSilence 秒")
        assertEquals(usual, afterSilence)
    }

    @Test
    fun `an ordinary reconnection is as fast as ever`() = assertOrdinaryReconnectionIsFast(ReconnectMode.ADVERTISE)

    @Test
    fun `with the iPhone app an ordinary reconnection is as fast as ever`() =
        assertOrdinaryReconnectionIsFast(ReconnectMode.AUTO_CONNECT)
}
