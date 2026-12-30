package com.wearos.ancsbridge.ui

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory
import androidx.navigation.NavHostController
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.wearos.ancsbridge.ancs.TrackingBluetoothManager
import com.wearos.ancsbridge.health.DailyMetric
import com.wearos.ancsbridge.health.DailyTotal
import com.wearos.ancsbridge.health.DatabaseCondition
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.Recording
import com.wearos.ancsbridge.health.Workout
import com.wearos.ancsbridge.health.WorkoutType
import com.wearos.ancsbridge.health.sync.AnsweringLink
import com.wearos.ancsbridge.health.sync.Hello
import com.wearos.ancsbridge.health.sync.HelloOk
import com.wearos.ancsbridge.health.sync.NothingConnected
import com.wearos.ancsbridge.health.sync.StopReason
import com.wearos.ancsbridge.health.sync.SyncApp
import com.wearos.ancsbridge.health.sync.SyncMessage
import com.wearos.ancsbridge.health.sync.SyncPermission
import com.wearos.ancsbridge.health.sync.SyncResult
import com.wearos.ancsbridge.health.sync.SyncSettings
import com.wearos.ancsbridge.health.sync.SyncStatus
import com.wearos.ancsbridge.health.sync.sharedConnection
import com.wearos.ancsbridge.health.sync.sharedLink
import com.wearos.ancsbridge.health.sync.waitUntil
import com.wearos.ancsbridge.model.ConnectionState
import com.wearos.ancsbridge.ui.theme.AncsBridgeTheme
import com.wearos.ancsbridge.update.UpdateMode
import com.wearos.ancsbridge.viewmodel.MainViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.RandomAccessFile
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private const val ENGLISH_WATCH = "en-rUS-w240dp-h240dp-small-notlong-round-watch-xhdpi-keyshidden-nonav"
private const val SMALL_WATCH = "zh-rTW-w192dp-h192dp-small-notlong-round-watch-xhdpi-keyshidden-nonav"
private const val SMALL_ENGLISH_WATCH = "en-rUS-w192dp-h192dp-small-notlong-round-watch-xhdpi-keyshidden-nonav"

/** 整頁由上到下每一段文字。看不到的項目不在畫面裡，所以要一邊捲一邊收集。 */
internal fun AndroidComposeTestRule<*, ComponentActivity>.pageTexts(onStep: () -> Unit = {}): List<String> {
    // 文字與位置。最後一段比螢幕還高時，捲動前後看得到的文字相同，要靠位置才知道有沒有到底
    fun visible() = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
        // boundsInRoot 會把螢幕外的項目裁成 0，排序時會跑到最前面
        .sortedBy { it.positionInRoot.y }
        .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text to node.positionInRoot.y } }

    val list = onNode(hasScrollToIndexAction())
    list.performScrollToIndex(0)
    val seen = LinkedHashSet<String>()
    do {
        waitForIdle()
        val before = visible()
        seen += before.map { it.first }
        onStep()
        val step = 0.55f * activity.resources.displayMetrics.heightPixels
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, step) }
        waitForIdle()
    } while (visible() != before)
    return seen.toList()
}

