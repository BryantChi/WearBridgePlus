package com.wearos.ancsbridge.ancs

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.Bluetooth
import com.wearos.ancsbridge.ble.ReconnectMode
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
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

private const val LINE = "jp.naver.line"
private const val CALL = AncsConstants.CATEGORY_INCOMING_CALL

/** 健康通道接上真正的連線與通知流程。最重要的是：不管它發生什麼事，通知與來電都和沒有它時一樣。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, RecordingGatt::class])
class HealthLinkTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val scope = CoroutineScope(Job() + Dispatchers.Main)

    private val manager: BleConnectionManager get() = ReflectionHelpers.getField(service.get(), "connectionManager")
    private val link: HealthLink? get() = manager.healthLink.value
    private val state get() = AncsService.sharedConnectionState.value
    private val message = byteArrayOf(1, 2, 3)

    init {
        app.onTerminate() // 回覆只能收集一次，App 自己的同步會先收走
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        Bluetooth.reset()
        iPhone = FakeIPhone(app)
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

    private fun send(action: String) {
        service.get().onStartCommand(Intent(action), 0, 0)
        idle()
    }

    private fun seconds(seconds: Double) = idleFor(Duration.ofMillis((seconds * 1000).toLong()))

    /** 剛連上，還沒輪到音樂控制與健康服務。 */
    private fun link() {
        service.create()
        send(AncsService.ACTION_START)
        iPhone.accept()
        assertConnected()
    }

    private fun connect(): HealthLink {
        link()
        seconds(5.0)
        return checkNotNull(link) { "no health link" }.also { Bluetooth.operations.clear() }
    }

    private fun reconnect() {
        iPhone.dropLink()
        seconds(5.0)
        iPhone.accept()
        assertConnected()
        seconds(5.0)
    }

    private fun assertConnected() = assertTrue("$state", state is ConnectionState.Connected)

    private fun HealthLink.sending(): Deferred<Boolean> = scope.async { send(message) }.also { idle() }

    private fun Deferred<Boolean>.assertReturns(expected: Boolean) {
        assertTrue("still waiting", isCompleted)
        assertEquals(expected, getCompleted())
    }

    private fun assertStillNotified(uid: Int = 77) {
        iPhone.notify(uid)
        assertEquals("asked for the message", uid, iPhone.lastReadUid)
        iPhone.answer(uid, LINE, "小明", "還在嗎 $uid")
        iPhone.answerAppName(LINE, "LINE")
        seconds(3.0)
        assertEquals("還在嗎 $uid", app.messages.last().message)
    }

    // region 提供

    @Test
    fun `the replies are subscribed after notifications and music`() {
        connectAndList().let { operations ->
            val subscriptions = operations.filter { it.startsWith("subscribe") }
            assertEquals(
                listOf("data source", "notification source", "remote command", "entity update", "health reply"),
                subscriptions.map { it.removePrefix("subscribe ") }
            )
            assertEquals("found in the same discovery", 1, operations.count { it == "discover" })
        }
        assertNotNull(link)
    }

    /** 系統剛好在音樂控制等著重試時有空，也不能插隊。 */
    @Test
    fun `the health service does not jump the queue while music waits for another try`() {
        link()
        Bluetooth.holdsResults = true
        seconds(2.1)
        assertEquals("subscribe remote command", Bluetooth.operations.last { it.startsWith("subscribe") })
        Bluetooth.report(staysBusy = true) // 下一個訂閱被拒絕，0.3 秒後才重試
        Bluetooth.holdsResults = false
        Bluetooth.isBusy = false
        seconds(5.0)
        assertEquals(
            listOf("subscribe entity update", "subscribe health reply"),
            Bluetooth.operations.filter { it.startsWith("subscribe") }.takeLast(2)
        )
    }

    private fun connectAndList(): List<String> {
        link()
        seconds(5.0)
        return Bluetooth.operations.toList()
    }

    /** 健康服務只多了登記與訂閱，沒有要求更快的連線，也沒有多找一次服務。 */
    @Test
    fun `the health service adds nothing but its own subscription`() {
        val own = listOf("register health reply", "subscribe health reply")
        val operations = connectAndList()
        assertEquals(own, operations.filter { "health" in it })
        assertEquals(
            listOf("mtu 512", "discover") +
                listOf("data source", "notification source", "remote command", "entity update")
                    .flatMap { listOf("register $it", "subscribe $it") } + List(2) { "write entity update type 2" },
            operations - own.toSet()
        )
    }

    @Test
    fun `there is no health link before the iPhone is paired`() {
        iPhone.notPairedYet()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        service.get().onStartCommand(
            Intent(AncsService.ACTION_CONNECT).putExtra(AncsService.EXTRA_DEVICE_ADDRESS, iPhone.device.address), 0, 0
        )
        idle()
        iPhone.accept()
        seconds(30.0)
        assertTrue("$state", state is ConnectionState.Bonding)
        assertNull(link)
        assertTrue(Bluetooth.operations.none { "health" in it })
        iPhone.acceptPairing()
        seconds(5.0)
        assertNotNull(link)
    }

    @Test
    fun `an iPhone without music control still gets a health link`() {
        iPhone.offersMusic = false
        connect()
    }

    /** 剛連上時通知最多，訂閱也要占用藍牙。 */
    @Test
    fun `the replies are not subscribed while a message is being read`() {
        link()
        iPhone.notify(uid = 1)
        seconds(2.5) // 沒有回應，會再讀兩次
        assertNull(link)
        assertFalse("subscribe health reply" in Bluetooth.operations)
        assertTrue("others are not held up", "subscribe entity update" in Bluetooth.operations)
        seconds(60.0)
        assertNotNull(link)
    }

    /** 小米 Watch 5 可能回報兩次（2026-12-30 整理的實機紀錄）。 */
    @Test
    fun `the limit follows the last successful MTU`() {
        Bluetooth.mtuReports = listOf(495 to BluetoothGatt.GATT_SUCCESS, 512 to BluetoothGatt.GATT_SUCCESS)
        assertEquals(509, connect().maxMessageBytes)
        Bluetooth.mtuReports = listOf(495 to BluetoothGatt.GATT_SUCCESS, 498 to 1)
        reconnect()
        assertEquals(492, link?.maxMessageBytes)
        Bluetooth.mtuReports = listOf(498 to 1)
        reconnect()
        assertEquals(20, link?.maxMessageBytes)
    }

    // endregion

    // region 讓路

    @Test
    fun `nothing is sent until every message is read, retries included`() {
        val link = connect()
        iPhone.notify(uid = 1)
        val sending = link.sending()
        seconds(5.5) // 第一次沒有回應，正在等重試
        assertEquals(0, Bluetooth.uploads.size)
        seconds(0.6)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals(0, Bluetooth.uploads.size)
        seconds(1.0)
        sending.assertReturns(true)
        assertEquals(1, app.messages.size)
    }

    @Test
    fun `nothing is sent from the first ring to the end of the call`() {
        val link = connect()
        iPhone.notify(uid = 2, category = CALL)
        iPhone.answer(2, "com.apple.mobilephone", "小明", "來電")
        val sending = link.sending()
        seconds(10.0)
        iPhone.notify(uid = 2, event = AncsConstants.EVENT_ID_MODIFIED, category = CALL) // 在 iPhone 接聽
        iPhone.answer(2, "com.apple.mobilephone", "小明", "來電")
        seconds(10.0)
        assertEquals(0, Bluetooth.uploads.size)
        iPhone.remove(uid = 2, category = CALL)
        seconds(1.0)
        sending.assertReturns(true)
    }

    /** iOS 27：接聽後，來電的通知會消失，換成「通話中」的另一則。 */
    @Test
    fun `nothing is sent while a call is in progress as its own notification`() {
        val link = connect()
        iPhone.notify(uid = 2, category = CALL)
        iPhone.answer(2, "com.apple.mobilephone", "小明", "來電")
        iPhone.remove(uid = 2, category = CALL)
        iPhone.notify(uid = 3, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        iPhone.answer(3, "com.apple.mobilephone", "小明", "通話中")
        iPhone.answerAppName("com.apple.mobilephone", "電話")
        seconds(2.0)
        val sending = link.sending()
        seconds(20.0)
        assertEquals(0, Bluetooth.uploads.size)
        iPhone.remove(uid = 3, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        seconds(1.0)
        sending.assertReturns(true)
    }

    @Test
    fun `a message that arrives during a write is read right after it`() {
        val link = connect()
        Bluetooth.holdsResults = true
        link.sending()
        iPhone.notify(uid = 1)
        assertEquals("the system is still busy", listOf("write health upload type 1"), Bluetooth.operations)
        Bluetooth.holdsResults = false
        Bluetooth.report()
        seconds(0.3)
        assertEquals(1, iPhone.lastReadUid)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals("晚上吃什麼？", app.messages.single().message)
    }

    // endregion

    // region 失敗只影響健康通道

    private fun assertUntouched(attempts: Int) {
        assertConnected()
        assertEquals("connection attempts", attempts, iPhone.connectionAttempts)
        assertEquals("open links", 1, iPhone.openLinks)
        assertEquals("advertisements", 0, iPhone.advertisements)
        val disturbing = listOf("discover", "disconnect", "close", "subscribe data source", "subscribe notification source")
        assertEquals(emptyList<String>(), Bluetooth.operations.filter { it in disturbing })
        assertStillNotified()
    }

    @Test
    fun `a refused subscription leaves the connection alone`() {
        Bluetooth.healthSubscriptionResult = BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION
        link()
        Bluetooth.operations.clear()
        seconds(5.0)
        assertTrue("subscribe health reply" in Bluetooth.operations)
        seconds(90.0)
        assertNull(link)
        assertUntouched(attempts = 1)
    }

    @Test
    fun `failed and unanswered writes leave the connection alone`() {
        val link = connect()
        Bluetooth.holdsResults = true
        val failed = link.sending()
        Bluetooth.report(BluetoothGatt.GATT_FAILURE)
        idle()
        failed.assertReturns(false)
        val unanswered = link.sending()
        seconds(10.5)
        unanswered.assertReturns(false)
        Bluetooth.holdsResults = false
        Bluetooth.report()
        assertUntouched(attempts = 1)
        link.sending().assertReturns(true)
    }

    /** 沒有人攔截的例外，在手錶上會讓整個 App 閃退，通知也跟著中斷。 */
    private fun assertNoCrash(block: () -> Unit) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val crashes = mutableListOf<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        try {
            block()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
        assertEquals(emptyList<Throwable>(), crashes)
    }

    @Test
    fun `a subscription that throws crashes nothing and leaves the connection alone`() {
        Bluetooth.healthWritesThrow = true
        link()
        Bluetooth.operations.clear()
        assertNoCrash { seconds(90.0) }
        assertNull(link)
        assertUntouched(attempts = 1)
    }

    @Test
    fun `a write that throws crashes nothing and leaves the connection alone`() {
        val link = connect()
        Bluetooth.healthWritesThrow = true
        assertNoCrash {
            val sending = link.sending()
            seconds(60.5)
            sending.assertReturns(false)
        }
        assertUntouched(attempts = 1)
        Bluetooth.healthWritesThrow = false
        link.sending().assertReturns(true)
    }

    /** iPhone App 比連線晚開。為了它重新找服務的話，那段時間的通知可能會不見。 */
    @Test
    fun `a health service that appears later is used from the next connection on`() {
        iPhone.offersHealth = false
        link()
        seconds(5.0)
        Bluetooth.operations.clear()
        iPhone.startOfferingHealth()
        seconds(90.0)
        assertNull(link)
        assertUntouched(attempts = 1)
        reconnect()
        assertNotNull(link)
    }

    @Test
    fun `restarting the iPhone app changes nothing until the next connection`() {
        val before = connect()
        iPhone.startOfferingHealth()
        seconds(90.0)
        assertSame(before, link)
        assertUntouched(attempts = 1)
        reconnect()
        assertNotNull(link)
        assertNotSame(before, link)
    }

    // endregion

    // region 作廢

    private fun assertEndsWhen(isFollowedByNewLink: Boolean = false, happens: () -> Unit) {
        val old = connect()
        val collecting = scope.launch { old.incoming.collect { } }
        Bluetooth.holdsResults = true
        val written = old.sending()
        val waiting = old.sending()
        assertEquals(1, Bluetooth.uploads.size)
        Bluetooth.holdsResults = false
        Bluetooth.isBusy = false
        happens()
        idle()
        assertTrue("replies ended", collecting.isCompleted && !collecting.isCancelled)
        written.assertReturns(false)
        waiting.assertReturns(false)
        old.sending().assertReturns(false)
        if (!isFollowedByNewLink) assertNull(link)
        assertNotSame(old, link)
        assertEquals(1, Bluetooth.uploads.size)
    }

    @Test
    fun `the link ends when the connection drops`() = assertEndsWhen { iPhone.dropLink() }

    @Test
    fun `the link ends when the user disconnects`() = assertEndsWhen { send(AncsService.ACTION_DISCONNECT) }

    @Test
    fun `the link ends when Bluetooth is turned off`() = assertEndsWhen {
        app.sendBroadcast(
            Intent(BluetoothAdapter.ACTION_STATE_CHANGED).putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF)
        )
    }

    @Test
    fun `the link ends when another iPhone is connected`() = assertEndsWhen { manager.connect(iPhone.stranger) }

    @Test
    fun `the link ends with the service`() {
        Bluetooth.reportsOwnDisconnect = false
        assertEndsWhen { manager.destroy() }
    }

    private fun bondsAgain() = app.sendBroadcast(
        Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            .putExtra(BluetoothDevice.EXTRA_DEVICE, iPhone.paired)
            .putExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_BONDED)
            .putExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.BOND_BONDING)
    )

    /** 重新配對後會在同一條連線上重新訂閱，前一個物件的訂閱已經沒有用了。 */
    @Test
    fun `the link ends when the iPhone is paired again, and a new one follows`() {
        assertEndsWhen { bondsAgain() }
        seconds(5.0)
        assertConnected()
        checkNotNull(link).sending().assertReturns(true)
    }

    @Test
    fun `a late reply and a late result from the old connection do not reach the new link`() {
        connect()
        val oldCallback = iPhone.link.gattCallback
        val oldGatt = ReflectionHelpers.getField<BluetoothGatt>(iPhone.link, "real")
        val health = oldGatt.getService(AncsConstants.HEALTH_SERVICE_UUID)
        reconnect()
        val new = checkNotNull(link)
        val received = mutableListOf<List<Byte>>()
        scope.launch { new.incoming.collect { received += it.toList() } }
        Bluetooth.holdsResults = true
        val sending = new.sending()

        oldCallback.onCharacteristicChanged(oldGatt, health.getCharacteristic(AncsConstants.HEALTH_REPLY_UUID), message)
        oldCallback.onCharacteristicWrite(
            oldGatt, health.getCharacteristic(AncsConstants.HEALTH_UPLOAD_UUID), BluetoothGatt.GATT_SUCCESS
        )
        oldCallback.onMtuChanged(oldGatt, 100, BluetoothGatt.GATT_SUCCESS)
        idle()
        assertEquals(emptyList<List<Byte>>(), received)
        assertFalse(sending.isCompleted)
        assertEquals(509, new.maxMessageBytes)

        iPhone.replyToHealth(7)
        assertEquals(listOf(listOf<Byte>(7)), received)
    }

    /**
     * 健康訂閱的結果與其他訂閱無關。當成別人的，還在等重試的那一筆就會被插隊，順序跟著改變。
     * 真正會發生的是舊連線的結果晚到，這時新的連線正在訂閱音樂控制。
     */
    @Test
    fun `a late subscription result does not disturb the other subscriptions`() {
        connect()
        val oldCallback = iPhone.link.gattCallback
        val oldGatt = ReflectionHelpers.getField<BluetoothGatt>(iPhone.link, "real")
        val subscription = oldGatt.getService(AncsConstants.HEALTH_SERVICE_UUID)
            .getCharacteristic(AncsConstants.HEALTH_REPLY_UUID).getDescriptor(AncsConstants.CCCD_UUID)
        iPhone.dropLink()
        seconds(5.0)
        iPhone.accept()
        seconds(1.4)
        Bluetooth.operations.clear()
        Bluetooth.isBusy = true
        seconds(0.2) // 第一筆被拒絕，0.3 秒後才重試
        Bluetooth.isBusy = false
        oldCallback.onDescriptorWrite(oldGatt, subscription, BluetoothGatt.GATT_SUCCESS)
        seconds(5.0)
        assertEquals(
            listOf("subscribe remote command", "subscribe entity update", "subscribe health reply"),
            Bluetooth.operations.filter { it.startsWith("subscribe") }
        )
    }

    // endregion

    // region 系統又回報一次找到的服務

    @Test
    fun `the link still works when the same services are reported again`() {
        val before = connect()
        val received = mutableListOf<List<Byte>>()
        scope.launch { before.incoming.collect { received += it.toList() } }
        iPhone.reportsServicesAgain(isEmpty = false)
        seconds(5.0)
        assertSame(before, link)
        iPhone.replyToHealth(7)
        assertEquals(listOf(listOf<Byte>(7)), received)
        before.sending().assertReturns(true)
        assertStillNotified()
    }

    private fun operationsAfterAnEmptyList(offersHealth: Boolean): List<String> {
        iPhone.offersHealth = offersHealth
        link()
        seconds(5.0)
        Bluetooth.operations.clear()
        iPhone.reportsServicesAgain(isEmpty = true)
        assertNull(link)
        seconds(90.0)
        return Bluetooth.operations.toList()
    }

    @Test
    fun `an empty list of services gives up the health link only`() {
        // 沒有健康服務時的操作，和加入健康通道之前（b1caa76）相同
        assertEquals(EMPTY_LIST_OPERATIONS, operationsAfterAnEmptyList(offersHealth = true))
    }

    @Test
    fun `an empty list of services without the health service`() {
        assertEquals(EMPTY_LIST_OPERATIONS, operationsAfterAnEmptyList(offersHealth = false))
    }

    // endregion

    @Test
    fun `no log line holds what was sent or received`() {
        val link = connect()
        ShadowLog.clear()
        val secret = "祕密7351".toByteArray()
        scope.launch { link.send(secret) }
        idle()
        iPhone.replyToHealth(*secret)
        seconds(1.0)
        val log = ShadowLog.getLogs().map { it.msg }
        assertTrue("health was logged", ShadowLog.getLogs().any { it.tag == "HealthChannel" })
        val written = listOf(
            "祕密", "7351", secret.joinToString("") { "%02X".format(it) }, secret.joinToString("") { it.toString() }
        )
        log.forEach { line ->
            val squeezed = line.filter { it.isLetterOrDigit() || it == '-' }.uppercase()
            assertTrue(line, written.none { it in line || it in squeezed })
        }
    }

    private companion object {
        val EMPTY_LIST_OPERATIONS = listOf("discover")
    }
}
