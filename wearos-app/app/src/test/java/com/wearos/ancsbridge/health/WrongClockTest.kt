package com.wearos.ancsbridge.health

import android.app.Application
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

private const val DAY = 24 * 3_600_000L

/** 手錶時間誤調到未來時，不能因為存入一筆「未來」的心率，就把原有的紀錄都當成過期刪除。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WrongClockTest {

    private val database = HealthDatabase(RuntimeEnvironment.getApplication())

    @After
    fun close() = database.close()

    private fun add(vararg times: Long, keepPendingDays: Int = 30) =
        database.addBackgroundHeartRates(times.map { HeartRateSample(it, 60.0) }, "Asia/Taipei", keepPendingDays * DAY)

    private fun confirm(vararg times: Long) = assertTrue(database.markHeartRates(times.toList(), SyncState.CONFIRMED))
    private fun stored() = database.backgroundHeartRates(0, Long.MAX_VALUE).map { it.time }

    /** @param keepPendingDays 30 是關閉同步時的值，90 是開啟時 */
    private fun futureSample(keepPendingDays: Int) {
        add(100 * DAY, 101 * DAY)
        confirm(100 * DAY)
        assertEquals(0, add(466 * DAY, keepPendingDays = keepPendingDays))
        assertEquals(listOf(100 * DAY, 101 * DAY, 466 * DAY), stored())
        assertEquals("sent or not is unchanged", 2, database.pendingHeartRateCount())

        // 時間調回來之後，照常記錄，也照常清理
        assertEquals(0, add(102 * DAY, keepPendingDays = keepPendingDays))
        assertEquals(0, add(120 * DAY, keepPendingDays = keepPendingDays))
        assertEquals("only the confirmed one is too old", 0, add(131 * DAY - 1, keepPendingDays = keepPendingDays))
        assertEquals(listOf(101L, 102, 120).map { it * DAY } + (131 * DAY - 1) + 466 * DAY, stored())
    }

    @Test
    fun `a sample from next year deletes nothing while sync is off`() {
        futureSample(keepPendingDays = 30)
        assertEquals("101 and 102 are too old now", 2, add(133 * DAY))
        assertEquals(listOf(120 * DAY, 131 * DAY - 1, 133 * DAY, 466 * DAY), stored())
    }

    @Test
    fun `a sample from next year deletes nothing while sync is on`() {
        futureSample(keepPendingDays = 90)
        assertEquals(0, add(180 * DAY, keepPendingDays = 90))
        assertEquals("101 and 102 are too old now", 2, add(193 * DAY, keepPendingDays = 90))
        assertEquals(listOf(120 * DAY, 131 * DAY - 1, 180 * DAY, 193 * DAY, 466 * DAY), stored())
    }

    /** 每天都有戴手錶的人，不能因為上面的規則而多留或少留。 */
    @Test
    fun `daily use deletes exactly what it did before`() {
        for (keepPendingDays in listOf(30, 90)) {
            database.clear()
            var expected = emptyList<Long>()
            for (day in 1L..130L) {
                val now = day * DAY
                val (kept, old) = (expected + now).partition { time ->
                    val isConfirmed = time != now && time / DAY % 2 == 0L
                    time >= now - (if (isConfirmed) 30 else keepPendingDays) * DAY
                }
                assertEquals("day $day", old.count { it / DAY % 2 != 0L }, add(now, keepPendingDays = keepPendingDays))
                assertEquals("day $day", kept, stored())
                if (day % 2 == 0L) confirm(now)
                expected = kept
            }
        }
    }

    /** @return 有一筆比最新的早 [age] 時，會不會清理過期的紀錄 */
    private fun cleansWithSampleOfAge(age: Long): Boolean {
        database.clear()
        val now = 200 * DAY
        add(1 * DAY)
        add(now - age)
        assertTrue(1 * DAY in stored())
        add(now)
        return 1 * DAY !in stored()
    }

    @Test
    fun `the new time is trusted when a sample is 1 to 30 days older`() {
        assertEquals("just under a day", false, cleansWithSampleOfAge(DAY - 1))
        assertEquals("exactly 1 day", true, cleansWithSampleOfAge(DAY))
        assertEquals("exactly 30 days", true, cleansWithSampleOfAge(30 * DAY))
        assertEquals("just over 30 days", false, cleansWithSampleOfAge(30 * DAY + 1))
    }

    /** 先刪已確認的，再刪待傳的。第一次刪除不能刪掉第二次判斷時要看的那一筆，即使它剛好在期限上，而且是已確認的。 */
    @Test
    fun `deleting confirmed samples does not change the decision for pending ones`() {
        add(1 * DAY, 2 * DAY)
        add(170 * DAY)
        confirm(1 * DAY, 170 * DAY)
        assertEquals("the pending one", 1, add(200 * DAY))
        assertEquals("both old ones are gone", listOf(170 * DAY, 200 * DAY), stored())
    }
}
