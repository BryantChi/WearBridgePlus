package com.wearos.ancsbridge.health.sync

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncSettingsTest {

    private val context = RuntimeEnvironment.getApplication()
    private val stored get() = context.getSharedPreferences("health_sync", Context.MODE_PRIVATE).all
    private val settings = SyncSettings(context)

    private fun assertInitial() {
        assertFalse(settings.isEnabled)
        assertNull(settings.watchId)
        assertNull(settings.lastSuccess)
        assertNull(settings.lastStop)
        assertNull(settings.enabledAt)
        assertEquals(0, settings.expiredCount)
        assertEquals("nothing is stored", emptyMap<String, Any>(), stored)
    }

    @Test
    fun `sync is off and the watch has no identifier until the user turns it on`() {
        assertInitial()
        settings.disable()
        assertNull(settings.watchId)
    }

    /** iPhone 用識別碼避免重複寫入。換了的話，手錶上還保留的心率會在 Apple 健康裡多出一份。 */
    @Test
    fun `the identifier never changes once it exists`() {
        settings.enable()
        assertTrue(settings.isEnabled)
        val id = settings.watchId
        assertNotNull(id)

        settings.enable()
        assertEquals(id, settings.watchId)
        settings.disable()
        assertFalse(settings.isEnabled)
        assertEquals("kept while sync is off", id, settings.watchId)
        settings.enable()
        assertEquals(id, settings.watchId)
        assertEquals("kept after a restart", id, SyncSettings(context).watchId)
    }

    /** 背景服務與同步流程可能各有一份，其中一份改了，另一份要馬上看得到。 */
    @Test
    fun `every object sees the changes of the others`() {
        val other = SyncSettings(context)
        assertFalse(other.isEnabled)
        settings.enable()
        settings.lastSuccess = 1_234
        settings.addExpired(2)
        assertTrue(other.isEnabled)
        assertEquals(settings.watchId, other.watchId)
        assertEquals(1_234L, other.lastSuccess)
        other.addExpired(3)
        assertEquals("added up", 5, settings.expiredCount)
        other.clear()
        assertInitial()
    }

    @Test
    fun `clearing forgets everything and the next identifier is a new one`() {
        settings.enable()
        val id = settings.watchId
        settings.lastSuccess = 1_234
        settings.lastStop = StopReason.PERMISSION_DENIED
        settings.addExpired(2)
        settings.clear()
        assertInitial()

        settings.enable()
        assertNotEquals(id, settings.watchId)
    }

    /** 斷線後狀態只剩「沒有連線」，使用者晚一點才看手錶時，要靠這裡知道該怎麼辦。 */
    @Test
    fun `the last reason to stop is kept until everything has arrived or sync is turned off`() {
        settings.enable()
        StopReason.entries.forEach {
            settings.lastStop = it
            assertEquals("kept after a restart", it, SyncSettings(context).lastStop)
        }
        settings.lastSuccess = 1_234
        assertNull(settings.lastStop)

        settings.lastStop = StopReason.NO_RESPONSE
        settings.disable()
        assertNull(settings.lastStop)
        assertEquals("only the reason is forgotten", 1_234L, settings.lastSuccess)
    }

    /** 由更新的版本寫入，之後又裝回這一版。 */
    @Test
    fun `an unknown reason counts as none`() {
        context.getSharedPreferences("health_sync", Context.MODE_PRIVATE).edit().putString("last_stop", "FROM_THE_FUTURE").commit()
        assertNull(settings.lastStop)
    }

    @Test
    fun `the time sync was turned on belongs to this time only`() {
        settings.enable(now = 1_000)
        assertEquals(1_000L, settings.enabledAt)
        settings.enable(now = 2_000)
        assertEquals("it was on already", 1_000L, settings.enabledAt)
        settings.disable()
        assertNull(settings.enabledAt)
        settings.enable(now = 3_000)
        assertEquals(3_000L, SyncSettings(context).enabledAt)
    }

    /** 清除沒有完成時留下的記號，見 [HealthSync.clear]。 */
    @Test
    fun `while clearing is not complete nothing else can be stored`() {
        settings.enable()
        settings.lastSuccess = 1_234
        settings.lastStop = StopReason.PERMISSION_DENIED
        settings.addExpired(2)
        val other = SyncSettings(context)
        settings.startClearing()
        assertTrue(other.isNotCleared)
        assertFalse(other.isEnabled)
        assertNull(other.watchId)

        // 還沒結束的同步與背景服務，可能剛好在這時寫入
        other.lastSuccess = 5_678
        other.lastStop = StopReason.DATABASE
        other.addExpired(3)
        other.enable()
        assertEquals(setOf("not_cleared"), stored.keys)

        assertTrue(settings.clear())
        assertFalse(other.isNotCleared)
        assertInitial()
    }

    @Test
    fun `sync does not count as on while clearing is not complete`() {
        settings.startClearing()
        settings.enable()
        assertFalse(settings.isEnabled)
    }

    /** 記憶體裡的內容與檔案不一致時，重新啟動後才會發現沒有清除。 */
    @Test
    fun `settings that cannot be deleted from the file are not cleared`() {
        settings.startClearing()
        assertTrue(settings.save())
        val folder = File(context.dataDir, "shared_prefs")
        assertTrue(folder.setWritable(false))
        try {
            assertFalse(settings.clear())
            assertTrue(settings.isNotCleared)
        } finally {
            folder.setWritable(true)
        }
        assertTrue(settings.clear())
        assertInitial()
    }

    private val day = 24 * 3_600_000L

    @Test
    fun `days without success count from the last success`() {
        assertNull("off", settings.daysWithoutSuccess(100 * day))
        settings.enable(now = 10 * day)
        assertEquals("never synced: since it was turned on", 6, settings.daysWithoutSuccess(17 * day - 1))
        assertEquals(7, settings.daysWithoutSuccess(17 * day))
        settings.lastSuccess = 15 * day
        assertEquals(2, settings.daysWithoutSuccess(17 * day))
        settings.disable()
        assertNull("off again", settings.daysWithoutSuccess(100 * day))
    }

    /** 上次成功是很久以前，但中間是使用者自己關閉的，不是同步壞了。 */
    @Test
    fun `days while sync was off do not count`() {
        settings.enable(now = 0)
        settings.lastSuccess = day
        settings.disable()
        settings.enable(now = 41 * day)
        assertEquals(0, settings.daysWithoutSuccess(41 * day))
        assertEquals(6, settings.daysWithoutSuccess(48 * day - 1))
        assertEquals(7, settings.daysWithoutSuccess(48 * day))
    }

    /** 使用者把手錶的時間往前調過。 */
    @Test
    fun `a time in the future counts as unknown`() {
        settings.enable(now = 10 * day)
        assertNull("turned on later than now", settings.daysWithoutSuccess(9 * day))
        settings.lastSuccess = 30 * day
        assertNull("succeeded later than now", settings.daysWithoutSuccess(20 * day))
    }
}
