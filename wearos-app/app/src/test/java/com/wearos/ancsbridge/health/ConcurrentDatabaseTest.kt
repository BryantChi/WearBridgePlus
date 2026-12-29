package com.wearos.ancsbridge.health

import android.app.Application
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private const val LIMIT_SECONDS = 10L

/** close() 繼承自 SQLiteOpenHelper，呼叫堆疊裡不會有 HealthDatabase。 */
private val DATABASE_CLASSES = setOf(HealthDatabase::class.java.name, SQLiteOpenHelper::class.java.name)

/**
 * 處理損毀或清除時會關閉連線、搬走或刪除檔案。這時其他執行緒的讀寫要等它做完，
 * 不能丟出例外，也不能回報成功，資料卻留在被搬走的檔案裡。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConcurrentDatabaseTest {

    private val context = RuntimeEnvironment.getApplication()
    private val file: File = context.getDatabasePath("health.db").apply { parentFile!!.mkdirs() }
    private val database = HealthDatabase(context)

    @After
    fun close() = database.close()

    /** 在另一個執行緒執行。例外會留到 [results] 檢查，不會只印出來。 */
    private class Background<T>(action: () -> T) {
        private val task = FutureTask(action)
        private val thread = thread(isDaemon = true) { task.run() }

        fun result(): Result<T> = runCatching { task.get(LIMIT_SECONDS, TimeUnit.SECONDS) }

        /**
         * 等到它做完，或確定停在資料庫裡等別人：等鎖是 BLOCKED，沒有鎖的時候則是等連線（TIMED_WAITING）。
         * 看呼叫堆疊是為了排除載入類別等無關的等待。
         */
        fun awaitDoneOrStuck() {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LIMIT_SECONDS)
            while (thread.isAlive && !isStuck()) {
                check(System.nanoTime() < deadline) { "neither finished nor waiting: ${thread.state}" }
                Thread.onSpinWait()
            }
        }

        private fun isStuck() = when (thread.state) {
            Thread.State.BLOCKED -> thread.stackTrace.any { it.className in DATABASE_CLASSES }
            Thread.State.TIMED_WAITING -> thread.stackTrace.any { it.methodName == "waitForConnection" }
            else -> false
        }
    }

    /** 讓一個執行緒停在指定的地方，直到測試放行。 */
    private class Pause {
        private val reached = CountDownLatch(1)
        private val released = CountDownLatch(1)

        fun here() {
            reached.countDown()
            check(released.await(LIMIT_SECONDS, TimeUnit.SECONDS)) { "never released" }
        }

        fun awaitReached() = assertTrue("never got there", reached.await(LIMIT_SECONDS, TimeUnit.SECONDS))
        fun release() = released.countDown()
    }

    /** @return 每個執行緒的結果。有任何一個丟出例外或逾時就失敗 */
    private fun results(vararg calls: Background<*>): List<Any?> {
        val results = calls.map { it.result() }
        assertEquals("exceptions", emptyList<Throwable>(), results.mapNotNull { it.exceptionOrNull() })
        return results.map { it.getOrNull() }
    }

    /** [first] 停在交易途中時才開始 [second]，等 [second] 做完或卡住後放行。 */
    private fun <A, B> overlap(pause: Pause, first: () -> A, second: () -> B): List<Any?> {
        val one = Background(first)
        pause.awaitReached()
        val two = Background(second)
        two.awaitDoneOrStuck()
        pause.release()
        return results(one, two)
    }

    /** 寫入交易已經開始，取第 [pauseAt] 筆時停下來。 */
    private fun samples(pauseAt: Int, pause: Pause) = object : AbstractList<HeartRateSample>() {
        override val size = 2
        override fun get(index: Int): HeartRateSample {
            if (index == pauseAt) pause.here()
            return HeartRateSample(index + 1L, 60.0)
        }
    }

    private fun workout(id: String) = Workout(id, WorkoutType.YOGA, 1_000, 1_500, "Asia/Taipei", endedAt = 2_000)

    private fun damage(table: String) {
        val root = SQLiteDatabase.openDatabase(file.path, null, 0).use { db ->
            db.rawQuery("SELECT rootpage FROM sqlite_master WHERE name = ?", arrayOf(table)).use {
                it.moveToFirst()
                it.getLong(0)
            }
        }
        RandomAccessFile(file, "rw").use {
            it.seek((root - 1) * 4096)
            it.write(ByteArray(4096) { 0x5A })
        }
    }

    private fun kept() = file.parentFile!!.list()!!.filter { "damaged" in it }.sorted()

    private fun savedIds(database: HealthDatabase = this.database): List<String> {
        database.close()
        return HealthDatabase(context).use { reopened -> reopened.finishedWorkouts().map { it.id } }
    }

    @Test
    fun `a write waits while another one sets the damaged file aside`() {
        database.saveWorkout(workout("old"))
        database.close()
        database.sleepSince(0) // 先打開，損毀才會在寫入途中發現
        damage("heart_rate")
        val pause = Pause()
        val (found, saved) = overlap(
            pause,
            { database.addSamples("old", samples(0, pause), emptyList()) },
            { database.saveWorkout(workout("new")) }
        )
        assertEquals(false, found)
        assertEquals(true, saved)
        assertEquals(listOf("health.db.damaged-1"), kept())
        assertEquals("reported as saved, so it must be there", listOf("new"), savedIds())
    }

    /** 清空資料表時磁碟已滿，所以改成刪除檔案。觸發器先讓清除停在交易途中，再要求一塊放不下的空間。 */
    @Test
    fun `a write waits while the file is being deleted`() {
        database.saveWorkout(workout("old"))
        val pause = Pause()
        database.writableDatabase.apply {
            setCustomScalarFunction("pause") {
                pause.here()
                it
            }
            execSQL("CREATE TABLE extra (data)")
            execSQL(
                """CREATE TRIGGER t BEFORE DELETE ON workout
                   BEGIN SELECT pause('here'); INSERT INTO extra VALUES (zeroblob(100000)); END"""
            )
            rawQuery("PRAGMA max_page_count = 1", null).use { it.moveToFirst() }
        }
        val (cleared, saved) = overlap(pause, { database.clear() }, { database.saveWorkout(workout("new")) })
        assertEquals(true, cleared)
        assertEquals(true, saved)
        assertEquals("nothing old, and nothing new is lost", listOf("new"), savedIds())
    }

    /**
     * 清空失敗之後、刪除檔案之前也不能有別的寫入：它會回報成功，資料卻跟著檔案一起被刪掉。
     * write 與 close 各自有鎖，所以只有 clear 整段鎖住才擋得下來。
     * clear 關閉資料庫後才會問檔案的位置，測試就停在那裡。
     */
    @Test
    fun `a write waits between the failed clearing and the deletion`() {
        val pause = Pause()
        val pauseOnce = AtomicReference<Pause?>()
        val pausing = object : ContextWrapper(context) {
            override fun getDatabasePath(name: String): File {
                if (name == file.name) pauseOnce.getAndSet(null)?.here()
                return super.getDatabasePath(name)
            }
        }
        HealthDatabase(pausing).use { database ->
            database.saveWorkout(workout("old"))
            database.writableDatabase.apply {
                execSQL("CREATE TABLE extra (data)")
                execSQL("CREATE TRIGGER t BEFORE DELETE ON workout BEGIN INSERT INTO extra VALUES (zeroblob(100000)); END")
                rawQuery("PRAGMA max_page_count = 1", null).use { it.moveToFirst() }
            }
            pauseOnce.set(pause) // 資料庫已經打開，下一次問位置的就是 clear
            val (cleared, saved) = overlap(pause, { database.clear() }, { database.saveWorkout(workout("new")) })
            assertEquals(true, cleared)
            assertEquals(true, saved)
            assertEquals("reported as saved, so it must be there", listOf("new"), savedIds(database))
        }
    }

    @Test
    fun `closing waits for a write in progress`() {
        val pause = Pause()
        val (saved, _) = overlap(
            pause,
            { database.addSamples("a", samples(1, pause), emptyList()) },
            { database.close() }
        )
        assertEquals(true, saved)
        assertEquals(2, database.heartRates("a").size)
    }

    /** 後發現的執行緒不能把剛建立的正常資料庫也搬走。 */
    @Test
    fun `many threads that find the same damage set it aside once`() = repeat(ROUNDS) {
        findSameDamage()
        assertEquals("round $it", listOf("health.db.damaged-1"), kept())
    }

    /** 保留檔已滿時，搬走會變成刪除：正常的資料庫一旦被誤認，資料就永久消失。 */
    @Test
    fun `many threads that find the same damage delete nothing else when three copies are kept`() = repeat(ROUNDS) { round ->
        val copies = (1..3).map { "health.db.damaged-$it" }
        findSameDamage { copies.forEach { File(file.parentFile, it).writeText("$it, round $round") } }
        assertEquals("round $round", copies, kept())
        copies.forEach { assertEquals("$it, round $round", File(file.parentFile, it).readText()) }
    }

    /** 不控制先後順序，靠多輪碰撞。每一筆回報成功的資料都要在。 */
    private fun findSameDamage(prepare: () -> Unit = {}) {
        file.parentFile!!.listFiles()!!.filter { it.name.startsWith("health.db") }.forEach { assertTrue(it.delete()) }
        prepare()
        HealthDatabase(context).use { shared ->
            shared.saveWorkout(workout("old"))
            shared.close()
            shared.sleepSince(0)
            damage("workout")
            val start = Pause()
            val calls = (0 until 6).map { n ->
                Background {
                    start.here()
                    if (n % 2 == 1) {
                        repeat(15) { shared.finishedWorkouts() }
                        emptyList()
                    } else {
                        (0 until 15).map { "$n-$it" }.filter { shared.saveWorkout(workout(it)) }
                    }
                }
            }
            start.release()
            val saved = results(*calls.toTypedArray()).flatMap { it as List<*> }
            assertEquals(saved.toSet(), savedIds(shared).toSet())
        }
    }

    private companion object {
        const val ROUNDS = 10
    }
}
