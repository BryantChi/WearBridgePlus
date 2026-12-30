package com.wearos.ancsbridge.health

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.time.LocalDate

/** 最多保留幾份損毀的檔案。 */
internal const val MAX_DAMAGED = 3

/**
 * 自行量測的健康與運動資料。放在 App 專屬空間（其他 App 讀不到），也不進系統備份。
 * 只有幾張簡單的表，直接用系統內建的 SQLite，不為此加入 Room 與程式碼產生器。
 *
 * App 一啟動就會讀這裡，丟出例外的話連 iPhone 通知都收不到。所以以下情況都不丟出，讀取回傳空的，寫入算失敗：
 * - 打不開或升級失敗：檔案不動，下一次讀寫再試。
 * - 檔案損毀：改名保留（最多 [MAX_DAMAGED] 份），下一次讀寫建立新的。
 * - 磁碟已滿、讀寫錯誤、檔案或資料夾唯讀，或建不出復原用的日誌檔：這一次寫入整個復原，現有資料不變，檔案不搬動。
 *
 * 其他 SQL 錯誤是程式寫錯，照常丟出。
 *
 * 讀、寫與清除整段都要鎖住（[write]、[query]、[clear]），因為處理損毀時會關閉連線並搬走檔案，不能有別的執行緒正在使用。
 * 用物件本身的鎖，因為 SQLiteOpenHelper 的開啟與 close() 用的也是這一把。
 */
