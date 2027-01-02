package com.wearos.ancsbridge.ams

import android.Manifest
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.Intent
import android.os.DeadObjectException
import android.os.SystemClock
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ancs.FakeIPhone
import com.wearos.ancsbridge.ancs.TrackingBluetoothManager
import com.wearos.ancsbridge.ancs.idle
import com.wearos.ancsbridge.ancs.idleFor
import com.wearos.ancsbridge.ancs.message
import com.wearos.ancsbridge.ancs.messages
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBluetoothGatt
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.UUID

private const val LINE = "jp.naver.line"

/** 一直被拒絕時，八次寫入各在第幾毫秒送出。 */
private val EVERY_ATTEMPT = listOf(0L, 150, 450, 900, 1_500, 2_250, 3_150, 4_200)

private val TRACK = listOf<Byte>(2, 0, 1, 2, 3)
private val PLAYER = listOf<Byte>(0, 0, 1, 2)

/**
 * 音樂控制的寫入。系統的藍牙程序當掉時，新版的寫入函式會丟出例外；沒有攔截的話整個 App 會閃退，
 * 通知也跟著中斷。應該當成被拒絕：等一下再試，次數用完就放棄。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, MusicGatt::class])
class AmsWriteTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private var isServiceRunning = false
    private val state get() = AncsService.sharedConnectionState.value
    private val music get() = ReflectionHelpers.getField<BleConnectionManager>(service.get(), "connectionManager").ams

    /** 協程裡沒有攔截的例外。真的手錶上，任何一個都會讓 App 閃退；測試裡不記下來就會被忽略。 */
    private val crashes = mutableListOf<Throwable>()
    private val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        iPhone = FakeIPhone(app)
    }

    @Before
    fun watchForCrashes() {
        MusicWrites.reset()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
    }

    @After
    fun stop() {
        if (isServiceRunning) service.destroy()
        idle()
        Thread.setDefaultUncaughtExceptionHandler(previousHandler)
    }

    private fun assertNoCrash() = assertEquals("the app crashed", emptyList<Throwable>(), crashes)

    private fun pass(ms: Long) = idleFor(Duration.ofMillis(ms))

    /** 連上有音樂服務的 iPhone，並等音樂控制設定完成。 */
    private fun connect() {
        service.create()
        isServiceRunning = true
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.link.addDiscoverableService(musicService())
        iPhone.accept()
        assertTrue("$state", state is ConnectionState.Connected)
        pass(15_000)
    }

    /** 連線沒有受影響，之後的通知照常收到。 */
    private fun assertStillWorking() {
        assertNoCrash()
        assertTrue("$state", state is ConnectionState.Connected)
        assertEquals("the link was replaced", 1, iPhone.connectionAttempts)
        assertEquals(1, iPhone.openLinks)
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals(listOf("晚上吃什麼？"), app.messages.map { it.message })
        assertNoCrash()
    }

    /** 送出一個指令，回傳每一次寫入是在幾毫秒後送出的。 */
    private fun send(command: Int, waitMs: Long = 10_000): List<Long> {
        MusicWrites.attempts.clear()
        val start = SystemClock.uptimeMillis()
        music.sendCommand(command)
        pass(waitMs)
        assertNoCrash()
        assertTrue(MusicWrites.attempts.all { it.value == listOf(command.toByte()) })
        return MusicWrites.attempts.map { it.at - start }
    }

    // region 藍牙程序當掉

    @Test
    fun `a command sent while Bluetooth crashes does not take the app down`() {
        connect()
        MusicWrites.usual = Outcome.CRASH
        send(AmsConstants.CMD_NEXT_TRACK)
        assertStillWorking()
    }

    /** Android 14 丟出的是另一個型別，同樣是 RuntimeException 的子類別。 */
    @Test
    fun `the exception of Android 14 does not take the app down either`() {
        connect()
        val type = Class.forName("android.os.DeadSystemRuntimeException")
        MusicWrites.crash = type.getDeclaredConstructor().newInstance() as RuntimeException
        MusicWrites.usual = Outcome.CRASH
        assertEquals(EVERY_ATTEMPT, send(AmsConstants.CMD_NEXT_TRACK))
        assertStillWorking()
    }

    @Test
    fun `a Bluetooth crash while music control is set up does not take the app down`() {
        MusicWrites.usual = Outcome.CRASH
        connect()
        assertNoCrash()
        assertEquals(List(8) { TRACK } + List(8) { PLAYER }, MusicWrites.attempts.map { it.value })
        assertStillWorking()
    }

    @Test
    fun `a command is given up after the usual attempts and the next one works again`() {
        connect()
        MusicWrites.usual = Outcome.CRASH
        assertEquals(EVERY_ATTEMPT, send(AmsConstants.CMD_NEXT_TRACK))
        MusicWrites.usual = Outcome.ACCEPT
        assertEquals(listOf(0L), send(AmsConstants.CMD_PAUSE))
    }

    @Test
    fun `a single failure is made up for by the next attempt`() {
        connect()
        MusicWrites.planned += Outcome.CRASH
        assertEquals(listOf(0L, 150L), send(AmsConstants.CMD_NEXT_TRACK))
    }

    // endregion

    // region 取消

    private val job = Job()

    /** 直接使用 [AmsClient]：服務裡的那一個不會取消。 */
    private fun sendAlone() {
        val device = app.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("00:11:22:33:44:55")
        val gatt = ShadowBluetoothGatt.newInstance(device)
        shadowOf(gatt).gattCallback = object : BluetoothGattCallback() {}
        shadowOf(gatt).addDiscoverableService(musicService())
        gatt.discoverServices()
        AmsClient(CoroutineScope(job + Dispatchers.Main)) { gatt }.run {
            attach(gatt)
            sendCommand(AmsConstants.CMD_NEXT_TRACK)
        }
        idle()
        assertNoCrash()
        assertEquals(1, MusicWrites.attempts.size)
    }

    private fun assertCancelStopsIt() {
        val sending = job.children.single()
        job.cancel()
        pass(10_000)
        assertTrue(sending.isCancelled)
        assertEquals("written again after being cancelled", 1, MusicWrites.attempts.size)
        assertNoCrash()
    }

    @Test
    fun `cancelling while waiting for the next attempt ends it`() {
        MusicWrites.usual = Outcome.CRASH
        sendAlone()
        assertCancelStopsIt()
    }

    @Test
    fun `cancelling while waiting for the answer ends it`() {
        MusicWrites.usual = Outcome.NO_ANSWER
        sendAlone()
        assertCancelStopsIt()
    }

    // endregion

    // region 平常的寫入

    @Test
    fun `an accepted write is sent once`() {
        connect()
        assertEquals(listOf(TRACK, PLAYER), MusicWrites.attempts.map { it.value })
        assertEquals(listOf(0L), send(AmsConstants.CMD_NEXT_TRACK))
    }

    @Test
    fun `a rejected write is retried and given up as before`() {
        connect()
        MusicWrites.usual = Outcome.REJECT
        assertEquals(EVERY_ATTEMPT, send(AmsConstants.CMD_NEXT_TRACK))
        MusicWrites.usual = Outcome.ACCEPT
        MusicWrites.planned += Outcome.REJECT
        assertEquals(listOf(0L, 150L), send(AmsConstants.CMD_PAUSE))
    }

    /** 已經送出的不重送，否則可能連跳兩首；下一個指令要等 3 秒。 */
    @Test
    fun `a write without an answer is not sent again`() {
        connect()
        MusicWrites.usual = Outcome.NO_ANSWER
        val start = SystemClock.uptimeMillis()
        assertEquals(listOf(0L), send(AmsConstants.CMD_NEXT_TRACK, waitMs = 0))
        music.sendCommand(AmsConstants.CMD_PAUSE)
        pass(10_000)
        assertEquals(listOf(0L, 3_000L), MusicWrites.attempts.map { it.at - start })
    }

    // endregion
}

