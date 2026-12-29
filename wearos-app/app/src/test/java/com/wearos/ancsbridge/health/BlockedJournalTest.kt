package com.wearos.ancsbridge.health

import android.app.Application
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
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * SQLite 寫入前要先建立復原用的 -journal 檔。讀取都正常，只有這個檔案建不出來時，也不能閃退。
 * 這裡讓它成為指向不存在資料夾的連結：讀取時看不到它，要建立時則會失敗。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BlockedJournalTest {

    private val context = RuntimeEnvironment.getApplication()
    private val file: File = context.getDatabasePath("health.db")
    private val journal = File(file.path + "-journal")
    private val database = HealthDatabase(context)
    private val old = workout("old")

    private fun workout(id: String) = Workout(id, WorkoutType.YOGA, 1_000, 1_500, "Asia/Taipei", endedAt = 2_000)

    @Before
    fun block() {
        assertTrue(database.saveWorkout(old))
        // Robolectric 預設把日誌放在記憶體，要改成會建立檔案的模式
        val mode = database.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use {
            it.moveToFirst()
            it.getString(0)
        }
        assertEquals("delete", mode)
        Files.createSymbolicLink(journal.toPath(), Path.of("${file.parent}/missing/journal"))
    }

    private fun unblock() = assertTrue(journal.delete())

    @After
    fun close() = database.close()

    @Test
    fun `a write without a journal fails and keeps everything`() {
        assertFalse(database.saveWorkout(workout("lost")))
        assertEquals("reading still works", listOf(old), database.finishedWorkouts())
        assertEquals("not damaged, so it stays where it is", emptyList<String>(), file.parentFile!!.list()!!.filter { "damaged" in it })

        unblock()
        val new = workout("new")
        assertTrue("the same connection is usable again", database.saveWorkout(new))
        database.close()
        HealthDatabase(context).use {
            assertEquals(old, it.workout("old"))
            assertEquals(new, it.workout("new"))
            assertNull(it.workout("lost"))
        }
    }

    @Test
    fun `clearing without a journal deletes the file instead`() {
        assertTrue(database.clear())
        assertFalse("the old data is gone", file.exists())
        assertEquals(emptyList<Workout>(), database.finishedWorkouts())
        assertTrue("usable again", database.saveWorkout(workout("new")))
        assertEquals(listOf("new"), database.finishedWorkouts().map { it.id })
    }
}
