package com.wearos.ancsbridge.health

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

private const val MARKER = "old-workout"
private const val PAGE = 4096

private fun workout(id: String, endedAt: Long? = 2_000) =
    Workout(id, WorkoutType.YOGA, startedAt = 1_000, updatedAt = 1_500, zone = "Asia/Taipei", endedAt = endedAt)

/** 資料庫檔案，以及直接檢查或破壞它的工具。 */
private class DatabaseFiles(context: Context) {
    val file: File = context.getDatabasePath("health.db")
    val folder: File = file.parentFile!!.apply { mkdirs() }

    fun kept(number: Int) = File(folder, "health.db.damaged-$number")
    fun keptNames() = folder.list()!!.filter { ".damaged-" in it }.sorted()

    /** 不經過 HealthDatabase，損毀時也不會動到檔案。 */
    fun <T> raw(file: File = this.file, block: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE) { }.use(block)

    fun overwrite(offset: Long, bytes: ByteArray) = RandomAccessFile(file, "rw").use {
        it.seek(offset)
        it.write(bytes)
    }

    /** 內容要多到 workout 表有自己的好幾頁。 */
    fun fill(database: HealthDatabase) {
        repeat(200) { database.saveWorkout(workout("$MARKER-$it")) }
        database.saveWorkout(workout("$MARKER-unfinished", endedAt = null))
        database.addSamples("a", listOf(HeartRateSample(20, 120.0)), listOf(RoutePoint(20, 25.0, 121.0, null)))
        database.recordSleepState(asleep = true, at = 40)
        database.recordSleepState(asleep = false, at = 50)
        database.addBackgroundHeartRates((1L..500L).map { HeartRateSample(it * 60_000, 60.0) }, "Asia/Taipei")
    }

    fun otherTables(file: File) = raw(file) { db ->
        listOf("heart_rate", "route", "daily", "sleep", "background_heart_rate").associateWith { table ->
            db.rawQuery("SELECT * FROM $table", null).use { row ->
                buildList { while (row.moveToNext()) add(List(row.columnCount) { row.getString(it) }) }
            }
        }
    }

    fun filesWithOldData() = folder.listFiles()!!.filter { it.name.startsWith("health.db") }
        .filter { MARKER in it.readText(Charsets.ISO_8859_1) }.map { it.name }
}