/** 所有筆數與時間都是假的。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HealthSyncScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val taps = mutableListOf<String>()
    private var page by mutableStateOf(on(SyncStatus.Waiting))

    @Before
    fun use24Hours() {
        Settings.System.putString(compose.activity.contentResolver, Settings.System.TIME_12_24, "24")
    }

    private fun time(month: Int, day: Int, hour: Int = 11, minute: Int = 28, year: Int = 2026) =
        LocalDateTime.of(year, month, day, hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun on(status: SyncStatus) = SyncPage(status, now = time(12, 30, 11, 30))

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        AncsBridgeTheme { Box(Modifier.background(Color.Black)) { AppScaffold { content() } } }
    }

    private fun show(first: SyncPage) {
        page = first
        show {
            HealthSyncScreen(page, { taps += "on" }, { taps += "off" }, { taps += "sync" }, { taps += "recording" })
        }
    }

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun press(text: String) {
        scrollTo(text)
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    private fun texts(onStep: () -> Unit = {}) = compose.pageTexts(onStep)

    private fun gone(text: String) = assertFalse("$text in ${texts()}", texts().any { text in it })

    private val switch get() = compose.onNodeWithText("同步背景心率")

    // 開啟與關閉

    @Test
    fun `when off there is only the switch and what it does`() {
        show(on(SyncStatus.Off).copy(pending = 36, lastSuccess = time(12, 1), expired = 4, isRecording = false))
        switch.assertIsOff().assertIsEnabled()
        assertEquals(
            listOf("同步到 iPhone", "同步背景心率", "寫入 Apple 健康", "把手錶量到的背景心率，用藍牙傳到 iPhone，寫入 Apple 健康。"), texts()
        )
    }

    /** 使用者要先知道會送出哪些資料，才能決定要不要開啟。 */
    @Test
    fun `turning on first shows what will be sent and does nothing before the answer`() {
        show(on(SyncStatus.Off).copy(pending = 1_240, oldest = time(12, 2)))
        press("同步背景心率")
        assertEquals(
            listOf(
                "開啟同步？", "之後量到的背景心率，會寫入 iPhone 的 Apple 健康。",
                "手錶上現有的 1,240 筆也會一併傳送，最早是 12月2日。", "之後要刪除，請到 iPhone 的「健康」App。", "開啟", "取消"
            ),
            texts()
        )
        assertEquals(emptyList<String>(), taps)

        press("取消")
        assertEquals("cancelled", emptyList<String>(), taps)
        switch.assertIsOff()

        press("同步背景心率")
        press("開啟")
        assertEquals(listOf("on"), taps)
        scrollTo("同步到 iPhone")
    }

    @Test
    fun `leaving the question counts as no`() {
        var isOpen by mutableStateOf(true)
        show { if (isOpen) HealthSyncScreen(on(SyncStatus.Off), { taps += "on" }, {}, {}, {}) }
        press("同步背景心率")
        scrollTo("開啟同步？")
        isOpen = false
        compose.waitForIdle()
        isOpen = true
        compose.waitForIdle()
        switch.assertIsOff()
        assertEquals(emptyList<String>(), taps)
    }

    @Test
    fun `before turning on it says when there is nothing or it cannot tell`() {
        show(on(SyncStatus.Off).copy(pending = 0))
        press("同步背景心率")
        scrollTo("手錶上目前沒有要傳的紀錄。")
        listOf(on(SyncStatus.Off).copy(pending = null), on(SyncStatus.Off).copy(pending = 3, oldest = null)).forEach {
            page = it
            compose.waitForIdle()
            scrollTo("目前讀不到手錶上的紀錄。讀得到之後，現有的也會一併傳送。")
            gone("手錶上目前沒有要傳的紀錄")
        }
    }

    /** 手錶時間調錯過的話，最早的一筆可能差了一年，只寫月與日會讓人以為是最近的。 */
    @Test
    fun `the oldest reading of another year says so`() {
        show(on(SyncStatus.Off).copy(pending = 5, oldest = time(12, 2, year = 2025)))
        press("同步背景心率")
        scrollTo("手錶上現有的 5 筆也會一併傳送，最早是 2025年12月2日。")
    }

    @Test
    fun `turning off asks only when something would be lost`() {
        show(on(SyncStatus.Waiting).copy(pending = 0))
        switch.assertIsOn()
        press("同步背景心率")
        assertEquals("nothing to lose", listOf("off"), taps)

        taps.clear()
        page = on(SyncStatus.Waiting).copy(pending = 36)
        press("同步背景心率")
        assertEquals(listOf("關閉同步？", "還有 36 筆沒有傳。關閉後只保留 30 天，超過就會刪除，無法補回。", "關閉", "取消"), texts())
        press("取消")
        assertEquals(emptyList<String>(), taps)
        switch.assertIsOn()

        page = on(SyncStatus.Waiting).copy(pending = null)
        press("同步背景心率")
        scrollTo("目前讀不到還有幾筆沒有傳。關閉後只保留 30 天，超過就會刪除，無法補回。")
        press("關閉")
        assertEquals(listOf("off"), taps)
    }

    /** 按了沒有反應的開關，會讓人以為壞了。 */
    @Test
    fun `while clearing or not cleared the switch cannot be used`() {
        show(on(SyncStatus.Off).copy(isClearing = true, lastStop = StopReason.DATABASE))
        switch.assertIsOff().assertIsNotEnabled()
        assertEquals("正在清除資料，完成前不能開啟同步。", texts().last())

        page = on(SyncStatus.NotCleared)
        compose.waitForIdle()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        switch.assertIsOff().assertIsNotEnabled()
        assertEquals("上次沒有清除完成。請先到「設定 → 隱私與資料」再清除一次。", texts().last())
    }

    @Test
    fun `a question that is open disappears when clearing starts`() {
        show(on(SyncStatus.Off))
        press("同步背景心率")
        page = on(SyncStatus.Off).copy(isClearing = true)
        compose.waitForIdle()
        gone("開啟同步？")
        page = on(SyncStatus.Off)
        compose.waitForIdle()
        gone("開啟同步？")
    }

    // 狀態

    @Test
    fun `not connected and no app are different things`() {
        show(on(SyncStatus.NotConnected).copy(pending = 36))
        scrollTo("還沒連上 iPhone")
        scrollTo("連上後會自動同步。")
        scrollTo("36 筆")
        scrollTo("立即同步")
        compose.onNodeWithText("立即同步").assertIsNotEnabled()

        page = page.copy(isIPhoneConnected = true)
        scrollTo("找不到 iPhone App")
        scrollTo("請在 iPhone 開啟 WearBridge，並打開「寫入 Apple 健康」。下次連線後開始同步。")
        gone("還沒連上 iPhone")
    }

    @Test
    fun `while syncing the number is shown once and the button waits`() {
        show(on(SyncStatus.Syncing(820)).copy(pending = 820))
        scrollTo("正在同步，還有 820 筆")
        scrollTo("尚未同步")
        gone("還沒傳")
        scrollTo("立即同步")
        compose.onNodeWithText("立即同步").assertIsNotEnabled()

        page = on(SyncStatus.Syncing(null)).copy(pending = 820)
        scrollTo("正在同步…")
        scrollTo("還沒傳")
        scrollTo("820 筆")
    }

    @Test
    fun `everything sent`() {
        show(on(SyncStatus.Completed(0)).copy(lastSuccess = time(12, 30)))
        assertEquals(
            listOf(
                "同步到 iPhone", "同步背景心率", "寫入 Apple 健康", "已是最新", "還沒傳", "0 筆", "上次成功", "12月30日 11:28",
                "立即同步", "只傳背景心率，不傳睡眠、步數與運動。"
            ).toSet(),
            texts().toSet()
        )
        press("立即同步")
        assertEquals(listOf("sync"), taps)

        page = page.copy(status = SyncStatus.Completed(7))
        scrollTo("Apple 健康沒有收下其中 7 筆，這些不會再傳。")
    }

    /** 傳完之後又量到新的心率時，狀態不會變。上面寫「已是最新」、下面寫「還沒傳 3 筆」就互相矛盾了。 */
    @Test
    fun `it is only up to date while nothing is waiting and the database works`() {
        val done = on(SyncStatus.Completed(0))
        show(done)
        scrollTo("已是最新")
        listOf(
            done.copy(pending = 3), done.copy(pending = null),
            done.copy(condition = DatabaseCondition.NOT_WRITABLE), done.copy(condition = DatabaseCondition.UNREADABLE)
        ).forEach {
            page = it
            compose.waitForIdle()
            gone("已是最新")
            scrollTo("已連線")
            scrollTo("有新資料時會自動同步。")
        }
    }

    /** 顯示 0 筆的話，使用者會以為全部傳完了而關閉同步，或移除 App。 */
    @Test
    fun `an unreadable number is never shown as zero`() {
        show(on(SyncStatus.Waiting).copy(pending = null))
        scrollTo("目前讀不到")
        gone("0 筆")
        assertFalse("0" in texts())
    }

    // 停止原因

    @Test
    fun `every reason has its own text`() = everyReason(chinese = true)

    @Test
    @Config(qualifiers = ENGLISH_WATCH)
    fun `every reason has its own text in English`() = everyReason(chinese = false)

    private fun everyReason(chinese: Boolean) {
        show(on(SyncStatus.NotConnected))
        val others = texts().toSet()
        val direct = StopReason.entries.associateWith { reason ->
            page = on(SyncStatus.Stopped(reason)).copy(lastStop = reason)
            texts().filterNot { it in others }
        }
        direct.forEach { (reason, text) ->
            // 這支 iPhone 不能用 Apple 健康時，沒有下一步可以做
            assertEquals("$reason $text", if (reason == StopReason.HEALTH_UNAVAILABLE) 1 else 2, text.size)
        }
        assertEquals("all different", direct.values.sumOf { it.size }, direct.values.flatten().toSet().size)

        // 之後斷線了，原因與下一步仍然看得到
        direct.forEach { (reason, text) ->
            page = on(SyncStatus.NotConnected).copy(lastStop = reason)
            val end = if (chinese) "。" else "."
            val last = texts().single { it.startsWith(if (chinese) "上次沒有完成：" else "Last time it did not finish: ") }
            assertTrue(last, text.first() + end in last && last.endsWith(text.last() + if (text.size == 1) end else ""))
        }
    }

    @Test
    fun `the last reason is shown below the status and not twice`() {
        show(on(SyncStatus.NotConnected).copy(lastStop = StopReason.PERMISSION_DENIED))
        scrollTo("還沒連上 iPhone")
        scrollTo("上次沒有完成：iPhone 沒有允許寫入心率。請到 iPhone「設定 → 隱私權與安全性 → 健康 → WearBridge」開啟。")
        listOf(SyncStatus.Waiting, SyncStatus.Syncing(null), SyncStatus.Syncing(3)).forEach {
            page = page.copy(status = it)
            assertTrue("$it", texts().any { text -> text.startsWith("上次沒有完成：") })
        }
        page = page.copy(status = SyncStatus.Stopped(StopReason.PERMISSION_DENIED))
        gone("上次沒有完成")
    }

    // 補充說明

    /** 開了同步卻一直沒有資料，使用者會以為是同步壞了。只說明並帶過去，不替使用者打開。 */
    @Test
    fun `without background heart rate it says so right below the status`() {
        show(on(SyncStatus.Completed(0)).copy(isRecording = false))
        val texts = texts()
        val start = texts.indexOf("已是最新")
        assertEquals(listOf("已是最新", "背景心率沒有開啟，不會有新的資料。", "前往記錄項目", "還沒傳"), texts.subList(start, start + 4))
        press("前往記錄項目")
        assertEquals(listOf("recording"), taps)

        page = on(SyncStatus.Completed(0))
        gone("背景心率沒有開啟")
    }

    @Test
    fun `readings deleted before they were sent are not hidden`() {
        show(on(SyncStatus.Waiting).copy(expired = 1_024))
        scrollTo("有 1,024 筆太久沒有同步，已經刪除。")
        page = on(SyncStatus.Waiting)
        gone("已經刪除")
    }

    // 每一種畫面都存成圖片，供人工檢查。同時確認兩種語言沒有混在一起、按鈕都捲得到

    private fun scenes(): Map<String, @Composable () -> Unit> {
        val seen = time(12, 30)
        val pages = mapOf(
            "02_off" to on(SyncStatus.Off),
            "04_syncing" to on(SyncStatus.Syncing(820)).copy(pending = 820),
            "04b_preparing" to on(SyncStatus.Syncing(null)).copy(pending = 820, lastSuccess = seen),
            "05_completed" to on(SyncStatus.Completed(0)).copy(lastSuccess = seen),
            "05b_rejected" to on(SyncStatus.Completed(12)).copy(lastSuccess = seen),
            "05c_waiting" to on(SyncStatus.Waiting).copy(pending = 3, lastSuccess = seen, expired = 1_024),
            "05d_unreadable" to on(SyncStatus.Waiting).copy(pending = null, lastSuccess = seen),
            "06_not_connected" to on(SyncStatus.NotConnected).copy(pending = 36),
            "08_app_not_found" to on(SyncStatus.NotConnected).copy(pending = 36, isIPhoneConnected = true),
            "09_last_stop" to on(SyncStatus.NotConnected).copy(pending = 36, lastStop = StopReason.PERMISSION_DENIED),
            "10_not_recording" to on(SyncStatus.Completed(0)).copy(lastSuccess = seen, isRecording = false),
            "14_not_cleared" to on(SyncStatus.NotCleared),
            "14b_clearing" to on(SyncStatus.Off).copy(isClearing = true)
        ) + StopReason.entries.associate {
            "07_${it.name.lowercase()}" to on(SyncStatus.Stopped(it)).copy(pending = 36, lastSuccess = seen, lastStop = it)
        }
        return pages.mapValues { (_, page) -> @Composable { HealthSyncScreen(page, {}, {}, {}, {}) } } + mapOf(
            "03_turn_on" to @Composable { TurnOnScreen(on(SyncStatus.Off).copy(pending = 1_240, oldest = time(12, 2)), {}, {}) },
            "03b_turn_on_nothing" to @Composable { TurnOnScreen(on(SyncStatus.Off), {}, {}) },
            "03c_turn_on_unreadable" to @Composable { TurnOnScreen(on(SyncStatus.Off).copy(pending = null), {}, {}) },
            "11_turn_off" to @Composable { TurnOffScreen(36, {}, {}) },
            "11b_turn_off_unreadable" to @Composable { TurnOffScreen(null, {}, {}) },
            "12_health_not_synced" to health(HealthNotices(pending = 1_240, daysWithoutSync = 8)),
            "12b_health_unreadable" to health(HealthNotices(condition = DatabaseCondition.UNREADABLE), totals = emptyList()),
            "12c_health_not_writable" to health(HealthNotices(condition = DatabaseCondition.NOT_WRITABLE)),
            "12d_health_damaged" to health(HealthNotices(damagedFiles = 1)),
            "12e_health_damaged_full" to health(HealthNotices(damagedFiles = 3)),
            "15_recording" to @Composable { RecordingScreen(emptySet(), notice = null) { _, _ -> } },
            "13_clear_failed" to @Composable { PrivacyScreen({}, {}, {}, isNotCleared = true) },
            "13b_clearing" to @Composable { PrivacyScreen({}, {}, {}, isClearing = true) },
            "13c_cleared" to @Composable {
                var isClearing by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) { isClearing = false }
                PrivacyScreen({}, {}, {}, isClearing)
            },
            "15b_privacy" to @Composable { PrivacyScreen(onClearData = {}, onUnpair = {}, onPermissions = {}) },
            "15c_about" to @Composable { AboutScreen("1.0") }
        )
    }

    private val steps = DailyTotal(LocalDate.of(2026, 12, 30), DailyMetric.STEPS, 8432.0, time(12, 30))

    private fun health(notices: HealthNotices, totals: List<DailyTotal> = listOf(steps)): @Composable () -> Unit =
        { HealthScreen(setOf(Recording.ACTIVITY), totals, emptyList(), null, notices, onOpen = {}) }

    /** 寫不下而省略，或在單字中間換行的文字。 */
    private fun cutOff() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .flatMap { node -> buildList { node.config[SemanticsActions.GetTextLayoutResult].action!!(this) } }
        .filter { layout ->
            val text = layout.layoutInput.text.text
            (0 until layout.lineCount).any { line ->
                val end = layout.getLineEnd(line)
                layout.isLineEllipsized(line) || end in 1 until text.length && text[end - 1].isLatin() && text[end].isLatin()
            }
        }
        .map { it.layoutInput.text.text }

    private fun Char.isLatin() = this in 'a'..'z' || this in 'A'..'Z'

    private fun gallery(folder: String) {
        val scenes = scenes()
        var name by mutableStateOf(scenes.keys.first())
        show { key(name) { scenes.getValue(name)() } }
        val chinese = Regex("[\\u4e00-\\u9fff]")
        val english = Regex("[A-Za-z]{2,}")
        val names = setOf("iPhone", "Apple", "WearBridge", "App", "MIT")
        scenes.keys.forEach { scene ->
            name = scene
            compose.waitForIdle()
            var number = 0
            val texts = texts {
                save("sync/$folder/${scene}_${++number}")
                // 192 dp 加上大字級時，開關旁的空間放不下 Background 這個字，只能從中間斷開；內容完整
                assertEquals("cut off in $scene", emptyList<String>(), cutOff() - "Background heart rate")
            }
            val foreign = if (folder.startsWith("zh")) {
                texts.flatMap { text -> english.findAll(text).map { it.value } }.filterNot { it in names }
            } else {
                texts.filter { chinese.containsMatchIn(it) }
            }
            assertEquals(scene, emptyList<String>(), foreign)
        }
    }

    private fun save(name: String) {
        val view = compose.activity.findViewById<View>(android.R.id.content)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/reports/screens/$name.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `pictures in Chinese`() = gallery("zh_240")

    @Test
    @Config(qualifiers = ENGLISH_WATCH)
    fun `pictures in English`() = gallery("en_240")

    @Test
    @Config(qualifiers = SMALL_WATCH)
    fun `pictures on a small watch`() = gallery("zh_192")

    @Test
    @Config(qualifiers = SMALL_ENGLISH_WATCH)
    fun `pictures in English on a small watch`() = gallery("en_192")

    @Test
    @Config(qualifiers = WATCH, fontScale = 1.3f)
    fun `pictures with large text`() = gallery("zh_240_large")

    @Test
    @Config(qualifiers = ENGLISH_WATCH, fontScale = 1.3f)
    fun `pictures in English with large text`() = gallery("en_240_large")

    @Test
    @Config(qualifiers = SMALL_WATCH, fontScale = 1.3f)
    fun `pictures on a small watch with large text`() = gallery("zh_192_large")

    @Test
    @Config(qualifiers = SMALL_ENGLISH_WATCH, fontScale = 1.3f)
    fun `pictures in English on a small watch with large text`() = gallery("en_192_large")
}

