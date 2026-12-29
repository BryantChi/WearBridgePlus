package com.wearos.ancsbridge.ancs

import android.Manifest
import com.wearos.ancsbridge.ble.PairedIPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 完整流程在 [MessageRecoveryTest]，這裡只有不容易用流程重現的情況。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class])
class MissedMessagesTest {

    private val app = RuntimeEnvironment.getApplication()

    @Before
    fun allowBluetooth() = shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)

    /** 行事曆提醒的時間可能是明天。照存的話，明天以前漏掉的訊息都找不回來。 */
    @Test
    fun `a notification dated in the future does not hide missed messages`() {
        val now = System.currentTimeMillis()
        MissedMessages(app).apply {
            onConnected(now)
            onHandled(now + 86_400_000, now)
            save()
        }
        val afterRestart = MissedMessages(app).apply { onConnected(now + 3_600_000) }
        assertTrue(afterRestart.isMissed(now + 60_000))
    }

    @Test
    fun `a removed pairing also forgets the place`() {
        val prefs = app.getSharedPreferences(PairedIPhone.PREFS_NAME, 0)
        prefs.edit().putLong(MissedMessages.KEY, 1).commit()
        FakeIPhone(app).notPairedYet()
        PairedIPhone.forgetIfUnpaired(app)
        assertFalse(prefs.contains(MissedMessages.KEY))
    }

    @Test
    fun `the oldest is removed by its time and not by when it was listed`() {
        val shown = ShownNotifications(capacity = 2)
        shown.add(1, time = 300)
        shown.add(2, time = 100)
        assertEquals(listOf(2), shown.add(3, time = 200))
        assertEquals("更新不佔新的位置", emptyList<Int>(), shown.add(3, time = 400))
    }
}
