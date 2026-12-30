package com.wearos.ancsbridge.health.sync

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.HealthUnavailableException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 背景工作已經有結果、主執行緒還沒接續時，使用者又做了別的事。已經取消的同步不能再改變狀態。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthSyncStatusTest {

    @get:Rule
    internal val sending = Sending

    private val context = RuntimeEnvironment.getApplication()
    private val database = HealthDatabase(context)
    private val file = context.getDatabasePath("health.db")

    @After
    fun close() = database.close()

    private fun TestScope.wait(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun TestScope.connectedWatch(): FakeWatch {
        SyncSettings(context).enable()
        return FakeWatch(this, context, database).also {
            it.sync.start()
            it.connect()
            runCurrent()
        }
    }

    /** 由更新的版本寫入，這一版打不開。 */
    private fun setVersion(version: Int) {
        database.close()
        SQLiteDatabase.openDatabase(file.path, null, 0).use { it.version = version }
    }

    /** 從現在起出現過的每一個狀態，包括馬上又被蓋掉的。 */
    private fun TestScope.statuses(watch: FakeWatch): List<SyncStatus> = mutableListOf<SyncStatus>().also { seen ->
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { watch.sync.status.collect { seen += it } }
    }

    /**
     * 資料庫打不開，同步正要因此停止時執行 [action]。
     *
     * @param isFirst 在背景工作結束的前一刻執行。連線的變化要排隊才會處理，這樣它才會排在同步的接續之前
     * @return 之後出現過的狀態
     */
    private fun TestScope.whileStopping(watch: FakeWatch, isFirst: Boolean = false, action: () -> Unit): List<SyncStatus> {
        watch.store(3)
        setVersion(99)
        var seen: List<SyncStatus>? = null
        val act = {
            if (seen == null) {
                assertEquals("not stopped yet", SyncStatus.Syncing(remaining = null), watch.status)
                action()
                seen = statuses(watch)
            }
        }
        if (isFirst) watch.onIoTask = act else watch.afterIoTask = act
        watch.sync.syncNow()
        wait(1_000)
        return seen!!
    }

    @Test
    fun `off stays off when the sync was just about to stop`() = runTest {
        val watch = connectedWatch()
        val seen = whileStopping(watch) { watch.sync.disable() }
        assertEquals(listOf(SyncStatus.Off), seen)
        wait(60 * MINUTE)
        assertEquals(listOf(SyncStatus.Off), seen)
        setVersion(2)
    }

    @Test
    fun `turned off and on again the old sync does not change the new status`() = runTest {
        val watch = connectedWatch()
        val seen = whileStopping(watch) {
            watch.sync.disable()
            setVersion(2)
            watch.sync.enable()
        }
        wait(10_000)
        assertEquals(listOf(SyncStatus.Waiting, SyncStatus.Syncing(null), SyncStatus.Syncing(3), SyncStatus.Completed(0)), seen)
    }

    /** 通道由 iPhone 那一端結束，手錶稍後才知道已經斷線。 */
    @Test
    fun `a link that ends shows not connected instead of the old reason`() = runTest {
        val watch = connectedWatch()
        val link = watch.link.value as FakeHealthLink
        val seen = whileStopping(watch, isFirst = true) { link.end() }
        wait(60 * MINUTE)
        assertEquals(listOf(SyncStatus.Syncing(null), SyncStatus.NotConnected), seen)
        setVersion(2)
    }

    @Test
    fun `without a link the old reason is never shown`() = runTest {
        val watch = connectedWatch()
        val seen = whileStopping(watch, isFirst = true) { watch.link.value = null }
        assertEquals(listOf(SyncStatus.Syncing(null), SyncStatus.NotConnected), seen)
        setVersion(2)
    }

    @Test
    fun `a new link shows its own status and never the old reason`() = runTest {
        val watch = connectedWatch()
        val seen = whileStopping(watch, isFirst = true) { watch.connect() }
        assertEquals(listOf(SyncStatus.Syncing(null), SyncStatus.Waiting), seen)
        setVersion(2)
    }

    @Test
    fun `without a cancellation the reason is shown`() = runTest {
        val watch = connectedWatch()
        val seen = whileStopping(watch) {}
        assertEquals(listOf(SyncStatus.Syncing(null), SyncStatus.Stopped(StopReason.DATABASE)), seen)
        setVersion(2)
    }

    /** 每一件背景工作結束後的空檔都試一次，涵蓋同步途中所有改變狀態的地方。 */
    private fun offAfterEveryTask(least: Int, start: TestScope.(FakeWatch) -> Unit) = runTest {
        var step = 0
        var isReached = true
        while (isReached) {
            step++
            database.clear()
            val watch = connectedWatch()
            var tasks = 0
            var seen: List<SyncStatus>? = null
            watch.afterIoTask = {
                if (++tasks == step) {
                    watch.sync.disable()
                    seen = statuses(watch)
                }
            }
            start(watch)
            wait(2 * MINUTE)
            isReached = seen != null
            if (isReached) assertEquals("step $step", listOf(SyncStatus.Off), seen)
            watch.link.value = null
            runCurrent()
        }
        assertTrue("$step", step > least)
    }

    @Test
    fun `off stays off after every step of a sync`() = offAfterEveryTask(least = 5) {
        it.store(3)
        it.sync.syncNow()
    }

    @Test
    fun `off stays off when an automatic sync finds nothing to send`() = offAfterEveryTask(least = 1) {}

    /** 這個例外會被略過並繼續同步，不能因此錯過取消。 */
    @Test
    fun `off stays off when the accumulated data was refused at the same moment`() = runTest {
        val watch = connectedWatch()
        watch.store(3)
        val seen = statuses(watch)
        watch.refresh = {
            watch.sync.disable()
            throw HealthUnavailableException(null)
        }
        watch.sync.syncNow()
        wait(MINUTE)
        assertEquals(listOf(SyncStatus.Waiting, SyncStatus.Syncing(null), SyncStatus.Off), seen)
    }
}
