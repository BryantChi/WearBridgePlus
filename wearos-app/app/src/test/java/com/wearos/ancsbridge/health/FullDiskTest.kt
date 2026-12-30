package com.wearos.ancsbridge.health

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.health.services.client.data.CumulativeDataPoint
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.SampleDataPoint
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Duration
import java.time.Instant

/** 磁碟已滿或資料庫打不開時，不能閃退，也不能假裝已經存好。磁碟已滿是用 SQLite 的頁數上限製造的。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FullDiskTest {

    private val context = RuntimeEnvironment.getApplication()
    private val file = context.getDatabasePath("health.db")
    private val provider = FakeHealthProvider()
    private val database = HealthDatabase(context)
    private val running = Workout("a", WorkoutType.OUTDOOR_RUN, 10, updatedAt = 500, zone = "Asia/Taipei", activeMillis = 400)

    @After
    fun close() = database.close()

    private fun TestScope.controller(database: HealthDatabase = this@FullDiskTest.database) = WorkoutController(
        provider, database, backgroundScope, StandardTestDispatcher(testScheduler), clock = { 1_000_000 + testScheduler.currentTime }
    )

    private fun limitPages(pages: Int) =
        database.writableDatabase.rawQuery("PRAGMA max_page_count = $pages", null).use { it.moveToFirst() }

    /** 不能再變大，而且把 workout 表剩下的空位也用完，之後每一筆運動都存不進去。 */
    private fun fillDisk() {
        val db = database.writableDatabase
        var id = 0
        // 用最短的內容填，剩下的空位才放不下任何真正的紀錄
        val insert = { db.execSQL("INSERT INTO workout VALUES ('${id++}', '', 0, 0, '', 0, 0, $NULLS)") }
        repeat(1_000) { insert() } // 要有很多頁，否則改寫第一筆時騰出的空位就夠用了
        limitPages(1) // 不會小於目前的頁數
        while (runCatching(insert).isSuccess) Unit
    }

    private fun freeDisk() = limitPages(1_000_000)

    private fun rows(): List<List<String?>> = SQLiteDatabase.openDatabase(file.path, null, 0).use { db ->
        listOf("workout", "heart_rate", "route").flatMap { table ->
            db.rawQuery("SELECT * FROM $table", null).use { row ->
                buildList { while (row.moveToNext()) add(List(row.columnCount) { row.getString(it) }) }
            }
        }
    }

    @Test
    fun `a write that does not fit fails as a whole`() {
        fillDisk()
        val before = rows()
        assertFalse(database.saveWorkout(running))
        val beats = (1L..5_000L).map { HeartRateSample(it, 60.0) }
        database.addSamples("a", beats, emptyList())
        assertEquals("not even the part that did fit", emptyList<HeartRateSample>(), database.heartRates("a"))
        assertEquals(before, rows())

        freeDisk()
        assertTrue(database.saveWorkout(running))
        database.addSamples("a", beats, emptyList())
        assertEquals(beats, database.heartRates("a"))
    }

    /** 磁碟滿的時候讀取照樣成功。因此以為恢復正常的話，畫面上的提醒會馬上消失，新的資料卻還是存不進去。 */
    @Test
    fun `a full disk is reported until a write works again`() {
        assertEquals(DatabaseCondition.OK, database.condition.value)
        fillDisk()
        assertFalse(database.saveWorkout(running))
        assertEquals(DatabaseCondition.NOT_WRITABLE, database.condition.value)
        database.finishedWorkouts()
        assertEquals("reading works on a full disk", DatabaseCondition.NOT_WRITABLE, database.condition.value)

        freeDisk()
        assertEquals("not known before the next write", DatabaseCondition.NOT_WRITABLE, database.condition.value)
        assertTrue(database.saveWorkout(running))
        assertEquals(DatabaseCondition.OK, database.condition.value)
    }

    @Test
    fun `a database that cannot be opened is reported until it is read again`() {
        assertTrue(database.saveWorkout(running))
        database.close()
        setVersion(99) // 由更新的版本寫入，這一版打不開
        assertNull(database.pendingHeartRateCount())
        assertEquals(DatabaseCondition.UNREADABLE, database.condition.value)
        assertFalse(database.saveWorkout(running))
        assertEquals(DatabaseCondition.UNREADABLE, database.condition.value)

        setVersion(2)
        assertEquals(0, database.pendingHeartRateCount())
        assertEquals("the last write failed", DatabaseCondition.NOT_WRITABLE, database.condition.value)
        assertTrue(database.saveWorkout(running))
        assertEquals(DatabaseCondition.OK, database.condition.value)
    }

    /** 真的讀寫錯誤：寫到一半時資料夾變成唯讀，提交時就刪不掉復原用的日誌檔。 */
    @Test
    fun `a write that the disk refuses is undone`() {
        assertTrue(database.saveWorkout(running))
        val before = rows()
        val folder = file.parentFile!!
        val mode = database.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst(); it.getString(0) }
        assertEquals("delete", mode)
        val beats = object : AbstractList<HeartRateSample>() {
            override val size = 2
            override fun get(index: Int): HeartRateSample {
                if (index == 1) assertTrue(folder.setWritable(false))
                return HeartRateSample(index + 1L, 60.0)
            }
        }
        try {
            database.addSamples("a", beats, emptyList())
        } finally {
            folder.setWritable(true)
        }
        val log = ShadowLog.getLogsForTag("HealthDatabase").single().msg
        assertEquals("Health database not readable or writable: SQLiteDiskIOException", log)
        assertEquals(before, rows())

        val next = running.copy(id = "b")
        assertTrue("the same connection is usable again", database.saveWorkout(next))
        assertEquals(next, database.workout("b"))
        database.close()
        HealthDatabase(context).use {
            assertEquals(running, it.workout("a"))
            assertEquals(next, it.workout("b"))
            assertEquals("the refused part never appears", emptyList<HeartRateSample>(), it.heartRates("a"))
        }
    }

    /** 沒有結束的交易會讓同一個連線之後的寫入都存不進檔案，看起來卻像成功。 */
    @Test
    fun `a write stopped by another error does not block the next one`() {
        assertTrue(database.saveWorkout(running))
        val beats = object : AbstractList<HeartRateSample>() {
            override val size = 2
            override fun get(index: Int): HeartRateSample {
                check(index == 0) { "not an SQL error" }
                return HeartRateSample(1, 60.0)
            }
        }
        val error = assertThrows(IllegalStateException::class.java) { database.addSamples("a", beats, emptyList()) }
        assertEquals("not an SQL error", error.message)

        val next = running.copy(id = "b")
        assertTrue(database.saveWorkout(next))
        database.close()
        HealthDatabase(context).use {
            assertEquals(next, it.workout("b"))
            assertEquals("the stopped write is undone", emptyList<HeartRateSample>(), it.heartRates("a"))
        }
    }

    /** 使用者跑完一小時才發現沒有紀錄，比一開始就說不能記錄更糟。 */
    @Test
    fun `a workout does not start on a full disk`() = runTest {
        fillDisk()
        val controller = controller()
        assertEquals(StartResult.FAILED, controller.start(WorkoutType.OUTDOOR_RUN, emptySet()))
        assertEquals("the sensors stay off", emptyList<String>(), provider.calls)
        assertNull(controller.live.value)

        freeDisk()
        startsAndIsSaved(controller)
    }

    @Test
    fun `a workout does not start when the database cannot be opened`() = runTest {
        database.finishedWorkouts()
        database.close()
        setVersion(99) // 由更新的版本寫入，這一版打不開
        val controller = controller()
        assertEquals(StartResult.FAILED, controller.start(WorkoutType.OUTDOOR_RUN, emptySet()))
        assertEquals(emptyList<String>(), provider.calls)
        assertNull(controller.live.value)

        setVersion(2)
        startsAndIsSaved(controller)
    }

    private fun setVersion(version: Int) = SQLiteDatabase.openDatabase(file.path, null, 0).use { it.version = version }

    private suspend fun TestScope.startsAndIsSaved(controller: WorkoutController) {
        assertEquals(StartResult.STARTED, controller.start(WorkoutType.OUTDOOR_RUN, emptySet()))
        provider.send(WorkoutPhase.ENDED, 60_000)
        runCurrent()
        val id = controller.finished.value!!.id
        assertEquals(60_000L, database.workout(id)!!.activeMillis)
    }

    @Test
    fun `an interrupted workout waits until there is space to close it`() = runTest {
        assertTrue(database.saveWorkout(running))
        fillDisk()
        val before = rows()
        controller().recover()
        assertEquals("unchanged", running, database.unfinishedWorkout())
        assertEquals(before, rows())

        database.close()
        HealthDatabase(context).use { restarted ->
            controller(restarted).recover()
            assertNull(restarted.unfinishedWorkout())
            assertEquals("closed at its last update", 500L, restarted.workout("a")!!.endedAt)
        }
    }

    /** 接續之後每 10 秒寫入一次。會閃退的話，系統重啟 App 後又接續、又閃退。 */
    @Test
    fun `a workout picked up on a full disk keeps running`() = runTest {
        assertTrue(database.saveWorkout(running))
        fillDisk()
        provider.status = ExerciseStatus.OURS
        val controller = controller()
        controller.recover()
        repeat(3) { round ->
            advanceTimeBy(11_000)
            provider.send(
                WorkoutPhase.ACTIVE, 5_000,
                CumulativeDataPoint(DataType.DISTANCE_TOTAL, 20.0, Instant.EPOCH, Instant.EPOCH),
                SampleDataPoint(DataType.HEART_RATE_BPM, 100.0, Duration.ofSeconds(round + 1L))
            )
            runCurrent()
        }
        assertNotNull(controller.live.value)
        assertEquals(running, database.unfinishedWorkout())

        freeDisk()
        provider.send(WorkoutPhase.ENDED, 60_000)
        runCurrent()
        assertEquals("totals are complete", 60_000L, database.workout("a")!!.activeMillis)
    }

    /** 重試是為了檔案損毀後存進新的資料庫。磁碟已滿時再試也沒有用，一直重試只會耗電，還會擋住後面的寫入。 */
    @Test
    fun `a write that keeps failing is tried again only once`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, emptySet())
        var attempts = 0
        database.writableDatabase.apply {
            // 第三次就放得下，這樣即使程式改成一直重試，測試也會結束
            setCustomScalarFunction("needed") { if (++attempts <= 2) "100000" else "0" }
            execSQL("CREATE TABLE extra (data)")
            execSQL(
                """CREATE TRIGGER t BEFORE INSERT ON workout
                   BEGIN INSERT INTO extra VALUES (zeroblob(CAST(needed('') AS INTEGER))); END"""
            )
        }
        limitPages(1)
        provider.send(WorkoutPhase.ENDED, 60_000)
        runCurrent()
        assertEquals(2, attempts)
        assertNotNull("not saved", database.unfinishedWorkout())
    }

    /** 清空資料表時需要空間卻已經滿了：觸發器讓刪除動作真的需要新的頁。 */
    @Test
    fun `clearing works on a full disk`() {
        assertTrue(database.saveWorkout(running))
        val db = database.writableDatabase
        db.execSQL("CREATE TABLE extra (data)")
        db.execSQL("CREATE TRIGGER t BEFORE DELETE ON workout BEGIN INSERT INTO extra VALUES (zeroblob(100000)); END")
        limitPages(1)
        assertTrue(database.clear())
        assertEquals("the new file has room", DatabaseCondition.OK, database.condition.value)
        assertEquals(emptyList<Workout>(), database.finishedWorkouts())
        assertNull(database.unfinishedWorkout())
        assertTrue("usable again", database.saveWorkout(running))
    }

    private companion object {
        const val NULLS = "NULL, NULL, NULL, NULL, NULL, NULL, NULL"
    }
}
