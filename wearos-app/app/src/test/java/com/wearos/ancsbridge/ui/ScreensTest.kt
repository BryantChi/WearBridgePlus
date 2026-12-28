package com.wearos.ancsbridge.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.wear.compose.material3.AppScaffold
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.diagnostics.CheckResult
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.Diagnostics
import com.wearos.ancsbridge.diagnostics.SystemCheck
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.notification.AppRule
import com.wearos.ancsbridge.notification.ContentPrivacy
import com.wearos.ancsbridge.notification.HistoryItem
import com.wearos.ancsbridge.notification.NotificationSettings
import com.wearos.ancsbridge.notification.QuietHours
import com.wearos.ancsbridge.notification.SeenApp
import com.wearos.ancsbridge.ui.theme.AncsBridgeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 小米 Watch 5 的螢幕規格：圓形、480×480 像素。 */
internal const val WATCH = "zh-rTW-w240dp-h240dp-small-notlong-round-watch-xhdpi-keyshidden-nonav"

/** 在圓形、繁體中文的環境顯示每一頁，並把畫面存到 build/reports/screens 供人工檢查。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreensTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        AncsBridgeTheme { Box(Modifier.background(Color.Black)) { AppScaffold { content() } } }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        // Robolectric 沒有真正的畫面更新，captureToImage 會一直等不到重繪，所以直接把 View 畫到圖片上
        val view = compose.activity.findViewById<View>(android.R.id.content)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val file = File("build/reports/screens/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun home(state: ConnectionState, paired: Boolean = true, missing: List<String> = emptyList(), onOpenSettings: () -> Unit = {}) =
        show { HomeScreen(state, paired, missing, {}, {}, {}, {}, {}, false, {}, onOpenSettings) }

    @Test
    fun `home when connected`() {
        var opened = false
        home(ConnectionState.Connected("王小明的 iPhone")) { opened = true }
        save("home_connected")
        compose.onNodeWithText("王小明的 iPhone").assertIsDisplayed()
        compose.onNodeWithText("正在接收通知").assertIsDisplayed()
        scrollTo("設定")
        compose.onNodeWithText("設定").performClick()
        assertEquals(true, opened)
    }

    @Test
    fun `home before pairing explains what to do`() {
        home(ConnectionState.Idle, paired = false)
        save("home_unpaired")
        compose.onNodeWithText("尚未配對 iPhone").assertIsDisplayed()
        scrollTo("配對新裝置")
    }

    /** iPhone 已經忘記這支手錶時，連線會一直等下去；沒有這個按鈕就到不了重新配對。 */
    @Test
    fun `home offers a way out while connecting`() {
        var stopped = false
        show {
            HomeScreen(ConnectionState.Connecting("iPhone"), true, emptyList(), {}, {}, { stopped = true }, {}, {}, false, {}, {})
        }
        save("home_connecting")
        scrollTo("停止連線")
        compose.onNodeWithText("停止連線").performClick()
        assertEquals(true, stopped)
    }

    @Test
    fun `home shows the reason for an error`() {
        home(ConnectionState.Error("無法讀取 iPhone 的藍牙服務"))
        save("home_error")
        compose.onNodeWithText("無法讀取 iPhone 的藍牙服務").assertIsDisplayed()
        scrollTo("重新連線")
    }

    @Test
    fun `home tells which refused permission matters`() {
        home(ConnectionState.Connected("iPhone"), missing = listOf(android.Manifest.permission.POST_NOTIFICATIONS))
        save("home_no_notification_permission")
        compose.onNodeWithText("沒有「通知」權限，手錶連上了也不會顯示通知。").assertIsDisplayed()
    }

    @Test
    fun `pairing offers both ways`() {
        show { PairNewDeviceScreen(ConnectionState.Idle, false, "", {}, {}, {}) }
        save("pair")
        scrollTo("開始搜尋")
        scrollTo("不裝 App 直接配對")
    }

    /** 失敗後會回到這一頁：要說明原因，並且能馬上再試。 */
    @Test
    fun `pairing says why it failed`() {
        show { PairNewDeviceScreen(ConnectionState.Error("配對失敗"), false, "", {}, {}, {}) }
        save("pair_failed")
        compose.onNodeWithText("配對失敗").assertIsDisplayed()
        scrollTo("不裝 App 直接配對")
    }

    @Test
    fun `notification settings show and change the privacy mode`() {
        var changed: NotificationSettings? = null
        show { NotificationSettingsScreen(NotificationSettings(), { changed = it }, {}) }
        save("settings_notifications")
        scrollTo("隱藏驗證碼")
        compose.onNodeWithText("隱藏驗證碼").assertIsSelected()
        scrollTo("只顯示 App 名稱")
        compose.onNodeWithText("只顯示 App 名稱").performClick()
        assertEquals(ContentPrivacy.HIDE_CONTENT, changed?.privacy)
        scrollTo("保留最近通知")
        save("settings_notifications_end")
    }

    @Test
    fun `app list shows each app's rule`() {
        var opened = ""
        val settings = NotificationSettings(appRules = mapOf("com.example.game" to AppRule.BLOCKED))
        show {
            AppListScreen(
                settings,
                listOf(SeenApp("jp.naver.line", "LINE"), SeenApp("com.example.game", "一個名稱非常非常長的遊戲 App")),
                {}, { opened = it }
            )
        }
        save("settings_apps")
        scrollTo("一個名稱非常非常長的遊戲 App")
        compose.onNodeWithText("不顯示").assertIsDisplayed()
        scrollTo("LINE")
        compose.onNodeWithText("LINE").performClick()
        assertEquals("jp.naver.line", opened)
    }

    @Test
    fun `app list is explained while empty`() {
        show { AppListScreen(NotificationSettings(), emptyList(), {}, {}) }
        scrollTo("App 傳來第一則通知後，就會列在這裡。")
    }

    @Test
    fun `choosing a rule for an app`() {
        var picked: AppRule? = null
        show { AppRuleScreen("LINE", AppRule.NORMAL) { picked = it } }
        save("settings_app_rule")
        scrollTo("一律提醒")
        compose.onNodeWithText("一律提醒").performClick()
        assertEquals(AppRule.PRIORITY, picked)
    }

    @Test
    fun `quiet hours show their times`() {
        show { QuietHoursScreen(NotificationSettings(quietHours = QuietHours(23 * 60, 7 * 60 + 5)), {}, {}, {}) }
        save("settings_quiet_hours")
        scrollTo("23:00")
        scrollTo("07:05")
        scrollTo("允許來電")
    }

    @Test
    fun `history says how to turn it on`() {
        show { HistoryScreen(emptyList(), enabled = false, onClear = {}) }
        compose.onNodeWithText("請先到「通知」開啟「保留最近通知」。").assertIsDisplayed()
    }

    @Test
    fun `history lists recent notifications`() {
        val items = listOf(HistoryItem(1, "LINE", "小美", "晚上一起吃飯嗎？🍜", 0), HistoryItem(2, "訊息", "銀行", "您的驗證碼為 ••••••", 0))
        show { HistoryScreen(items, enabled = true, onClear = {}) }
        save("history")
        compose.onNodeWithText("晚上一起吃飯嗎？🍜").assertIsDisplayed()
        scrollTo("您的驗證碼為 ••••••")
    }

    @Test
    fun `diagnostics show problems and measured numbers`() {
        var now = 0L
        val diagnostics = Diagnostics { now }.apply {
            serviceStarted(90)
            record(DiagnosticEvent.CONNECTED)
            repeat(12) { record(DiagnosticEvent.NOTIFICATION_SHOWN) }
        }
        val checks = listOf(
            SystemCheck(R.string.diag_bluetooth, CheckResult.OK),
            SystemCheck(R.string.diag_full_screen, CheckResult.PROBLEM),
            SystemCheck(R.string.diag_telecom, CheckResult.UNAVAILABLE)
        )
        val state = diagnostics.state.value
        show { DiagnosticsScreen(checks, state, batteryNow = 72, now = 9 * 3_600_000L + 5 * 60_000L) }
        save("diagnostics")
        compose.onNodeWithText("需要處理").assertIsDisplayed()
        scrollTo("9 小時 5 分")
        scrollTo("90% → 72%")
        scrollTo("12")
        save("diagnostics_counts")
    }

    @Test
    fun `settings menu lists every page`() {
        show { SettingsMenu {} }
        save("settings")
        listOf("通知", "App 過濾", "靜音時段", "最近的通知", "隱私與資料", "診斷", "關於").forEach { scrollTo(it) }
    }

    @Test
    fun `clearing all data needs a second tap`() {
        var cleared = 0
        show { PrivacyScreen(onClearData = { cleared++ }, onUnpair = {}, onPermissions = {}) }
        save("privacy")
        scrollTo("清除所有資料")
        compose.onNodeWithText("清除所有資料").performClick()
        assertEquals("one tap must not erase anything", 0, cleared)
        compose.onNodeWithText("再按一次確認清除").performClick()
        assertEquals(1, cleared)
        compose.onNodeWithText("已清除").assertIsDisplayed()
    }

    @Test
    fun `about states the privacy promise and the original author`() {
        show { AboutScreen("1.0") }
        save("about")
        compose.onNodeWithText("所有資料只留在手錶和 iPhone。這個 App 沒有網路權限。").assertIsDisplayed()
        scrollTo("以 k97 的 WearBridge 為基礎（MIT 授權）")
        scrollTo("版本 1.0")
    }

    @Test
    fun `incoming call fits with a long caller name`() {
        show { IncomingCallScreen("歐陽非常長的名字王小明股份有限公司客服中心", "LINE", {}, {}, {}) }
        save("incoming_call")
        compose.onNodeWithText("來電").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = WATCH, fontScale = 1.3f)
    fun `home stays usable with large text`() {
        home(ConnectionState.Connected("王小明的 iPhone"))
        save("home_large_text")
        scrollTo("中斷連線")
        scrollTo("設定")
    }
}