@Suppress("TooManyFunctions") // 每種資料一組讀寫，拆成多個類別只會讓同一個檔案的交易分散
class HealthDatabase(private val context: Context) : SQLiteOpenHelper(
    context, NAME, null, 2,
    // 預設的處理方式是刪掉整個檔案。這裡故意什麼都不做：系統接著會丟出例外，等交易結束後才由 setDamagedAside 處理。
    // 在這裡就關閉資料庫的話，之後結束交易會丟出 IllegalStateException，蓋掉真正的原因
    { }
) {

    private val _changes = MutableStateFlow(0)

    /** 每次寫入加一，畫面用它知道何時要重新讀取。 */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private val _condition = MutableStateFlow(DatabaseCondition.OK)

    /** 由最近的讀寫或清除得知。 */
    val condition: StateFlow<DatabaseCondition> = _condition.asStateFlow()

    // 分開記，因為讀取成功不能證明存得進去：磁碟已滿時，讀取仍然會成功
    private var readFailed = false
    private var writeFailed = false

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE workout (id TEXT PRIMARY KEY, type TEXT NOT NULL, started_at INTEGER NOT NULL,
               updated_at INTEGER NOT NULL, zone TEXT NOT NULL, ended_at INTEGER, active_ms INTEGER NOT NULL,
               distance_m REAL, calories REAL, heart_rate_avg REAL, heart_rate_max REAL, speed_max REAL,
               elevation_gain_m REAL, vo2_max REAL)"""
        )
        // 主鍵包含時間：系統重送同一筆資料時不會重複
        db.execSQL(
            """CREATE TABLE heart_rate (workout_id TEXT NOT NULL, time INTEGER NOT NULL, bpm REAL NOT NULL,
               PRIMARY KEY (workout_id, time)) WITHOUT ROWID"""
        )
        db.execSQL(
            """CREATE TABLE route (workout_id TEXT NOT NULL, time INTEGER NOT NULL, latitude REAL NOT NULL,
               longitude REAL NOT NULL, altitude REAL, PRIMARY KEY (workout_id, time)) WITHOUT ROWID"""
        )
        db.execSQL(
            """CREATE TABLE daily (date TEXT NOT NULL, metric TEXT NOT NULL, value REAL NOT NULL,
               measured_at INTEGER NOT NULL, PRIMARY KEY (date, metric)) WITHOUT ROWID"""
        )
        // ended_at 是 null 代表還在睡
        db.execSQL("CREATE TABLE sleep (started_at INTEGER PRIMARY KEY, ended_at INTEGER)")
        // 每分鐘一筆就足以看出趨勢，也避免手錶的儲存空間被塞滿
        // zone 是收到資料時的時區，null 代表不知道；sync 見 SyncState
        db.execSQL(
            """CREATE TABLE background_heart_rate (minute INTEGER PRIMARY KEY, time INTEGER NOT NULL, bpm REAL NOT NULL,
               zone TEXT, sync INTEGER NOT NULL DEFAULT 0)"""
        )
    }

    /**
     * 系統在一個交易裡執行這裡，丟出例外就會整個復原，資料留在舊版本。
     * 所以不能在這裡攔截例外：那樣會標成新版本，實際上卻缺少欄位。
     */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE background_heart_rate ADD COLUMN zone TEXT")
            db.execSQL("ALTER TABLE background_heart_rate ADD COLUMN sync INTEGER NOT NULL DEFAULT 0")
        }
    }

    /** @return 是否真的存下來了 */
    fun saveWorkout(workout: Workout): Boolean = write { db ->
        val values = ContentValues().apply {
            put("id", workout.id)
            put("type", workout.type.name)
            put("started_at", workout.startedAt)
            put("updated_at", workout.updatedAt)
            put("zone", workout.zone)
            put("ended_at", workout.endedAt)
            put("active_ms", workout.activeMillis)
            put("distance_m", workout.distanceMeters)
            put("calories", workout.calories)
            put("heart_rate_avg", workout.averageHeartRate)
            put("heart_rate_max", workout.maxHeartRate)
            put("speed_max", workout.maxSpeed)
            put("elevation_gain_m", workout.elevationGain)
            put("vo2_max", workout.vo2Max)
        }
        db.insertWithOnConflict("workout", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun addSamples(workoutId: String, heartRates: List<HeartRateSample>, route: List<RoutePoint>) = write { db ->
        heartRates.forEach {
            db.execSQL("INSERT OR IGNORE INTO heart_rate VALUES (?, ?, ?)", arrayOf<Any>(workoutId, it.time, it.bpm))
        }
        route.forEach {
            db.execSQL(
                "INSERT OR IGNORE INTO route VALUES (?, ?, ?, ?, ?)",
                arrayOf(workoutId, it.time, it.latitude, it.longitude, it.altitude)
            )
        }
    }

    fun workout(id: String): Workout? = workouts("id = ?", id).firstOrNull()

    fun finishedWorkouts(): List<Workout> = workouts("ended_at IS NOT NULL")

    /** App 在運動途中被系統關閉時會留下一筆沒有結束時間的紀錄。 */
    fun unfinishedWorkout(): Workout? = workouts("ended_at IS NULL").firstOrNull()

    private fun workouts(where: String, vararg args: String): List<Workout> =
        query("SELECT * FROM workout WHERE $where ORDER BY started_at DESC", *args) { row ->
            // 認不得的類型（由較新版本寫入）略過，不讓整頁閃退
            val type = WorkoutType.entries.firstOrNull { it.name == row.text("type") } ?: return@query null
            Workout(
                id = row.text("id"),
                type = type,
                startedAt = row.long("started_at"),
                updatedAt = row.long("updated_at"),
                zone = row.text("zone"),
                endedAt = row.optional("ended_at", Cursor::getLong),
                activeMillis = row.long("active_ms"),
                distanceMeters = row.optional("distance_m", Cursor::getDouble),
                calories = row.optional("calories", Cursor::getDouble),
                averageHeartRate = row.optional("heart_rate_avg", Cursor::getDouble),
                maxHeartRate = row.optional("heart_rate_max", Cursor::getDouble),
                maxSpeed = row.optional("speed_max", Cursor::getDouble),
                elevationGain = row.optional("elevation_gain_m", Cursor::getDouble),
                vo2Max = row.optional("vo2_max", Cursor::getDouble)
            )
        }

    fun heartRates(workoutId: String): List<HeartRateSample> =
        query("SELECT time, bpm FROM heart_rate WHERE workout_id = ? ORDER BY time", workoutId) {
            HeartRateSample(it.getLong(0), it.getDouble(1))
        }

    fun route(workoutId: String): List<RoutePoint> =
        query("SELECT time, latitude, longitude, altitude FROM route WHERE workout_id = ? ORDER BY time", workoutId) {
            RoutePoint(it.getLong(0), it.getDouble(1), it.getDouble(2), it.optional("altitude", Cursor::getDouble))
        }

    fun deleteWorkout(id: String) = write { db ->
        db.delete("heart_rate", "workout_id = ?", arrayOf(id))
        db.delete("route", "workout_id = ?", arrayOf(id))
        db.delete("workout", "id = ?", arrayOf(id))
    }

    /** 系統可能晚送較舊的累計值，只有較新的才能覆蓋。 */
    fun saveDaily(totals: List<DailyTotal>) = write { db ->
        totals.forEach {
            db.execSQL(
                """INSERT INTO daily VALUES (?, ?, ?, ?) ON CONFLICT (date, metric) DO UPDATE
                   SET value = excluded.value, measured_at = excluded.measured_at
                   WHERE excluded.measured_at >= daily.measured_at""",
                arrayOf<Any>(it.date.toString(), it.metric.name, it.value, it.measuredAt)
            )
        }
    }

    fun daily(date: LocalDate): List<DailyTotal> =
        query("SELECT metric, value, measured_at FROM daily WHERE date = ?", date.toString()) { row ->
            DailyMetric.entries.firstOrNull { it.name == row.getString(0) }
                ?.let { DailyTotal(date, it, row.getDouble(1), row.getLong(2)) }
        }.sortedBy { it.metric }

    /**
     * 手錶回報的睡眠狀態改變。同一個狀態可能重複送來，也可能漏送。
     * 漏掉「醒來」時，那一段的長度無從得知，寧可整段捨棄，不自己填結束時間。
     */
    fun recordSleepState(asleep: Boolean, at: Long) = write { db ->
        val open = db.rawQuery("SELECT started_at FROM sleep WHERE ended_at IS NULL", null)
            .use { if (it.moveToFirst()) it.getLong(0) else null }
        when {
            asleep && (open == null || at > open) -> {
                db.delete("sleep", "ended_at IS NULL", null)
                db.execSQL("INSERT OR IGNORE INTO sleep VALUES (?, NULL)", arrayOf<Any>(at))
            }
            asleep || open == null || at <= open -> Unit
            at - open > MAX_SLEEP_MS -> db.delete("sleep", "ended_at IS NULL", null)
            else -> db.execSQL("UPDATE sleep SET ended_at = ? WHERE ended_at IS NULL", arrayOf<Any>(at))
        }
    }

    /** 在 [time] 之後醒來的睡眠；還沒醒來的不包含在內。 */
    fun sleepSince(time: Long): List<SleepSegment> =
        query("SELECT started_at, ended_at FROM sleep WHERE ended_at >= ? ORDER BY started_at", time.toString()) {
            SleepSegment(it.getLong(0), it.getLong(1))
        }

    /**
     * @param zone 收到這些資料時的時區
     * @param keepPendingMs 待傳的資料保留多久。同步還沒開啟時用預設值，與其他資料一樣是 30 天
     * @return 因為超過 [keepPendingMs] 而刪除的待傳筆數
     */
    fun addBackgroundHeartRates(samples: List<HeartRateSample>, zone: String?, keepPendingMs: Long = KEEP_HEART_RATE_MS): Int {
        var deleted = 0
        val saved = write { db ->
            samples.forEach {
                // 同一分鐘已經有資料時略過，已確認的才不會又變回待傳
                db.execSQL(
                    "INSERT OR IGNORE INTO background_heart_rate (minute, time, bpm, zone) VALUES (?, ?, ?, ?)",
                    arrayOf<Any?>(it.time / 60_000, it.time, it.bpm, zone)
                )
            }
            samples.maxOfOrNull { it.time }?.let { newest ->
                val pending = SyncState.PENDING.code
                // 時間一律用 ? 帶入：SQL 出錯時，系統會把整句寫進 log
                val monthAgo = (newest - KEEP_HEART_RATE_MS).toString()
                val dayAgo = (newest - DAY_MS).toString()
                val expired = arrayOf(monthAgo, monthAgo, dayAgo)
                val expiredPending = arrayOf((newest - keepPendingMs).toString(), monthAgo, dayAgo)
                // 第一句只刪早於 monthAgo 的，不會動到第二句判斷時要看的紀錄
                db.delete("background_heart_rate", "sync <> $pending AND time < ? AND " + TIME_IS_TRUSTED, expired)
                deleted = db.delete("background_heart_rate", "sync = $pending AND time < ? AND " + TIME_IS_TRUSTED, expiredPending)
            }
        }
        return if (saved) deleted else 0 // 沒有存成時整個復原，一筆都沒有刪
    }

    /** @return 資料庫讀不到時是 null，不能當成 0 筆，否則會誤以為全部都同步完了 */
    fun pendingHeartRateCount(): Int? =
        query("SELECT COUNT(*) FROM background_heart_rate WHERE sync = ${SyncState.PENDING.code}") { it.getInt(0) }.firstOrNull()

    /**
     * 從最早的待傳資料開始，遇到不同的時區就停。
     *
     * @return 沒有待傳資料，或資料庫讀不到時是 null。兩者要用 [pendingHeartRateCount] 分辨
     */
    fun nextPendingHeartRates(limit: Int): PendingHeartRates? {
        // minute 是主鍵，順序與 time 相同；用 time 的話，每取一批都要排序所有待傳資料
        val oldest = query(
            "SELECT time, bpm, zone FROM background_heart_rate WHERE sync = ${SyncState.PENDING.code} ORDER BY minute LIMIT $limit"
        ) { it.optional("zone", Cursor::getString) to HeartRateSample(it.getLong(0), it.getDouble(1)) }
        val zone = (oldest.firstOrNull() ?: return null).first
        return PendingHeartRates(zone, oldest.takeWhile { it.first == zone }.map { it.second })
    }

    /**
     * @param times 每一筆的 [HeartRateSample.time]
     * @return 是否真的標記了。失敗時全部仍是待傳，立刻再取一批會拿到相同的資料
     */
    fun markHeartRates(times: List<Long>, state: SyncState): Boolean = write { db ->
        times.forEach {
            // minute 是主鍵，查得快；time 確認是同一筆
            db.execSQL(
                "UPDATE background_heart_rate SET sync = ? WHERE minute = ? AND time = ?", arrayOf<Any>(state.code, it / 60_000, it)
            )
        }
    }

    fun backgroundHeartRates(from: Long, until: Long): List<HeartRateSample> =
        query(
            "SELECT time, bpm FROM background_heart_rate WHERE time BETWEEN ? AND ? ORDER BY time", from.toString(), until.toString()
        ) { HeartRateSample(it.getLong(0), it.getDouble(1)) }

    /**
     * 清空所有資料，包括先前保留的損毀檔案。清不掉時改成刪除整個資料庫檔案，不能讓使用者以為已經清除，資料卻還在。
     *
     * @return 舊資料是否真的都不在了
     */
    @Synchronized
    fun clear(): Boolean {
        val files = (1..MAX_DAMAGED).map(::damagedFile).toMutableList()
        val isEmptied = write { db -> TABLES.forEach { db.delete(it, null, null) } }
        if (!isEmptied) {
            close()
            files += context.getDatabasePath(NAME)
            _changes.update { it + 1 }
        }
        files.forEach(SQLiteDatabase::deleteDatabase)
        val cleared = files.none { file -> FILE_SUFFIXES.any { File(file.path + it).exists() } }
        if (!cleared) {
            Log.e(TAG, "Health data could not be deleted")
        } else if (!isEmptied) {
            // 有問題的檔案已經不在，下一次寫入會建立新的。不重設的話，會一直說存不進去，直到下一次寫入
            report(readFailed = false, writeFailed = false)
        }
        return cleared
    }

    /**
     * @param get 只能用來取得資料庫。讀寫要放在外面，否則那裡的錯誤也會被略過
     * @return 打不開或升級失敗時是 null
     */
    private fun open(get: () -> SQLiteDatabase): SQLiteDatabase? = try {
        guarded(get)
    } catch (e: SQLiteException) {
        // 例外訊息含有 SQL，只記類別名稱
        Log.e(TAG, "Health database not opened: ${e.javaClass.simpleName}")
        null
    }

    /** @return 檔案損毀、磁碟已滿、讀寫錯誤、唯讀或建不出日誌檔時是 null。其他錯誤照常丟出 */
    private fun <T : Any> guarded(action: () -> T): T? = try {
        action()
    } catch (e: SQLiteDatabaseCorruptException) {
        Log.e(TAG, "Health database damaged: ${e.javaClass.simpleName}")
        setDamagedAside()
        null
    } catch (e: SQLiteFullException) {
        Log.e(TAG, "Health data not saved: ${e.javaClass.simpleName}")
        null
    } catch (e: SQLiteDiskIOException) {
        Log.e(TAG, "Health database not readable or writable: ${e.javaClass.simpleName}")
        null
    } catch (e: SQLiteCantOpenDatabaseException) {
        // 資料庫已經打開，也可能在寫入前建立 -journal 檔時發生
        Log.e(TAG, "Health database file not opened: ${e.javaClass.simpleName}")
        null
    } catch (e: SQLiteReadOnlyDatabaseException) {
        // 資料庫檔案本身可以寫入，只有資料夾唯讀時也是這個錯誤：SQLite 要在資料夾裡建立 -journal 檔
        Log.e(TAG, "Health database is read-only: ${e.javaClass.simpleName}")
        null
    }

    /** 損毀的檔案改名保留，裡面可能還有救得回來的資料。改名失敗就維持原狀，等同打不開。 */
    private fun setDamagedAside() {
        close()
        val file = context.getDatabasePath(NAME)
        val kept = (1..MAX_DAMAGED).map(::damagedFile).firstOrNull { !it.exists() }
        if (kept == null) {
            // 最早的幾份通常有最多的歷史資料，所以保留它們，刪除這一份
            Log.e(TAG, "Damaged health database deleted, $MAX_DAMAGED are already kept")
            SQLiteDatabase.deleteDatabase(file)
            return
        }
        val renamed = FILE_SUFFIXES.all { suffix ->
            val part = File(file.path + suffix)
            !part.exists() || part.renameTo(File(kept.path + suffix))
        }
        Log.e(TAG, if (renamed) "Damaged health database kept" else "Damaged health database could not be set aside")
    }

    /** @return 保留了幾份損毀的檔案，最多 [MAX_DAMAGED] 份 */
    fun damagedFiles(): Int = (1..MAX_DAMAGED).count { damagedFile(it).exists() }

    private fun damagedFile(number: Int): File = context.getDatabasePath("$NAME.damaged-$number")

    /** @return 是否成功。失敗時整個復原 */
    @Synchronized
    private fun write(block: (SQLiteDatabase) -> Unit): Boolean {
        val db = open { writableDatabase }
        val isSaved = db != null && guarded { inTransaction(db, block) } != null
        // 打得開但寫入失敗時，不能證明已經讀得到
        report(readFailed = db == null || readFailed && !isSaved, writeFailed = !isSaved)
        if (isSaved) _changes.update { it + 1 }
        return isSaved
    }

    private fun report(readFailed: Boolean, writeFailed: Boolean = this.writeFailed) {
        this.readFailed = readFailed
        this.writeFailed = writeFailed
        _condition.value = when {
            readFailed -> DatabaseCondition.UNREADABLE
            writeFailed -> DatabaseCondition.NOT_WRITABLE
            else -> DatabaseCondition.OK
        }
    }

    private fun inTransaction(db: SQLiteDatabase, block: (SQLiteDatabase) -> Unit) {
        var complete = false
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
            complete = true
        } finally {
            // 任何例外都要結束交易，否則之後的寫入看似成功，其實都沒有存進檔案
            endTransaction(db, complete)
        }
    }

    private fun endTransaction(db: SQLiteDatabase, complete: Boolean) {
        try {
            db.endTransaction()
        } catch (e: SQLiteException) {
            // 磁碟已滿時 SQLite 可能已經自行復原，這裡只會說「沒有交易」，不能蓋掉真正的原因
            if (complete) throw e
        }
    }

    @Synchronized
    private fun <T : Any> query(sql: String, vararg args: String, map: (Cursor) -> T?): List<T> {
        val rows = open { readableDatabase }?.let { db ->
            guarded {
                db.rawQuery(sql, args).use { cursor ->
                    buildList<T> { while (cursor.moveToNext()) map(cursor)?.let(::add) }
                }
            }
        }
        report(readFailed = rows == null)
        return rows.orEmpty()
    }

    private fun Cursor.text(column: String) = getString(getColumnIndexOrThrow(column))
    private fun Cursor.long(column: String) = getLong(getColumnIndexOrThrow(column))
    private fun <T> Cursor.optional(column: String, read: Cursor.(Int) -> T): T? =
        getColumnIndexOrThrow(column).let { if (isNull(it)) null else read(it) }

    private companion object {
        const val TAG = "HealthDatabase"
        const val NAME = "health.db"

        /** 附屬檔在前：先改名主檔的話，中途被結束時，留下的附屬檔會被套用到新的資料庫。 */
        val FILE_SUFFIXES = listOf("-wal", "-shm", "-journal", "")
        val TABLES = listOf("workout", "heart_rate", "route", "daily", "sleep", "background_heart_rate")

        /** 比這更長的睡眠，幾乎可以確定是漏掉了醒來的通知。 */
        const val MAX_SLEEP_MS = 16 * 3_600_000L
        const val DAY_MS = 24 * 3_600_000L
        const val KEEP_HEART_RATE_MS = 30 * DAY_MS

        /**
         * 保留期限由最新一筆的時間算起。手錶時間誤調到 1 年後的話，存入一筆就會刪掉全部舊紀錄，
         * 所以要有一筆比它早 1 天到 30 天的紀錄，也就是這個時間已經用了一天，才相信它並清理。
         *
         * 已知限制：錯誤的時間連續記錄超過一天，仍會刪除；只調快 30 天以內時，快到期的會提早刪除；
         * 超過 30 天沒有記錄時，恢復記錄滿一天後才清理；第二次又誤調到相近的未來時，
         * 第一次留下的那一筆會讓它被當成可信，舊資料會被刪除。
         */
        const val TIME_IS_TRUSTED = "EXISTS (SELECT 1 FROM background_heart_rate WHERE time BETWEEN ? AND ?)"
    }
}
