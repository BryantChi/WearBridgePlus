package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import android.os.VibrationAttributes
import android.os.Vibrator
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.notification.AppRule
import com.wearos.ancsbridge.notification.VibrationStyle
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import java.time.Duration

private const val LINE = "jp.naver.line"

/**
 * 小米 Watch 5 實測：螢幕暗著時，系統會列出訊息但不震動，使用者不會知道有新訊息。
 * 這時由 App 震動；其他情況系統自己會震，App 再震就是兩次。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class])
class DarkScreenVibrationTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val vibrator = shadowOf(app.getSystemService(Vibrator::class.java))
    private val iPhone: FakeIPhone
    private val service = Robolectric.buildService(AncsService::class.java)

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        ShadowBuild.setModel("Xiaomi Watch 5")
        iPhone = FakeIPhone(app)
        screen(on = false)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun screen(on: Boolean) = shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(on)

    private fun connect() {
        service.create()
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
    }

    private fun receive(uid: Int, category: Int = AncsConstants.CATEGORY_SOCIAL) {
        iPhone.notify(uid, category = category)
        iPhone.answer(uid, LINE, "小明", "晚上吃什麼？")
        if (uid == 1) iPhone.answerAppName(LINE, "LINE")
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(1000 + uid)
        assertTrue("通知要照常顯示", shown != null)
    }

    /** 上一次檢查之後有沒有震動。 */
    private fun vibrated(): Boolean = vibrator.isVibrating.also {
        app.getSystemService(Vibrator::class.java).cancel()
    }

    /** 用「通知」的名義震動，系統才會套用靜音與震動強度設定，並允許背景 App 震動。 */
    @Test
    fun `a message vibrates while the screen is dark`() {
        connect()
        receive(1)
        val attributes = vibrator.vibrationAttributesFromLastVibration as? VibrationAttributes
        assertEquals(VibrationAttributes.USAGE_NOTIFICATION, attributes?.usage)
        assertTrue(vibrated())
    }

    @Test
    fun `the chosen vibration style is used`() {
        app.setVibration(VibrationStyle.DOUBLE)
        connect()
        receive(1)
        assertArrayEquals(VibrationStyle.DOUBLE.pattern, vibrator.pattern)
    }

    @Test
    fun `the system vibrates by itself while the screen is on`() {
        screen(on = true)
        connect()
        receive(1)
        assertFalse(vibrated())
    }

    @Test
    fun `other watches vibrate by themselves even in the dark`() {
        ShadowBuild.setModel("Pixel Watch 2")
        connect()
        receive(1)
        assertFalse(vibrated())
    }

    @Test
    fun `an app set to Quiet does not vibrate`() {
        app.notificationSettings.update { it.copy(appRules = mapOf(LINE to AppRule.QUIET)) }
        connect()
        receive(1)
        assertFalse(vibrated())
    }

    @Test
    fun `turning the notifications of this app off also stops the vibration`() {
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        connect()
        receive(1)
        assertFalse(vibrated())
    }

    @Test
    fun `Do Not Disturb is respected`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_NOTIFICATION_POLICY)
        val notifications = app.getSystemService(NotificationManager::class.java)
        shadowOf(notifications).setNotificationPolicyAccessGranted(true)
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        connect()
        receive(1)
        assertFalse(vibrated())
    }

    /** 沒戴在手上，震動只會在床頭櫃上吵人。 */
    @Test
    fun `a watch on its charger does not vibrate`() {
        app.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_PLUGGED, BatteryManager.BATTERY_PLUGGED_WIRELESS)
        )
        connect()
        receive(1)
        assertFalse(vibrated())
    }

    /** 使用者正拿著 iPhone 講電話。 */
    @Test
    fun `a call in progress on the iPhone does not vibrate`() {
        connect()
        receive(1, AncsConstants.CATEGORY_ACTIVE_CALL)
        assertFalse(vibrated())
    }

    /** iPhone 會為同一則通知送出更新，內容相同也會。 */
    @Test
    fun `an update of a message already shown does not vibrate again`() {
        connect()
        receive(1)
        assertTrue(vibrated())
        idleFor(Duration.ofSeconds(10))
        iPhone.notify(1, event = AncsConstants.EVENT_ID_MODIFIED)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？（已編輯）")
        assertFalse(vibrated())
    }

    /** iPhone 重新連線後會重複使用編號，新訊息不能被當成舊訊息的更新。 */
    @Test
    fun `a new message after reconnecting vibrates even when its number was used before`() {
        connect()
        receive(1)
        assertTrue(vibrated())
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(10))
        iPhone.accept()
        receive(1)
        assertTrue(vibrated())
    }

    /** 後一次震動會打斷前一次，連續好幾則會變成一直震。 */
    @Test
    fun `messages arriving together vibrate once`() {
        connect()
        receive(1)
        assertTrue(vibrated())
        receive(2)
        assertFalse(vibrated())
        idleFor(Duration.ofSeconds(5))
        receive(3)
        assertTrue(vibrated())
    }
}
