package com.wearos.ancsbridge.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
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
import com.wearos.ancsbridge.diagnostics.DiagnosticEntry
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.diagnostics.Diagnostics
import com.wearos.ancsbridge.diagnostics.DiagnosticsState
import com.wearos.ancsbridge.diagnostics.Moment
import com.wearos.ancsbridge.diagnostics.StartReason
import com.wearos.ancsbridge.diagnostics.SystemCheck
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.notification.AppRule
import com.wearos.ancsbridge.notification.ContentPrivacy
import com.wearos.ancsbridge.notification.HistoryItem
import com.wearos.ancsbridge.notification.NotificationSettings
import com.wearos.ancsbridge.notification.QuietHours
import com.wearos.ancsbridge.notification.SeenApp
import com.wearos.ancsbridge.ui.theme.AncsBridgeTheme
import com.wearos.ancsbridge.update.AppVersion
import com.wearos.ancsbridge.update.Release
import com.wearos.ancsbridge.update.UpdateMode
import com.wearos.ancsbridge.update.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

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

    /** 手錶只知道還沒連上。寫「不在範圍內」的話，iPhone 就在旁邊時會讓人找錯方向。 */
    @Test
    fun `home when not connected says what to do instead of guessing`() {
        home(ConnectionState.Disconnected())
        save("home_disconnected")
        compose.onNodeWithText("尚未連上 iPhone").assertIsDisplayed()
        compose.onNodeWithText("請按「重新連線」", substring = true).assertIsDisplayed()
        scrollTo("重新連線")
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

    /** 上次失敗的說明還在時再試一次，要看得到這次的結果，不是上次的。 */
    @Test
    fun `pairing shows what happened last`() {
        val timeout = RuntimeEnvironment.getApplication().getString(R.string.advertise_timeout)
        assertTrue("the way out must be mentioned: $timeout", "關閉再開啟" in timeout)
        show { PairNewDeviceScreen(ConnectionState.Error("配對失敗"), false, timeout, {}, {}, {}) }
        save("pair_timeout")
        compose.onNodeWithText(timeout).assertIsDisplayed()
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
        val diagnostics = Diagnostics { Moment(0, 0, 0) }.apply {
            serviceStarted(90)
            record(DiagnosticEvent.CONNECTED)
            record(DiagnosticEvent.CONNECT_FAILED, 133)
            repeat(12) { record(DiagnosticEvent.NOTIFICATION_SHOWN) }
        }
        val checks = listOf(
            SystemCheck(R.string.diag_bluetooth, CheckResult.OK),
            SystemCheck(R.string.diag_full_screen, CheckResult.PROBLEM),
            SystemCheck(R.string.diag_telecom, CheckResult.UNAVAILABLE)
        )
        val state = diagnostics.state.value
        show { DiagnosticsScreen(checks, state, batteryNow = 72, now = Moment(0, 9 * 3_600_000L + 5 * 60_000L, 0)) }
        save("diagnostics")
        compose.onNodeWithText("需要處理").assertIsDisplayed()
        scrollTo("9 小時 5 分")
        scrollTo("90% → 72%")
        scrollTo("連線失敗 · 133")
        scrollTo("12")
        save("diagnostics_counts")
    }

    /** 從當地時間 2026/12/29 23:47:05 開始，在哪個時區執行都顯示一樣。 */
    private class LogClock {
        var now = Moment(
            LocalDateTime.of(2026, 12, 29, 23, 47, 5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), 50_000_000, 40_000_000
        )

        fun step(awake: Long, asleep: Long = 0) {
            now = Moment(now.time + awake + asleep, now.elapsed + awake + asleep, now.uptime + awake)
        }
    }

    /** 一次離開範圍的經過，包含最長的文字。 */
    private fun absence(clock: LogClock) = Diagnostics { clock.now }.apply {
        serviceStarted(90) { null }
        startedBecause(StartReason.SYSTEM)
        clock.step(9_000)
        record(DiagnosticEvent.CONNECTED)
        clock.step(3_600_000, asleep = 7_200_000)
        record(DiagnosticEvent.DISCONNECTED)
        record(DiagnosticEvent.ADVERTISING)
        clock.step(10_000)
        record(DiagnosticEvent.REACHED_OUT, 211)
        clock.step(15_000)
        record(DiagnosticEvent.CONNECT_FAILED, 133)
        record(DiagnosticEvent.STOPPED_REACHING_OUT)
        clock.step(5_000)
        record(DiagnosticEvent.UNLISTED_LINKED_IN, 291)
        repeat(1_440) {
            clock.step(60_000, asleep = 500)
            record(DiagnosticEvent.ADVERTISING_AGAIN)
        }
    }

    private fun showAbsence() {
        val clock = LogClock()
        val state = absence(clock).state.value
        clock.step(5_000, asleep = 754_000)
        show { DiagnosticsScreen(emptyList(), state, batteryNow = 72, now = clock.now) }
    }

    @Test
    fun `the connection log shows date seconds repeats and sleep`() {
        Settings.System.putString(compose.activity.contentResolver, Settings.System.TIME_12_24, "24")
        showAbsence()
        scrollTo("現在")
        scrollTo("手錶睡眠 12 分 34 秒")
        save("diagnostics_log_top")
        scrollTo("重新廣播")
        scrollTo("共 1440 次")
        scrollTo("首次 12/30 02:48:44")
        save("diagnostics_log_repeats")
        listOf("未知位址連入 · 291", "停止主動連線", "連線失敗 · 133", "手錶主動連線 · 211", "開始廣播", "中斷連線", "已連線").forEach { scrollTo(it) }
        scrollTo("服務啟動 · 系統重啟服務")
        scrollTo("12/29 23:47:05")
        save("diagnostics_log_start")
    }

    /** 12 小時制的文字最長。 */
    @Test
    @Config(qualifiers = WATCH, fontScale = 1.3f)
    fun `the connection log fits with large text`() {
        showAbsence()
        scrollTo("現在")
        save("diagnostics_large_top")
        scrollTo("未知位址連入 · 291")
        save("diagnostics_large_repeats")
        scrollTo("服務啟動 · 系統重啟服務")
        save("diagnostics_large_start")
    }

    /** 服務被結束之後才打開診斷頁，正是最需要看舊紀錄的時候。 */
    @Test
    fun `the log is still there when the service is not running`() {
        val state = absence(LogClock()).state.value.copy(startedAt = null)
        show { DiagnosticsScreen(emptyList(), state, batteryNow = 72, now = LogClock().now) }
        scrollTo("服務沒有在執行。")
        save("diagnostics_not_running")
        scrollTo("服務啟動 · 系統重啟服務")
    }

    @Test
    fun `an empty log says so`() {
        show { DiagnosticsScreen(emptyList(), DiagnosticsState(), batteryNow = 72, now = LogClock().now) }
        scrollTo("還沒有紀錄。")
    }

    @Test
    fun `a changed clock is pointed out`() {
        val clock = LogClock()
        val diagnostics = Diagnostics { clock.now }.apply { serviceStarted(90) }
        clock.now = clock.now.copy(time = clock.now.time + 3_600_000)
        diagnostics.record(DiagnosticEvent.CONNECTED)
        val state = diagnostics.state.value
        show { DiagnosticsScreen(emptyList(), state, batteryNow = 72, now = clock.now) }
        scrollTo("手錶時間調整過")
        scrollTo("0 小時 0 分")
    }

    /** 每一種會列出的事件都要有名稱，否則畫面上會少一筆而沒有人知道。 */
    @Test
    fun `every listed event has a name`() {
        val listed = DiagnosticEvent.entries.filter { it.id != null }
        val log = listed.map { DiagnosticEntry(it, Moment(0, 0, 0)) }
        show { DiagnosticsScreen(emptyList(), DiagnosticsState(log = log), batteryNow = null, now = Moment(0, 0, 0)) }
        assertEquals(listed.toSet(), CONNECTION_LABELS.keys)
        assertEquals(StartReason.entries.toSet(), START_REASONS.keys)
    }

    /** 只計次的事件沒有列出來的話，記了也沒有人看得到。 */
    @Test
    fun `every counted event is shown with its number`() {
        val counted = DiagnosticEvent.entries.filter { it.id == null }
        val counts = counted.withIndex().associate { (index, event) -> event to 100 + index }
        val state = DiagnosticsState(counts = counts, startedAt = Moment(0, 0, 0))
        show { DiagnosticsScreen(emptyList(), state, batteryNow = null, now = Moment(0, 0, 0)) }
        counts.values.forEach { scrollTo(it.toString()) }
        scrollTo("健康資料讀不懂")
    }

    @Test
    fun `settings menu lists every page`() {
        show { SettingsMenu {} }
        save("settings")
        listOf("通知", "App 過濾", "靜音時段", "最近的通知", "隱私與資料", "診斷", "更新", "關於").forEach { scrollTo(it) }
    }

    @Test
    fun `clearing all data needs a second tap`() {
        var cleared = 0
        show { PrivacyScreen(onClearData = { cleared++ }, onUnpair = {}, onPermissions = {}) }
        save("privacy")
        // 清除手錶的資料，不會動到 iPhone 的「健康」App
        scrollTo("會中斷連線，並刪除設定、App 清單、最近的通知、健康與運動紀錄、連線紀錄，以及記住的 iPhone。已經寫入 Apple 健康的不會刪除。")
        scrollTo("清除所有資料")
        compose.onNodeWithText("清除所有資料").performClick()
        assertEquals("one tap must not erase anything", 0, cleared)
        compose.onNodeWithText("再按一次確認清除").performClick()
        assertEquals(1, cleared)
        compose.onNodeWithText("已清除").assertIsDisplayed()
    }

    /** 按下後不能馬上說已經清除：可能要等約 10 秒，也可能沒有成功。 */
    @Test
    fun `clearing says cleared only when it is done`() {
        val failed = "沒有清除完成，資料可能還在。請再清除一次，之後新記錄的也會一起刪除。"
        var cleared = 0
        var isClearing by mutableStateOf(false)
        var isNotCleared by mutableStateOf(false)
        show { PrivacyScreen({ cleared++; isClearing = true }, {}, {}, isClearing, isNotCleared) }
        fun clear() {
            scrollTo("清除所有資料")
            compose.onNodeWithText("清除所有資料").performClick()
            compose.onNodeWithText("再按一次確認清除").performClick()
            scrollTo("清除中…")
            compose.onNodeWithText("清除中…").assertIsNotEnabled()
            compose.onNodeWithText("已清除").assertDoesNotExist()
        }
        clear()
        // App 會先記下還沒完成，這時還在清除，不能說已經失敗
        isNotCleared = true
        compose.waitForIdle()
        compose.onNodeWithText(failed).assertDoesNotExist()

        isClearing = false
        scrollTo(failed)
        compose.onNodeWithText("已清除").assertDoesNotExist()
        clear()
        assertEquals("can be tried again", 2, cleared)

        isNotCleared = false
        isClearing = false
        scrollTo("已清除")
        compose.onNodeWithText("已清除").assertIsNotEnabled()
        compose.onNodeWithText(failed).assertDoesNotExist()
    }

    @Test
    fun `about states the privacy promise and the original author`() {
        show { AboutScreen("1.0") }
        save("about")
        compose.onNodeWithText("資料只在手錶和 iPhone 之間傳送，不經過我們的伺服器。這個 App 只有檢查和下載更新時會使用網路。").assertIsDisplayed()
        scrollTo("以 k97 的 WearBridge 為基礎（MIT 授權）")
        scrollTo("版本 1.0")
    }

    private val release = Release(AppVersion.parse("1.2.0")!!, "・修正配對問題\n・新增自動更新", "", 4_200_000, null)

    private fun updates(
        state: UpdateState,
        mode: UpdateMode = UpdateMode.NOTIFY,
        mayInstall: Boolean = true,
        tapped: MutableList<String> = mutableListOf()
    ) = show {
        UpdateScreen(
            installed = "1.0.2",
            state = state,
            mode = mode,
            mayInstall = mayInstall,
            onCheck = { tapped += "check" },
            onInstall = { tapped += "install" },
            onAllow = { tapped += "allow" },
            onWifi = { tapped += "wifi" },
            onMode = { tapped += it.name }
        )
    }

    @Test
    fun `a new version shows what changed and can be installed`() {
        val tapped = mutableListOf<String>()
        updates(UpdateState.Available(release), tapped = tapped)
        save("update_available")
        scrollTo("有新版本 1.2.0")
        scrollTo("・修正配對問題\n・新增自動更新")
        scrollTo("下載並安裝")
        compose.onNodeWithText("下載並安裝").performClick()
        assertEquals(listOf("install"), tapped)
        scrollTo("自動安裝")
        save("update_modes")
        compose.onNodeWithText("自動安裝").performClick()
        assertEquals("AUTOMATIC", tapped.last())
    }

    @Test
    fun `download progress is visible`() {
        updates(UpdateState.Downloading(release, 45))
        save("update_downloading")
        scrollTo("下載中 45%")
    }

    @Test
    fun `without a connection the Wi-Fi settings are one tap away`() {
        val tapped = mutableListOf<String>()
        updates(UpdateState.Failed(R.string.update_no_connection), tapped = tapped)
        save("update_no_connection")
        scrollTo("Wi‑Fi 設定")
        compose.onNodeWithText("Wi‑Fi 設定").performClick()
        scrollTo("再試一次")
        compose.onNodeWithText("再試一次").performClick()
        assertEquals(listOf("wifi", "check"), tapped)
    }

    /** 選了自動安裝卻沒有權限時，永遠不會自動安裝，要當場講清楚。 */
    @Test
    fun `automatic updates point out the missing permission`() {
        val tapped = mutableListOf<String>()
        updates(UpdateState.UpToDate, UpdateMode.AUTOMATIC, mayInstall = false, tapped = tapped)
        scrollTo("開啟設定")
        save("update_permission")
        compose.onNodeWithText("開啟設定").performClick()
        assertEquals(listOf("allow"), tapped)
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
