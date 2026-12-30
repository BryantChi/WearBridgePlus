package com.wearos.ancsbridge.health

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/**
 * 資料夾唯讀，又沒有現成的 -journal 檔：SQLite 建不出復原用的日誌，回報的是「唯讀」，與 [BlockedJournalTest] 的「打不開」不同。
 * App 啟動時要結束中斷的運動，這時丟出例外的話，系統每次重開 App 都會再閃退一次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReadOnlyFolderTest {

    private val context = RuntimeEnvironment.getApplication()
    private val file: File = context.getDatabasePath("health.db")
    private val folder: File = file.parentFile!!
    private val database = HealthDatabase(context)
    private val running = Workout("a", WorkoutType.YOGA, 1_000, updatedAt = 1_500, zone = "Asia/Taipei")
    private val beat = HeartRateSample(60_000, 61.0)

    @Before
    fun block() {
        assertTrue(database.saveWorkout(running))
        database.addBackgroundHeartRates(listOf(beat), "Asia/Taipei")
        // Robolectric 預設把日誌放在記憶體，要改成會建立檔案的模式
        val mode = database.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use {
            it.moveToFirst()
            it.getString(0)
        }
        assertEquals("delete", mode)
        assertFalse(File(file.path + "-journal").exists())
        assertTrue(folder.setWritable(false))
    }

    private fun unblock() = assertTrue(folder.setWritable(true))

    @After
    fun close() {
        folder.setWritable(true)
        database.close()
    }

    /** 確認真的遇到唯讀的錯誤，而不是別種本來就會處理的錯誤。 */
    private fun assertRefusedAsReadOnly() = assertEquals(
        setOf("Health database is read-only: SQLiteReadOnlyDatabaseException"),
        ShadowLog.getLogsForTag("HealthDatabase").map { it.msg }.toSet()
    )

    private fun assertUnchanged() {
        assertEquals(listOf(running), listOfNotNull(database.unfinishedWorkout()))
        assertEquals(emptyList<Workout>(), database.finishedWorkouts())
        assertEquals(listOf(beat), database.backgroundHeartRates(0, Long.MAX_VALUE))
        assertEquals("not damaged, so it stays where it is", listOf("health.db"), folder.list()!!.toList())
    }

    private fun TestScope.controller() = WorkoutController(
        FakeHealthProvider(), database, backgroundScope, StandardTestDispatcher(testScheduler)
    )

    @Test
    fun `the app starts although an interrupted workout cannot be closed`() = runTest {
        val workouts = controller()
        workouts.recover()
        assertNull(workouts.live.value)
        assertRefusedAsReadOnly()
        assertUnchanged()

        unblock()
        workouts.recover()
        assertEquals("closed at its last update", 1_500L, database.workout("a")!!.endedAt)
    }

    @Test
    fun `a workout is reported as not saved`() {
        val next = running.copy(id = "b", endedAt = 2_000)
        assertFalse(database.saveWorkout(next))
        assertRefusedAsReadOnly()
        assertUnchanged()
        assertEquals(DatabaseCondition.NOT_WRITABLE, database.condition.value)

        unblock()
        assertTrue("the same object is usable again", database.saveWorkout(next))
        assertEquals(DatabaseCondition.OK, database.condition.value)
        database.close()
        HealthDatabase(context).use { assertEquals(listOf(next), it.finishedWorkouts()) }
    }

    @Test
    fun `heart rates are not stored and nothing is counted as expired`() {
        val later = listOf(10, 31).map { HeartRateSample(beat.time + it * 24 * 3_600_000L, 70.0) }
        assertEquals(0, database.addBackgroundHeartRates(later, "Asia/Taipei"))
        assertRefusedAsReadOnly()
        assertUnchanged()

        unblock()
        assertEquals("the same object is usable again", 1, database.addBackgroundHeartRates(later, "Asia/Taipei"))
        assertEquals(later, database.backgroundHeartRates(0, Long.MAX_VALUE))
    }

    /** 刪不掉時不能說已經清除，資料其實都還在。 */
    @Test
    fun `clearing says that the data is still there`() {
        assertFalse(database.clear())
        assertTrue(file.exists())
        assertUnchanged()
        assertEquals("nothing was deleted", DatabaseCondition.NOT_WRITABLE, database.condition.value)

        unblock()
        assertTrue(database.clear())
        assertNull(database.unfinishedWorkout())
        assertEquals(emptyList<HeartRateSample>(), database.backgroundHeartRates(0, Long.MAX_VALUE))
        assertTrue("usable again", database.saveWorkout(running))
    }

    /** 標記失敗卻沒有人知道的話，同步會一直重送同一批。 */
    @Test
    fun `the caller learns that samples could not be marked`() {
        assertFalse(database.markHeartRates(listOf(beat.time), SyncState.CONFIRMED))
        assertRefusedAsReadOnly()
        assertEquals("still waiting", 1, database.pendingHeartRateCount())

        unblock()
        assertTrue(database.markHeartRates(listOf(beat.time), SyncState.CONFIRMED))
        assertEquals(0, database.pendingHeartRateCount())
    }

    /** 刪除之後、提交時才失敗：資料整個復原，筆數也不能算，否則每失敗一次就多算一次。 */
    @Test
    fun `samples that are back after a failed write are not counted as expired`() {
        unblock()
        val later = listOf(10, 31).map { HeartRateSample(beat.time + it * 24 * 3_600_000L, 70.0) }
        val beats = object : AbstractList<HeartRateSample>() {
            override val size = 2
            override fun get(index: Int): HeartRateSample {
                if (index == 1) assertTrue(folder.setWritable(false))
                return later[index]
            }
        }
        assertEquals(0, database.addBackgroundHeartRates(beats, "Asia/Taipei"))
        val log = ShadowLog.getLogsForTag("HealthDatabase").single().msg
        assertEquals("Health database not readable or writable: SQLiteDiskIOException", log)

        // 復原用的日誌還留在唯讀的資料夾裡，恢復可寫入後 SQLite 才讀得到資料
        assertNull("unreadable is not the same as empty", database.pendingHeartRateCount())
        assertEquals(DatabaseCondition.UNREADABLE, database.condition.value)
        assertFalse(database.saveWorkout(running))
        assertEquals("a failed write proves nothing about reading", DatabaseCondition.UNREADABLE, database.condition.value)
        unblock()
        assertUnchanged()
        assertEquals("really deleted now", 1, database.addBackgroundHeartRates(later, "Asia/Taipei"))
        assertEquals("and only counted once", 0, database.addBackgroundHeartRates(later, "Asia/Taipei"))
        assertEquals(later, database.backgroundHeartRates(0, Long.MAX_VALUE))
    }
}
