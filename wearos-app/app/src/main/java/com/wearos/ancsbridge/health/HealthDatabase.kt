package com.wearos.ancsbridge.health

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.LocalDate

/**
 * 自行量測的健康與運動資料。放在 App 專屬空間（其他 App 讀不到），也不進系統備份。
 * 只有幾張簡單的表，直接用系統內建的 SQLite，不為此加入 Room 與程式碼產生器。
 *
 * App 一啟動就會讀這裡，所以資料庫打不開或升級失敗時不能丟出例外，否則連 iPhone 通知都收不到：
 * 讀取回傳空的，寫入略過，下一次讀寫再試。打開之後才發生的錯誤照常丟出。
 */
@Suppress("TooManyFunctions") // 每種資料一組讀寫，拆成多個類別只會讓同一個檔案的交易分散
class HealthDatabase(private val context: Context) : SQLiteOpenHelper(context, NAME, null, 2) {

    private val _changes = MutableStateFlow(0)

    /** 每次寫入加一，畫面用它知道何時要重新讀取。 */
    val changes: StateFlow<Int> = _changes.asStateFlow()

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

    fun saveWorkout(workout: Workout) = write { db ->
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
        write { db ->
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
                val expired = arrayOf((newest - KEEP_HEART_RATE_MS).toString())
                val expiredPending = arrayOf((newest - keepPendingMs).toString())
                db.delete("background_heart_rate", "sync <> $pending AND time < ?", expired)
                deleted = db.delete("background_heart_rate", "sync = $pending AND time < ?", expiredPending)
            }
        }
        return deleted
    }

    fun pendingHeartRateCount(): Int =
        query("SELECT COUNT(*) FROM background_heart_rate WHERE sync = ${SyncState.PENDING.code}") { it.getInt(0) }.firstOrNull() ?: 0

    /** 從最早的待傳資料開始，遇到不同的時區就停。沒有待傳資料時回傳 null。 */
    fun nextPendingHeartRates(limit: Int): PendingHeartRates? {
        // minute 是主鍵，順序與 time 相同；用 time 的話，每取一批都要排序所有待傳資料
        val oldest = query(
            "SELECT time, bpm, zone FROM background_heart_rate WHERE sync = ${SyncState.PENDING.code} ORDER BY minute LIMIT $limit"
        ) { it.optional("zone", Cursor::getString) to HeartRateSample(it.getLong(0), it.getDouble(1)) }
        val zone = (oldest.firstOrNull() ?: return null).first
        return PendingHeartRates(zone, oldest.takeWhile { it.first == zone }.map { it.second })
    }

    /** @param times 每一筆的 [HeartRateSample.time] */
    fun markHeartRates(times: List<Long>, state: SyncState) = write { db ->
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

    fun clear() {
        if (open { writableDatabase } == null) {
            // 使用者要求清除，打不開也要做到，不能讓他以為已經清除，資料卻還在
            close()
            context.deleteDatabase(NAME)
            _changes.update { it + 1 }
            return
        }
        write { db -> TABLES.forEach { db.delete(it, null, null) } }
    }

    /**
     * @param get 只能用來取得資料庫。讀寫要放在外面，否則那裡的錯誤也會被略過
     * @return 打不開或升級失敗時是 null
     */
    private fun open(get: () -> SQLiteDatabase): SQLiteDatabase? = try {
        get()
    } catch (e: SQLiteException) {
        // 例外訊息含有 SQL，只記類別名稱
        Log.e(TAG, "Health database not opened: ${e.javaClass.simpleName}")
        null
    }

    private fun write(block: (SQLiteDatabase) -> Unit) {
        val db = open { writableDatabase } ?: return
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _changes.update { it + 1 }
    }

    private fun <T : Any> query(sql: String, vararg args: String, map: (Cursor) -> T?): List<T> =
        open { readableDatabase }?.rawQuery(sql, args)?.use { cursor ->
            buildList { while (cursor.moveToNext()) map(cursor)?.let(::add) }
        }.orEmpty()

    private fun Cursor.text(column: String) = getString(getColumnIndexOrThrow(column))
    private fun Cursor.long(column: String) = getLong(getColumnIndexOrThrow(column))
    private fun <T> Cursor.optional(column: String, read: Cursor.(Int) -> T): T? =
        getColumnIndexOrThrow(column).let { if (isNull(it)) null else read(it) }

    private companion object {
        const val TAG = "HealthDatabase"
        const val NAME = "health.db"
        val TABLES = listOf("workout", "heart_rate", "route", "daily", "sleep", "background_heart_rate")

        /** 比這更長的睡眠，幾乎可以確定是漏掉了醒來的通知。 */
        const val MAX_SLEEP_MS = 16 * 3_600_000L
        const val KEEP_HEART_RATE_MS = 30 * 24 * 3_600_000L
    }
}
