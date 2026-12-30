package com.wearos.ancsbridge.health.sync

import android.app.Application
import android.os.Looper
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.SyncState
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.random.Random

/** 清除還沒完成時又開啟同步，以及隨機的操作順序。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthSyncClearTest {

    @get:Rule
    internal val sending = Sending

    private val context = RuntimeEnvironment.getApplication()
    private val database = HealthDatabase(context)
    private val prefs = context.getSharedPreferences("health_sync", 0)

    @After
    fun close() = database.close()

    private fun TestScope.wait(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun TestScope.enabledWatch(): FakeWatch {
        SyncSettings(context).enable()
        return FakeWatch(this, context, database).also {
            it.sync.start()
            runCurrent()
        }
    }

    private fun TestScope.connected(watch: FakeWatch) = watch.connect().also { runCurrent() }

    /** 當場開始清除，與使用者按下的那一刻相同。 */
    private fun TestScope.clear(watch: FakeWatch, deleteData: () -> Boolean = { true }): Job =
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { watch.sync.clear(deleteData) }

    private fun assertOff(watch: FakeWatch) {
        assertEquals(emptyMap<String, Any>(), prefs.all)
        assertFalse(watch.settings.isEnabled)
        assertNull(watch.settings.watchId)
        assertEquals(SyncStatus.Off, watch.status)
    }

    private fun TestScope.enableAfter(gap: Long, prepare: (FakeWatch, FakeHealthLink) -> Unit) {
        val watch = enabledWatch()
        val link = connected(watch)
        watch.store(3)
        val before = watch.settings.watchId
        prepare(watch, link)
        val clearing = clear(watch)
        wait(gap)
        assertFalse(clearing.isCompleted)
        assertFalse("the screen must know that it is still off", watch.sync.enable())
        assertEquals(SyncStatus.Off, watch.status)
        wait(10_000)
        assertTrue(clearing.isCompleted)
        assertOff(watch)
        wait(2 * MINUTE)
        assertOff(watch)

        assertTrue(watch.sync.enable())
        assertTrue(watch.settings.isEnabled)
        assertNotNull(watch.settings.watchId)
        assertNotEquals(before, watch.settings.watchId)
        wait(10_000)
        assertEquals("it works again", 3, watch.times(SyncState.CONFIRMED).size)
    }

    @Test
    fun `turning sync on at the moment of clearing is refused`() = runTest {
        enableAfter(gap = 0) { watch, _ -> watch.ioBusy = 200 }
    }

    @Test
    fun `turning sync on while the settings are being cleared is refused`() = runTest {
        enableAfter(gap = 100) { watch, _ -> watch.ioBusy = 200 }
    }

    @Test
    fun `turning sync on while clearing waits for a write is refused`() = runTest {
        enableAfter(gap = 500) { watch, link ->
            link.afterWrite = { writeThatCannotBeCancelled(2_000) }
            watch.sync.syncNow()
            wait(500)
            assertEquals(1, Sending.now)
        }
    }

    /** 沒有清除完成時不能開啟，再清除一次成功之後才可以。 */
    private fun TestScope.refusedUntilCleared(watch: FakeWatch) {
        assertFalse(watch.sync.enable())
        assertEquals(SyncStatus.NotCleared, watch.status)
        wait(10_000)
        assertEquals("nothing was sent", 3, watch.times(SyncState.PENDING).size)

        clear(watch) { database.clear() }
        wait(1_000)
        assertOff(watch)
        assertTrue(watch.sync.enable())
        watch.store(2)
        watch.sync.syncNow()
        wait(10_000)
        assertEquals(2, watch.times(SyncState.CONFIRMED).size)
    }

    @Test
    fun `after clearing was cancelled sync can only be turned on once clearing succeeds`() = runTest {
        val watch = enabledWatch()
        connected(watch)
        watch.store(3)
        watch.ioBusy = 200
        val clearing = clear(watch)
        wait(100)
        clearing.cancel()
        wait(1_000)
        refusedUntilCleared(watch)
    }

    @Test
    fun `after deleting the data failed sync can only be turned on once clearing succeeds`() = runTest {
        val watch = enabledWatch()
        connected(watch)
        watch.store(3)
        var error: Throwable? = null
        backgroundScope.launch {
            error = runCatching { watch.sync.clear { throw IOException() } }.exceptionOrNull()
        }
        wait(1_000)
        assertTrue("$error", error is IOException)
        refusedUntilCleared(watch)
    }

    /** 兩次清除重疊時，第一次做完，第二次還在等。這時開啟的話，會被第二次無聲關掉。 */
    @Test
    fun `sync stays off until every clearing is over`() = runTest {
        val watch = enabledWatch()
        connected(watch)
        watch.ioBusy = 200
        val first = clear(watch)
        val second = clear(watch)
        wait(300)
        assertTrue(first.isCompleted)
        assertFalse(second.isCompleted)
        assertFalse(watch.sync.enable())
        wait(300)
        assertTrue(second.isCompleted)
        assertTrue(watch.sync.enable())
    }

    /** 清除期間不論發生什麼事，刪除資料的前後都不能送出。 */
    @Test
    fun `nothing starts a sync while the data is being deleted`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        wait(MINUTE)
        watch.store(3)
        watch.ioBusy = 200
        var isOnIo = false
        val links = mutableListOf(link)
        fun everything() {
            watch.sync.enable()
            watch.sync.syncNow()
            links.last().reply(SyncNow())
            watch.store(1, first = NOW - DAY / 2)
            watch.sync.onNewData()
        }
        val clearing = clear(watch) {
            isOnIo = watch.isOnIo
            everything()
            database.clear()
        }
        everything()
        wait(100)
        everything()
        links += connected(watch)
        everything()
        wait(1_000)
        assertTrue(clearing.isCompleted)
        assertTrue("not on the main thread", isOnIo)
        assertEquals("deleted before it returned", emptyList<Long>(), watch.times(SyncState.PENDING))
        wait(20 * MINUTE)
        assertEquals(0, links.sumOf { it.written.size })
        assertOff(watch)
    }

    /** 設定只寫進一半的狀態。照開啟處理的話，每次連線滿 60 秒都會閃退。 */
    @Test
    fun `on without an identifier counts as off`() = runTest {
        prefs.edit().putBoolean("enabled", true).commit()
        val watch = FakeWatch(this, context, database)
        watch.sync.start()
        val link = connected(watch)
        watch.store(3)
        assertFalse(watch.settings.isEnabled)
        assertEquals(SyncStatus.Off, watch.status)
        wait(2 * MINUTE)
        watch.sync.onNewData()
        watch.sync.syncNow()
        wait(MINUTE)
        assertEquals(0, link.written.size)
        assertEquals(SyncStatus.Off, watch.status)

        assertTrue(watch.sync.enable())
        wait(10_000)
        assertEquals(watch.settings.watchId, link.hellos.single().watchId)
        assertEquals(3, watch.times(SyncState.CONFIRMED).size)
    }

    /** 例如別的地方直接清除了設定。 */
    @Test
    fun `an identifier that disappears during a sync does not crash`() = runTest {
        val watch = enabledWatch()
        val link = connected(watch)
        watch.store(3)
        watch.refresh = { prefs.edit().clear().commit() }
        watch.sync.syncNow()
        wait(10_000)
        assertEquals(0, link.written.size)
        assertEquals(3, watch.times(SyncState.PENDING).size)
    }

    /** 與 App 相同的執行緒。清除後立刻開啟。 */
    @Test
    fun `turning sync on right after clearing never crashes with real threads`() {
        val main = shadowOf(Looper.getMainLooper())
        fun until(what: String, condition: () -> Boolean) {
            val deadline = System.currentTimeMillis() + 5_000
            while (!condition()) {
                assertTrue(what, System.currentTimeMillis() < deadline)
                main.idle()
                Thread.sleep(1)
            }
        }
        val crashes = mutableListOf<Throwable>()
        var kept = 0
        repeat(30) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> crashes += e })
            val settings = SyncSettings(context)
            database.addBackgroundHeartRates(List(5) { HeartRateSample(NOW + it * MINUTE, 60.0) }, null)
            val link = FakeHealthLink(TestScope())
            link.answer = { null }
            val sync = HealthSync(
                MutableStateFlow(link), database, settings, WatchInfo("", "", ""), refresh = {}, record = {}, scope,
                Dispatchers.IO.limitedParallelism(1), newSession = { 7 }
            )
            sync.start()
            sync.enable()
            until("sending") { link.written.isNotEmpty() }
            val before = settings.watchId
            val clearing = scope.launch { sync.clear { true } }
            if (sync.enable()) kept++
            until("cleared") { clearing.isCompleted }
            repeat(20) {
                main.idle()
                Thread.sleep(1)
            }
            if (prefs.contains("enabled") || prefs.contains("watch_id")) kept++
            sync.enable()
            if (settings.watchId.let { it == null || it == before }) kept++
            scope.cancel()
            until("over") { Sending.now == 0 }
            prefs.edit().clear().commit()
        }
        assertEquals(emptyList<Throwable>(), crashes)
        assertEquals("kept something or was not refused", 0, kept)
    }

    /** 每 4 則有 1 則沒有回覆，每次寫入最多要 6 秒，而且無法取消。 */
    private fun unreliableLink(watch: FakeWatch, random: Random) = watch.connect().also { link ->
        link.answer = { if (random.nextInt(4) == 0) null else if (it is Hello) writable(it) else stored(it) }
        link.afterWrite = { writeThatCannotBeCancelled(random.nextLong(6_000)) }
    }

    /**
     * 清除完成後，直到再次開啟為止，不能有寫入，也不能有設定。
     * 不論清除有沒有完成，要求清除時已經存在的心率，之後都不能送出。
     */
    private inner class Rules(private val test: TestScope, private val watch: FakeWatch) {
        val links = mutableListOf<FakeHealthLink>()
        private val checked = mutableMapOf<FakeHealthLink, Int>()
        private val forbidden = mutableSetOf<Long>()
        private val mark = mapOf<String, Any>("not_cleared" to true)
        private var clearedAt: Int? = null
        private var requests = 0
        private var clearedRequest = 0 // 最後成功的是第幾次。之後又要求過或有一次失敗的話，設定裡可能有記號

        private fun written() = links.sumOf { it.written.size }

        private fun checkSamples() = links.forEach { link ->
            val new = link.written.drop(checked[link] ?: 0).map { (decodeSyncMessage(it) as DecodedSyncMessage.Message).message }
            checked[link] = link.written.size
            val sent = new.filterIsInstance<HeartRateBatch>().flatMap { it.samples }.map { it.time }
            assertEquals("the user wanted these deleted", emptyList<Long>(), sent.filter { it in forbidden })
        }

        fun check() {
            assertTrue("${Sending.most} messages at the same time", Sending.most <= 1)
            checkSamples()
            if (watch.status == SyncStatus.NotCleared) assertEquals("only the mark is left", mark, prefs.all)
            val expected = clearedAt ?: return
            assertEquals("sent after clearing", expected, written())
            assertEquals("in flight after clearing", 0, Sending.now)
            val isMarkAllowed = requests > clearedRequest && prefs.all.isNotEmpty()
            assertEquals("settings after clearing", if (isMarkAllowed) mark else emptyMap<String, Any>(), prefs.all)
        }

        fun enable() {
            val isRefused = watch.status == SyncStatus.NotCleared
            if (!watch.sync.enable()) return
            assertFalse("not cleared", isRefused)
            clearedAt = null
        }

        fun clear(delete: () -> Boolean): Job = test.backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            checkSamples()
            forbidden += watch.times(SyncState.PENDING)
            val request = ++requests
            val isCleared = try {
                watch.sync.clear(delete)
            } catch (_: IOException) {
                false
            }
            if (isCleared) {
                clearedAt = written()
                clearedRequest = request
            } else {
                assertEquals("not cleared", mark, prefs.all)
                clearedRequest = 0
            }
            check()
        }
    }

    /** 一半的清除會失敗，或在等待、刪除時被取消。 */
    private fun TestScope.randomClear(rules: Rules, random: Random): String {
        val kind = listOf("clear", "clear", "clear", "clearFails", "clearThrows", "clearCancelled").random(random)
        val clearing = rules.clear {
            when (kind) {
                "clearFails" -> false
                "clearThrows" -> throw IOException()
                else -> database.clear()
            }
        }
        if (kind == "clearCancelled") {
            val after = listOf(0L, 0, 100, 250, 3_000).random(random)
            backgroundScope.launch {
                delay(after)
                clearing.cancel()
            }
        }
        return kind
    }

    private fun randomOrder(seed: Int, log: MutableList<String>) = runTest {
        val random = Random(seed)
        val watch = enabledWatch()
        val rules = Rules(this, watch)
        rules.links += unreliableLink(watch, random)
        repeat(25) { step ->
            val action = listOf("enable", "enable", "disable", "clear", "clear", "sync", "sync", "link", "gone", "data").random(random)
            val pause = listOf(0L, 0, 10, 300, 5_000, 61_000).random(random)
            watch.ioBusy = listOf(0L, 0, 200).random(random)
            log += "$action+$pause"
            when (action) {
                "enable" -> rules.enable()
                "disable" -> watch.sync.disable()
                "clear" -> log += randomClear(rules, random)
                "sync" -> watch.sync.syncNow()
                "link" -> rules.links += unreliableLink(watch, random)
                "gone" -> {
                    rules.links.last().end()
                    watch.link.value = null
                }
                "data" -> {
                    watch.store(random.nextInt(1, 60), first = NOW - DAY + step * 60 * MINUTE)
                    watch.sync.onNewData()
                }
            }
            rules.check()
            wait(pause)
            rules.check()
        }
        wait(2 * MINUTE)
        rules.check()
    }

    @Test
    fun `no order of actions breaks the rules`() {
        for (seed in 1..150) {
            val log = mutableListOf<String>()
            prefs.edit().clear().commit()
            database.clear()
            try {
                randomOrder(seed, log)
            } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
                throw AssertionError("seed $seed: ${log.joinToString(" ")}", e)
            }
        }
    }
}