internal fun musicService() = BluetoothGattService(AmsConstants.AMS_SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
    listOf(AmsConstants.REMOTE_COMMAND_UUID, AmsConstants.ENTITY_UPDATE_UUID).forEach { addCharacteristic(musicCharacteristic(it)) }
}

private fun musicCharacteristic(uuid: UUID) = BluetoothGattCharacteristic(
    uuid,
    BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_WRITE,
    BluetoothGattCharacteristic.PERMISSION_WRITE
).apply {
    addDescriptor(BluetoothGattDescriptor(AncsConstants.CCCD_UUID, BluetoothGattDescriptor.PERMISSION_WRITE))
}

internal enum class Outcome {
    ACCEPT,
    REJECT,

    /** 系統收下了，但一直沒有回報結果。 */
    NO_ANSWER,

    /** 系統的藍牙程序當掉。 */
    CRASH
}

internal class Attempt(val at: Long, val value: List<Byte>)

/** 音樂控制的每一次寫入，以及系統怎麼回應。測試之間不會自動清空，要先呼叫 [reset]。 */
internal object MusicWrites {
    val attempts = mutableListOf<Attempt>()

    /** 接下來幾次的結果；用完後都是 [usual]。 */
    val planned = ArrayDeque<Outcome>()
    var usual = Outcome.ACCEPT

    /** 和 Android 15、16 丟出的型別相同。換成更明確的型別，就測不出攔截的型別對不對。 */
    var crash = RuntimeException(DeadObjectException())

    fun reset() {
        attempts.clear()
        planned.clear()
        usual = Outcome.ACCEPT
        crash = RuntimeException(DeadObjectException())
    }
}

/** 只有音樂控制用新版的寫入函式，其他寫入都和 Robolectric 內建的相同。 */
@Implements(BluetoothGatt::class)
class MusicGatt : ShadowBluetoothGatt() {

    @Implementation
    public override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic, value: ByteArray, writeType: Int): Int {
        MusicWrites.attempts += Attempt(SystemClock.uptimeMillis(), value.toList())
        return when (MusicWrites.planned.removeFirstOrNull() ?: MusicWrites.usual) {
            Outcome.ACCEPT -> super.writeCharacteristic(characteristic, value, writeType)
            Outcome.REJECT -> BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY
            Outcome.NO_ANSWER -> BluetoothStatusCodes.SUCCESS
            Outcome.CRASH -> throw MusicWrites.crash
        }
    }
}
