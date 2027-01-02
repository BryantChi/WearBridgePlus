package com.wearos.ancsbridge.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import com.wearos.ancsbridge.ancs.ServiceGatt
import com.wearos.ancsbridge.ancs.idle
import com.wearos.ancsbridge.ancs.idleFor
import com.wearos.ancsbridge.ble.SubscriptionReader.State
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothGatt
import java.time.Duration

/** 讀回 iPhone 上的訂閱狀態。讀不到和「關閉」要分得出來。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ServiceGatt::class])
class SubscriptionReaderTest {

    private val scope = CoroutineScope(Dispatchers.Main)
    private val device: BluetoothDevice = RuntimeEnvironment.getApplication()
        .getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("AA:BB:CC:DD:EE:FF")
    private val gatt: BluetoothGatt = ShadowBluetoothGatt.newInstance(device)
    private val link = shadowOf(gatt) as ServiceGatt
    private var current: BluetoothGatt? = gatt
    private val reader = SubscriptionReader { current }
    private val cccd = BluetoothGattDescriptor(AncsConstants.CCCD_UUID, 17)
    private val source = BluetoothGattCharacteristic(AncsConstants.NOTIFICATION_SOURCE_UUID, 16, 0)
    private val results = mutableListOf<State>()

    init {
        source.addDescriptor(cccd)
        link.gattCallback = GattCallback(
            { _ -> }, { _, _ -> }, { _, _ -> }, { _ -> }, { _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }
        ).also { it.onDescriptorReadCallback = reader::onRead }
    }

    @After
    fun stop() = scope.cancel()

    @Suppress("DEPRECATION")
    private fun write(value: ByteArray) {
        cccd.value = value
        gatt.writeDescriptor(cccd)
    }

    private fun read() {
        scope.launch { results += reader.read(source) }
        idle()
    }

    @Test
    fun `tells an open subscription from a closed one`() {
        write(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        read()
        write(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
        read()
        assertEquals(listOf(State.ON, State.OFF), results)
    }

    /** 只有讀取成功、內容是關閉才算關閉。錯誤碼可能只是手錶系統當下的狀況，內容還是上一次留下的。 */
    @Test
    fun `an error or no answer says nothing`() {
        for (value in listOf(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)) {
            write(value)
            for (status in listOf(5, 133, 257)) {
                link.readStatus = status
                read()
            }
            link.readStatus = null
            read()
            idleFor(Duration.ofSeconds(11))
        }
        assertEquals(List(8) { State.UNKNOWN }, results)
    }

    @Test
    fun `a value that is neither on nor off says nothing`() {
        write(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        link.readStatus = null
        read()
        link.gattCallback.onDescriptorRead(gatt, cccd.apply { value = ByteArray(0) }, BluetoothGatt.GATT_SUCCESS, ByteArray(0))
        idle()
        assertEquals(listOf(State.UNKNOWN), results)
    }

    /** 音樂或來電操作正在進行：稍後再試，一直忙碌就算不知道。 */
    @Test
    fun `a busy link is tried again and then given up`() {
        write(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        link.isBusy = true
        read()
        assertTrue(results.isEmpty())
        link.isBusy = false
        idleFor(Duration.ofMillis(300))
        assertEquals(listOf(State.ON), results)

        link.isBusy = true
        read()
        idleFor(Duration.ofSeconds(2))
        assertEquals(State.UNKNOWN, results.last())
        assertEquals(2, results.size)
        assertEquals("忙碌時一次都沒有送出", 1, link.reads)
    }

    @Test
    fun `nothing is claimed after the link has changed`() {
        link.readStatus = null
        read()
        current = null
        idleFor(Duration.ofSeconds(11))
        assertEquals(listOf(State.UNKNOWN), results)
    }

    /** 系統要等前一筆有結果才收下一筆，所以被拒絕、等著再試時到的，一定是更早之前那一次的。 */
    @Test
    fun `a late answer to the previous request does not count`() {
        write(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        link.readStatus = null
        read()
        idleFor(Duration.ofSeconds(11))
        write(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
        link.isBusy = true
        read()
        link.gattCallback.onDescriptorRead(gatt, cccd, BluetoothGatt.GATT_SUCCESS, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        idle()
        assertEquals("還沒有結果", 1, results.size)
        link.isBusy = false
        link.readStatus = BluetoothGatt.GATT_SUCCESS
        idleFor(Duration.ofMillis(300))
        assertEquals(listOf(State.UNKNOWN, State.OFF), results)
        assertEquals(2, link.reads)
    }

    @Test
    fun `the answer about another subscription does not count`() {
        link.readStatus = null
        read()
        val other = BluetoothGattDescriptor(AncsConstants.CCCD_UUID, 17)
        BluetoothGattCharacteristic(AncsConstants.DATA_SOURCE_UUID, 16, 0).addDescriptor(other)
        link.gattCallback.onDescriptorRead(gatt, other, BluetoothGatt.GATT_SUCCESS, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        idle()
        assertTrue("$results", results.isEmpty())
    }

    @Test
    fun `a second request does not take the first one's answer`() {
        link.readStatus = null
        read()
        read()
        assertEquals(listOf(State.UNKNOWN), results)
        assertEquals(1, link.reads)
    }
}
