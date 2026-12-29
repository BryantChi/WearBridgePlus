package com.wearos.ancsbridge.health

import android.app.Application
import android.database.sqlite.SQLiteDatabase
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.time.Duration

/** 運動結束的那次寫入才發現存不進去：沒有下一次寫入會補上，所以要當場再試一次。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WorkoutDamageTest {

    private val context = RuntimeEnvironment.getApplication()
    private val file: File = context.getDatabasePath("health.db")
    private val provider = FakeHealthProvider()
    private val database = HealthDatabase(context)

    @After
    fun close() = database.close()

    private fun TestScope.controller() = WorkoutController(
        provider, database, backgroundScope, StandardTestDispatcher(testScheduler), clock = { 1_000_000 + testScheduler.currentTime }
    )

    private fun beat(second: Long) = SampleDataPoint(DataType.HEART_RATE_BPM, 100.0 + second, Duration.ofSeconds(second))

    private fun damage(table: String) {
        database.close()
        database.sleepSince(0) // 先打開，損毀才會在寫入時發現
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

    private fun finishesAfterDamageTo(table: String) = runTest {
        val controller = controller()
        assertEquals(StartResult.STARTED, controller.start(WorkoutType.OUTDOOR_RUN, emptySet()))
        provider.send(WorkoutPhase.ACTIVE, 5_000, beat(1))
        runCurrent()
        damage(table)
        provider.send(WorkoutPhase.ENDED, 60_000, beat(2), beat(3))
        runCurrent()

        val shown = database.workout(controller.finished.value!!.id)
        assertNotNull("the screen opens this workout", shown)
        assertNotNull(shown!!.endedAt)
        assertEquals(60_000L, shown.activeMillis)
        assertEquals("the last heart rates", listOf(102.0, 103.0), database.heartRates(shown.id).map { it.bpm })
        assertTrue(File(file.path + ".damaged-1").exists())
    }

    @Test
    fun `a workout is saved although its last write finds a damaged workout table`() = finishesAfterDamageTo("workout")

    /** 運動本身已經存進舊檔，接著存心率才發現損毀，所以運動也要重新存進新的資料庫。 */
    @Test
    fun `a workout is saved although its last write finds a damaged heart rate table`() = finishesAfterDamageTo("heart_rate")

    /** 磁碟已滿時存不進新的內容，但心率表可能還有空位。放得下的就要留著，下次啟動結束運動後看得到。 */
    @Test
    fun `heart rates that still fit are kept on a full disk`() = runTest {
        val controller = controller()
        controller.start(WorkoutType.OUTDOOR_RUN, emptySet())
        val id = database.unfinishedWorkout()!!.id
        val db = database.writableDatabase
        val filler = { n: Int -> db.execSQL("INSERT INTO workout VALUES ('$n', '', 0, 0, '', 0, 0, $NULLS)") }
        repeat(1_000, filler)
        db.rawQuery("PRAGMA max_page_count = 1", null).use { it.moveToFirst() } // 不會小於目前的頁數
        var next = 1_000
        while (runCatching { filler(next++) }.isSuccess) Unit

        provider.send(WorkoutPhase.ENDED, 60_000, beat(1), beat(2))
        runCurrent()
        assertNull("still unfinished", database.workout(id)!!.endedAt)
        assertEquals(listOf(101.0, 102.0), database.heartRates(id).map { it.bpm })
    }

    private companion object {
        const val NULLS = "NULL, NULL, NULL, NULL, NULL, NULL, NULL"
    }
}
