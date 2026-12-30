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
        settings.addExpired(2)
        settings.clear()
        assertInitial()

        settings.enable()
        assertNotEquals(id, settings.watchId)
    }

    /** 清除沒有完成時留下的記號，見 [HealthSync.clear]。 */
    @Test
    fun `while clearing is not complete nothing else can be stored`() {
        settings.enable()
        settings.lastSuccess = 1_234
        settings.addExpired(2)
        val other = SyncSettings(context)
        settings.startClearing()
        assertTrue(other.isNotCleared)
        assertFalse(other.isEnabled)
        assertNull(other.watchId)

        // 還沒結束的同步與背景服務，可能剛好在這時寫入
        other.lastSuccess = 5_678
        other.addExpired(3)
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
}
