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
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.wear.compose.material3.AppScaffold
import com.wearos.ancsbridge.model.ConnectionState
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
        show { HomeScreen(state, paired, missing, {}, {}, {}, {}, {}, onOpenSettings) }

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

    @Test
    fun `settings menu lists every page`() {
        show { SettingsMenu {} }
        save("settings")
        listOf("關於").forEach { scrollTo(it) }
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