/** 檔案損毀時，App 要能照常啟動與使用，而且不能刪掉還救得回來的資料。 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DamagedDatabaseTest(private val damage: Damage) {

    enum class Damage { HEADER, WORKOUT_PAGE }

    private val context = RuntimeEnvironment.getApplication()
    private val files = DatabaseFiles(context)
    private val database = HealthDatabase(context)

    @After
    fun close() {
        files.folder.setWritable(true)
        database.close()
    }

    private fun damage() {
        if (damage == Damage.HEADER) return files.overwrite(0, ByteArray(100) { 0x55 })
        val root = files.raw { db ->
            db.rawQuery("SELECT rootpage FROM sqlite_master WHERE name = 'workout'", null).use {
                it.moveToFirst()
                it.getLong(0)
            }
        }
        files.overwrite((root - 1) * PAGE, ByteArray(PAGE) { 0x5A })
    }

    private fun filledAndDamaged(): ByteArray {
        files.fill(database)
        database.close()
        damage()
        return files.file.readBytes()
    }

    private fun worksAgain(expectedCopies: List<String> = listOf("health.db.damaged-1")) {
        assertTrue(database.saveWorkout(workout("new")))
        assertEquals(DatabaseCondition.OK, database.condition.value)
        assertEquals(listOf("new"), database.finishedWorkouts().map { it.id })
        database.close()
        HealthDatabase(context).use {
            assertEquals(listOf("new"), it.finishedWorkouts().map { workout -> workout.id })
            assertTrue(it.saveWorkout(workout("newer")))
        }
        assertEquals("a healthy database is not set aside again", expectedCopies, files.keptNames())
    }

    @Test
    fun `the app starts`() = runTest {
        filledAndDamaged()
        val workouts = WorkoutController(FakeHealthProvider(), database, this, StandardTestDispatcher(testScheduler))
        workouts.recover()
        assertNull(workouts.live.value)
        worksAgain()
    }

    @Test
    fun `reading finds the damage`() {
        val damaged = filledAndDamaged()
        val others = if (damage == Damage.WORKOUT_PAGE) files.otherTables(files.file) else null
        assertEquals(emptyList<Workout>(), database.finishedWorkouts())
        assertArrayEquals("kept as it was", damaged, files.kept(1).readBytes())
        if (others != null) {
            assertEquals(500, others.getValue("background_heart_rate").size)
            assertEquals("undamaged tables can still be rescued", others, files.otherTables(files.kept(1)))
        }
        worksAgain()
    }

    @Test
    fun `the first write finds the damage`() {
        val damaged = filledAndDamaged()
        assertFalse("must not be reported as saved", database.saveWorkout(workout("lost")))
        assertNotEquals(DatabaseCondition.OK, database.condition.value)
        assertArrayEquals(damaged, files.kept(1).readBytes())
        worksAgain()
    }

    /** 已經打開之後才損毀，所以是在交易途中發現的。 */
    @Test
    fun `a write in an open database finds the damage`() {
        files.fill(database)
        database.close()
        database.sleepSince(0)
        damage()
        val damaged = files.file.readBytes()
        assertFalse(database.saveWorkout(workout("lost")))
        assertArrayEquals(damaged, files.kept(1).readBytes())
        worksAgain()
    }

    @Test
    fun `at most three damaged files are kept, the oldest ones`() {
        assertEquals(0, database.damagedFiles())
        val damaged = (1..5).map { round ->
            assertTrue(database.saveWorkout(workout("round-$round")))
            database.close()
            damage()
            files.file.readBytes().also {
                assertNull(database.unfinishedWorkout())
                assertEquals("no more than are kept", minOf(round, MAX_DAMAGED), database.damagedFiles())
            }
        }
        val names = (1..3).map { "health.db.damaged-$it" }
        assertEquals(names, files.keptNames())
        (1..3).forEach { assertArrayEquals("copy $it", damaged[it - 1], files.kept(it).readBytes()) }
        worksAgain(names)
    }

    /** 唯讀的資料夾不能改名。這時寧可沒有資料可用，也不能刪除原檔。 */
    @Test
    fun `a file that cannot be renamed is left alone`() {
        val damaged = filledAndDamaged()
        assertTrue(files.folder.setWritable(false))
        assertFalse("this test needs a folder it cannot write to", File(files.folder, "x").runCatching { createNewFile() }.isSuccess)
        assertNull(database.unfinishedWorkout())
        assertFalse(database.saveWorkout(workout("lost")))
        assertArrayEquals(damaged, files.file.readBytes())
        assertEquals(emptyList<String>(), files.keptNames())

        files.folder.setWritable(true)
        assertNull(database.unfinishedWorkout())
        worksAgain()
    }

    /** 留在原處的附屬檔會被套用到新的資料庫，所以要一起移走，而且要比主檔先移。 */
    @Test
    fun `the files that belong to it move along`() {
        val damaged = filledAndDamaged()
        val extra = File(files.file.path + "-shm").apply { writeText("extra") }
        val blocked = File(files.kept(1).path + "-shm/occupied").apply { mkdirs() }
        assertNull(database.unfinishedWorkout())
        assertArrayEquals("nothing moves unless everything can", damaged, files.file.readBytes())
        assertEquals("extra", extra.readText())

        assertTrue(blocked.parentFile!!.deleteRecursively())
        assertNull(database.unfinishedWorkout())
        assertArrayEquals(damaged, files.kept(1).readBytes())
        assertEquals("extra", File(files.kept(1).path + "-shm").readText())
        assertFalse(extra.exists())
        worksAgain(listOf("health.db.damaged-1", "health.db.damaged-1-shm"))
    }

    @Test
    fun `clearing also removes the damaged files`() {
        repeat(2) {
            filledAndDamaged()
            assertNull(database.unfinishedWorkout())
        }
        files.fill(database)
        listOf("-wal", "-shm", "-journal").forEach { File(files.kept(2).path + it).writeText(MARKER) }
        assertEquals("the check must recognise old data", 6, files.filesWithOldData().size)
        assertEquals("only whole databases count", 2, database.damagedFiles())

        assertTrue(database.clear())
        assertEquals(0, database.damagedFiles())
        assertEquals(emptyList<String>(), files.filesWithOldData())
        assertEquals(emptyList<String>(), files.keptNames())
        worksAgain(emptyList())
    }

    @Test
    fun `clearing a damaged database leaves nothing behind`() {
        filledAndDamaged()
        assertTrue(database.clear())
        assertEquals(emptyList<String>(), files.filesWithOldData())
        assertEquals("the screen must read again", true, database.changes.value > 0)
        assertEquals("known without another write", DatabaseCondition.OK, database.condition.value)
        worksAgain(emptyList())
    }

    @Test
    fun `clearing says so when the old data is still there`() {
        filledAndDamaged()
        files.folder.setWritable(false)
        assertFalse(database.clear())
        assertNotEquals("still not usable", DatabaseCondition.OK, database.condition.value)
        files.folder.setWritable(true)
        assertTrue(database.clear())
        assertEquals(emptyList<String>(), files.filesWithOldData())
        assertEquals(DatabaseCondition.OK, database.condition.value)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun damages() = Damage.entries.map { arrayOf<Any>(it) }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DamagedDuringUpgradeTest {

    private val context = RuntimeEnvironment.getApplication()
    private val files = DatabaseFiles(context)

    /**
     * 開啟時還看不出來，升級到第二行 SQL 需要新的一頁，去讀可用頁的清單時才發現損毀。
     * 做法：把存放建表語法的第一頁塞到幾乎全滿，再把檔頭記的可用頁數改成不可能的數字。
     */
    @Test
    fun `damage found half way through the upgrade`() {
        SQLiteDatabase.openOrCreateDatabase(files.file, null).use { db ->
            // 與版本 1 相同，升級只會用到這張表
            db.execSQL("CREATE TABLE background_heart_rate (minute INTEGER PRIMARY KEY, time INTEGER NOT NULL, bpm REAL NOT NULL)")
            db.execSQL("INSERT INTO background_heart_rate VALUES (1, 60000, 61.5)")
            db.version = 1
        }
        val head = ByteBuffer.wrap(files.file.readBytes())
        val cells = head.getShort(103)
        val free = head.getShort(105) - 108 - 2 * cells
        files.raw { it.execSQL("CREATE TABLE f (" + "x".repeat(free - 65) + ")") }
        files.overwrite(36, ByteBuffer.allocate(4).putInt(1_000_000).array())
        val damaged = files.file.readBytes()
        assertEquals("opens normally", 1, files.raw { it.version })
        val failure = files.raw { db ->
            db.beginTransaction()
            db.execSQL("ALTER TABLE background_heart_rate ADD COLUMN zone TEXT")
            runCatching { db.execSQL("ALTER TABLE background_heart_rate ADD COLUMN sync INTEGER NOT NULL DEFAULT 0") }
                .also { db.endTransaction() }.exceptionOrNull()
        }
        assertEquals("found by the second statement", "SQLiteDatabaseCorruptException", failure?.javaClass?.simpleName)

        HealthDatabase(context).use { database ->
            assertNull(database.unfinishedWorkout())
            assertArrayEquals("the upgrade is undone", damaged, files.kept(1).readBytes())
            assertTrue(database.saveWorkout(workout("new")))
            assertEquals(listOf("new"), database.finishedWorkouts().map { it.id })
        }
        assertEquals(listOf("health.db.damaged-1"), files.keptNames())
        assertEquals(1, files.raw(files.kept(1)) { it.version })
    }
}
