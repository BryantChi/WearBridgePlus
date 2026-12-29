package com.wearos.ancsbridge.ancs

import android.Manifest
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.Bluetooth
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.ble.RecordingGatt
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
 * iPhone 沒有健康服務時（沒有裝 iPhone App 的人都是），藍牙操作的次數與順序。
 *
 * 預期的內容是在加入健康通道之前（b1caa76）量到的。多一筆寫入就會占用連線，讓通知變慢；
 * 所以這裡失敗時要先弄清楚多了什麼，不能直接改成新的結果。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, RecordingGatt::class])
class BluetoothOperationsTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        Bluetooth.reset()
        iPhone = FakeIPhone(app)
        iPhone.offersMusic = true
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

    private fun connect() {
        service.create()
        send(AncsService.ACTION_START)
        iPhone.accept()
        settle()
    }

    /** 等到音樂控制也訂閱完，並留時間給不該出現的操作。 */
    private fun settle() {
        idleFor(Duration.ofSeconds(90))
        assertTrue(AncsService.sharedConnectionState.value is ConnectionState.Connected)
    }

    private fun assertOperations(vararg expected: List<String>) =
        assertEquals(expected.toList().flatten().joinToString("\n"), Bluetooth.operations.joinToString("\n"))

    private fun subscribed(vararg names: String) = names.flatMap { listOf("register $it", "subscribe $it") }
    private val notifications = subscribed("data source", "notification source")
    private val music = subscribed("remote command", "entity update") + List(2) { "write entity update type 2" }
    private val reading = "write control point type 2"

    @Test
    fun `a normal connection`() {
        connect()
        assertOperations(listOf("mtu 512", "discover"), notifications, music)
    }

    @Test
    fun `a connection with the companion app but without the health service`() {
        iPhone.offersCompanion = true
        connect()
        assertOperations(listOf("mtu 512", "discover"), notifications, subscribed("call state"), music)
    }

    @Test
    fun `the first connection right after pairing`() {
        iPhone.notPairedYet()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        send(AncsService.ACTION_CONNECT) { putExtra(AncsService.EXTRA_DEVICE_ADDRESS, iPhone.device.address) }
        iPhone.accept()
        iPhone.acceptPairing()
        settle()
        assertOperations(listOf("mtu 512", "discover", "discover"), notifications, music)
    }

    @Test
    fun `reconnecting after the link dropped`() {
        connect()
        Bluetooth.operations.clear()
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(5))
        iPhone.accept()
        settle()
        assertOperations(listOf("close", "mtu 512", "discover"), notifications, music)
    }

    @Test
    fun `a message`() {
        connect()
        Bluetooth.operations.clear()
        iPhone.notify(uid = 1)
        iPhone.answer(1, "jp.naver.line", "小明", "晚上吃什麼？")
        iPhone.answerAppName("jp.naver.line", "LINE")
        settle()
        assertOperations(listOf(reading, reading)) // 內容，再來是 App 名稱
    }

    @Test
    fun `a call from ringing to its end`() {
        connect()
        Bluetooth.operations.clear()
        iPhone.notify(uid = 2, category = AncsConstants.CATEGORY_INCOMING_CALL)
        iPhone.answer(2, "com.apple.mobilephone", "小明", "來電")
        iPhone.notify(uid = 2, event = AncsConstants.EVENT_ID_MODIFIED, category = AncsConstants.CATEGORY_INCOMING_CALL)
        iPhone.remove(uid = 2, category = AncsConstants.CATEGORY_INCOMING_CALL)
        settle()
        assertOperations(listOf(reading))
    }
}
