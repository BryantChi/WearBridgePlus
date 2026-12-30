package com.wearos.ancsbridge.health.sync

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.SyncState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/** 清除沒有完成：使用者要求刪除的心率還在手錶上，之後不能送出，App 重新啟動後也一樣。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthSyncNotClearedTest {

    @get:Rule
    internal val sending = Sending

    private val context = RuntimeEnvironment.getApplication()
    private val database = HealthDatabase(context)
    private val databaseFolder = context.getDatabasePath("health.db").parentFile!!
    private val settingsFolder = File(context.dataDir, "shared_prefs")
    private val prefs = context.getSharedPreferences("health_sync", 0)
    private val mark = setOf("not_cleared")

    /** 每一次的 [HealthSync.clear] 有什麼結果。 */
    private val results = mutableListOf<Any>()

    @After
    fun close() {
        databaseFolder.setWritable(true)
        settingsFolder.setWritable(true)
        database.close()
    }

    private fun TestScope.wait(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun TestScope.enabledWatch(context: Context = this@HealthSyncNotClearedTest.context): FakeWatch {
        SyncSettings(context).enable()
        return FakeWatch(this, context, database).also {
            it.sync.start()
            it.store(3)
            it.connect()
            runCurrent()
        }
    }

    private val FakeWatch.phone get() = link.value as FakeHealthLink

    /** 第一則寫入要 5 秒才有結果，清除要等它。 */
    private fun TestScope.writing(context: Context = this@HealthSyncNotClearedTest.context) = enabledWatch(context).also {
        it.phone.afterWrite = { writeThatCannotBeCancelled() }
        it.sync.syncNow()
        wait(1_000)
        assertEquals(1, Sending.now)
    }

    private fun TestScope.clear(watch: FakeWatch, deleteData: () -> Boolean = { database.clear() }): Job =
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                results += watch.sync.clear(deleteData)
            } catch (e: CancellationException) {
                results += "cancelled"
                throw e
            } catch (_: IOException) {
                results += "failed"
            }
        }

    /** 檔案裡的項目。不經過 SharedPreferences，它在同一個處理程序裡只看記憶體。 */
    private fun namesInFile(): Set<String> {
        val file = File(settingsFolder, "health_sync.xml")
        if (!file.exists()) return emptySet()
        return Regex("name=\"([^\"]+)\"").findAll(file.readText()).map { it.groupValues[1] }.toSet()
    }

    /** App 重新啟動：只剩下檔案裡的內容。換一個檔名，才不會拿到還在記憶體裡的設定。 */
    private fun restarted(): Context {
        val name = "health_sync_restarted"
        context.deleteSharedPreferences(name)
        File(settingsFolder, "health_sync.xml").takeIf { it.exists() }?.copyTo(File(settingsFolder, "$name.xml"))
        return object : ContextWrapper(context) {
            override fun getSharedPreferences(ignored: String, mode: Int): SharedPreferences = context.getSharedPreferences(name, mode)
        }
    }

    private fun assertOnlyMark(watch: FakeWatch) {
        assertEquals(SyncStatus.NotCleared, watch.status)
        assertFalse(watch.settings.isEnabled)
        assertNull(watch.settings.watchId)
        assertNull(watch.settings.lastSuccess)
        assertEquals(0, watch.settings.expiredCount)
    }

    /** 試過每一種會開始同步的方法，都沒有寫入。 */
    private fun TestScope.assertRefused(watch: FakeWatch) {
        assertOnlyMark(watch)
        assertFalse(watch.sync.enable())
        assertOnlyMark(watch)
        val before = watch.phone
        val writtenBefore = before.written.size
        repeat(2) { // 第二次是新的連線
            watch.sync.syncNow()
            watch.phone.reply(SyncNow())
            wait(MINUTE)
            watch.store(1, first = NOW - DAY / 2 + it * MINUTE)
            watch.sync.onNewData()
            wait(1_000)
            assertFalse(watch.sync.enable())
            watch.sync.disable()
            wait(20 * MINUTE)
            watch.sync.onNewData()
            wait(1_000)
            assertEquals(0, if (watch.phone === before) before.written.size - writtenBefore else watch.phone.written.size)
            assertOnlyMark(watch)
            if (it == 0) watch.connect()
            runCurrent()
        }
    }

    /** 再清除一次成功之後，與從來沒有開啟過相同，只會送出新的心率。 */
    private fun TestScope.assertUsableAfterClearing(watch: FakeWatch) {
        results.clear()
        clear(watch)
        wait(1_000)
        assertEquals(listOf<Any>(true), results)
        assertEquals(SyncStatus.Off, watch.status)
        assertNull(watch.settings.watchId)
        assertFalse(watch.settings.isNotCleared)
        assertTrue(watch.sync.enable())
        assertNotNull(watch.settings.watchId)
        val new = watch.store(2, first = NOW).map { it.time }
        val link = watch.connect()
        runCurrent()
        watch.sync.syncNow()
        wait(10_000)
        assertEquals(new, link.batches.flatMap { it.samples }.map { it.time })
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    /** 之後的每一個要求都相同：現在、重新啟動後，以及再清除一次成功後。 */
    private fun TestScope.assertNotCleared(watch: FakeWatch) {
        assertEquals("in memory", mark, prefs.all.keys)
        assertEquals("in the file", mark, namesInFile())
        assertRefused(watch)
        assertEquals(mark, prefs.all.keys)
        assertEquals("still in the file", mark, namesInFile())
        watch.link.value = null
        runCurrent()

        val restarted = FakeWatch(this, restarted(), database)
        assertEquals("known from the start", SyncStatus.NotCleared, restarted.status)
        restarted.sync.start()
        restarted.connect()
        runCurrent()
        assertRefused(restarted)
        assertUsableAfterClearing(restarted)
    }

    @Test
    fun `data that could not be deleted is never sent`() = runTest {
        val watch = enabledWatch()
        clear(watch) { false }
        wait(1_000)
        assertEquals(listOf<Any>(false), results)
        assertNotCleared(watch)
    }

    @Test
    fun `an error while deleting reaches the caller and the data is never sent`() = runTest {
        val watch = enabledWatch()
        clear(watch) { throw IOException() }
        wait(1_000)
        assertEquals(listOf<Any>("failed"), results)
        assertNotCleared(watch)
    }

    @Test
    fun `the same object works again after clearing succeeds`() = runTest {
        val watch = enabledWatch()
        val before = watch.settings.watchId
        clear(watch) { false }
        wait(1_000)
        assertUsableAfterClearing(watch)
        assertNotEquals(before, watch.settings.watchId)
    }

    /** 審查的 g：資料夾唯讀時刪不掉，恢復後再開啟，要刪的心率就送到 iPhone 了。 */
    @Test
    fun `heart rates in a real database that cannot be deleted are never sent`() = runTest {
        val watch = enabledWatch()
        // Robolectric 預設把日誌放在記憶體，資料夾唯讀時仍然刪得掉
        database.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
        assertTrue(databaseFolder.setWritable(false))
        clear(watch)
        wait(1_000)
        assertTrue(databaseFolder.setWritable(true))
        assertEquals(listOf<Any>(false), results)
        assertEquals("still there", 3, watch.times(SyncState.PENDING).size)
        assertNotCleared(watch)
    }

    @Test
    fun `clearing that was cancelled while it waited is not complete`() = runTest {
        val watch = writing()
        var isDeleted = false
        val clearing = clear(watch) { true.also { isDeleted = true } }
        wait(1_000)
        assertEquals("already in the file while it waits", mark, namesInFile())
        assertEquals(SyncStatus.Off, watch.status)
        clearing.cancel()
        wait(10_000)
        assertEquals(listOf<Any>("cancelled"), results)
        assertFalse(isDeleted)
        assertNotCleared(watch)
    }

    /** 畫面按下清除後馬上關閉，連背景執行緒都還沒輪到。 */
    @Test
    fun `clearing that was cancelled at once is not complete`() = runTest {
        val watch = enabledWatch()
        clear(watch).cancel()
        wait(1_000)
        assertEquals(listOf<Any>("cancelled"), results)
        val deadline = System.currentTimeMillis() + 5_000
        while (namesInFile() != mark && System.currentTimeMillis() < deadline) Thread.sleep(10) // 系統稍後才寫入檔案
        assertNotCleared(watch)
    }

    private fun TestScope.cancelledWhileDeleting(result: String = "cancelled", delete: () -> Boolean): FakeWatch {
        val watch = enabledWatch()
        var clearing: Job? = null
        clearing = clear(watch) {
            clearing!!.cancel()
            delete()
        }
        wait(1_000)
        assertEquals(listOf<Any>(result), results)
        return watch
    }

    @Test
    fun `cancelled while deleting, but the data is gone`() = runTest {
        val watch = cancelledWhileDeleting { database.clear() }
        assertEquals(SyncStatus.Off, watch.status)
        assertEquals(emptySet<String>(), prefs.all.keys)
        assertEquals(emptySet<String>(), namesInFile())
        assertTrue(watch.sync.enable())
        wait(10_000)
        assertEquals(0, watch.phone.batches.size)
    }

    @Test
    fun `cancelled while deleting, and the data is still there`() = runTest {
        assertNotCleared(cancelledWhileDeleting { false })
    }

    @Test
    fun `cancelled while deleting fails with an error`() = runTest {
        assertNotCleared(cancelledWhileDeleting("failed") { throw IOException() })
    }

    /** App 可能在刪除到一半時被系統結束，所以要先寫進檔案。 */
    @Test
    fun `the mark is in the file before anything is deleted`() = runTest {
        val watch = enabledWatch()
        watch.settings.lastSuccess = NOW
        watch.settings.addExpired(2)
        var inFile: Set<String>? = null
        clear(watch) {
            inFile = namesInFile()
            assertTrue("not on the main thread", watch.isOnIo)
            database.clear()
        }
        wait(1_000)
        assertEquals(mark, inFile)
        assertEquals(listOf<Any>(true), results)
        assertEquals(emptySet<String>(), prefs.all.keys)
        assertEquals("cleared in the file, too", emptySet<String>(), namesInFile())
    }

    /**
     * apply() 只改記憶體，commit() 才寫進檔案。系統的 apply() 也是稍後才寫入，但 Robolectric 幾乎馬上就寫好，
     * 分不出 App 在這之前被結束會不會遺失。
     */
    private class LatePreferences(private val prefs: SharedPreferences) : SharedPreferences by prefs {
        var file: Set<String> = emptySet()
            private set

        override fun edit(): SharedPreferences.Editor = Late(prefs.edit())

        private inner class Late(private val editor: SharedPreferences.Editor) : SharedPreferences.Editor by editor {
            override fun putString(key: String, value: String?) = also { editor.putString(key, value) }
            override fun putBoolean(key: String, value: Boolean) = also { editor.putBoolean(key, value) }
            override fun putLong(key: String, value: Long) = also { editor.putLong(key, value) }
            override fun remove(key: String) = also { editor.remove(key) }
            override fun clear() = also { editor.clear() }
            override fun commit() = editor.commit().also { file = prefs.all.keys.toSet() }
        }
    }

    private val late = LatePreferences(prefs)
    private val lateContext = object : ContextWrapper(context) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = late
    }

    @Test
    fun `the mark is written to the file before waiting for the old sync`() = runTest {
        val watch = writing(lateContext)
        clear(watch)
        assertEquals("not on the main thread", emptySet<String>(), late.file)
        wait(1_000)
        assertEquals("still waiting", emptyList<Any>(), results)
        assertEquals(mark, late.file)
        wait(10_000)
        assertEquals(listOf<Any>(true), results)
        assertEquals(emptySet<String>(), late.file)
    }

    @Test
    fun `without waiting the mark is written to the file before anything is deleted`() = runTest {
        val watch = enabledWatch(lateContext)
        var inFile: Set<String>? = null
        clear(watch) {
            inFile = late.file
            false
        }
        wait(1_000)
        assertEquals(mark, inFile)
        assertEquals(mark, late.file)
    }

    /** 舊的同步正要記下完成的時間，清除在等它，然後被取消。 */
    @Test
    fun `a sync that was not over yet cannot add settings to the mark`() = runTest {
        val watch = enabledWatch()
        var clearing: Job? = null
        watch.onClock = {
            if (watch.phone.batches.isNotEmpty() && clearing == null) clearing = clear(watch).also { it.cancel() }
        }
        watch.sync.syncNow()
        wait(10_000)
        assertNotNull(clearing)
        assertEquals(listOf<Any>("cancelled"), results)
        watch.onClock = {}
        assertEquals(mark, prefs.all.keys)
        assertRefused(watch)
    }

    /** 連記號都寫不進檔案，重新啟動後就不知道沒有清除完成，所以至少要告訴呼叫端。 */
    @Test
    fun `settings that cannot be written are not cleared`() = runTest {
        val watch = enabledWatch()
        prefs.edit().commit()
        assertTrue(settingsFolder.setWritable(false))
        clear(watch)
        wait(1_000)
        assertEquals(listOf<Any>(false), results)
        assertRefused(watch)
        assertTrue(settingsFolder.setWritable(true))
        assertUsableAfterClearing(watch)
    }

    @Test
    fun `settings that become read-only while deleting are not cleared`() = runTest {
        val watch = enabledWatch()
        clear(watch) { database.clear() && settingsFolder.setWritable(false) }
        wait(1_000)
        assertEquals(listOf<Any>(false), results)
        assertEquals("known after a restart", mark, namesInFile())
        assertRefused(watch)
        assertTrue(settingsFolder.setWritable(true))
        assertNotCleared(watch)
    }

    @Test
    fun `the status is off until clearing is over`() = runTest {
        val watch = writing()
        val seen = mutableListOf<SyncStatus>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { watch.sync.status.collect { seen += it } }
        clear(watch) { false }
        wait(1_000)
        assertFalse(watch.sync.enable())
        watch.sync.disable()
        watch.connect()
        wait(1_000)
        assertEquals(listOf(SyncStatus.Syncing(null), SyncStatus.Off), seen)
        wait(5_000)
        assertEquals(SyncStatus.NotCleared, seen.last())

        clear(watch)
        assertEquals("trying again", SyncStatus.Off, watch.status)
        wait(1_000)
        assertEquals(listOf(SyncStatus.Syncing(null), SyncStatus.Off, SyncStatus.NotCleared, SyncStatus.Off), seen)
    }

    /** 第二次要求時已經存在的資料，都由第一次刪除了。 */
    @Test
    fun `clearing succeeds, then the second one is cancelled`() = runTest {
        val watch = writing()
        clear(watch)
        val second = clear(watch)
        var isFirst = true
        watch.afterIoTask = {
            if (prefs.all.isEmpty() && isFirst) {
                isFirst = false
                second.cancel()
            }
        }
        wait(10_000)
        assertEquals(setOf<Any>(true, "cancelled"), results.toSet())
        assertEquals(SyncStatus.Off, watch.status)
        assertEquals(emptySet<String>(), prefs.all.keys)
        assertTrue(watch.sync.enable())
        watch.phone.afterWrite = { true }
        wait(10_000)
        assertEquals(0, watch.phone.batches.size)
    }

    /** 第一次刪除之後又存入新的心率，使用者才第二次要求清除。第一次的成功不能蓋掉它。 */
    @Test
    fun `clearing again after new data was stored is not covered by the first success`() = runTest {
        val watch = enabledWatch()
        var second: Job? = null
        clear(watch) {
            watch.afterIoTask = {
                if (second == null) {
                    watch.store(2, first = NOW - DAY / 2)
                    second = clear(watch).also { it.cancel() }
                }
            }
            database.clear()
        }
        wait(1_000)
        assertEquals(setOf<Any>(true, "cancelled"), results.toSet())
        val deadline = System.currentTimeMillis() + 5_000
        while (namesInFile() != mark && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertNotCleared(watch)
    }

    @Test
    fun `clearing is cancelled, then the second one succeeds`() = runTest {
        val watch = writing()
        val first = clear(watch)
        clear(watch)
        first.cancel()
        wait(1_000)
        assertEquals("the second one is not over", SyncStatus.Off, watch.status)
        assertFalse(watch.sync.enable())
        wait(10_000)
        assertEquals(listOf("cancelled", true), results)
        assertEquals(SyncStatus.Off, watch.status)
        assertEquals(emptySet<String>(), namesInFile())
        assertUsableAfterClearing(watch)
    }

    @Test
    fun `clearing fails, then the second one succeeds`() = runTest {
        val watch = writing()
        clear(watch) { false }
        clear(watch)
        wait(10_000)
        assertEquals(listOf<Any>(false, true), results)
        assertEquals(SyncStatus.Off, watch.status)
        assertEquals(emptySet<String>(), namesInFile())
        assertUsableAfterClearing(watch)
    }

    @Test
    fun `clearing succeeds, then the second one fails`() = runTest {
        val watch = writing()
        clear(watch)
        clear(watch) { false }
        wait(10_000)
        assertEquals(listOf<Any>(true, false), results)
        assertNotCleared(watch)
    }
}
