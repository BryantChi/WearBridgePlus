package com.wearos.ancsbridge.ancs

import android.Manifest
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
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
import java.time.Duration

/**
 * iPhone 就在旁邊、一接就通，卻一直不回應訂閱。放掉後它約 2 秒又會連回來，不休息的話一小時約 170 次。
 * 休息只用在這種情況，平常斷線後的重新連線不能變慢。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, ServiceGatt::class, RecordingAdvertiser::class])
class SilentLinkTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private var service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val link get() = iPhone.link as ServiceGatt
    private val isConnected get() = AncsService.sharedConnectionState.value is ConnectionState.Connected

    /** 每次接通時 iPhone 的樣子。 */
    private var onLink: (ServiceGatt) -> Unit = {}
    private var downFor = 0

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        iPhone = FakeIPhone(app)
        iPhone.pairedOnXiaomi()
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun send(intent: Intent) {
        service.get().onStartCommand(intent, 0, 0)
        idle()
    }

    private fun start(mode: ReconnectMode) {
        ReconnectMode.set(app, mode)
        service.create()
        send(Intent(AncsService.ACTION_START))
    }

    /** 過了 [seconds] 秒。iPhone 在旁邊，斷線 2 秒後就連回來；手錶要有在等它才接得上。 */
    private fun pass(seconds: Int, each: (Int) -> Unit = {}) = repeat(seconds) {
        each(it)
        idleFor(Duration.ofSeconds(1))
        downFor = if (link.isConnected && !link.isClosed) 0 else downFor + 1
        if (downFor >= 2) {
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
        var seconds = 0
        while (!isConnected) {
            pass(1)
            seconds++
        }
        return seconds
    }

    /** 次數還沒歸零，但平常的斷線要和從來沒有發生過一樣快。 */
    private fun assertOrdinaryReconnectionIsFast(mode: ReconnectMode) {
        recoverAfterSilence(mode, 0)
        val usual = secondsToReconnect()
        stop()
        service = Robolectric.buildService(AncsService::class.java)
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
