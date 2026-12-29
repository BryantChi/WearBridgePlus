package com.wearos.ancsbridge

import android.Manifest
import android.app.job.JobScheduler
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.diagnostics.DiagnosticEntry
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.notification.ContentPrivacy
import com.wearos.ancsbridge.notification.HistoryItem
import com.wearos.ancsbridge.notification.NotificationSettings
import com.wearos.ancsbridge.update.UpdateJob
import com.wearos.ancsbridge.update.UpdateMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AncsApplicationTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication

    /** 沒有藍牙權限時，系統不允許服務成為 connectedDevice 前景服務，一啟動就會閃退。 */
    @Test
    fun `clearing all data without the Bluetooth permission does not start the service`() {
        app.clearAllData()
        assertNull(shadowOf(app).nextStartedService)
    }

    /** 還連著的話，服務會馬上把 iPhone 的位址存回去。 */
    @Test
    fun `clearing all data disconnects first`() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        app.clearAllData()
        assertEquals(AncsService.ACTION_DISCONNECT, shadowOf(app).nextStartedService?.action)
        assertEquals(ReconnectMode.AUTO_CONNECT, ReconnectMode.get(app))
    }

    @Test
    fun `clearing all data also resets automatic updates`() {
        app.setUpdateMode(UpdateMode.OFF)
        app.clearAllData()
        assertEquals(UpdateMode.NOTIFY, app.updater.mode.value)
        assertNotNull(app.getSystemService(JobScheduler::class.java).getPendingJob(UpdateJob.ID))
    }

    private fun recordMessage() = app.history.record(HistoryItem(1, "LINE", "小明", "驗證碼 482913", 0), enabled = true)

    /** 改成隱藏後，先前以完整內容記下的通知不能還留在「最近的通知」裡。 */
    @Test
    fun `hiding more content also removes what was already listed`() {
        app.changeNotificationSettings(NotificationSettings(keepHistory = true, privacy = ContentPrivacy.SHOW_ALL))
        recordMessage()
        app.changeNotificationSettings(NotificationSettings(keepHistory = true, privacy = ContentPrivacy.HIDE_CODES))
        assertEquals(emptyList<HistoryItem>(), app.history.items.value)
    }

    @Test
    fun `showing more content or changing something else keeps the list`() {
        app.changeNotificationSettings(NotificationSettings(keepHistory = true, privacy = ContentPrivacy.HIDE_CODES))
        recordMessage()
        app.changeNotificationSettings(
            NotificationSettings(keepHistory = true, privacy = ContentPrivacy.SHOW_ALL, followIPhoneSilence = true)
        )
        assertEquals(1, app.history.items.value.size)
    }

    @Test
    fun `turning the list off empties it`() {
        app.changeNotificationSettings(NotificationSettings(keepHistory = true))
        recordMessage()
        app.changeNotificationSettings(NotificationSettings(keepHistory = false))
        assertEquals(emptyList<HistoryItem>(), app.history.items.value)
    }

    private val savedLog get() = File(app.noBackupFilesDir, "connection_log")

    /** 寫入在背景執行緒進行，等它完成。 */
    private fun waitUntil(what: String, isTrue: () -> Boolean) {
        val giveUpAt = System.nanoTime() + 10_000_000_000
        while (!isTrue() && System.nanoTime() < giveUpAt) Thread.sleep(10)
        assertTrue(what, isTrue())
    }

    @Test
    fun `clearing all data also deletes the connection log`() {
        app.diagnostics.record(DiagnosticEvent.CONNECTED)
        waitUntil("saved") { savedLog.exists() }
        app.diagnostics.record(DiagnosticEvent.CONNECT_FAILED, 133) // 還在排隊
        app.clearAllData()
        waitUntil("deleted") { !savedLog.exists() }
        assertEquals(emptyList<DiagnosticEntry>(), app.diagnostics.state.value.log)
        Thread.sleep(2_500) // 排隊的那筆原本會在這時寫入
        assertFalse("an old entry came back", savedLog.exists())
    }

    /** 說明文件寫的是 100 筆。 */
    @Test
    fun `the app keeps the newest 100 entries`() {
        repeat(75) {
            app.diagnostics.record(DiagnosticEvent.CONNECTED)
            app.diagnostics.record(DiagnosticEvent.DISCONNECTED)
        }
        assertEquals(100, app.diagnostics.state.value.log.size)
    }

    /** 系統固定略過 noBackupFilesDir；規則檔也排除了它所在的整個 root，備份與裝置轉移都要有。 */
    @Test
    fun `the connection log is neither backed up nor transferred`() {
        assertTrue(savedLog.startsWith(app.dataDir))
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        listOf("cloud-backup", "device-transfer").forEach { section ->
            assertTrue(section, rules.substringAfter("<$section>").substringBefore("</$section>").contains("<exclude domain=\"root\" />"))
        }
    }
}
