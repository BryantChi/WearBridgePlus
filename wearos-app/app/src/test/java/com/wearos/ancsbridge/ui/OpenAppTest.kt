package com.wearos.ancsbridge.ui

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ancs.FakeIPhone
import com.wearos.ancsbridge.ancs.TrackingBluetoothManager
import com.wearos.ancsbridge.ancs.idle
import com.wearos.ancsbridge.ancs.messages
import com.wearos.ancsbridge.health.WorkoutService
import com.wearos.ancsbridge.update.AppVersion
import com.wearos.ancsbridge.update.Release
import com.wearos.ancsbridge.update.UpdateMode
import com.wearos.ancsbridge.update.UpdateNotice
import com.wearos.ancsbridge.update.Updater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 從 App 清單或任何一則通知打開，都要回到同一個畫面。
 *
 * 模擬環境不會照系統的規則疊畫面，所以這裡檢查系統用來判斷的兩個條件；實際層數在模擬器上看。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, shadows = [TrackingBluetoothManager::class])
class OpenAppTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val manager = app.getSystemService(NotificationManager::class.java)

    @get:Rule
    val compose = createEmptyComposeRule()

    init {
        app.setUpdateMode(UpdateMode.OFF) // 測試時不要真的連上 GitHub
    }

    private val Notification.tap: Intent get() = shadowOf(contentIntent).savedIntent

    private fun newVersion(): Notification {
        UpdateNotice(app, app.getSharedPreferences("test", Context.MODE_PRIVATE))
            .show(Release(AppVersion(listOf(9, 9)), notes = "", url = "", size = 1, sha256 = null))
        return shadowOf(manager).getNotification(Updater.NOTIFICATION_ID)
    }

    private fun workout(): Notification {
        shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        val service = Robolectric.buildService(WorkoutService::class.java).create().startCommand(0, 1)
        return shadowOf(service.get()).lastForegroundNotification
    }

    /** 連線狀態與訊息。 */
    private fun statusAndMessage(): Pair<Notification, Notification> {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val iPhone = FakeIPhone(app)
        val service = Robolectric.buildService(AncsService::class.java).create()
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
        iPhone.notify(1)
        iPhone.answer(1, "jp.naver.line", "小明", "你好")
        iPhone.answerAppName("jp.naver.line", "LINE")
        idle()
        return shadowOf(manager).getNotification(AncsService.SERVICE_NOTIFICATION_ID) to app.messages.single()
    }

    /** App 已經開著時，系統把 Intent 交給現有的畫面。 */
    private fun ActivityScenario<MainActivity>.receive(intent: Intent) {
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }
        compose.waitForIdle()
    }

    private fun assertOnUpdatePage() {
        compose.onNodeWithText("檢查更新").assertIsDisplayed()
    }

    private fun assertOnHomePage() {
        compose.onNodeWithText("檢查更新").assertDoesNotExist()
        compose.onNodeWithText("WearBridge").assertIsDisplayed()
    }

    /** 畫面已經在最上面時，系統才會重複使用它，不再疊一個。 */
    @Test
    fun `the screen on top is reused`() {
        val info = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
    }

    /**
     * 權限視窗蓋在上面時，和 App 清單不同的 Intent 會再疊一個畫面。
     * 不能改用 singleTask 避免：它會把權限視窗關掉，等於使用者拒絕。
     */
    @Test
    fun `every notification opens the app like the app list does`() {
        val fromList = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app, MainActivity::class.java))
        val (status, message) = statusAndMessage()
        val taps = mapOf("連線狀態" to status, "訊息" to message, "運動" to workout(), "有新版本" to newVersion())
        assertEquals(emptyList<String>(), taps.filterNot { it.value.tap.filterEquals(fromList) }.keys.toList())
    }

    @Test
    fun `tapping the new version while the app is open shows the update page`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertOnHomePage()
            scenario.receive(newVersion().tap)
            assertOnUpdatePage()
        }
    }

    @Test
    fun `tapping it again on the update page does not stack a second one`() {
        val tap = newVersion().tap
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.receive(tap)
            scenario.receive(tap)
            assertOnUpdatePage()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            assertOnHomePage()
        }
    }

    @Test
    fun `tapping it again after going home shows the update page again`() {
        val tap = newVersion().tap
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            repeat(2) {
                scenario.receive(tap)
                assertOnUpdatePage()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                assertOnHomePage()
            }
        }
    }

    /** 使用者已經離開更新頁，語言或字體大小改變時不能又跳回去。 */
    @Test
    fun `a recreated screen does not return to the update page`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.receive(newVersion().tap)
            assertOnUpdatePage()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            scenario.recreate()
            assertOnHomePage()
        }
    }

    /** 同上，但 App 是由「有新版本」打開的：重建的畫面仍會拿到同一個 Intent，所以要另外判斷。 */
    @Test
    fun `a screen opened by the new version does not return to the update page when recreated`() {
        ActivityScenario.launch<MainActivity>(newVersion().tap).use { scenario ->
            assertOnUpdatePage()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            assertOnHomePage()
            scenario.recreate()
            assertOnHomePage()
        }
    }

    /** 這些通知的 Intent 只差在附加資料，系統比對時不看，編號相同就會互相蓋掉。 */
    @Test
    fun `tapping a message does not show the update page`() {
        val update = newVersion()
        val (status, message) = statusAndMessage()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for (tap in listOf(status.tap, message.tap, workout().tap)) {
                scenario.receive(tap)
                assertOnHomePage()
            }
            assertTrue(update.contentIntent != message.contentIntent)
            scenario.receive(update.tap)
            assertOnUpdatePage()
        }
    }
}