/** 畫面接上 App 真正的同步與清除。資料都是假的。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, application = SyncApp::class)
class HealthSyncRouteTest {

    @get:Rule(order = 0)
    val nothingConnected = NothingConnected()

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = RuntimeEnvironment.getApplication() as SyncApp
    private val recordingStopped = CompletableDeferred<Unit>()
    private lateinit var nav: NavHostController

    @After
    fun stop() {
        sharedLink.value = null
        app.getDatabasePath("health.db").parentFile!!.setWritable(true)
        app.healthDatabase.close()
    }

    private fun open(route: String) {
        compose.setContent {
            nav = rememberSwipeDismissableNavController()
            AncsBridgeTheme {
                AppScaffold {
                    SwipeDismissableNavHost(nav, startDestination = "start") {
                        composable("start") { Text("start") }
                        settingsScreens(nav)
                        healthScreens(nav)
                    }
                }
            }
        }
        go(route)
    }

    private fun go(route: String) {
        compose.runOnUiThread { nav.navigate(route) }
        compose.waitForIdle()
    }

    private fun back() {
        compose.runOnUiThread { nav.popBackStack() }
        compose.waitForIdle()
    }

    /** 資料庫在另一個執行緒，畫面可能要等一下才會改變。 */
    private fun waitFor(text: String) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        runCatching { compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text)) }.isSuccess
    }

    private fun press(text: String) {
        waitFor(text)
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    /** 背景記錄要等系統回應，所以清除會停在一半，直到 [recordingStopped]。 */
    private fun clearButNotDone() {
        runBlocking { assertTrue(app.backgroundRecording.enable(Recording.HEART_RATE)) }
        app.onUnregister = { recordingStopped.await() }
        app.healthDatabase.addBackgroundHeartRates(listOf(HeartRateSample(System.currentTimeMillis(), 70.0)), "Asia/Taipei")
        open("settings/privacy")
        press("清除所有資料")
        press("再按一次確認清除")
        waitFor("清除中…")
    }

    @Test
    fun `clearing goes on after the screen is gone`() {
        clearButNotDone()
        back()
        compose.activityRule.scenario.moveToState(Lifecycle.State.DESTROYED)
        recordingStopped.complete(Unit)
        waitUntil("clearing ended") { !app.isClearing.value }
        assertEquals(0, app.healthDatabase.pendingHeartRateCount())
        assertEquals(SyncStatus.Off, app.healthSync.status.value)
    }

    @Test
    fun `leaving and coming back still shows that it is clearing`() {
        clearButNotDone()
        back()
        go("settings/privacy")
        waitFor("清除中…")
        recordingStopped.complete(Unit)
        waitFor("已清除")
    }

    @Test
    fun `leaving and coming back still shows that it did not finish`() {
        app.healthDatabase.addBackgroundHeartRates(listOf(HeartRateSample(System.currentTimeMillis(), 70.0)), "Asia/Taipei")
        app.healthDatabase.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
        val folder = app.getDatabasePath("health.db").parentFile!!
        assertTrue(folder.setWritable(false))
        open("settings/privacy")
        press("清除所有資料")
        press("再按一次確認清除")
        val failed = "沒有清除完成，資料可能還在。請再清除一次，之後新記錄的也會一起刪除。"
        waitFor(failed)
        back()
        go("settings/privacy")
        waitFor(failed)
        compose.onNodeWithText("已清除").assertDoesNotExist()

        assertTrue(folder.setWritable(true))
        press("清除所有資料")
        press("再按一次確認清除")
        waitFor("已清除")
        compose.onNodeWithText(failed).assertDoesNotExist()
    }

    /** 清除時，先前保留的損毀紀錄也會刪除，說明要跟著消失。 */
    @Test
    fun `the note about damaged records is gone after clearing`() {
        app.getDatabasePath("health.db").apply { parentFile!!.mkdirs() }.writeText("not a database ".repeat(100))
        open(HEALTH_ROUTE)
        waitFor("有健康紀錄損毀，舊紀錄暫時看不到。檔案還保留在手錶上。")
        go("settings/privacy")
        press("清除所有資料")
        press("再按一次確認清除")
        waitFor("已清除")
        back()
        compose.waitUntil(10_000) { compose.pageTexts().none { "損毀" in it } }
    }

    private fun noWarning() = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.pageTexts().none { it == notWritable }
    }

    /** 執行中才損毀。清除時改成刪掉整個檔案，之後就能正常儲存，不能還說存不進去。 */
    @Test
    fun `clearing a database damaged while the app runs leaves no warning`() {
        store(*LongArray(500) { it * 60_000L })
        app.healthDatabase.close()
        RandomAccessFile(app.getDatabasePath("health.db"), "rw").use { it.write(ByteArray(100) { 0x55 }) }
        open("settings/privacy")
        press("清除所有資料")
        press("再按一次確認清除")
        waitFor("已清除")
        go(HEALTH_ROUTE)
        waitFor("運動紀錄")
        noWarning()
    }

    /** 停在健康頁，提醒要自己消失。空間已滿是用頁數上限製造的，觸發器讓清空資料表也需要新的頁。 */
    @Test
    fun `the warning on the open page goes away once everything is cleared`() {
        runBlocking(app.healthDispatcher) {
            assertTrue(app.healthDatabase.saveWorkout(Workout("a", WorkoutType.YOGA, 1_000, updatedAt = 1_500, zone = "Asia/Taipei")))
            val db = app.healthDatabase.writableDatabase
            db.execSQL("CREATE TABLE extra (data)")
            db.execSQL("CREATE TRIGGER t BEFORE DELETE ON workout BEGIN INSERT INTO extra VALUES (zeroblob(100000)); END")
            db.rawQuery("PRAGMA max_page_count = 1", null).use { it.moveToFirst() }
        }
        open(HEALTH_ROUTE)
        store(*LongArray(5_000) { it * 60_000L })
        waitFor(notWritable)

        app.clearAllData()
        waitUntil("clearing ended") { !app.isClearing.value }
        assertEquals(SyncStatus.Off, app.healthSync.status.value)
        noWarning()
    }

    /** 沒有刪掉時，問題還在，提醒也要留著。 */
    @Test
    fun `the warning stays when nothing could be deleted`() {
        store(System.currentTimeMillis())
        app.healthDatabase.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
        val folder = app.getDatabasePath("health.db").parentFile!!
        assertTrue(folder.setWritable(false))
        open(HEALTH_ROUTE)
        app.clearAllData()
        waitUntil("clearing ended") { !app.isClearing.value }
        assertEquals(SyncStatus.NotCleared, app.healthSync.status.value)
        waitFor(notWritable)
    }

    private val notWritable = "目前無法儲存新的健康資料。請確認手錶還有儲存空間。"

    private fun store(vararg times: Long) = runBlocking(app.healthDispatcher) {
        app.healthDatabase.addBackgroundHeartRates(times.map { HeartRateSample(it, 70.0) }, "Asia/Taipei")
    }

    private fun texts() = compose.pageTexts()

    /** 從選單進去，看到實際的筆數，確認之後才開始傳，傳完馬上看得到結果。 */
    @Test
    fun `turning it on from the menu sends what is stored`() {
        val link = AnsweringLink()
        sharedLink.value = link
        val now = System.currentTimeMillis()
        store(now - 120_000, now - 60_000, now)
        open(HEALTH_ROUTE)
        press("同步到 iPhone")
        press("同步背景心率")
        waitFor("取消")
        assertTrue("${texts()}", texts().any { it.startsWith("手錶上現有的 3 筆也會一併傳送，最早是 ") })
        assertEquals(emptyList<SyncMessage>(), link.received)
        assertFalse(SyncSettings(app).isEnabled)

        press("開啟")
        waitFor("已是最新")
        waitFor("0 筆")
        assertEquals(3, link.samples.size)
        assertFalse("尚未同步" in texts())
    }

    /** 開啟時已經自動同步過，所以要等它結束、沒有東西可傳時再按，才知道是不是按鈕的作用。 */
    @Test
    fun `the button starts a sync of its own`() {
        val link = AnsweringLink()
        sharedLink.value = link
        store(System.currentTimeMillis())
        app.healthSync.enable()
        open("health/sync")
        waitFor("已是最新")
        waitFor("0 筆")
        assertEquals(SyncStatus.Completed(rejected = 0), app.healthSync.status.value)
        assertEquals("the sync from turning it on", 1, link.received.count { it is Hello })

        press("立即同步")
        waitUntil("the iPhone is asked again") { link.received.count { it is Hello } == 2 }
        waitUntil("completed again") { app.healthSync.status.value is SyncStatus.Completed }
        assertEquals("nothing is sent twice", 1, link.samples.size)
    }

    /** 背景心率要由使用者自己打開，這一頁只帶他過去。 */
    @Test
    fun `the button only leads to the recordings`() {
        app.healthSync.enable()
        open("health/sync")
        press("前往記錄項目")
        waitFor("背景心率")
        assertEquals(emptySet<Recording>(), app.backgroundRecording.enabled.value)
    }

    /** 斷線後狀態只剩「沒有連線」，使用者晚一點才看手錶，仍然要知道該怎麼辦。 */
    @Test
    fun `the reason is still there after the link is lost`() {
        val refusing = AnsweringLink { HelloOk(it.session, SyncResult.OK, 1, 1, 1, listOf(SyncPermission.DENIED)) }
        sharedLink.value = refusing
        store(System.currentTimeMillis())
        app.healthSync.enable()
        open("health/sync")
        press("立即同步")
        waitFor("iPhone 沒有允許寫入心率")
        sharedLink.value = null
        waitFor("還沒連上 iPhone")
        assertTrue("${texts()}", texts().any { it.startsWith("上次沒有完成：iPhone 沒有允許寫入心率") })
        waitFor("1 筆")
    }

    @Test
    fun `connected without a link asks to open the app on the iPhone`() {
        app.healthSync.enable()
        open("health/sync")
        waitFor("還沒連上 iPhone")
        sharedConnection.value = ConnectionState.Connected("iPhone")
        waitFor("找不到 iPhone App")
    }

    /** 還沒連上時，打開 iPhone App 沒有用，不能叫使用者去做。 */
    @Test
    fun `only a finished connection asks to open the app on the iPhone`() {
        app.healthSync.enable()
        open("health/sync")
        val notConnected = listOf(
            ConnectionState.Idle, ConnectionState.Scanning, ConnectionState.Connecting("iPhone"), ConnectionState.Bonding("iPhone"),
            ConnectionState.Disconnected(), ConnectionState.Error("")
        )
        for (state in notConnected) {
            sharedConnection.value = ConnectionState.Connected("iPhone")
            waitFor("找不到 iPhone App")
            sharedConnection.value = state
            waitFor("還沒連上 iPhone")
            assertFalse("$state", "找不到 iPhone App" in texts())
        }
    }

    /** 只開每日活動時，同樣不會有新的心率。 */
    @Test
    fun `the page knows whether heart rate is recorded`() {
        val notice = "背景心率沒有開啟，不會有新的資料。"
        app.healthSync.enable()
        runBlocking { assertTrue(app.backgroundRecording.enable(Recording.ACTIVITY)) }
        open("health/sync")
        waitFor(notice)
        runBlocking { assertTrue(app.backgroundRecording.enable(Recording.HEART_RATE)) }
        compose.waitUntil(10_000) { notice !in texts() }
    }

    @Test
    fun `the page shows how many were deleted before they were sent`() {
        app.healthSync.enable()
        SyncSettings(app).addExpired(1_024)
        open("health/sync")
        waitFor("有 1,024 筆太久沒有同步，已經刪除。")
    }

    /** 傳完之後新的資料存不進去，筆數仍然是 0，不能說「已是最新」。 */
    @Test
    fun `the page is not up to date when new data cannot be saved`() {
        val now = System.currentTimeMillis()
        store(now - 60_000)
        app.healthDatabase.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
        sharedLink.value = AnsweringLink()
        app.healthSync.enable()
        open("health/sync")
        waitFor("已是最新")
        assertTrue(app.getDatabasePath("health.db").parentFile!!.setWritable(false))
        store(now)
        waitFor("已連線")
        waitFor("0 筆")
        assertFalse("已是最新" in texts())
    }

    /** 真的打不開資料庫。這時顯示 0 筆的話，使用者會以為都傳完了。 */
    @Test
    fun `a database that cannot be opened is not shown as nothing to send`() {
        runBlocking(app.healthDispatcher) { // App 啟動時已經建立了檔案
            app.healthDatabase.close()
            app.deleteDatabase("health.db")
            assertTrue(app.getDatabasePath("health.db").mkdirs())
        }
        app.healthSync.enable()
        open("health/sync")
        waitFor("目前讀不到")
        assertFalse("0 筆" in texts())
        press("同步背景心率")
        waitFor("目前讀不到還有幾筆沒有傳。關閉後只保留 30 天，超過就會刪除，無法補回。")
    }

    /** 讀得到、也傳出去了，只是記不下「已經傳過」。說成「讀不到」的話，和頁面上看得到的筆數互相矛盾。 */
    @Test
    fun `a result that cannot be saved is not described as unreadable only`() {
        store(System.currentTimeMillis())
        app.healthDatabase.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
        assertTrue(app.getDatabasePath("health.db").parentFile!!.setWritable(false))
        val link = AnsweringLink()
        sharedLink.value = link
        app.healthSync.enable()
        open("health/sync")
        waitFor("無法讀取或儲存手錶上的健康紀錄")
        assertEquals(1, link.samples.size)
        waitFor("1 筆")
    }

    @Test
    fun `turning it off keeps what is stored`() {
        store(System.currentTimeMillis())
        app.healthSync.enable()
        open("health/sync")
        press("同步背景心率")
        press("關閉")
        waitFor("把手錶量到的背景心率，用藍牙傳到 iPhone，寫入 Apple 健康。")
        assertFalse(SyncSettings(app).isEnabled)
        assertEquals(1, runBlocking(app.healthDispatcher) { app.healthDatabase.pendingHeartRateCount() })
    }

    @Test
    fun `while clearing it says so and stays off`() {
        app.healthSync.enable()
        clearButNotDone()
        go("health/sync")
        waitFor("正在清除資料，完成前不能開啟同步。")
        compose.onNodeWithText("同步背景心率").assertIsNotEnabled()
        recordingStopped.complete(Unit)
        waitFor("把手錶量到的背景心率，用藍牙傳到 iPhone，寫入 Apple 健康。")
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        compose.onNodeWithText("同步背景心率").assertIsEnabled().assertIsOff()
    }
}

