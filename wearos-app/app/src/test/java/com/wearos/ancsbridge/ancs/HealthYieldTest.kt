package com.wearos.ancsbridge.ancs

import android.Manifest
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.Bluetooth
import com.wearos.ancsbridge.ble.RecordingGatt
import com.wearos.ancsbridge.health.sync.HealthLink
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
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
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

private const val WHATSAPP = "net.whatsapp.WhatsApp"
private const val PHONE = "com.apple.mobilephone"
private const val CALL = AncsConstants.CATEGORY_INCOMING_CALL
private const val ACTIVE = AncsConstants.CATEGORY_ACTIVE_CALL
private const val MISSED = AncsConstants.CATEGORY_MISSED_CALL
private const val MODIFIED = AncsConstants.EVENT_ID_MODIFIED
private const val MINUTE = 60.0
private const val HOUR = 3600.0

/** 健康資料什麼時候讓路給來電，什麼時候恢復。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, RecordingGatt::class])
class HealthYieldTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val scope = CoroutineScope(Job() + Dispatchers.Main)

    private val manager: BleConnectionManager get() = ReflectionHelpers.getField(service.get(), "connectionManager")
    private val link: HealthLink? get() = manager.healthLink.value

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        Bluetooth.reset()
        iPhone = FakeIPhone(app)
        iPhone.offersCompanion = true
        iPhone.offersMusic = true
        iPhone.offersHealth = true
    }

    @After
    fun stop() {
        scope.cancel()
        Bluetooth.reset()
        service.destroy()
        idle()
    }

    private fun seconds(seconds: Double) = idleFor(Duration.ofMillis((seconds * 1000).toLong()))

    private fun start(action: String, extras: Intent.() -> Unit = {}) {
        service.get().onStartCommand(Intent(action).apply(extras), 0, 0)
        idle()
    }

    private fun connect() {
        service.create()
        start(AncsService.ACTION_START)
        iPhone.accept()
        assertTrue(AncsService.sharedConnectionState.value is ConnectionState.Connected)
        seconds(5.0)
    }

    private fun reconnect() {
        iPhone.dropLink()
        seconds(5.0)
        iPhone.accept()
        seconds(5.0)
    }

    private fun sending(): Deferred<Boolean> {
        val link = checkNotNull(link) { "no health link" }
        return scope.async { link.send(byteArrayOf(1)) }.also { idle() }
    }

    /** 現在送得出去嗎。會花 0.5 秒；送不出去就取消，不影響下一次。 */
    private fun canSend(): Boolean {
        val sending = sending()
        seconds(0.5)
        return (sending.isCompleted && sending.getCompleted()).also {
            sending.cancel()
            idle()
        }
    }

    private fun assertYields() = assertEquals("sends", false, canSend())
    private fun assertResumes() = assertEquals("sends", true, canSend())

    // region 靠文字判斷的來電

    private fun textCall(uid: Int, event: Int = AncsConstants.EVENT_ID_ADDED, text: String = "☎ Incoming voice call") {
        iPhone.notify(uid, event)
        iPhone.answer(uid, WHATSAPP, "小明", text)
    }

    private fun phoneCall(uid: Int, category: Int = CALL, event: Int = AncsConstants.EVENT_ID_ADDED) {
        iPhone.notify(uid, event, category)
        iPhone.answer(uid, PHONE, "小明", "電話")
        iPhone.answerAppName(PHONE, "電話")
    }

    /** 可能是誤判：一般訊息會一直留在通知中心，健康資料不能跟著一直等。 */
    @Test
    fun `a call recognised by its text holds health data back for five minutes`() {
        connect()
        textCall(5)
        assertYields()
        seconds(5 * MINUTE - 2)
        assertYields()
        seconds(2.0)
        assertResumes()
    }

    @Test
    fun `an update of the same call does not start the five minutes again`() {
        connect()
        textCall(5)
        seconds(4 * MINUTE)
        textCall(5, MODIFIED)
        assertYields()
        seconds(1 * MINUTE)
        assertResumes()
        textCall(5, MODIFIED)
        assertResumes()
    }

    @Test
    fun `another call starts its own five minutes`() {
        connect()
        textCall(5)
        seconds(4 * MINUTE)
        textCall(6)
        seconds(4 * MINUTE)
        assertYields()
        seconds(1 * MINUTE)
        assertResumes()
        textCall(5, MODIFIED) // 畫面又換回第一則，但它的時間早就用完了
        assertResumes()
    }

    @Test
    fun `clearing the call on the iPhone resumes at once`() {
        connect()
        textCall(5)
        assertYields()
        iPhone.remove(5)
        assertResumes()
    }

    @Test
    fun `a phone call within the five minutes is still waited for to its end`() {
        connect()
        textCall(5)
        seconds(2 * MINUTE)
        phoneCall(2)
        seconds(20 * MINUTE)
        assertYields()
        iPhone.remove(2, CALL)
        assertResumes()
    }

    @Test
    fun `the end of a phone call does not cut the five minutes short`() {
        connect()
        phoneCall(2)
        textCall(5)
        iPhone.remove(2, CALL)
        assertYields()
        iPhone.remove(5)
        assertResumes()
    }

    @Test
    fun `clearing a message taken for a call does not end the wait for a phone call`() {
        connect()
        phoneCall(2)
        textCall(5)
        iPhone.remove(5)
        seconds(10 * MINUTE)
        assertYields()
        iPhone.remove(2, CALL)
        assertResumes()
    }

    /** 手錶休眠時也要繼續算，否則實際上會等很久。 */
    @Test
    fun `the five minutes go on while the watch sleeps`() {
        connect()
        textCall(5)
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(5))
        assertResumes()
    }

    @Test
    fun `a call recognised by its text that becomes a phone call is waited for to its end`() {
        connect()
        textCall(5)
        iPhone.notify(5, MODIFIED, CALL)
        seconds(10 * MINUTE)
        assertYields()
        iPhone.remove(5, CALL)
        assertResumes()
    }

    // endregion

    // region 類別是來電或通話中

    @Test
    fun `a phone call is waited for to its end, answered or not`() {
        connect()
        phoneCall(2)
        seconds(6 * MINUTE)
        assertYields()
        iPhone.notify(2, MODIFIED, CALL) // 在 iPhone 接聽
        assertYields()
        seconds(1 * HOUR)
        assertYields()
        iPhone.remove(2, CALL)
        assertResumes()
    }

    @Test
    fun `a phone call that turns into a missed one no longer holds health data back`() {
        connect()
        phoneCall(2)
        assertYields()
        phoneCall(2, MISSED, MODIFIED)
        assertResumes()
    }

    @Test
    fun `a call in progress is waited for to its end`() {
        connect()
        phoneCall(3, ACTIVE)
        seconds(6 * MINUTE)
        assertYields()
        iPhone.remove(3, ACTIVE)
        assertResumes()
    }

    @Test
    fun `a call in progress that turns into something else no longer holds health data back`() {
        connect()
        phoneCall(3, ACTIVE)
        assertYields()
        phoneCall(3, MISSED, MODIFIED)
        assertResumes()
    }

    @Test
    fun `a phone call that turns into a call in progress is waited for to its end`() {
        connect()
        phoneCall(2)
        phoneCall(2, ACTIVE, MODIFIED)
        seconds(6 * MINUTE)
        assertYields()
        iPhone.remove(2, ACTIVE)
        assertResumes()
    }

    /** iPhone 一直沒有移除通知時，不能永遠卡住。更新也不能延長，否則還是可能永遠卡住。 */
    @Test
    fun `no phone call holds health data back for more than four hours`() {
        connect()
        phoneCall(2)
        seconds(2 * HOUR)
        iPhone.notify(2, MODIFIED, CALL)
        seconds(2 * HOUR - 2)
        assertYields()
        seconds(2.0)
        assertResumes()
    }

    @Test
    fun `no call in progress holds health data back for more than four hours`() {
        connect()
        phoneCall(3, ACTIVE)
        seconds(2 * HOUR)
        phoneCall(3, ACTIVE, MODIFIED)
        seconds(2 * HOUR - 2)
        assertYields()
        seconds(2.0)
        assertResumes()
    }

    @Test
    fun `the iPhone app reporting the end of the call resumes at once`() {
        connect()
        phoneCall(2)
        assertYields()
        iPhone.reportCall(AncsConstants.CALL_STATE_ENDED)
        assertResumes()
    }

    /** 每次連線的通知編號都從頭開始，前一次的來電不能算到新的通知上。 */
    @Test
    fun `calls from the previous connection are forgotten`() {
        connect()
        phoneCall(2)
        phoneCall(3, ACTIVE)
        textCall(5)
        reconnect()
        assertResumes()
        textCall(2)
        assertYields()
        seconds(5 * MINUTE)
        assertResumes()
    }

    // endregion
}
