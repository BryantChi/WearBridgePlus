package com.wearos.ancsbridge.health

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SleepTest {

    private val taipei = ZoneId.of("Asia/Taipei")
    private val database = HealthDatabase(RuntimeEnvironment.getApplication())

    @After
    fun close() = database.close()

    /** 12/27 晚上到 12/28 白天的台北時間 */
    private fun at(hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, if (hour >= 12) 27 else 28, hour, minute).atZone(taipei).toInstant().toEpochMilli()

    private fun segments() = database.sleepSince(0)

    @Test
    fun `falling asleep and waking up is one segment`() {
        database.recordSleepState(asleep = true, at = at(23))
        assertEquals("still asleep: nothing to show yet", emptyList<SleepSegment>(), segments())
        database.recordSleepState(asleep = false, at = at(7))
        assertEquals(listOf(SleepSegment(at(23), at(7))), segments())
    }

    @Test
    fun `the same state delivered again changes nothing`() {
        database.recordSleepState(true, at(23))
        database.recordSleepState(true, at(23))
        database.recordSleepState(false, at(7))
        database.recordSleepState(false, at(7))
        database.recordSleepState(false, at(9))
        assertEquals(listOf(SleepSegment(at(23), at(7))), segments())
    }

    /** 不知道何時醒來，就不能自己填一個時間。 */
    @Test
    fun `a night whose end was missed is dropped instead of guessed`() {
        database.recordSleepState(true, at(13)) // 之後手錶重新開機，沒有收到醒來
        database.recordSleepState(true, at(23))
        database.recordSleepState(false, at(7))
        assertEquals(listOf(SleepSegment(at(23), at(7))), segments())
    }

    @Test
    fun `an impossibly long sleep means the wake-up was missed`() {
        database.recordSleepState(true, at(13))
        database.recordSleepState(false, at(7)) // 18 小時
        assertEquals(emptyList<SleepSegment>(), segments())
    }

    /** 22:00 睡、23:50 醒、00:10 再睡：午夜前的那一段也是昨晚的睡眠。 */
    @Test
    fun `a night interrupted before midnight is counted whole`() {
        database.recordSleepState(true, at(22))
        database.recordSleepState(false, at(23, 50))
        database.recordSleepState(true, at(0, 10))
        database.recordSleepState(false, at(7))
        val night = database.sleepNights(LocalDate.of(2026, 12, 28), taipei).single()
        assertEquals(at(22), night.start)
        assertEquals((110 + 410) * 60_000L, night.asleepMillis)
        assertEquals("woke up on an earlier day", emptyList<SleepNight>(), database.sleepNights(LocalDate.of(2026, 12, 29), taipei))
    }

    @Test
    fun `waking up briefly stays part of the same night`() {
        val nights = sleepNights(
            listOf(SleepSegment(at(23), at(3)), SleepSegment(at(3, 20), at(7))), taipei
        )
        val night = nights.single()
        assertEquals(LocalDate.of(2026, 12, 28), night.date)
        assertEquals("only time asleep counts", (4 * 60 + 3 * 60 + 40) * 60_000L, night.asleepMillis)
        assertEquals(20 * 60_000L, night.awakeMillis)
        assertEquals(1, night.awakenings)
        assertEquals(at(23), night.start)
        assertEquals(at(7), night.end)
    }

    @Test
    fun `an afternoon nap is its own entry, newest first`() {
        val nights = sleepNights(listOf(SleepSegment(at(14), at(15)), SleepSegment(at(23), at(7))), taipei)
        assertEquals(listOf(at(23), at(14)), nights.map { it.start })
    }

    @Test
    fun `background heart rate keeps one sample per minute`() {
        val minute = at(23)
        database.addBackgroundHeartRates((0L..59L).map { HeartRateSample(minute + it * 1000, 50.0 + it) }, taipei.id)
        database.addBackgroundHeartRates(listOf(HeartRateSample(minute + 60_000, 80.0)), taipei.id)
        assertEquals(listOf(50.0, 80.0), database.backgroundHeartRates(0, Long.MAX_VALUE).map { it.bpm })
    }

    @Test
    fun `old heart rate samples are deleted so storage does not grow forever`() {
        val day = 24 * 3_600_000L
        database.addBackgroundHeartRates(listOf(HeartRateSample(at(23), 60.0)), taipei.id)
        database.addBackgroundHeartRates(listOf(HeartRateSample(at(23) + 20 * day, 65.0)), taipei.id)
        database.addBackgroundHeartRates(listOf(HeartRateSample(at(23) + 31 * day, 61.0)), taipei.id)
        assertEquals(listOf(65.0, 61.0), database.backgroundHeartRates(0, Long.MAX_VALUE).map { it.bpm })
    }

    @Test
    fun `sleeping heart rate uses only samples taken while asleep`() {
        val night = sleepNights(listOf(SleepSegment(at(23), at(3)), SleepSegment(at(4), at(7))), taipei).single()
        val samples = listOf(
            HeartRateSample(at(22), 90.0), HeartRateSample(at(1), 50.0),
            HeartRateSample(at(3, 30), 80.0), HeartRateSample(at(6), 54.0)
        )
        assertEquals(52.0, night.averageHeartRate(samples)!!, 0.0)
        assertNull("not measured", night.averageHeartRate(emptyList()))
    }

    @Test
    fun `clearing also removes sleep and heart rate`() {
        database.recordSleepState(true, at(23))
        database.recordSleepState(false, at(7))
        database.addBackgroundHeartRates(listOf(HeartRateSample(at(1), 50.0)), taipei.id)
        database.recordSleepState(true, at(8))
        database.clear()
        database.recordSleepState(false, at(9))
        assertEquals("an open night must be gone too", emptyList<SleepSegment>(), segments())
        assertEquals(emptyList<HeartRateSample>(), database.backgroundHeartRates(0, Long.MAX_VALUE))
    }
}
