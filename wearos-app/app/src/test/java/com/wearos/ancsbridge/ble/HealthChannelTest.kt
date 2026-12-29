package com.wearos.ancsbridge.ble

import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import com.wearos.ancsbridge.ancs.idle
import com.wearos.ancsbridge.ancs.idleFor
import com.wearos.ancsbridge.health.sync.HealthLink
import kotlinx.coroutines.CancellationException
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothGatt
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.UUID

/** 健康通道本身。接上連線流程之後的行為在 HealthLinkTest。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [RecordingGatt::class])
class HealthChannelTest {

    private val scope = CoroutineScope(Job() + Dispatchers.Main)
    private var mayWrite = true
    private val channel = HealthChannel(scope) { mayWrite }
    private val link get() = channel.link.value

    init {
        Bluetooth.reset()
    }

    @After
    fun stop() = scope.cancel()

    // region 模擬的連線

    private fun characteristic(uuid: UUID, handle: Int, canSubscribe: Boolean = true) = BluetoothGattCharacteristic(
        uuid,
        BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
        BluetoothGattCharacteristic.PERMISSION_WRITE
    ).apply {
        ReflectionHelpers.setField(this, "mInstance", handle) // 系統用這個編號（handle）決定寫到哪裡
        if (canSubscribe) addDescriptor(BluetoothGattDescriptor(AncsConstants.CCCD_UUID, BluetoothGattDescriptor.PERMISSION_WRITE))
    }

    private fun health(
        hasUpload: Boolean = true, hasReply: Boolean = true, canSubscribe: Boolean = true, handle: Int = 40
    ) = BluetoothGattService(AncsConstants.HEALTH_SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
        if (hasUpload) addCharacteristic(characteristic(AncsConstants.HEALTH_UPLOAD_UUID, handle))
        if (hasReply) addCharacteristic(characteristic(AncsConstants.HEALTH_REPLY_UUID, handle + 2, canSubscribe))
    }

    private val unrelated = BluetoothGattService(UUID(0, 1), BluetoothGattService.SERVICE_TYPE_PRIMARY)
    private val BluetoothGatt.shadow get() = Shadow.extract<ShadowBluetoothGatt>(this)

    private fun newGatt() = ShadowBluetoothGatt.newInstance(
        RuntimeEnvironment.getApplication().getSystemService(BluetoothManager::class.java).adapter
            .getRemoteDevice("00:11:22:33:AA:BB")
    ).apply {
        shadow.gattCallback = object : BluetoothGattCallback() {
            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                channel.onDescriptorWritten(gatt, descriptor, status)
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
                channel.onWritten(gatt, characteristic.uuid, status)
        }
    }

    /** 重新讀出服務清單。每一次，系統都會換成新的物件。 */
    private fun BluetoothGatt.offers(service: BluetoothGattService?) {
        shadow.addDiscoverableService(unrelated)
        getService(AncsConstants.HEALTH_SERVICE_UUID)?.let(shadow::removeDiscoverableService)
        if (service != null) {
            shadow.addDiscoverableService(service)
            service.characteristics.forEach(shadow::allowCharacteristicNotification)
        }
        discoverServices()
        Bluetooth.operations.clear()
    }

    /** 連上，並找過服務；還沒訂閱。 */
    private fun connect(service: BluetoothGattService? = health(), mtu: Int? = 512): BluetoothGatt {
        val gatt = newGatt()
        channel.onConnected(gatt)
        if (mtu != null) channel.onMtuChanged(gatt, mtu, BluetoothGatt.GATT_SUCCESS)
        gatt.offers(service)
        channel.find(gatt)
        return gatt
    }

    private fun subscribe() {
        channel.found?.subscribe()
        idle()
    }

    private fun connectFully(mtu: Int? = 512) = connect(mtu = mtu).also {
        subscribe()
        assertNotNull("health link", link)
    }

    private fun BluetoothGatt.reply(vararg bytes: Byte) = channel.onReply(this, bytes)

    // endregion

    private val message = byteArrayOf(1, 2, 3)
    private val uploads get() = Bluetooth.uploads.map { it.toList() }

    private fun send(bytes: ByteArray = message, over: HealthLink = checkNotNull(link)): Deferred<Boolean> =
        scope.async { over.send(bytes) }.also { idle() }

    private fun Deferred<Boolean>.assertReturns(expected: Boolean) {
        assertTrue("still waiting", isCompleted)
        assertEquals(expected, getCompleted())
    }

    private fun seconds(seconds: Double) = idleFor(Duration.ofMillis((seconds * 1000).toLong()))

    /** 開始收集，結果隨時可以看。 */
    private class Received(val replies: MutableList<List<Byte>> = mutableListOf()) {
        lateinit var job: Job
    }

    private fun collect(from: HealthLink = checkNotNull(link)) = Received().also { received ->
        received.job = scope.launch { from.incoming.collect { received.replies += it.toList() } }
        idle()
    }

    // region 什麼時候提供

    @Test
    fun `the link appears only after the replies are subscribed`() {
        Bluetooth.holdsResults = true
        connect()
        assertNull(link)
        subscribe()
        assertEquals(listOf("register health reply", "subscribe health reply"), Bluetooth.operations)
        assertNull(link)
        Bluetooth.report()
        assertNotNull(link)
    }

    @Test
    fun `without a complete health service there is no link and nothing is sent`() {
        listOf(null, health(hasUpload = false), health(hasReply = false), health(canSubscribe = false)).forEach {
            connect(it)
            subscribe()
            seconds(120.0)
            assertNull(link)
            assertEquals(emptyList<String>(), Bluetooth.operations)
        }
    }

    /** 訂閱也是一筆寫入。剛連上時，通知最多。 */
    @Test
    fun `subscribing waits for notifications and calls as long as it takes`() {
        mayWrite = false
        connect()
        subscribe()
        seconds(600.0)
        assertFalse("subscribe health reply" in Bluetooth.operations)
        mayWrite = true
        seconds(1.0)
        assertNotNull(link)
    }

    @Test
    fun `subscribing is tried again while the system is busy`() {
        Bluetooth.isBusy = true
        connect()
        subscribe()
        assertNull(link)
        Bluetooth.isBusy = false
        seconds(1.0)
        assertNotNull(link)
    }

    @Test
    fun `a subscription that throws is tried again`() {
        Bluetooth.healthWritesThrow = true
        connect()
        subscribe()
        seconds(5.0)
        assertNull(link)
        Bluetooth.healthWritesThrow = false
        seconds(1.0)
        assertNotNull(link)
    }

    @Test
    fun `a refused subscription gives up the health link only`() {
        Bluetooth.holdsResults = true
        connect()
        subscribe()
        Bluetooth.report(BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION)
        seconds(120.0)
        assertNull(link)
        assertEquals(listOf("register health reply", "subscribe health reply"), Bluetooth.operations)
    }

    @Test
    fun `a link dropped while waiting to subscribe never subscribes`() {
        mayWrite = false
        connect()
        subscribe()
        channel.drop()
        mayWrite = true
        seconds(120.0)
        assertFalse("subscribe health reply" in Bluetooth.operations)
        assertNull(link)
    }

    @Test
    fun `other subscriptions are left to the caller`() {
        val gatt = connectFully()
        val other = characteristic(AncsConstants.DATA_SOURCE_UUID, handle = 10)
        assertFalse(channel.onDescriptorWritten(gatt, other.descriptors.single(), BluetoothGatt.GATT_SUCCESS))
    }

    // endregion

    // region 單次上限

    @Test
    fun `the limit is what fits in one write`() {
        listOf(null to 20, 23 to 20, 141 to 138, 142 to 139, 512 to 509, 517 to 512).forEach { (mtu, limit) ->
            connectFully(mtu)
            assertEquals("mtu $mtu", limit, link?.maxMessageBytes)
        }
    }

    /** 小米 Watch 5 實測（2026-12-30 整理）：同一次連線可能回報兩次，第二次不一定成功。 */
    @Test
    fun `the last successful MTU counts`() {
        val gatt = connect(mtu = 495)
        channel.onMtuChanged(gatt, 512, BluetoothGatt.GATT_SUCCESS)
        subscribe()
        assertEquals(509, link?.maxMessageBytes)
    }

    @Test
    fun `a failed MTU request does not replace the earlier one`() {
        val gatt = connect(mtu = 495)
        channel.onMtuChanged(gatt, 498, 1)
        subscribe()
        assertEquals(492, link?.maxMessageBytes)
    }

    @Test
    fun `a new connection does not inherit the MTU`() {
        val old = connectFully(mtu = 512)
        connectFully(mtu = null)
        assertEquals(20, link?.maxMessageBytes)
        channel.onMtuChanged(old, 512, BluetoothGatt.GATT_SUCCESS)
        assertEquals(20, link?.maxMessageBytes)
    }

    @Test
    fun `a message over the limit is not written`() {
        connectFully(mtu = 100)
        send(ByteArray(98)).assertReturns(false)
        assertEquals(0, uploads.size)
        send(ByteArray(97)).assertReturns(true)
        assertEquals(1, uploads.size)
    }

    // endregion

    // region 送出

    /** 需回應的寫入在 iPhone 沒有回應時，會拖住通知，30 秒後還會切斷連線。 */
    @Test
    fun `messages are written without asking for a response`() {
        connectFully()
        Bluetooth.operations.clear()
        send().assertReturns(true)
        assertEquals(listOf("write health upload type ${BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE}"), Bluetooth.operations)
        assertEquals(listOf(message.toList()), uploads)
    }

    @Test
    fun `sending waits for notifications and calls`() {
        connectFully()
        mayWrite = false
        val sending = send()
        seconds(59.0)
        assertEquals(0, uploads.size)
        mayWrite = true
        seconds(0.9)
        sending.assertReturns(true)
        assertEquals(1, uploads.size)
    }

    @Test
    fun `after a minute without a turn nothing is written`() {
        connectFully()
        mayWrite = false
        val sending = send()
        seconds(59.9)
        assertFalse(sending.isCompleted)
        seconds(0.2)
        sending.assertReturns(false)
        mayWrite = true
        seconds(120.0)
        assertEquals(0, uploads.size)
    }

    @Test
    fun `a write the busy system rejects is tried again`() {
        connectFully()
        Bluetooth.isBusy = true
        val sending = send()
        seconds(5.0)
        assertFalse(sending.isCompleted)
        Bluetooth.isBusy = false
        seconds(1.0)
        sending.assertReturns(true)
        assertEquals(1, uploads.size)
    }

    /** 丟出例外的那一筆不會有回報。留在帳上的話，下一筆的結果會算到它頭上。 */
    @Test
    fun `a write that throws is tried again and leaves nothing behind`() {
        connectFully()
        Bluetooth.healthWritesThrow = true
        val sending = send()
        seconds(5.0)
        assertFalse(sending.isCompleted)
        Bluetooth.healthWritesThrow = false
        Bluetooth.holdsResults = true
        seconds(1.0)
        assertEquals(1, uploads.size)
        Bluetooth.report()
        idle()
        sending.assertReturns(true)
    }

    @Test
    fun `writes that keep throwing fail after a minute`() {
        connectFully()
        Bluetooth.healthWritesThrow = true
        val sending = send()
        seconds(60.5)
        sending.assertReturns(false)
        Bluetooth.healthWritesThrow = false
        send().assertReturns(true)
        assertEquals(1, uploads.size)
    }

    @Test
    fun `cancelling while writes throw is still a cancellation`() {
        connectFully()
        Bluetooth.healthWritesThrow = true
        val sending = send()
        sending.cancel()
        idle()
        assertTrue("${sending.getCompletionExceptionOrNull()}", sending.getCompletionExceptionOrNull() is CancellationException)
        Bluetooth.healthWritesThrow = false
        seconds(120.0)
        assertEquals(0, uploads.size)
    }

    @Test
    fun `a write without a result fails after ten seconds`() {
        connectFully()
        Bluetooth.holdsResults = true
        val sending = send()
        seconds(9.9)
        assertFalse(sending.isCompleted)
        seconds(0.2)
        sending.assertReturns(false)
        assertNotNull("still usable", link)
    }

    @Test
    fun `a failed write says so`() {
        connectFully()
        Bluetooth.holdsResults = true
        val sending = send()
        Bluetooth.report(BluetoothGatt.GATT_FAILURE)
        idle()
        sending.assertReturns(false)
    }

    /** AOSP 14～16 的 att_protocol.cc：壅塞時訊息已經收下，只是要晚一點才送出。 */
    @Test
    fun `a write accepted while the connection is congested counts as written`() {
        connectFully()
        Bluetooth.holdsResults = true
        val sending = send()
        Bluetooth.report(BluetoothGatt.GATT_CONNECTION_CONGESTED)
        idle()
        sending.assertReturns(true)
    }

    @Test
    fun `cancelling before the turn comes means it is never written`() {
        connectFully()
        mayWrite = false
        val sending = send()
        seconds(5.0)
        sending.cancel()
        mayWrite = true
        seconds(120.0)
        assertEquals(0, uploads.size)
    }

    @Test
    fun `a caller that is already cancelled writes nothing`() {
        connectFully()
        val link = checkNotNull(link)
        scope.launch {
            cancel()
            link.send(message)
        }
        seconds(120.0)
        assertEquals(0, uploads.size)
    }

    /** 不看系統忙不忙：回報可能在系統已經有空、App 還沒收到時就被下一則搶先。 */
    @Test
    fun `after cancelling a written message the next one waits for its result`() {
        connectFully()
        Bluetooth.holdsResults = true
        send().cancel()
        Bluetooth.isBusy = false
        val next = send(byteArrayOf(9))
        seconds(5.0)
        assertEquals(1, uploads.size)
        Bluetooth.report()
        seconds(1.0)
        assertEquals(2, uploads.size)
        Bluetooth.report()
        idle()
        next.assertReturns(true)
    }

    @Test
    fun `after cancelling a written message the next one waits ten seconds at most`() {
        connectFully()
        Bluetooth.holdsResults = true
        send().cancel()
        Bluetooth.isBusy = false
        seconds(4.0)
        send(byteArrayOf(9))
        seconds(5.5)
        assertEquals(1, uploads.size)
        seconds(1.0)
        assertEquals(2, uploads.size)
    }

    @Test
    fun `waiting for the previous result counts towards the minute`() {
        connectFully()
        Bluetooth.holdsResults = true
        send().cancel()
        val next = send(byteArrayOf(9)) // 系統一直沒有空
        seconds(59.9)
        assertFalse(next.isCompleted)
        seconds(0.2)
        next.assertReturns(false)
        assertEquals(1, uploads.size)
    }

    @Test
    fun `two messages at once are written one after the other`() {
        connectFully()
        Bluetooth.holdsResults = true
        send()
        Bluetooth.isBusy = false
        send(byteArrayOf(9))
        seconds(2.0)
        assertEquals(1, uploads.size)
    }

    /** 當成下一則的結果的話，第三則會在第二則還沒有結果時就寫入。 */
    @Test
    fun `a result that comes too late is not taken for the next message`() {
        connectFully()
        Bluetooth.holdsResults = true
        val first = send()
        seconds(10.1)
        first.assertReturns(false)
        Bluetooth.isBusy = false // 系統已經收到第一則的結果，但還沒轉交給 App
        val second = send(byteArrayOf(9))
        assertEquals(2, uploads.size)
        Bluetooth.report()
        idle()
        assertFalse("took the late result", second.isCompleted)
        Bluetooth.report()
        idle()
        second.assertReturns(true)
    }

    // endregion

    // region 接收

    @Test
    fun `replies are kept in order until they are collected`() {
        val gatt = connectFully()
        repeat(500) { gatt.reply(it.toByte()) }
        assertEquals(List(500) { listOf(it.toByte()) }, collect().replies)
    }

    @Test
    fun `a reply that comes before the subscription is confirmed is kept`() {
        Bluetooth.holdsResults = true
        val gatt = connect()
        subscribe()
        gatt.reply(7)
        Bluetooth.report()
        assertEquals(listOf(listOf<Byte>(7)), collect().replies)
    }

    @Test
    fun `a reply that comes before the result of the write is kept`() {
        val gatt = connectFully()
        val received = collect()
        Bluetooth.holdsResults = true
        val sending = send()
        gatt.reply(7)
        idle()
        assertFalse(sending.isCompleted)
        assertEquals(listOf(listOf<Byte>(7)), received.replies)
    }

    /** HealthSync 沒有攔截例外，丟出來的話整個 App 會閃退。 */
    @Test
    fun `collecting a second time does not throw`() {
        val gatt = connectFully()
        collect().job.cancel()
        idle()
        val again = collect()
        gatt.reply(7)
        idle()
        assertEquals(listOf(listOf<Byte>(7)), again.replies)
        collect()
        channel.drop()
        idle()
        assertFalse(again.job.isCancelled)
    }

    // endregion

    // region 作廢

    @Test
    fun `dropping ends the replies and every send at once`() {
        connectFully()
        val old = checkNotNull(link)
        val received = collect()
        Bluetooth.holdsResults = true
        val written = send()
        val waiting = send(byteArrayOf(9))
        channel.drop()
        idle()
        assertNull(link)
        written.assertReturns(false)
        waiting.assertReturns(false)
        assertTrue(received.job.isCompleted)
        assertFalse("ended with an exception", received.job.isCancelled)
        send(over = old).assertReturns(false)
        assertEquals(1, uploads.size)
    }

    @Test
    fun `every connection gets its own link`() {
        connectFully()
        val old = checkNotNull(link)
        connectFully()
        assertNotSame(old, link)
        send(over = old).assertReturns(false)
    }

    @Test
    fun `a late reply from the old connection does not reach the new link`() {
        val old = connectFully()
        connectFully()
        old.reply(7)
        assertEquals(emptyList<List<Byte>>(), collect().replies)
    }

    @Test
    fun `a late result from the old connection does not end a write on the new one`() {
        val old = connectFully()
        connectFully()
        Bluetooth.holdsResults = true
        val sending = send()
        channel.onWritten(old, AncsConstants.HEALTH_UPLOAD_UUID, BluetoothGatt.GATT_SUCCESS)
        idle()
        assertFalse(sending.isCompleted)
    }

    @Test
    fun `a late subscription result from the old connection does not make the new link available`() {
        Bluetooth.holdsResults = true
        connect()
        subscribe()
        Bluetooth.isBusy = false
        connect()
        subscribe()
        Bluetooth.report() // 舊連線的
        assertNull(link)
        Bluetooth.report()
        assertNotNull(link)
    }

    /** 重新配對時沿用同一條連線，只看連線分不出來。 */
    @Test
    fun `a reply to the previous link on the same connection does not reach the new link`() {
        val gatt = connectFully()
        channel.drop()
        channel.find(gatt)
        gatt.reply(7)
        subscribe()
        assertEquals(emptyList<List<Byte>>(), collect().replies)
    }

    // endregion

    // region 服務又找了一次（不是健康通道要求的）

    /** 系統會換成新的物件。用物件分辨的話，通道從此收不到回覆，寫入也一直沒有結果。 */
    @Test
    fun `the link survives when the services are listed again`() {
        val gatt = connectFully()
        val before = link
        gatt.offers(health())
        channel.onServicesDiscovered(gatt)
        assertSame(before, link)
        gatt.reply(7)
        assertEquals(listOf(listOf<Byte>(7)), collect().replies)
        send().assertReturns(true)
    }

    @Test
    fun `the link is given up when the health service is gone or has moved`() {
        listOf(null, health(handle = 60)).forEach { listedAgain ->
            val gatt = connectFully()
            val received = collect()
            gatt.offers(listedAgain)
            channel.onServicesDiscovered(gatt)
            idle()
            assertNull(link)
            assertTrue(received.job.isCompleted)
            assertEquals(emptyList<String>(), Bluetooth.operations)
        }
    }

    // endregion

    @Test
    fun `the log holds sizes and status codes only`() {
        ShadowLog.clear()
        val gatt = connectFully()
        val secret = "祕密123".toByteArray()
        send(secret)
        gatt.reply(*secret)
        Bluetooth.holdsResults = true
        send(secret)
        Bluetooth.report(BluetoothGatt.GATT_FAILURE)
        channel.drop()
        idle()
        val log = ShadowLog.getLogs().filter { it.tag == "HealthChannel" }.map { it.msg }
        assertTrue("nothing logged", log.isNotEmpty())
        val hex = secret.joinToString("") { "%02X".format(it) }
        log.forEach { line ->
            val squeezed = line.filter { it.isLetterOrDigit() }.uppercase()
            assertFalse(line, "祕密" in line || "123" in line || hex in squeezed || secret.joinToString("") in squeezed)
        }
    }
}
