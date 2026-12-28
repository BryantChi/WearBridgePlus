package com.wearos.ancsbridge.ancs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootReceiverTest {

    @Test
    fun `service starts after boot only with permission and a bonded iPhone`() {
        assertTrue(BootReceiver.shouldStart(canConnect = true) { true })
        assertFalse(BootReceiver.shouldStart(canConnect = true) { false })
    }

    @Test
    fun `bonded devices are not even queried without permission`() {
        // 沒有 BLUETOOTH_CONNECT 時，查詢配對清單或啟動 connectedDevice 前景服務都會拋 SecurityException
        assertFalse(BootReceiver.shouldStart(canConnect = false) { error("must not be called") })
    }
}
