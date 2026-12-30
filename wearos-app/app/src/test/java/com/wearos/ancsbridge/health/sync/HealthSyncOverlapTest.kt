package com.wearos.ancsbridge.health.sync

import android.app.Application
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.SyncState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 一則寫入還沒有結果時，使用者又做了別的事。同時最多只能有一則：Android 會直接拒絕第二則。
 * 每一項結束時由 [Sending] 檢查。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthSyncOverlapTest {

    @get:Rule
    internal val sending = Sending

    private val context = RuntimeEnvironment.getApplication()
    private val database = HealthDatabase(context)

    @After
    fun close() = database.close()

    private fun TestScope.wait(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    /** 第一則寫入要 5 秒才有結果，現在過了 1 秒。 */
    private fun TestScope.writing(): Pair<FakeWatch, FakeHealthLink> {
        SyncSettings(context).enable()
        val watch = FakeWatch(this, context, database)
        watch.sync.start()
        watch.store(3)
        val link = slowLink(watch)
        watch.sync.syncNow()
        wait(1_000)
        assertEquals(1, Sending.now)
        return watch to link
    }

    private fun TestScope.slowLink(watch: FakeWatch) = watch.connect().also {
        it.afterWrite = { writeThatCannotBeCancelled() }
        runCurrent()
    }

    /** 清除要等到寫入有結果才返回，之後也不再送出。 */
    private fun TestScope.clearAndCheck(watch: FakeWatch, vararg links: FakeHealthLink) {
        var inFlight = -1
        val clearing = backgroundScope.launch {
            watch.sync.clear { true }
            inFlight = Sending.now
        }
        wait(1_000)
        assertFalse("the write is not over yet", clearing.isCompleted)
        wait(10_000)
        assertTrue(clearing.isCompleted)
        assertEquals("messages in flight when it returned", 0, inFlight)
        wait(20 * MINUTE)
        assertEquals(1, links.sumOf { it.written.size })
        assertFalse(watch.settings.isEnabled)
        assertEquals(SyncStatus.Off, watch.status)
    }

    private fun TestScope.offOnOffOn(pause: Long) {
        val (watch, link) = writing()
        repeat(2) {
            watch.sync.disable()
            wait(pause)
            watch.sync.enable()
            wait(pause)
        }
        wait(30_000)
        assertEquals("the last request is still carried out", 3, watch.times(SyncState.CONFIRMED).size)
        assertEquals(2, link.hellos.size)
    }

    @Test
    fun `off, on, off, on at the same moment`() = runTest { offOnOffOn(pause = 0) }

    @Test
    fun `off, on, off, on with pauses`() = runTest { offOnOffOn(pause = 100) }

    @Test
    fun `off, on, off, clear`() = runTest {
        val (watch, link) = writing()
        watch.sync.disable()
        watch.sync.enable()
        watch.sync.disable()
        clearAndCheck(watch, link)
    }

    @Test
    fun `off, on, clear`() = runTest {
        val (watch, link) = writing()
        watch.sync.disable()
        watch.sync.enable()
        clearAndCheck(watch, link)
    }

    @Test
    fun `new link, sync now, clear`() = runTest {
        val (watch, link) = writing()
        val new = slowLink(watch)
        watch.sync.syncNow()
        clearAndCheck(watch, link, new)
    }

    @Test
    fun `new link, off, on`() = runTest {
        val (watch, link) = writing()
        val new = slowLink(watch)
        watch.sync.disable()
        watch.sync.enable()
        wait(90_000)
        assertEquals(1, link.written.size)
        assertEquals(1, new.hellos.size)
        assertEquals(3, watch.times(SyncState.CONFIRMED).size)
    }

    /** 新的同步要等舊的寫入有結果才開始，但使用者要馬上看到開關已經開啟。 */
    @Test
    fun `turning sync on shows at once although the old write is not over`() = runTest {
        val (watch, _) = writing()
        watch.sync.disable()
        assertEquals(SyncStatus.Off, watch.status)
        watch.sync.enable()
        assertEquals(SyncStatus.Waiting, watch.status)
        wait(3_999)
        assertEquals("the old write is not over yet", 1, Sending.now)
        assertEquals(SyncStatus.Waiting, watch.status)
        wait(30_000)
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
        assertEquals(3, watch.times(SyncState.CONFIRMED).size)
    }

    @Test
    fun `turning sync on again does not hide a running sync`() = runTest {
        val (watch, link) = writing()
        assertEquals(SyncStatus.Syncing(remaining = null), watch.status)
        repeat(3) {
            watch.sync.enable()
            assertEquals(SyncStatus.Syncing(remaining = null), watch.status)
            wait(100)
        }
        wait(5_000) // HELLO 已經有回覆，正在送心率
        watch.sync.enable()
        assertEquals(SyncStatus.Syncing(remaining = 3), watch.status)
        wait(30_000)
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
        assertEquals(1, link.hellos.size)
    }
}
