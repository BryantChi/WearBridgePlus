package com.wearos.ancsbridge.ancs

import android.Manifest
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.model.ConnectionState
import org.junit.After
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** iPhone 的服務改變時用的假 iPhone 與服務。測試類別的 shadows 要有 [ServiceGatt]。 */
abstract class ServiceChangeHarness {

    protected val app = RuntimeEnvironment.getApplication() as AncsApplication
    protected val iPhone: FakeIPhone
    protected val service = Robolectric.buildService(AncsService::class.java)
    protected val link get() = iPhone.link as ServiceGatt
    protected val state get() = AncsService.sharedConnectionState.value
    protected val manager: BleConnectionManager get() = field("connectionManager")

    /** 真的收得到通知。剛開始重新訂閱的幾秒，畫面仍顯示「已連線」，不能只看畫面。 */
    protected val isConnected get() = state is ConnectionState.Connected && field("isSessionActive")

    protected fun <T> field(name: String): T {
        @Suppress("UNCHECKED_CAST")
        return AncsService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(service.get()) as T
    }

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        iPhone = FakeIPhone(app)
        PairedIPhone.remember(app, iPhone.device)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    protected fun start() {
        service.create()
        send(AncsService.ACTION_START)
    }

    protected fun connect() {
        start()
        iPhone.accept()
        pass(70)
        assertTrue("$state", isConnected)
        link.writes.clear()
        link.searches = 0
    }

    protected fun send(action: String) {
        service.get().onStartCommand(Intent(action), 0, 0)
        idle()
    }

    protected fun pass(seconds: Long) = idleFor(Duration.ofSeconds(seconds))

    protected fun receive(uid: Int, text: String) {
        iPhone.notify(uid)
        iPhone.answer(uid, "jp.naver.line", "小明", text)
        iPhone.answerAppName("jp.naver.line", "LINE")
    }

    protected val listed get() = app.messages.map { it.message }
}