/**
 * 停在同步頁時離開，再打開 App，要回到同一個畫面，不能疊上另一個。
 * 模擬環境不會照系統的規則疊畫面，這裡檢查 App 自己的部分；系統用來判斷的條件見 [OpenAppTest]。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, application = SyncApp::class, shadows = [TrackingBluetoothManager::class])
class OpenAppOnSyncPageTest {

    @get:Rule(order = 0)
    val nothingConnected = NothingConnected()

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private val app = RuntimeEnvironment.getApplication() as SyncApp

    init {
        app.setUpdateMode(UpdateMode.OFF) // 測試時不要真的連上 GitHub
        forgetPreviousApp()
    }

    /** AndroidX 只記住整個行程的第一個 Application，不清掉的話，MainActivity 的 ViewModel 會用到前一項測試的。 */
    private fun forgetPreviousApp() =
        AndroidViewModelFactory::class.java.getDeclaredField("_instance").apply { isAccessible = true }.set(null, null)

    @After
    fun stop() = app.healthDatabase.close()

    private fun press(text: String) {
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runCatching { compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text)) }.isSuccess
        }
        compose.onNodeWithText(text).performClick()
        compose.waitForIdle()
    }

    private fun assertOnSyncPage() = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodesWithText("寫入 Apple 健康").fetchSemanticsNodes().size == 1
    }

    @Test
    fun `opening the app again or tapping a notification returns to the same page once`() {
        val fromList = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(ComponentName(app, MainActivity::class.java))
        ActivityScenario.launch<MainActivity>(fromList).use { scenario ->
            scenario.onActivity {
                assertSame("畫面用的不是這項測試的 App", app, ViewModelProvider(it)[MainViewModel::class.java].getApplication())
            }
            press("健康與運動")
            press("同步到 iPhone")
            assertOnSyncPage()
            var first: MainActivity? = null
            scenario.onActivity { first = it }
            while (shadowOf(app).nextStartedActivity != null) Unit

            for (intent in listOf(fromList, MainActivity.openIntent(app), MainActivity.openIntent(app))) {
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }
                scenario.moveToState(Lifecycle.State.RESUMED)
                assertOnSyncPage()
            }
            scenario.onActivity { assertSame(first, it) }
            assertNull("no other screen", shadowOf(app).nextStartedActivity)

            // 退一次是健康頁，再退一次是首頁，中間沒有重複的
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            compose.onNodeWithText("寫入 Apple 健康").assertDoesNotExist()
            compose.onNodeWithText("睡眠").assertIsDisplayed()
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitForIdle()
            compose.onNodeWithText("睡眠").assertDoesNotExist()
            compose.onNodeWithText("健康與運動").assertIsDisplayed()
        }
    }
}
