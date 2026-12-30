package com.wearos.ancsbridge.health.sync

import android.app.Application
import android.os.Looper
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.HealthUnavailableException
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.SyncState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/** 什麼時候開始同步，什麼時候立即停止。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthSyncTriggerTest {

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

    /** 之前就已經開啟同步的手錶，App 剛啟動。 */
    private fun TestScope.enabledWatch(): FakeWatch {
        SyncSettings(context).enable()
        return FakeWatch(this, context, database).also {
            it.sync.start()
            runCurrent()
        }
    }

    private fun TestScope.connected(watch: FakeWatch) = watch.connect().also { runCurrent() }

    /** 第一批送出後，iPhone 沒有回覆，同步停在中間。 */
    private fun TestScope.halfway(watch: FakeWatch, link: FakeHealthLink): List<Long> {
        val times = watch.store(50).map { it.time }
        link.answer = { if (it is HeartRateBatch && it.sequence == 2) null else if (it is Hello) writable(it) else stored(it) }
        watch.sync.syncNow()
        wait(1_000)
        assertEquals(SyncStatus.Syncing(remaining = 11), watch.status)
        assertEquals(3, link.written.size)
        return times
    }

    @Test
    fun `while sync is off not a single byte is sent`() = runTest {
        val watch = FakeWatch(this, context, database)
        watch.sync.start()
        val link = connected(watch)
        watch.store(3)
        wait(61_000)
        watch.sync.onNewData()
        watch.sync.syncNow()
        link.reply(SyncNow())
        wait(20 * MINUTE)
        watch.sync.onNewData()
        watch.link.value = FakeHealthLink(this)
        wait(20 * MINUTE)
        assertEquals(0, link.written.size + (watch.link.value as FakeHealthLink).written.size)
        assertEquals(SyncStatus.Off, watch.status)
        assertNull(watch.settings.watchId)
        assertEquals(3, watch.times(SyncState.PENDING).size)
    }

    @Test
    fun `the first sync starts 60 seconds after the link appears`() = runTest {
        val watch = enabledWatch()
        assertEquals(SyncStatus.NotConnected, watch.status)
        watch.store(3)
        val link = connected(watch)
        assertEquals(SyncStatus.Waiting, watch.status)
        wait(30_000)
        watch.sync.onNewData()
        wait(29_999)
        assertEquals("missed notifications are read first", 0, link.written.size)
        wait(1)
        assertEquals(1, link.hellos.size)
        wait(5_000)
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    @Test
    fun `nothing is sent automatically when nothing is pending`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        wait(61_000)
        watch.sync.onNewData()
        wait(1_000)
        assertEquals(0, link.written.size)
        assertEquals(SyncStatus.Waiting, watch.status)
        assertNull("nothing was synced", watch.settings.lastSuccess)
    }

    @Test
    fun `asking for a sync always sends HELLO`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        watch.sync.syncNow()
        wait(1_000)
        assertEquals("the user learns that the iPhone answers", 0L, link.hellos.single().pending)
        assertEquals(0, link.batches.size)
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    @Test
    fun `new data starts a sync 15 minutes after the last one started`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        wait(61_000)
        watch.store(1)
        link.answer = { null } // 不論那次成功與否
        watch.sync.onNewData()
        runCurrent()
        val started = link.writtenAt.single()
        wait(60_000)
        assertEquals(SyncStatus.Stopped(StopReason.NO_RESPONSE), watch.status)
        val before = link.written.size

        wait(started + 15 * MINUTE - 1 - testScheduler.currentTime)
        watch.sync.onNewData()
        runCurrent()
        assertEquals(before, link.written.size)
        wait(1)
        watch.sync.onNewData()
        runCurrent()
        assertEquals(before + 1, link.written.size)
    }

    @Test
    fun `asking for a sync does not wait`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        repeat(2) {
            watch.store(1, first = NOW - DAY + it * MINUTE)
            watch.sync.syncNow()
            wait(1_000)
            assertEquals(it + 1, link.hellos.size)
        }
        link.reply(SyncNow())
        wait(1_000)
        assertEquals("asked on the iPhone", 3, link.hellos.size)
    }

    @Test
    fun `turning sync on starts at once`() = runTest {
        val watch = FakeWatch(this, context, database)
        watch.sync.start()
        val link = connected(watch)
        watch.store(3)
        assertEquals(SyncStatus.Off, watch.status)
        watch.sync.enable()
        wait(1_000)
        assertEquals(3, watch.times(SyncState.CONFIRMED).size)
        assertEquals(watch.settings.watchId, link.hellos.single().watchId)
    }

    @Test
    fun `accumulated data is requested first when the user asks`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        var requests = 0
        watch.refresh = {
            requests++
            delay(2_000)
            watch.store(3)
        }
        watch.sync.syncNow()
        wait(1_000)
        assertEquals(SyncStatus.Syncing(remaining = null), watch.status)
        assertEquals(0, link.written.size)
        wait(2_000)
        assertEquals(3L, link.hellos.single().pending)

        watch.store(1, first = NOW - DAY / 2)
        wait(60_000)
        assertEquals("sent automatically", 2, link.hellos.size)
        assertEquals("only when the user asks", 1, requests)
    }

    @Test
    fun `a sync goes on when accumulated data cannot be requested`() = runTest {
        val watch = enabledWatch()
        connected(watch)
        watch.store(3)
        watch.refresh = { throw HealthUnavailableException(null) }
        watch.sync.syncNow()
        wait(1_000)
        assertEquals(3, watch.times(SyncState.CONFIRMED).size)
    }

    @Test
    fun `only one sync runs at a time`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        halfway(watch, link)
        watch.sync.syncNow()
        watch.sync.enable()
        link.reply(SyncNow())
        wait(5_000)
        assertEquals(1, link.hellos.size)
        link.answer = { if (it is Hello) writable(it) else stored(it) }
        wait(10_000)
        assertEquals("and it is not repeated afterwards", 1, link.hellos.size)
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    @Test
    fun `without a link a request is not kept for later`() = runTest {
        val watch = enabledWatch()
        watch.store(3)
        watch.sync.syncNow()
        wait(1_000)
        assertEquals(SyncStatus.NotConnected, watch.status)
        val link = connected(watch)
        wait(59_000)
        assertEquals(0, link.written.size)
    }

    @Test
    fun `after a lost link the unconfirmed batch is sent again`() = runTest {
        val watch = enabledWatch()
        val first = connected(watch)
        val times = halfway(watch, first)
        first.end()
        watch.link.value = null
        runCurrent()
        assertEquals(SyncStatus.NotConnected, watch.status)
        assertEquals("what was confirmed stays confirmed", times.take(39), watch.times(SyncState.CONFIRMED))
        assertEquals(times.drop(39), watch.times(SyncState.PENDING))

        val second = connected(watch)
        wait(61_000)
        assertEquals(times.drop(39), second.batches.single().samples.map { it.time })
        assertNotEquals(first.hellos[0].session, second.hellos[0].session)
        assertEquals(times, watch.times(SyncState.CONFIRMED))
        assertEquals("the old link is not used again", 3, first.written.size)
    }

    @Test
    fun `a new link replaces the old one without null in between`() = runTest {
        val watch = enabledWatch()
        val old = connected(watch)
        val times = halfway(watch, old)
        val unanswered = old.batches.last()
        val new = connected(watch)
        assertEquals(SyncStatus.Waiting, watch.status)
        old.reply(stored(unanswered))
        wait(59_999)
        assertEquals("a late answer of the old link", times.drop(39), watch.times(SyncState.PENDING))
        assertEquals("60 seconds from the new link", 0, new.written.size)
        wait(1)
        assertEquals(1, new.hellos.size)
        wait(1_000)
        assertEquals(times, watch.times(SyncState.CONFIRMED))
        assertEquals(3, old.written.size)
    }

    /** 斷線的那一瞬間，App 可能還拿著已經作廢的通道：送不出去，也還不知道已經斷線。 */
    @Test
    fun `a link that is already dead loses nothing and is not tried again and again`() = runTest {
        val watch = enabledWatch()
        val times = watch.store(50).map { it.time }
        var attempts = 0
        val dead = connected(watch).apply {
            waitForTurn = { false }
            onSend = { attempts++ }
        }
        wait(10 * MINUTE)
        assertEquals("automatic", 1, attempts)
        assertEquals(SyncStatus.Stopped(StopReason.TEMPORARY), watch.status)
        watch.sync.syncNow()
        wait(4 * MINUTE)
        assertEquals("asked by the user", 2, attempts)
        assertEquals(SyncStatus.Stopped(StopReason.TEMPORARY), watch.status)
        assertEquals(times, watch.times(SyncState.PENDING))
        assertNull(watch.settings.lastSuccess)

        val new = connected(watch)
        wait(61_000)
        assertEquals("each one once", times, new.batches.flatMap { batch -> batch.samples.map { it.time } })
        assertEquals(times, watch.times(SyncState.CONFIRMED))
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
        assertEquals(0, dead.written.size)
    }

    @Test
    fun `another link within the 60 seconds starts them again`() = runTest {
        val watch = enabledWatch()
        watch.store(3)
        val old = connected(watch)
        wait(40_000)
        val new = connected(watch)
        wait(59_999)
        watch.sync.onNewData()
        runCurrent()
        assertEquals(0, old.written.size + new.written.size)
        wait(1)
        assertEquals(1, new.written.size)
    }

    @Test
    fun `the sync stops at once when the answers end`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        val times = halfway(watch, link)
        link.end()
        runCurrent()
        assertEquals("not after a timeout", SyncStatus.NotConnected, watch.status)
        assertEquals(times.drop(39), watch.times(SyncState.PENDING))
        watch.sync.syncNow()
        wait(20 * MINUTE)
        watch.sync.onNewData()
        wait(1_000)
        assertEquals("this link is not used again", 3, link.written.size)

        val next = connected(watch)
        wait(61_000)
        assertEquals(times, watch.times(SyncState.CONFIRMED))
        assertEquals(1, next.hellos.size)
    }

    @Test
    fun `turning sync off stops at once and keeps the data`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        val times = halfway(watch, link)
        watch.sync.disable()
        assertEquals(SyncStatus.Off, watch.status)
        link.reply(stored(link.batches.last()))
        wait(20 * MINUTE)
        watch.sync.onNewData()
        wait(1_000)
        assertEquals(3, link.written.size)
        assertEquals(times.drop(39), watch.times(SyncState.PENDING))
        assertEquals(SyncStatus.Off, watch.status)
        assertFalse(watch.settings.isEnabled)

        link.answer = { if (it is Hello) writable(it) else stored(it) }
        watch.sync.enable()
        wait(1_000)
        assertEquals("usable again on the same link", times, watch.times(SyncState.CONFIRMED))
    }

    /** 等待讓路時關閉，輪到時就不能再寫入。 */
    @Test
    fun `turning sync off cancels a message that waits for its turn`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        watch.store(3)
        link.waitForTurn = { delay(30_000); true }
        watch.sync.syncNow()
        wait(10_000)
        watch.sync.disable()
        wait(60_000)
        assertEquals(0, link.written.size)
    }

    @Test
    fun `clearing stops the sync and nothing is written back`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        halfway(watch, link)
        watch.sync.clear { true }
        assertFalse(watch.settings.isEnabled)
        assertNull(watch.settings.watchId)
        link.reply(stored(link.batches.last()))
        wait(20 * MINUTE)
        assertEquals(3, link.written.size)
        assertEquals(SyncStatus.Off, watch.status)
        assertEquals(emptyMap<String, Any>(), storedSettings())
    }

    private fun storedSettings() = context.getSharedPreferences("health_sync", 0).all

    /** 背景執行緒的工作做到一半時清除。UNDISPATCHED 讓清除當場開始，等同另一個執行緒同時在做。 */
    private fun TestScope.clearWhile(watch: FakeWatch): Job =
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { watch.sync.clear { true } }

    @Test
    fun `clearing at any step leaves no settings and sends nothing more`() = runTest {
        var step = 0
        var isReached = true
        while (isReached) {
            step++
            database.clear()
            val watch = enabledWatch()
            val link = connected(watch)
            watch.store(3)
            var tasks = 0
            var clearing: Job? = null
            var sent = 0
            watch.onIoTask = {
                if (++tasks == step) {
                    clearing = clearWhile(watch).also { it.invokeOnCompletion { sent = link.written.size } }
                }
            }
            watch.sync.syncNow()
            wait(MINUTE)
            isReached = clearing != null
            if (isReached) {
                assertTrue(clearing!!.isCompleted)
                assertEquals("step $step", emptyMap<String, Any>(), storedSettings())
                assertEquals("step $step", sent, link.written.size)
                assertEquals("step $step", SyncStatus.Off, watch.status)
            }
            watch.link.value = null
            runCurrent()
        }
        assertTrue("$step", step > 5)
    }

    @Test
    fun `the time of the last success is not written after clearing`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        watch.store(3)
        var clearing: Job? = null
        // 這時正要記下「全部完成」的時間
        watch.onClock = { if (link.batches.isNotEmpty() && clearing == null) clearing = clearWhile(watch) }
        watch.sync.syncNow()
        wait(MINUTE)
        assertTrue(clearing!!.isCompleted)
        assertEquals(emptyMap<String, Any>(), storedSettings())
        assertEquals(SyncStatus.Off, watch.status)
    }

    @Test
    fun `turning sync on again waits until the old write is over`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        watch.store(3)
        link.answer = { null }
        link.afterWrite = { writeThatCannotBeCancelled() }
        watch.sync.syncNow()
        wait(1_000)
        link.answer = { if (it is Hello) writable(it) else stored(it) }
        watch.sync.disable()
        watch.sync.enable()
        wait(3_999)
        assertEquals("only one message at a time", 1, link.written.size)
        wait(30_000)
        assertEquals(2, link.hellos.size)
        assertEquals(3, watch.times(SyncState.CONFIRMED).size)
    }

    @Test
    fun `clearing returns only after the current write is over`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        watch.store(3)
        link.afterWrite = { writeThatCannotBeCancelled() }
        watch.sync.syncNow()
        wait(1_000)
        val clearing = backgroundScope.launch { watch.sync.clear { true } }
        wait(3_999)
        assertFalse(clearing.isCompleted)
        wait(1)
        assertTrue(clearing.isCompleted)
        assertEquals(1, link.written.size)
    }

    /** 其他測試用虛擬時間，只有一個執行緒。這裡用真正的主執行緒，與 App 相同。 */
    @Test
    fun `it works with real threads`() {
        val executor = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val settings = SyncSettings(context)
        val link = FakeHealthLink(TestScope())
        val samples = List(100) { HeartRateSample(NOW + it * MINUTE, 60.0) }
        database.addBackgroundHeartRates(samples, "Asia/Taipei")
        val isMain = mutableListOf<Boolean>()
        link.onSend = { isMain += Looper.getMainLooper().isCurrentThread }
        link.answer = { message -> null.also { link.reply(if (message is Hello) writable(message) else stored(message)) } }
        val sync = HealthSync(
            MutableStateFlow(link), database, settings, WatchInfo("", "", ""), refresh = {}, record = {}, scope,
            executor.asCoroutineDispatcher(), newSession = { 7 }
        )
        try {
            sync.start()
            sync.enable()
            val deadline = System.currentTimeMillis() + 10_000
            while (sync.status.value !is SyncStatus.Completed && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(SyncStatus.Completed(rejected = 0), sync.status.value)
            assertEquals(samples, link.batches.flatMap { it.samples })
            assertEquals(0, database.pendingHeartRateCount())
            assertEquals(List(4) { true }, isMain)
        } finally {
            scope.cancel()
            executor.shutdown()
        }
    }
}
