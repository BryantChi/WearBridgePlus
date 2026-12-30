package com.wearos.ancsbridge.health.sync

import android.content.Context
import android.os.Looper
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.SampleDataPoint
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.Recording
import com.wearos.ancsbridge.health.StartResult
import com.wearos.ancsbridge.health.Workout
import com.wearos.ancsbridge.health.WorkoutPhase
import com.wearos.ancsbridge.health.WorkoutType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

/** 「清除所有資料」和同步一起運作時，使用者要求刪除的資料不能再送出去，沒有刪掉也不能說已經清除。心率都是假的。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SyncApp::class)
class AppClearTest {

    @get:Rule
    val nothingConnected = NothingConnected()

    private val app = RuntimeEnvironment.getApplication() as SyncApp
    private val settings = SyncSettings(app)
    private val folder = app.getDatabasePath("health.db").parentFile!!

    @After
    fun stop() {
        sharedLink.value = null
        shadowOf(Looper.getMainLooper()).idle()
        folder.setWritable(true)
        app.healthDatabase.close()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun store(count: Int) = runBlocking(app.healthDispatcher) {
        app.healthDatabase.addBackgroundHeartRates(List(count) { HeartRateSample(NOW + it * 60_000L, 70.0) }, "Asia/Taipei")
    }

    private fun pending() = runBlocking(app.healthDispatcher) { app.healthDatabase.pendingHeartRateCount() }

    /** 資料夾唯讀時，資料庫與設定檔以外的檔案都還在，但刪不掉也清不空。 */
    private fun blockDatabase() {
        // Robolectric 預設把日誌放在記憶體，要改成會建立檔案的模式才會遇到唯讀
        app.healthDatabase.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
        assertTrue(folder.setWritable(false))
    }

    private fun clear() {
        app.clearAllData()
        waitUntil("clearing ended") { !app.isClearing.value }
    }

    /** 停止背景記錄要等系統回應，可能很久。這段時間不能繼續把要刪除的資料送出去。 */
    @Test
    fun `sending stops at once and not after the recording has stopped`() {
        runBlocking { assertTrue(app.backgroundRecording.enable(Recording.HEART_RATE)) }
        val answer = CompletableDeferred<Unit>()
        app.onUnregister = { answer.await() }
        store(3)
        settings.enable()
        val link = AnsweringLink { if (it is Hello) writable(it) else null }
        sharedLink.value = link
        idle()
        app.healthSync.syncNow()
        waitUntil("the first batch is sent") { link.received.size == 2 }

        app.clearAllData()
        assertTrue(app.isClearing.value)
        assertFalse(settings.isEnabled)
        assertTrue("known even if the app ends now", SyncSettings(app).isNotCleared)
        assertFalse("cannot be turned on", app.healthSync.enable())
        link.push(SyncNow())
        app.healthSync.syncNow()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        assertEquals("nothing more is sent", 2, link.received.size)
        assertTrue("still waiting for the system", app.isClearing.value)
        assertEquals("not deleted yet", 3, pending())

        answer.complete(Unit)
        waitUntil("clearing ended") { !app.isClearing.value }
        assertEquals(0, pending())
        assertEquals(SyncStatus.Off, app.healthSync.status.value)
        assertEquals(2, link.received.size)
    }

    @Test
    fun `everything about the sync is forgotten`() {
        store(3)
        settings.enable()
        settings.lastSuccess = NOW
        settings.lastStop = StopReason.PERMISSION_DENIED
        settings.addExpired(4)
        val before = settings.watchId
        assertNotNull(before)
        clear()
        assertEquals(SyncStatus.Off, app.healthSync.status.value)
        assertFalse(settings.isEnabled || settings.isNotCleared)
        assertEquals(listOf(null, null, null, null), listOf(settings.watchId, settings.enabledAt, settings.lastSuccess, settings.lastStop))
        assertEquals(0, settings.expiredCount)
        assertEquals(0, pending())

        assertTrue(app.healthSync.enable())
        assertNotEquals("a different watch for the iPhone", before, settings.watchId)
    }

    @Test
    fun `data that could not be deleted is reported and blocks the sync until it is`() {
        store(3)
        settings.enable()
        blockDatabase()
        clear()
        assertEquals(SyncStatus.NotCleared, app.healthSync.status.value)
        assertEquals(3, pending())
        assertFalse(app.healthSync.enable())

        val restarted = SyncApp()
        ReflectionHelpers.callInstanceMethod<Unit>(
            android.app.Application::class.java, restarted, "attach", ClassParameter.from(Context::class.java, app.baseContext)
        )
        assertFalse(restarted.isClearing.value)
        assertEquals("known after a restart", SyncStatus.NotCleared, restarted.healthSync.status.value)
        assertFalse(restarted.healthSync.enable())
        restarted.healthDatabase.close()

        assertTrue(folder.setWritable(true))
        assertEquals("not deleted by itself", SyncStatus.NotCleared, app.healthSync.status.value)
        clear()
        assertEquals(SyncStatus.Off, app.healthSync.status.value)
        assertEquals(0, pending())
        assertNull(settings.watchId)
        assertTrue(app.healthSync.enable())
    }

    /** 清除時手錶可能正在記錄運動，而且還有資料在路上。存下來的話，使用者要求刪除的運動會自己又出現。 */
    @Test
    fun `a running workout is stopped and what arrives later is not stored`() {
        app.health.sendsAfterDetach = true
        var started: StartResult? = null
        MainScope().launch { started = app.workouts.start(WorkoutType.OUTDOOR_RUN, emptySet()) }
        waitUntil("started") { started == StartResult.STARTED }
        val id = app.workouts.live.value!!.workout.id
        app.health.send(WorkoutPhase.ACTIVE, 1_000, beat(1))
        assertEquals("stored before clearing", 1, beatsOf(id))

        clear()
        app.health.send(WorkoutPhase.ACTIVE, 2_000, beat(2))
        app.health.send(WorkoutPhase.ENDED, 3_000, beat(3))
        idle()
        assertEquals("nothing is stored again", 0, beatsOf(id))
        assertEquals(emptyList<Workout>(), runBlocking(app.healthDispatcher) { app.healthDatabase.finishedWorkouts() })
        assertNull(runBlocking(app.healthDispatcher) { app.healthDatabase.unfinishedWorkout() })
        assertTrue("the watch stops measuring", "end" in app.health.calls)
        assertNull(app.workouts.live.value)
    }

    private fun beat(second: Long) = SampleDataPoint(DataType.HEART_RATE_BPM, 70.0, Duration.ofSeconds(second))

    /** 資料庫的工作依序執行，輪到這一件時，前面的寫入已經完成。 */
    private fun beatsOf(workout: String) = runBlocking(app.healthDispatcher) { app.healthDatabase.heartRates(workout).size }

    /** 正在清除時再要求一次，不能讓先結束的那一次把「清除中」拿掉。 */
    @Test
    fun `asking twice clears once`() {
        runBlocking { assertTrue(app.backgroundRecording.enable(Recording.HEART_RATE)) }
        val answer = CompletableDeferred<Unit>()
        app.onUnregister = { answer.await() }
        app.clearAllData()
        app.clearAllData()
        repeat(20) {
            idle()
            Thread.sleep(5)
        }
        assertTrue(app.isClearing.value)
        answer.complete(Unit)
        waitUntil("clearing ended") { !app.isClearing.value }
    }
}
