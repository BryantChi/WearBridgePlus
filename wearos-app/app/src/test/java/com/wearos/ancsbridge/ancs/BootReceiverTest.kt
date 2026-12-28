package com.wearos.ancsbridge.ancs

import android.content.Intent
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

    /** 更新 App 時系統會關閉服務，沒有人重新啟動的話，要等使用者打開 App 才會恢復收通知。 */
    @Test
    fun `the service also starts again after the app was updated`() {
        assertTrue(BootReceiver.isRestart(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(BootReceiver.isRestart(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(BootReceiver.isRestart(Intent.ACTION_PACKAGE_REPLACED))
        assertFalse(BootReceiver.isRestart(null))
    }
}
