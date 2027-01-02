package com.wearos.ancsbridge.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import com.wearos.ancsbridge.ancs.ServiceGatt
import com.wearos.ancsbridge.ancs.idle
import com.wearos.ancsbridge.ancs.idleFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothGatt
import java.time.Duration
import java.util.UUID

/** 完整流程在 ServiceChangeTest，這裡只有不容易用流程重現的情況。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ServiceGatt::class])
class SubscriptionQueueTest {

    private val gatt = ShadowBluetoothGatt.newInstance(BluetoothAdapter.getDefaultAdapter().getRemoteDevice("00:11:22:33:44:55"))
    private val link = Shadow.extract<ServiceGatt>(gatt).also { it.answersSubscriptions = false }
    private val queue = SubscriptionQueue(CoroutineScope(Dispatchers.Main), onRefused = {}, gatt = { gatt })

    private fun characteristic(uuid: UUID) = BluetoothGattCharacteristic(uuid, 16, 0)
        .apply { addDescriptor(BluetoothGattDescriptor(AncsConstants.CCCD_UUID, 16)) }

    /** Data Source 被系統拒絕、等著重試時又加入一項。先後不能顛倒：Apple 規定 Data Source 要先訂閱。 */
    @Test
    fun `one added while another waits to be retried comes after it`() {
        link.isBusy = true
        queue.add(characteristic(AncsConstants.DATA_SOURCE_UUID))
        link.isBusy = false
        queue.add(characteristic(AncsConstants.NOTIFICATION_SOURCE_UUID))
        queue.next()
        idle()
        assertEquals("還在等著重試", emptyList<Pair<UUID, Boolean>>(), link.writes)
        idleFor(Duration.ofMillis(300))
        queue.onWritten(AncsConstants.DATA_SOURCE_UUID)
        queue.next()
        assertEquals(listOf(AncsConstants.DATA_SOURCE_UUID, AncsConstants.NOTIFICATION_SOURCE_UUID), link.writes.map { it.first })
    }
}
