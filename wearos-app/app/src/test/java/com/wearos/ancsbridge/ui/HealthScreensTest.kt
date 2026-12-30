package com.wearos.ancsbridge.ui

import android.graphics.Bitmap
import android.graphics.Canvas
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
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.health.services.client.data.DataType
import androidx.lifecycle.Lifecycle
import androidx.wear.compose.material3.AppScaffold
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.health.DailyMetric
import com.wearos.ancsbridge.health.DailyTotal
import com.wearos.ancsbridge.health.DatabaseCondition
import com.wearos.ancsbridge.health.HealthCapabilities
import com.wearos.ancsbridge.health.HealthUnavailableException
import com.wearos.ancsbridge.health.HeartRateReading
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.LiveWorkout
import com.wearos.ancsbridge.health.Recording
import com.wearos.ancsbridge.health.SleepNight
import com.wearos.ancsbridge.health.SleepSegment
import com.wearos.ancsbridge.health.SyncState
import com.wearos.ancsbridge.health.Workout
import com.wearos.ancsbridge.health.WorkoutPhase
import com.wearos.ancsbridge.health.WorkoutType
import com.wearos.ancsbridge.health.sync.SyncSettings
import com.wearos.ancsbridge.ui.theme.AncsBridgeTheme
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HealthScreensTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(content: @Composable () -> Unit) = compose.setContent {
        AncsBridgeTheme { Box(Modifier.background(Color.Black)) { AppScaffold { content() } } }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val view = compose.activity.findViewById<View>(android.R.id.content)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File("build/reports/screens/$name.png").apply { parentFile!!.mkdirs() }
            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun scrollTo(text: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    private fun gone(text: String) = compose.onNodeWithText(text).assertDoesNotExist()

    /** 按錶冠回到錶面時畫面還在記憶體裡，但感測器不能繼續開著。 */
    @Test
    fun `heart rate stops measuring when the watch face is shown`() {
        var measuring = false
        val readings = callbackFlow<HeartRateReading> {
            measuring = true
            trySend(HeartRateReading.Value(72.0))
            awaitClose { measuring = false }
        }
        show { HeartRateRoute(readings) }
        compose.onNodeWithText("72").assertIsDisplayed()
        assertTrue(measuring)

        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertFalse("the sensor is still on", measuring)

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertTrue("measures again when the user returns", measuring)
    }

    @Test
    fun `a watch without heart rate says so`() {
        show { HeartRateRoute(flow { throw HealthUnavailableException(null) }) }
        compose.onNodeWithText("這支手錶沒有提供健康資料", substring = true).assertIsDisplayed()
    }

    private val run = Workout(
        "a", WorkoutType.OUTDOOR_RUN, startedAt = 0, updatedAt = 0, zone = "Asia/Taipei", endedAt = 1,
        activeMillis = 1_650_000, distanceMeters = 5000.0, calories = 321.4, averageHeartRate = 142.0,
        maxHeartRate = 171.0, maxSpeed = 4.0
    )

    @Test
    fun `with nothing turned on it explains how to start and shows no numbers`() {
        show { HealthScreen(emptySet(), totals = emptyList(), heartRates = emptyList(), lastNight = null, onOpen = {}) }
        save("health_off")
        scrollTo("還沒有記錄任何項目。請到「記錄項目」選擇。")
        gone("步數")
        gone("正在等第一筆資料，可能需要幾分鐘。")
        scrollTo("記錄項目")
    }

    @Test
    fun `before the first reading it says so instead of showing zero`() {
        show { HealthScreen(setOf(Recording.ACTIVITY), emptyList(), emptyList(), null, onOpen = {}) }
        scrollTo("正在等第一筆資料，可能需要幾分鐘。")
        gone("0")
    }

    private val notSynced = "已經 7 天沒有同步成功，還有 1,240 筆沒有傳。iPhone App 可能已到期，請重新安裝後開啟。"
    private val unreadable = "目前讀不到健康紀錄，也無法記錄新的資料。請確認手錶還有儲存空間。"
    private val notWritable = "目前無法儲存新的健康資料。請確認手錶還有儲存空間。"
    private val damaged = "有健康紀錄損毀，舊紀錄暫時看不到。檔案還保留在手錶上。"
    private val damagedFull = "損毀的紀錄已保留 3 份，不能再多。之後再損毀的檔案會直接刪除。"
    private val waiting = "正在等第一筆資料，可能需要幾分鐘。"
    private val steps = listOf(DailyTotal(LocalDate.of(2026, 12, 28), DailyMetric.STEPS, 8432.0, 0))

    private var notices by mutableStateOf(HealthNotices())

    private fun showNotices(first: HealthNotices, totals: List<DailyTotal> = steps) {
        notices = first
        show { HealthScreen(setOf(Recording.ACTIVITY), totals, emptyList(), null, notices, onOpen = {}) }
    }

    /** 整頁都沒有出現。[gone] 只看目前的畫面，捲到別處時也會通過。 */
    private fun nowhere(text: String) = assertFalse(text, text in compose.pageTexts())

    private fun assertOrder(vararg expected: String) =
        assertEquals(expected.toList(), compose.pageTexts().filter { it in expected })

    /** 使用者不會每天打開同步頁，iPhone App 到期之後，要在這裡才會發現。 */
    @Test
    fun `after 7 days without a sync it says so above the numbers`() {
        showNotices(HealthNotices(pending = 1_240, daysWithoutSync = 7))
        assertOrder("健康與運動", notSynced, "步數")
        listOf(
            HealthNotices(pending = 1_240, daysWithoutSync = 6),
            HealthNotices(pending = 0, daysWithoutSync = 30),
            HealthNotices(pending = null, daysWithoutSync = 30),
            HealthNotices(pending = 1_240, daysWithoutSync = null)
        ).forEach {
            notices = it
            assertEquals("$it", emptyList<String>(), compose.pageTexts().filter { text -> "沒有同步成功" in text })
        }
    }

    /** 資料存不進去時，「正在等第一筆資料」會讓使用者一直等下去。 */
    @Test
    fun `a database that does not work is not described as waiting`() {
        showNotices(HealthNotices(condition = DatabaseCondition.UNREADABLE), totals = emptyList())
        scrollTo(unreadable)
        nowhere(waiting)
        notices = HealthNotices(condition = DatabaseCondition.NOT_WRITABLE)
        scrollTo(notWritable)
        nowhere(waiting)
        nowhere(unreadable)
        notices = HealthNotices()
        scrollTo(waiting)
        nowhere(notWritable)
    }

    @Test
    fun `damaged records are mentioned at the bottom, and at the top once no more can be kept`() {
        showNotices(HealthNotices(damagedFiles = 1))
        assertEquals(damaged, compose.pageTexts().last())
        nowhere(damagedFull)
        notices = HealthNotices(damagedFiles = 2)
        scrollTo(damaged)
        notices = HealthNotices(damagedFiles = 3, pending = 1_240, daysWithoutSync = 7)
        assertOrder("健康與運動", damagedFull, notSynced, "步數")
        nowhere(damaged)
        notices = HealthNotices()
        nowhere(damagedFull)
        nowhere(damaged)
    }

    @Test
    fun `the menu opens the sync page`() {
        val opened = mutableListOf<String>()
        show { HealthScreen(emptySet(), emptyList(), emptyList(), null, onOpen = { opened += it }) }
        val menu = compose.pageTexts()
        val start = menu.indexOf("運動紀錄")
        assertEquals(listOf("運動紀錄", "睡眠", "同步到 iPhone", "心率"), menu.subList(start, start + 4))
        scrollTo("同步到 iPhone")
        compose.onNodeWithText("同步到 iPhone").performClick()
        assertEquals(listOf("health/sync"), opened)
    }

    /** 真的從設定與資料庫讀出來。心率是假的。 */
    @Test
    @Config(application = AncsApplication::class)
    fun `the page finds out by itself that nothing was sent for 8 days`() {
        val app = compose.activity.application as AncsApplication
        val now = System.currentTimeMillis()
        SyncSettings(app).enable(now - 8 * 24 * hour - 60_000)
        app.healthDatabase.addBackgroundHeartRates(listOf(HeartRateSample(now, 70.0)), "Asia/Taipei")
        show { HealthRoute(onOpen = {}) }
        waitFor("已經 8 天沒有同步成功，還有 1 筆沒有傳。iPhone App 可能已到期，請重新安裝後開啟。")

        app.healthDatabase.markHeartRates(listOf(now), SyncState.CONFIRMED)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("沒有同步成功", substring = true).fetchSemanticsNodes().isEmpty() }
    }

    /** 讀取時才發現損毀，檔案移開之後要自己再讀一次，不能停在「讀不到」。 */
    @Test
    @Config(application = AncsApplication::class)
    fun `the page recovers from a damaged file and says so`() {
        val app = compose.activity.application as AncsApplication
        app.getDatabasePath(app.healthDatabase.databaseName).apply { parentFile!!.mkdirs() }.writeText("not a database ".repeat(100))
        show { HealthRoute(onOpen = {}) }
        waitFor(damaged)
        nowhere(unreadable)
    }

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) { runCatching { scrollTo(text) }.isSuccess }
    }

    @Test
    fun `each recording is switched on its own`() {
        val changes = mutableListOf<Pair<Recording, Boolean>>()
        show { RecordingScreen(setOf(Recording.ACTIVITY), notice = null) { item, on -> changes += item to on } }
        save("health_recording")
        scrollTo("睡眠時間")
        compose.onNodeWithText("睡眠時間").performClick()
        scrollTo("每日活動")
        compose.onNodeWithText("每日活動").performClick()
        assertEquals(listOf(Recording.SLEEP to true, Recording.ACTIVITY to false), changes)
        scrollTo("背景心率")
        // 開啟同步後，心率不再只留在手錶上，保留的時間也不同
        scrollTo("每分鐘最多一筆，保留 30 天；等待同步的最多 90 天")
        scrollTo("由手錶自行量測，不是小米 App 的紀錄。只存在手錶上；開啟「同步到 iPhone」時，背景心率也會寫入 Apple 健康。")
    }

    private val hour = 3_600_000L
    private val night = SleepNight(
        LocalDate.of(2026, 12, 28), listOf(SleepSegment(0, 4 * hour), SleepSegment(4 * hour + 1_200_000, 8 * hour))
    )

    @Test
    fun `a night shows time asleep, times awake and heart rate, and no invented stages`() {
        show { SleepScreen(enabled = true, nights = listOf(night to 53.6)) }
        save("health_sleep")
        scrollTo("7 小時 40 分")
        scrollTo("中途醒來 1 次，共 20 分鐘")
        scrollTo("睡眠平均心率 54")
        scrollTo("手錶只回報睡著或醒著，沒有深睡、淺睡或 REM。")
    }

    @Test
    fun `sleep page without data says why`() {
        show { SleepScreen(enabled = false, nights = emptyList()) }
        scrollTo("請先到「記錄項目」開啟「睡眠時間」。")
    }

    @Test
    fun `the summary shows last night and today's heart rate`() {
        val beats = listOf(HeartRateSample(1, 52.0), HeartRateSample(2, 121.0), HeartRateSample(3, 70.0))
        show { HealthScreen(Recording.entries.toSet(), emptyList(), beats, night, onOpen = {}) }
        scrollTo("7 小時 40 分")
        scrollTo("52–121 下／分")
    }

    @Test
    fun `daily totals show only what was measured`() {
        val day = LocalDate.of(2026, 12, 28)
        show {
            HealthScreen(
                enabled = setOf(Recording.ACTIVITY),
                totals = listOf(
                    DailyTotal(day, DailyMetric.STEPS, 8432.0, 0),
                    DailyTotal(day, DailyMetric.DISTANCE, 6120.0, 0),
                    DailyTotal(day, DailyMetric.CALORIES, 1833.6, 0)
                ),
                heartRates = emptyList(), lastNight = null, onOpen = {}
            )
        }
        save("health_daily")
        scrollTo("8,432")
        scrollTo("6.12 公里")
        scrollTo("1,834 大卡")
        gone("樓層")
    }

    @Test
    fun `heart rate shows the current value and range`() {
        show { HeartRateScreen(HeartRateReading.Value(72.4), lowest = 65, highest = 90) }
        save("health_heart_rate")
        compose.onNodeWithText("72").assertIsDisplayed()
        compose.onNodeWithText("最低 65 · 最高 90").assertIsDisplayed()
    }

    @Test
    fun `a loose watch gets advice, not a number`() {
        show { HeartRateScreen(HeartRateReading.NotWorn, lowest = null, highest = null) }
        compose.onNodeWithText("請把手錶戴緊再測量。").assertIsDisplayed()
    }

    @Test
    fun `another app's workout is only replaced after confirming`() {
        val started = mutableListOf<Pair<WorkoutType, Boolean>>()
        show {
            WorkoutTypeScreen(
                listOf(WorkoutType.OUTDOOR_RUN), conflict = WorkoutType.OUTDOOR_RUN, notice = null
            ) { type, replace -> started += type to replace }
        }
        save("workout_conflict")
        scrollTo("另一個 App 正在記錄運動。在這裡開始會結束那一筆。")
        scrollTo("結束它並開始")
        compose.onNodeWithText("結束它並開始").performClick()
        assertEquals(listOf(WorkoutType.OUTDOOR_RUN to true), started)
    }

    @Test
    fun `a running workout keeps counting between updates`() {
        val live = LiveWorkout(run.copy(endedAt = null, activeMillis = 65_000), WorkoutPhase.ACTIVE, 151.0, measuredAt = 1_000)
        show { LiveWorkoutScreen(live, now = 6_000, onPause = {}, onResume = {}, onEnd = {}) }
        save("workout_live")
        compose.onNodeWithText("1:10").assertIsDisplayed()
        compose.onNodeWithText("151 下／分").assertIsDisplayed()
    }

    @Test
    fun `time stands still while paused, and ending needs a second tap`() {
        var ended = 0
        val live = LiveWorkout(run.copy(endedAt = null, activeMillis = 65_000), WorkoutPhase.PAUSED, null, measuredAt = 1_000)
        show { LiveWorkoutScreen(live, now = 60_000, onPause = {}, onResume = {}, onEnd = { ended++ }) }
        save("workout_paused")
        compose.onNodeWithText("1:05").assertIsDisplayed()
        scrollTo("繼續")
        scrollTo("結束")
        compose.onNodeWithText("結束").performClick()
        assertEquals(0, ended)
        compose.onNodeWithText("再按一次結束").performClick()
        assertEquals(1, ended)
    }

    @Test
    fun `a workout summary leaves out what was not measured and names its source`() {
        show { WorkoutDetailScreen(run, routePoints = 0, stoppedBySystem = false, onDelete = {}) }
        save("workout_detail")
        scrollTo("27:30")
        scrollTo("5.00 公里")
        scrollTo("每公里 5:30")
        scrollTo("142 下／分")
        scrollTo("WearBridge 自行量測")
        gone("爬升")
        gone("GPS 路線點數")
    }

    @Test
    fun `cycling is described by speed, not pace`() {
        val ride = run.copy(type = WorkoutType.BIKE, distanceMeters = 11_000.0)
        show { WorkoutDetailScreen(ride, routePoints = 1200, stoppedBySystem = true, onDelete = {}) }
        scrollTo("時速 24.0 公里")
        scrollTo("1,200")
        gone("平均配速")
    }

    @Test
    fun `deleting a workout needs a second tap`() {
        var deleted = 0
        show { WorkoutDetailScreen(run, routePoints = 0, stoppedBySystem = false, onDelete = { deleted++ }) }
        scrollTo("刪除這筆紀錄")
        compose.onNodeWithText("刪除這筆紀錄").performClick()
        assertEquals(0, deleted)
        compose.onNodeWithText("再按一次刪除").performClick()
        assertEquals(1, deleted)
    }

    @Test
    fun `sensor page lists what this watch lacks`() {
        val capabilities = HealthCapabilities(
            daily = setOf(DailyMetric.STEPS), sleep = false, backgroundHeartRate = true, heartRate = true,
            workouts = mapOf(WorkoutType.OUTDOOR_RUN to setOf(DataType.LOCATION, DataType.HEART_RATE_BPM))
        )
        show { SensorsScreen(capabilities, otherSensors = listOf("PPG Raw", "SpO2 Sensor")) }
        save("health_sensors")
        scrollTo("睡著或醒著")
        scrollTo("樓層")
        scrollTo("戶外跑步")
        scrollTo("瑜伽")
        scrollTo("SpO2 Sensor")
    }
}
