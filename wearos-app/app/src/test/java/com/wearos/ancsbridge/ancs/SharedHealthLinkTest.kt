package com.wearos.ancsbridge.ancs

import android.Manifest
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.Bluetooth
import com.wearos.ancsbridge.ble.RecordingGatt
import com.wearos.ancsbridge.health.sync.HealthLink
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

private const val LINE = "jp.naver.line"

/** 服務把健康通道交給 App。使用端靠「是不是同一個物件」判斷有沒有重新連線，拿到作廢的物件就會一直送不出去。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, RecordingGatt::class])
class SharedHealthLinkTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private var isServiceRunning = false

    private val manager: BleConnectionManager get() = ReflectionHelpers.getField(service.get(), "connectionManager")
    private val shared: HealthLink? get() = AncsService.sharedHealthLink.value

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        Bluetooth.reset()
        iPhone = FakeIPhone(app)
        iPhone.offersHealth = true
    }

    @After
    fun stop() {
        scope.cancel()
        Bluetooth.reset()
        if (isServiceRunning) destroyService()
        idle()
        // 靜態狀態會留到下一個測試。服務沒有清掉時，只能讓檢查它的那一項失敗，不能連累其他測試
        ReflectionHelpers.getStaticField<MutableStateFlow<HealthLink?>>(AncsService::class.java, "_sharedHealthLink").value = null
    }

    private fun seconds(seconds: Double) = idleFor(Duration.ofMillis((seconds * 1000).toLong()))

    private fun connect() {
        service.create()
        isServiceRunning = true
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
        assertTrue(AncsService.sharedConnectionState.value is ConnectionState.Connected)
        seconds(5.0)
    }

    private fun destroyService() {
        isServiceRunning = false
        service.destroy()
    }

    private fun assertSharesTheLink(): HealthLink {
        val link = checkNotNull(manager.healthLink.value) { "no health link" }
        assertSame(link, shared)
        return link
    }

    @Test
    fun `the app gets the very link of the connection`() {
        assertNull(shared)
        connect()
        assertSharesTheLink()
    }

    @Test
    fun `there is no link after the connection drops, and a new one after reconnecting`() {
        connect()
        val old = assertSharesTheLink()
        iPhone.dropLink()
        assertNull(shared)
        seconds(5.0)
        iPhone.accept()
        seconds(5.0)
        assertNotSame(old, assertSharesTheLink())
    }

    /** 不等主執行緒處理其他工作就檢查：服務停止後，它的收集也停了，之後不會再有人來清掉。 */
    @Test
    fun `there is no link once the service is destroyed, even while connected`() {
        connect()
        assertSharesTheLink()
        assertTrue(AncsService.sharedConnectionState.value is ConnectionState.Connected)
        destroyService()
        assertNull(shared)
        idle()
        assertNull(shared)
    }

    @Test
    fun `an iPhone without the health service never gets a link and still notifies`() {
        iPhone.offersHealth = false
        val seen = mutableListOf<HealthLink?>()
        scope.launch { AncsService.sharedHealthLink.collect { seen += it } }
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals("晚上吃什麼？", app.messages.single().message)
        iPhone.dropLink()
        seconds(5.0)
        iPhone.accept()
        seconds(90.0)
        assertEquals(listOf<HealthLink?>(null), seen)
    }
}
