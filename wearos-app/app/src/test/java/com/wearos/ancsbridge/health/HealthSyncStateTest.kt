package com.wearos.ancsbridge.health

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.time.LocalDate

private const val MINUTE = 60_000L
private const val DAY = 24 * 3_600_000L

/** 背景心率的同步狀態，以及由 1.0.12（資料庫版本 1）升級。App 一啟動就會讀這個資料庫，升級出錯不能讓它閃退。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthSyncStateTest {

    private val context get() = RuntimeEnvironment.getApplication()
    private val file: File get() = context.getDatabasePath("health.db")
    private val database = HealthDatabase(context)

    @After
    fun close() = database.close()

    /** 逐字取自 v1.0.12 的 HealthDatabase.onCreate。已發布的版本不會再變，所以這裡也不能改。 */
    private val versionOneTables = listOf(
        """CREATE TABLE workout (id TEXT PRIMARY KEY, type TEXT NOT NULL, started_at INTEGER NOT NULL,
               updated_at INTEGER NOT NULL, zone TEXT NOT NULL, ended_at INTEGER, active_ms INTEGER NOT NULL,
               distance_m REAL, calories REAL, heart_rate_avg REAL, heart_rate_max REAL, speed_max REAL,
               elevation_gain_m REAL, vo2_max REAL)""",
        """CREATE TABLE heart_rate (workout_id TEXT NOT NULL, time INTEGER NOT NULL, bpm REAL NOT NULL,
               PRIMARY KEY (workout_id, time)) WITHOUT ROWID""",
        """CREATE TABLE route (workout_id TEXT NOT NULL, time INTEGER NOT NULL, latitude REAL NOT NULL,
               longitude REAL NOT NULL, altitude REAL, PRIMARY KEY (workout_id, time)) WITHOUT ROWID""",
        """CREATE TABLE daily (date TEXT NOT NULL, metric TEXT NOT NULL, value REAL NOT NULL,
               measured_at INTEGER NOT NULL, PRIMARY KEY (date, metric)) WITHOUT ROWID""",
        "CREATE TABLE sleep (started_at INTEGER PRIMARY KEY, ended_at INTEGER)",
        "CREATE TABLE background_heart_rate (minute INTEGER PRIMARY KEY, time INTEGER NOT NULL, bpm REAL NOT NULL)"
    )

    private val oneOfEach = listOf(
        "INSERT INTO workout VALUES ('a', 'OUTDOOR_RUN', 10, 500, 'Asia/Taipei', NULL, 400, 12.5, NULL, NULL, NULL, NULL, NULL, NULL)",
        "INSERT INTO heart_rate VALUES ('a', 20, 120.5)",
        "INSERT INTO route VALUES ('a', 20, 25.03, 121.56, NULL)",
        "INSERT INTO daily VALUES ('2026-12-28', 'STEPS', 5000, 30)",
        "INSERT INTO sleep VALUES (40, 50)",
        "INSERT INTO background_heart_rate VALUES (1, 60000, 61.5)"
    )

    /** 不經過 HealthDatabase 直接操作檔案，才看得到升級前後真正的內容。 */
    private fun <T> raw(block: (SQLiteDatabase) -> T): T {
        file.parentFile!!.mkdirs()
        return SQLiteDatabase.openOrCreateDatabase(file, null).use(block)
    }

    private fun versionOne(vararg statements: String) = raw { db ->
        (versionOneTables + statements).forEach(db::execSQL)
        db.version = 1
    }

    private fun SQLiteDatabase.rows(sql: String): List<List<String?>> = rawQuery(sql, null).use { row ->
        buildList { while (row.moveToNext()) add(List(row.columnCount) { row.getString(it) }) }
    }

    /** 版本 1 就有的所有欄位與資料。 */
    private fun oldContents() = raw { db ->
        listOf("workout", "heart_rate", "route", "daily", "sleep").associateWith { db.rows("SELECT * FROM $it") } +
            ("background_heart_rate" to db.rows("SELECT minute, time, bpm FROM background_heart_rate"))
    }

    private fun columns() = raw { it.rows("PRAGMA table_info(background_heart_rate)") }
    private fun version() = raw { it.version }

    /** 第二行升級語法會失敗：欄位已經存在。 */
    private fun blockUpgrade() = raw { it.execSQL("ALTER TABLE background_heart_rate ADD COLUMN sync INTEGER") }
    private fun unblockUpgrade() = raw { it.execSQL("ALTER TABLE background_heart_rate DROP COLUMN sync") }

    /** 30 天、每分鐘一筆心率，加上一次有路線的運動。 */
    private fun fullVersionOne() {
        versionOne(oneOfEach.first())
        raw { db ->
            db.beginTransaction()
            for (minute in 0L until 43_200L) {
                db.execSQL(
                    "INSERT INTO background_heart_rate VALUES (?, ?, ?)",
                    arrayOf<Any>(minute, minute * MINUTE, 50.0 + minute % 90)
                )
            }
            for (second in 0L until 3_600L) {
                db.execSQL("INSERT INTO heart_rate VALUES ('a', ?, 140)", arrayOf<Any>(second * 1000))
                db.execSQL("INSERT INTO route VALUES ('a', ?, 25.03, 121.56, NULL)", arrayOf<Any>(second * 1000))
            }
            db.setTransactionSuccessful()
            db.endTransaction()
        }
    }

    private fun beat(time: Long, bpm: Double) = listOf(HeartRateSample(time, bpm))

    @Test
    fun `upgrading keeps every record and marks old heart rates as pending`() {
        versionOne(*oneOfEach.toTypedArray())
        val before = oldContents()
        assertEquals("a", database.unfinishedWorkout()?.id)
        database.addBackgroundHeartRates(beat(2 * MINUTE, 70.0), "Asia/Taipei")

        assertEquals(2, database.pendingHeartRateCount())
        assertEquals(
            "the time zone of old records is unknown, so they are a batch of their own",
            PendingHeartRates(null, beat(MINUTE, 61.5)), database.nextPendingHeartRates(limit = 39)
        )
        database.close()
        raw { it.execSQL("DELETE FROM background_heart_rate WHERE minute = 2") }
        assertEquals(before, oldContents())
        assertEquals(2, version())
    }

    @Test
    fun `an upgraded database has the same columns as a new one`() {
        database.pendingHeartRateCount()
        database.close()
        val new = columns()
        assertTrue(context.deleteDatabase("health.db"))
        versionOne()
        database.pendingHeartRateCount()
        database.close()
        assertEquals(new, columns())
        assertEquals(listOf("minute", "time", "bpm", "zone", "sync"), new.map { it[1] })
    }

    @Test
    fun `a batch holds the oldest pending samples of one time zone`() {
        database.addBackgroundHeartRates(beat(3 * MINUTE, 62.0), "Asia/Tokyo")
        database.addBackgroundHeartRates(beat(2 * MINUTE, 61.0) + beat(1 * MINUTE, 60.0), "Asia/Taipei")
        database.addBackgroundHeartRates(beat(4 * MINUTE, 63.0), "Asia/Taipei")
        assertEquals(
            PendingHeartRates("Asia/Taipei", beat(1 * MINUTE, 60.0) + beat(2 * MINUTE, 61.0)),
            database.nextPendingHeartRates(limit = 39)
        )
        assertEquals(beat(1 * MINUTE, 60.0), database.nextPendingHeartRates(limit = 1)!!.samples)
    }

    @Test
    fun `only the marked samples stop being pending`() {
        // 不在整分鐘上：確認的是量測時間，不是分鐘
        val times = listOf(1 * MINUTE + 7, 2 * MINUTE + 7, 3 * MINUTE + 7)
        database.addBackgroundHeartRates(times.map { HeartRateSample(it, 60.0) }, "Asia/Taipei")
        database.markHeartRates(listOf(times[0]), SyncState.CONFIRMED)
        database.markHeartRates(listOf(times[1]), SyncState.REJECTED)
        assertEquals(1, database.pendingHeartRateCount())
        assertEquals(listOf(times[2]), database.nextPendingHeartRates(limit = 39)!!.samples.map { it.time })
        assertEquals("still shown on the watch", times, database.backgroundHeartRates(0, Long.MAX_VALUE).map { it.time })
    }

    @Test
    fun `the same minute delivered again after confirmation is not sent twice`() {
        database.addBackgroundHeartRates(beat(MINUTE, 60.0), "Asia/Taipei")
        assertEquals(1, database.pendingHeartRateCount())
        database.markHeartRates(listOf(MINUTE), SyncState.CONFIRMED)
        database.addBackgroundHeartRates(beat(MINUTE + 5_000, 99.0), "Asia/Tokyo")
        assertEquals(0, database.pendingHeartRateCount())
        assertEquals(beat(MINUTE, 60.0), database.backgroundHeartRates(0, Long.MAX_VALUE))
    }

    @Test
    fun `pending samples are kept longer than confirmed ones`() {
        database.addBackgroundHeartRates(beat(1 * MINUTE, 60.0) + beat(2 * MINUTE, 61.0) + beat(3 * MINUTE, 62.0), "Asia/Taipei")
        database.addBackgroundHeartRates(beat(20 * DAY, 65.0), "Asia/Taipei")
        database.markHeartRates(listOf(1 * MINUTE), SyncState.CONFIRMED)
        database.markHeartRates(listOf(3 * MINUTE), SyncState.REJECTED)
        assertEquals(0, database.addBackgroundHeartRates(beat(31 * DAY, 70.0), "Asia/Taipei", keepPendingMs = 90 * DAY))
        assertEquals(listOf(61.0, 65.0, 70.0), database.backgroundHeartRates(0, Long.MAX_VALUE).map { it.bpm })
        assertEquals(0, database.addBackgroundHeartRates(beat(80 * DAY, 72.0), "Asia/Taipei", keepPendingMs = 90 * DAY))
        assertEquals(
            "deleted without being sent, so it must be reported",
            1, database.addBackgroundHeartRates(beat(91 * DAY, 71.0), "Asia/Taipei", keepPendingMs = 90 * DAY)
        )
        assertEquals(listOf(65.0, 70.0, 72.0, 71.0), database.backgroundHeartRates(0, Long.MAX_VALUE).map { it.bpm })
    }

    @Test
    fun `without sync everything is still deleted after 30 days`() {
        database.addBackgroundHeartRates(beat(MINUTE, 60.0) + beat(2 * DAY, 61.0), "Asia/Taipei")
        database.addBackgroundHeartRates(beat(31 * DAY, 70.0), "Asia/Taipei")
        assertEquals(listOf(61.0, 70.0), database.backgroundHeartRates(0, Long.MAX_VALUE).map { it.bpm })
    }

    @Test
    fun `clearing also removes samples waiting to be sent`() {
        database.addBackgroundHeartRates(beat(MINUTE, 60.0), "Asia/Taipei")
        assertEquals(1, database.pendingHeartRateCount())
        database.clear()
        assertEquals(0, database.pendingHeartRateCount())
        assertNull(database.nextPendingHeartRates(39))
    }

    /** 兩者都是 0 筆的話，打不開時會誤顯示成「全部同步完成」。 */
    @Test
    fun `an unreadable database is not the same as nothing to send`() {
        versionOne(*oneOfEach.toTypedArray())
        blockUpgrade()
        assertNull(database.pendingHeartRateCount())
        assertNull(database.nextPendingHeartRates(39))

        unblockUpgrade()
        assertEquals(1, database.pendingHeartRateCount())
        assertTrue(database.markHeartRates(listOf(MINUTE), SyncState.CONFIRMED))
        assertEquals(0, database.pendingHeartRateCount())
        assertNull(database.nextPendingHeartRates(39))
    }

    @Test
    fun `a failed upgrade keeps every record and does not crash`() {
        versionOne(*oneOfEach.toTypedArray())
        blockUpgrade()
        val before = oldContents()
        val columnsBefore = columns()

        assertEquals(emptyList<Workout>(), database.finishedWorkouts())
        assertNull(database.unfinishedWorkout())
        assertNull(database.workout("a"))
        assertEquals(emptyList<HeartRateSample>(), database.heartRates("a"))
        assertEquals(emptyList<RoutePoint>(), database.route("a"))
        assertEquals(emptyList<DailyTotal>(), database.daily(LocalDate.of(2026, 12, 28)))
        assertEquals(emptyList<SleepSegment>(), database.sleepSince(0))
        assertEquals(emptyList<HeartRateSample>(), database.backgroundHeartRates(0, Long.MAX_VALUE))
        assertNull(database.pendingHeartRateCount())
        assertNull(database.nextPendingHeartRates(39))

        database.saveWorkout(Workout("b", WorkoutType.YOGA, startedAt = 1, updatedAt = 1, zone = "Asia/Taipei"))
        database.addSamples("a", beat(99, 99.0), listOf(RoutePoint(99, 25.0, 121.0, null)))
        database.deleteWorkout("a")
        database.saveDaily(listOf(DailyTotal(LocalDate.of(2026, 12, 28), DailyMetric.STEPS, 1.0, measuredAt = 99)))
        database.recordSleepState(asleep = true, at = 99)
        assertEquals(0, database.addBackgroundHeartRates(beat(40 * DAY, 70.0), "Asia/Taipei"))
        database.markHeartRates(listOf(MINUTE), SyncState.CONFIRMED)
        assertEquals("nothing was written", 0, database.changes.value)

        database.close()
        assertEquals(1, version())
        assertEquals(before, oldContents())
        assertEquals("no half-finished upgrade", columnsBefore, columns())
    }

    /** 啟動時的第一次讀取。丟出例外的話，整個 App 會閃退，連通知都收不到。 */
    @Test
    fun `the app can start although the upgrade fails`() = runTest {
        versionOne(*oneOfEach.toTypedArray())
        blockUpgrade()
        val workouts = WorkoutController(FakeHealthProvider(), database, this, StandardTestDispatcher(testScheduler))
        workouts.recover()
        assertNull(workouts.live.value)
    }

    @Test
    fun `the log of a failed upgrade names only the kind of error`() {
        versionOne(*oneOfEach.toTypedArray())
        blockUpgrade()
        database.unfinishedWorkout()
        val log = ShadowLog.getLogsForTag("HealthDatabase").single()
        assertEquals("Health database not opened: SQLiteException", log.msg)
        assertNull("the message of the exception contains SQL", log.throwable)
    }

    private fun upgradesAfterRepair(reopened: HealthDatabase) {
        versionOne(*oneOfEach.toTypedArray())
        val before = oldContents()
        blockUpgrade()
        assertNull(database.unfinishedWorkout())
        unblockUpgrade()

        assertEquals("a", reopened.unfinishedWorkout()?.id)
        assertEquals(1, reopened.pendingHeartRateCount())
        reopened.close()
        assertEquals(before, oldContents())
        assertEquals(2, version())
        reopened.addBackgroundHeartRates(beat(2 * MINUTE, 70.0), "Asia/Taipei")
        assertEquals(2, reopened.pendingHeartRateCount())
        reopened.close()
    }

    @Test
    fun `the upgrade is tried again and then succeeds`() = upgradesAfterRepair(HealthDatabase(context))

    @Test
    fun `the upgrade is tried again without restarting the app`() = upgradesAfterRepair(database)

    /**
     * 升級做到一半時程式被結束。升級本身只改一點點，來不及寫進檔案，所以把快取縮到最小，
     * 並在同一個交易裡改動所有心率，讓只改了一半的內容真的寫進檔案，再留下當時的檔案。
     */
    @Test
    fun `an upgrade cut off half way is undone`() {
        fullVersionOne()
        val before = oldContents()
        val untouched = file.readBytes()
        val folder = file.parentFile!!
        val killed = File(context.cacheDir, "killed")
        raw { db ->
            // Robolectric 為了速度，把復原用的日誌放在記憶體。Android 預設會寫進檔案，被中斷後才救得回來
            assertEquals(listOf(listOf<String?>("truncate")), db.rows("PRAGMA journal_mode = TRUNCATE"))
            db.execSQL("PRAGMA synchronous = FULL")
            db.execSQL("PRAGMA cache_size = 1")
            db.beginTransaction()
            database.onUpgrade(db, 1, 2)
            db.execSQL("UPDATE background_heart_rate SET bpm = 0")
            folder.copyRecursively(killed)
            db.endTransaction()
        }
        folder.deleteRecursively()
        killed.copyRecursively(folder)
        assertFalse("the file must really be half written", file.readBytes().contentEquals(untouched))

        assertEquals("a", database.unfinishedWorkout()?.id)
        assertEquals(43_200, database.pendingHeartRateCount())
        database.close()
        assertEquals(before, oldContents())
        assertEquals(2, version())
    }

    @Test
    fun `an empty database upgrades`() {
        versionOne()
        assertEquals(0, database.pendingHeartRateCount())
        database.addBackgroundHeartRates(beat(MINUTE, 60.0), "Asia/Taipei")
        assertEquals(PendingHeartRates("Asia/Taipei", beat(MINUTE, 60.0)), database.nextPendingHeartRates(39))
        database.close()
        assertEquals(2, version())
    }

    @Test
    fun `a full database upgrades`() {
        fullVersionOne()
        val before = oldContents()
        assertEquals(43_200, database.pendingHeartRateCount())
        assertEquals(3_600, database.route("a").size)
        database.close()
        assertEquals("every value, not just the number of rows", before, oldContents())
        assertEquals(2, version())
    }

    @Test
    fun `clearing works even when the database cannot be opened`() {
        versionOne(*oneOfEach.toTypedArray())
        blockUpgrade()
        database.clear()
        assertEquals("the screen must read again", 1, database.changes.value)
        database.close()
        HealthDatabase(context).use {
            assertNull(it.unfinishedWorkout())
            it.addBackgroundHeartRates(beat(2 * MINUTE, 70.0), "Asia/Taipei")
            assertEquals("usable again", 1, it.pendingHeartRateCount())
            it.clear()
        }
        assertTrue(oldContents().toString(), oldContents().values.all { it.isEmpty() })
    }

    /** 只有「打不開」才略過。之後的錯誤要照常丟出，否則會無聲弄丟資料。 */
    @Test
    fun `errors after opening are not hidden`() {
        database.recordSleepState(asleep = true, at = 1)
        raw { it.execSQL("DROP TABLE sleep") }
        assertThrows(SQLiteException::class.java) { database.sleepSince(0) }
        assertThrows(SQLiteException::class.java) { database.recordSleepState(asleep = false, at = 2) }
        assertThrows(SQLiteException::class.java) { database.clear() }
    }

    @Test
    fun `marking another moment of the same minute changes nothing`() {
        database.addBackgroundHeartRates(beat(MINUTE, 60.0), "Asia/Taipei")
        database.markHeartRates(listOf(MINUTE + 5_000), SyncState.CONFIRMED)
        assertEquals("never sent, so it must not count as confirmed", 1, database.pendingHeartRateCount())
    }

    /**
     * SQL 出錯時，系統會把整句寫進 log，正式版也一樣。這段原生程式的 log 在測試裡攔不到，
     * 所以改看例外訊息，裡面是同一句 SQL。
     */
    @Test
    fun `an SQL error does not reveal when something was measured`() {
        val time = 1_234_567_890_123L
        database.workout("a") // 先開啟。用過的 SQL 會留在快取，錯誤訊息就不附 SQL，所以不能用下面要測的查詢
        raw {
            it.execSQL("DROP TABLE sleep")
            it.execSQL("ALTER TABLE background_heart_rate DROP COLUMN sync")
        }
        val stored = assertThrows(SQLiteException::class.java) { database.addBackgroundHeartRates(beat(time, 60.0), "Asia/Taipei") }
        raw { it.execSQL("DROP TABLE background_heart_rate") }
        val messages = listOf(
            stored,
            assertThrows(SQLiteException::class.java) { database.sleepSince(time) },
            assertThrows(SQLiteException::class.java) { database.backgroundHeartRates(time, time + 1) }
        ).map { it.message!! }
        assertTrue(messages.toString(), "DELETE" in messages[0] && messages.drop(1).all { "SELECT" in it })
        messages.forEach { assertFalse(it, Regex("""\d{6,}""").containsMatchIn(it)) }
        assertEquals(emptyList<String>(), ShadowLog.getLogs().mapNotNull { it.msg }.filter { "1234567890" in it || "1231975890" in it })
    }

    /** 上面只能讓每個函式的第一句 SQL 出錯，所以再檢查原始碼：拼進 SQL 的只能是這幾項。 */
    @Test
    fun `no time or value is written into the SQL text`() {
        val source = File("src/main/java/com/wearos/ancsbridge/health/HealthDatabase.kt").readText()
        val sql = Regex("""\b(SELECT|INSERT|UPDATE|DELETE|WHERE|AND|SET|VALUES|sync|time)\b""")
        val inserted = source.lines().filter { '"' in it && sql.containsMatchIn(it) }
            .flatMap { line -> Regex("""\$\{[^}]*}|\$\w+""").findAll(line).map { it.value } }.toSet()
        assertEquals(setOf("\$where", "\$limit", "\$pending", "\${SyncState.PENDING.code}"), inserted)
    }
}
