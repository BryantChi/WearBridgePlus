package com.wearos.ancsbridge.health.sync

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.SyncState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/** 一次同步的流程。什麼時候開始見 [HealthSyncTriggerTest]。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HealthSyncTest {

    @get:Rule
    internal val sending = Sending

    private val context = RuntimeEnvironment.getApplication()
    private val database = HealthDatabase(context)
    private val file = context.getDatabasePath("health.db")

    @After
    fun close() {
        file.parentFile!!.setWritable(true)
        database.close()
    }

    private fun TestScope.watch(maxSequence: Int = 0xFFFF) =
        FakeWatch(this, context, database, maxSequence).also { it.sync.start() }

    /** 連線後的自動觸發已經過了，只有 [HealthSync.enable] 會開始同步。 */
    private fun TestScope.connected(watch: FakeWatch, maxMessageBytes: Int = 509): FakeHealthLink {
        watch.settings.disable()
        return watch.connect(maxMessageBytes).also { wait(MINUTE) }
    }

    private fun TestScope.wait(millis: Long) {
        advanceTimeBy(millis)
        runCurrent()
    }

    private fun stopped(reason: StopReason) = SyncStatus.Stopped(reason)

    @Test
    fun `every sample arrives bit by bit and is marked`() = runTest {
        val watch = watch()
        val link = connected(watch)
        val samples = watch.store(60, "Asia/Taipei") + watch.store(40, "Asia/Tokyo", first = NOW - DAY / 2)
        val received = mutableListOf<HeartRateBatch>()
        var lost = 0
        link.answer = { message ->
            when {
                message !is HeartRateBatch -> writable(message)
                message.sequence == 2 && lost++ == 0 -> null
                else -> {
                    received += message
                    if (message.sequence == 3) Commit(3, message.session, SyncResult.PARTIAL, listOf(5)) else stored(message)
                }
            }
        }
        watch.sync.enable()
        wait(30_000)

        assertEquals(listOf(39, 21, 39, 1), received.map { it.samples.size })
        assertEquals(listOf(1, 2, 3, 4), received.map { it.sequence })
        assertEquals(listOf("Asia/Taipei", "Asia/Taipei", "Asia/Tokyo", "Asia/Tokyo"), received.map { it.zone })
        assertEquals("shown on the iPhone", listOf(61L, 40, 1, 0), received.map { it.remaining })
        assertEquals(
            samples.map { it.time to it.bpm.toRawBits() }, received.flatMap { it.samples }.map { it.time to it.bpm.toRawBits() }
        )
        assertEquals(emptyList<Long>(), watch.times(SyncState.PENDING))
        assertEquals(listOf(samples[65].time), watch.times(SyncState.REJECTED))
        assertEquals(samples.map { it.time } - samples[65].time, watch.times(SyncState.CONFIRMED))
        assertEquals(SyncStatus.Completed(rejected = 1), watch.status)
        assertTrue(watch.settings.lastSuccess!! >= NOW)

        val hello = link.hellos.single()
        assertEquals(watch.settings.watchId, hello.watchId)
        assertEquals(100L, hello.pending)
        assertEquals(listOf("Xiaomi", "Watch 5", "1.0.13"), listOf(hello.manufacturer, hello.model, hello.appVersion))
        assertEquals(listOf(1, 1, Hello.KIND_HEART_RATE), listOf(hello.minVersion, hello.maxVersion, hello.kinds))
    }

    @Test
    fun `without a confirmation the same bytes are sent 4 times and nothing is marked`() = runTest {
        val watch = watch()
        val link = connected(watch)
        val samples = watch.store(3)
        link.answer = { if (it is Hello) writable(it) else null }
        // 每次寫入要 3 秒才有結果。10 秒由寫入成功開始算
        link.afterWrite = { delay(3_000); true }
        watch.sync.enable()
        wait(200_000)

        val copies = link.written.drop(1)
        assertEquals(4, copies.size)
        copies.forEach { assertArrayEquals(copies[0], it) }
        assertEquals(listOf(13_000L, 13_000, 13_000), link.writtenAt.drop(1).zipWithNext { a, b -> b - a })
        assertEquals(samples.map { it.time }, watch.times(SyncState.PENDING))
        assertEquals(stopped(StopReason.NO_RESPONSE), watch.status)
        assertNull(watch.settings.lastSuccess)
    }

    @Test
    fun `without an answer HELLO is sent 4 times with only the time renewed`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(3)
        link.answer = { null }
        watch.sync.enable()
        runCurrent()
        watch.store(2, first = NOW - DAY / 2) // 待傳筆數改變了，重送的內容也不能變
        wait(100_000)

        val hellos = link.hellos
        assertEquals(4, hellos.size)
        assertEquals(link.writtenAt.map { NOW + it }, hellos.map { it.watchTime })
        assertEquals(listOf(10_000L, 10_000, 10_000), link.writtenAt.zipWithNext { a, b -> b - a })
        assertEquals("everything else is the same", 1, hellos.map { it.copy(watchTime = 0) }.toSet().size)
        assertEquals(stopped(StopReason.NO_RESPONSE), watch.status)
        assertEquals(5, watch.times(SyncState.PENDING).size)
    }

    /** 重送的 [HealthLink.send] 為了讓路可能等到 60 秒，前一次的回覆在這段時間到了就要採用。 */
    private fun lateAnswer(isLate: (SyncMessage) -> Boolean, resend: suspend (FakeHealthLink) -> Boolean) = runTest {
        val watch = watch()
        val link = connected(watch)
        val samples = watch.store(3)
        var held: SyncMessage? = null
        link.answer = { message ->
            val reply = if (message is Hello) writable(message) else stored(message)
            if (isLate(message)) null.also { held = reply } else reply
        }
        link.waitForTurn = {
            val reply = held
            if (reply == null) true else {
                delay(20_000)
                held = null
                link.reply(reply)
                resend(link)
            }
        }
        watch.sync.enable()
        wait(35_000)

        assertEquals("the resend was never written", 2, link.written.size)
        assertEquals(samples.map { it.time }, watch.times(SyncState.CONFIRMED))
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    @Test
    fun `a late HELLO_OK counts although the resend fails`() = lateAnswer({ it is Hello }) { false }

    @Test
    fun `a late COMMIT counts although the resend fails`() = lateAnswer({ it is HeartRateBatch }) { false }

    @Test
    fun `a late HELLO_OK counts while the resend still waits`() = lateAnswer({ it is Hello }) { awaitCancellation() }

    @Test
    fun `a late COMMIT counts while the resend still waits`() = lateAnswer({ it is HeartRateBatch }) { awaitCancellation() }

    @Test
    fun `answers may arrive before the write is reported`() = runTest {
        val watch = watch()
        val link = connected(watch)
        val samples = watch.store(50)
        link.replyDelay = 0
        link.afterWrite = { delay(5_000); true }
        watch.sync.enable()
        wait(60_000)
        assertEquals("nothing is sent twice", 3, link.written.size)
        assertEquals(samples.map { it.time }, watch.times(SyncState.CONFIRMED))
    }

    @Test
    fun `waiting for notifications is not a missing answer`() = runTest {
        val watch = watch()
        val link = connected(watch)
        val samples = watch.store(3)
        link.waitForTurn = { delay(55_000); true }
        watch.sync.enable()
        wait(120_000)
        assertEquals("nothing is sent twice", 2, link.written.size)
        assertEquals(samples.map { it.time }, watch.times(SyncState.CONFIRMED))
    }

    @Test
    fun `a failed write ends the sync without another attempt`() = runTest {
        for (failing in listOf(1, 2)) {
            val watch = watch()
            val link = connected(watch)
            var writes = 0
            var attempts = 0
            link.onSend = { attempts++ }
            link.waitForTurn = { ++writes < failing }
            val pending = watch.store(3).map { it.time }
            watch.sync.enable()
            wait(50_000)
            assertEquals(failing, attempts)
            assertEquals(stopped(StopReason.TEMPORARY), watch.status)
            assertEquals(pending, watch.times(SyncState.PENDING))
            watch.link.value = null
            runCurrent()
        }
    }

    /** @param wrong 由正確的回覆做出不能採用的回覆 */
    private fun ignored(isTarget: (SyncMessage) -> Boolean, wrong: (SyncMessage) -> List<ByteArray>) = runTest {
        val watch = watch()
        val link = connected(watch)
        val samples = watch.store(3)
        link.answer = { message ->
            if (isTarget(message)) null.also { wrong(message).forEach(link::reply) } else writable(message)
        }
        watch.sync.enable()
        wait(5_000)
        assertTrue("still waiting", watch.status is SyncStatus.Syncing)
        wait(100_000)
        assertEquals(4, link.messages.count(isTarget))
        assertEquals("a wrong message is not answered", 0, link.messages.count { it !is Hello && it !is HeartRateBatch })
        assertEquals(stopped(StopReason.NO_RESPONSE), watch.status)
        assertEquals(samples.map { it.time }, watch.times(SyncState.PENDING))
    }

    @Test
    fun `a COMMIT of another session or batch marks nothing`() = ignored({ it is HeartRateBatch }) {
        listOf(
            Commit(it.sequence, it.session - 1, SyncResult.OK), Commit(it.sequence + 1, it.session, SyncResult.OK),
            Commit(it.sequence - 1, it.session, SyncResult.OK)
        ).map(SyncMessage::encode)
    }

    @Test
    fun `a HELLO_OK of another session is not used`() =
        ignored({ it is Hello }) { listOf(writable(it).copy(session = it.session - 1).encode()) }

    @Test
    fun `a malformed or unknown message is treated as no answer`() {
        ignored({ it is HeartRateBatch }) {
            val commit = stored(it).encode()
            // 太短、多一個 byte、結果碼 0 卻有拒收清單、不認得的類型、版本不同
            listOf(
                ByteArray(3), commit + 0, commit.copyOf(9) + 1 + 0, commit.copyOf().also { b -> b[1] = 0x7F },
                commit.copyOf().also { b -> b[0] = 9 }
            )
        }
    }

    @Test
    fun `a malformed HELLO_OK is treated as no answer`() =
        ignored({ it is Hello }) { listOf(writable(it).encode().copyOf(13), writable(it).encode() + 0) }

    @Test
    fun `a COMMIT that rejects a sample outside the batch marks nothing`() =
        ignored({ it is HeartRateBatch }) { listOf(Commit(it.sequence, it.session, SyncResult.PARTIAL, listOf(0, 3)).encode()) }

    @Test
    fun `a sample rejected twice is one rejected sample`() = runTest {
        val watch = watch()
        val link = connected(watch)
        val times = watch.store(4).map { it.time }
        link.answer = {
            if (it is Hello) writable(it) else Commit(it.sequence, it.session, SyncResult.PARTIAL, listOf(3, 1, 3))
        }
        watch.sync.enable()
        wait(5_000)
        assertEquals(listOf(times[1], times[3]), watch.times(SyncState.REJECTED))
        assertEquals(listOf(times[0], times[2]), watch.times(SyncState.CONFIRMED))
        assertEquals(SyncStatus.Completed(rejected = 2), watch.status)
    }

    private fun TestScope.stopsWith(reason: StopReason, batches: Int, answer: (SyncMessage) -> SyncMessage?) {
        val watch = watch()
        val link = connected(watch)
        val times = watch.store(3).map { it.time }
        link.answer = answer
        watch.sync.enable()
        wait(5_000)
        assertEquals(stopped(reason), watch.status)
        assertEquals(times, watch.times(SyncState.PENDING))
        assertNull(watch.settings.lastSuccess)
        assertEquals("batches", batches, link.batches.size)
        wait(50_000)
        assertEquals("nothing more is sent", 1 + batches, link.written.size)
        watch.link.value = null
        runCurrent()
    }

    @Test
    fun `every result of HELLO_OK stops with its own reason`() = runTest {
        mapOf(
            SyncResult.WATCH_NOT_APPROVED to StopReason.WATCH_NOT_APPROVED,
            SyncResult.HEALTH_UNAVAILABLE to StopReason.HEALTH_UNAVAILABLE,
            SyncResult.CLOCK_SKEW to StopReason.CLOCK_SKEW,
            SyncResult.BAD_MESSAGE to StopReason.BAD_MESSAGE,
            SyncResult.SESSION_UNKNOWN to StopReason.TEMPORARY,
            SyncResult.TEMPORARY to StopReason.TEMPORARY
        ).forEach { (result, reason) ->
            stopsWith(reason, batches = 0) { HelloOk(it.session, result, 0, 1, 1, emptyList()) }
        }
    }

    @Test
    fun `every other result of COMMIT stops with its own reason`() = runTest {
        mapOf(
            SyncResult.VERSION_UNSUPPORTED to StopReason.BAD_MESSAGE,
            SyncResult.WATCH_NOT_APPROVED to StopReason.WATCH_NOT_APPROVED,
            SyncResult.HEALTH_UNAVAILABLE to StopReason.HEALTH_UNAVAILABLE,
            SyncResult.PERMISSION_NOT_ASKED to StopReason.PERMISSION_NOT_ASKED,
            SyncResult.PERMISSION_DENIED to StopReason.PERMISSION_DENIED,
            SyncResult.CLOCK_SKEW to StopReason.CLOCK_SKEW,
            SyncResult.BAD_MESSAGE to StopReason.BAD_MESSAGE,
            SyncResult.TEMPORARY to StopReason.TEMPORARY
        ).forEach { (result, reason) ->
            stopsWith(reason, batches = 1) { if (it is Hello) writable(it) else Commit(it.sequence, it.session, result) }
        }
    }

    @Test
    fun `a version mismatch says which app is too old`() = runTest {
        fun mismatch(min: Int, max: Int): (SyncMessage) -> SyncMessage =
            { HelloOk(it.session, SyncResult.VERSION_UNSUPPORTED, 0, min, max, emptyList()) }
        stopsWith(StopReason.UPDATE_IPHONE_APP, batches = 0, mismatch(0, 0))
        stopsWith(StopReason.UPDATE_WATCH_APP, batches = 0, mismatch(2, 3))
        stopsWith(StopReason.BAD_MESSAGE, batches = 0, mismatch(1, 1))
    }

    @Test
    fun `an agreed version the watch does not know is not used`() = runTest {
        stopsWith(StopReason.UPDATE_WATCH_APP, batches = 0) { writable(it).copy(version = 2, minVersion = 2, maxVersion = 2) }
        stopsWith(StopReason.BAD_MESSAGE, batches = 0) { writable(it).copy(version = 2, maxVersion = 2) }
    }

    @Test
    fun `without the permission for heart rate nothing is sent`() = runTest {
        stopsWith(StopReason.PERMISSION_DENIED, batches = 0) {
            writable(it).copy(permissions = listOf(SyncPermission.DENIED, SyncPermission.WRITABLE))
        }
        stopsWith(StopReason.PERMISSION_NOT_ASKED, batches = 0) { writable(it).copy(permissions = listOf(SyncPermission.NOT_ASKED)) }
    }

    @Test
    fun `an unknown permission counts as not asked`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(3)
        link.answer = { hello -> null.also { link.reply(writable(hello).encode().also { it[13] = 9 }) } }
        watch.sync.enable()
        wait(5_000)
        assertEquals(stopped(StopReason.PERMISSION_NOT_ASKED), watch.status)
        assertEquals(1, link.written.size)
    }

    /** 重送過 HELLO 時，iPhone 兩則都會回覆。 */
    @Test
    fun `a second HELLO_OK is ignored while a batch waits for its answer`() = runTest {
        val watch = watch()
        val link = connected(watch)
        val samples = watch.store(3)
        link.answer = { message ->
            if (message is Hello) writable(message) else {
                link.reply(writable(message).copy(permissions = listOf(SyncPermission.DENIED)))
                link.reply(writable(message))
                stored(message)
            }
        }
        link.replyDelay = 2_000
        watch.sync.enable()
        wait(20_000)
        assertEquals(2, link.written.size)
        assertEquals(samples.map { it.time }, watch.times(SyncState.CONFIRMED))
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    @Test
    fun `an iPhone App that restarted gets a new HELLO`() = runTest {
        val watch = watch()
        val link = connected(watch)
        val samples = watch.store(50)
        var forgotten = 0
        link.answer = { message ->
            when {
                message is Hello -> writable(message)
                message.sequence == 2 && forgotten++ == 0 -> Commit(2, message.session, SyncResult.SESSION_UNKNOWN)
                else -> stored(message)
            }
        }
        watch.sync.enable()
        wait(5_000)
        assertEquals(listOf(50L, 11L), link.hellos.map { it.pending })
        assertNotEquals(link.hellos[0].session, link.hellos[1].session)
        assertEquals(listOf(1, 2, 1), link.batches.map { it.sequence })
        assertEquals(link.hellos[1].session, link.batches[2].session)
        assertEquals(samples.map { it.time }, watch.times(SyncState.CONFIRMED))
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    @Test
    fun `an iPhone App that keeps forgetting is asked only twice`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(3)
        link.answer = { if (it is Hello) writable(it) else Commit(it.sequence, it.session, SyncResult.SESSION_UNKNOWN) }
        watch.sync.enable()
        wait(100_000)
        assertEquals(2, link.hellos.size)
        assertEquals(2, link.batches.size)
        assertEquals(stopped(StopReason.TEMPORARY), watch.status)
        assertEquals(3, watch.times(SyncState.PENDING).size)
    }

    @Test
    fun `after the last sequence number a new session starts`() = runTest {
        val watch = watch(maxSequence = 2)
        val link = connected(watch)
        val samples = watch.store(39 * 5)
        watch.sync.enable()
        wait(5_000)
        assertEquals(listOf(1, 2, 1, 2, 1), link.batches.map { it.sequence })
        assertEquals(3, link.hellos.map { it.session }.toSet().size)
        assertEquals(samples.map { it.time }, watch.times(SyncState.CONFIRMED))
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    private fun TestScope.batchSizes(zone: String?, maxMessageBytes: Int, count: Int = 60): List<Int> {
        val watch = watch()
        database.clear()
        val link = connected(watch, maxMessageBytes)
        watch.store(count, zone)
        watch.sync.enable()
        wait(30_000)
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
        watch.link.value = null
        runCurrent()
        return link.batches.map { it.samples.size }
    }

    /** 開頭 8 ＋ 筆數 1 ＋ 剩餘 4 ＋ 基準時間 8 ＋ 時區長度 1 ＝ 22，每筆 12。 */
    @Test
    fun `a batch holds as many samples as fit`() = runTest {
        assertEquals(listOf(39, 21), batchSizes("Asia/Taipei", 509))
        assertEquals("the time zone is unknown", listOf(40, 20), batchSizes(null, 509))
        assertEquals("a long time zone", listOf(35, 25), batchSizes("a".repeat(64), 509))
        assertEquals("too long, sent as unknown", listOf(40, 20), batchSizes("a".repeat(65), 509))
        assertEquals("characters are not bytes", listOf(35, 25), batchSizes("時".repeat(21), 509))
        assertEquals("the smallest limit", listOf(4, 4, 2), batchSizes("a".repeat(64), 139, count = 10))
        assertEquals("one byte short of 41", listOf(40, 20), batchSizes(null, 22 + 41 * 12 - 1))
        assertEquals("exactly 41", listOf(41, 19), batchSizes(null, 22 + 41 * 12))
    }

    /** 筆數只有 1 byte。藍牙目前不會給這麼大的上限。 */
    @Test
    fun `a batch never holds more than 255 samples`() = runTest {
        assertEquals(listOf(255, 45), batchSizes(null, 10_000, count = 300))
    }

    @Test
    fun `samples more than 2 to the 32 milliseconds apart go into separate batches`() = runTest {
        val watch = watch()
        val link = connected(watch)
        val first = NOW - 80 * DAY
        val limit = 0xFFFF_FFFFL
        val times = listOf(first, first + limit, first + limit + MINUTE)
        database.addBackgroundHeartRates(times.map { HeartRateSample(it, 60.0) }, null, SyncSettings.KEEP_PENDING_MS)
        watch.sync.enable()
        wait(5_000)
        assertEquals(listOf(times.take(2), times.drop(2)), link.batches.map { batch -> batch.samples.map { it.time } })
        assertEquals(times, watch.times(SyncState.CONFIRMED))
    }

    @Test
    fun `a limit below 139 bytes sends nothing`() = runTest {
        val watch = watch()
        val link = connected(watch, maxMessageBytes = 138)
        watch.store(3)
        watch.sync.enable()
        wait(100_000)
        assertEquals(0, link.written.size)
        assertEquals(stopped(StopReason.LIMIT_TOO_SMALL), watch.status)
        assertEquals(3, watch.times(SyncState.PENDING).size)
    }

    /** 資料夾唯讀，就標記不了。繼續取下一批的話會拿到同一批，一直重送。 */
    @Test
    fun `a batch that cannot be marked ends the sync`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(50)
        database.writableDatabase.rawQuery("PRAGMA journal_mode = DELETE", null).use { it.moveToFirst() }
        link.answer = { message ->
            if (message is Hello) writable(message) else {
                file.parentFile!!.setWritable(false)
                stored(message)
            }
        }
        watch.sync.enable()
        wait(100_000)
        assertEquals(1, link.batches.size)
        assertEquals(stopped(StopReason.DATABASE), watch.status)
        assertEquals(50, watch.times(SyncState.PENDING).size)
        assertNull(watch.settings.lastSuccess)
    }

    private fun setVersion(version: Int) {
        database.close()
        SQLiteDatabase.openDatabase(file.path, null, 0).use { it.version = version }
    }

    @Test
    fun `an unreadable database is not a completed sync`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(3)
        setVersion(99) // 由更新的版本寫入，這一版打不開
        watch.sync.enable()
        wait(5_000)
        assertEquals(0, link.written.size)
        assertEquals(stopped(StopReason.DATABASE), watch.status)
        assertNull(watch.settings.lastSuccess)
        setVersion(2)
    }

    @Test
    fun `a database that becomes unreadable half way is not a completed sync`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(3)
        link.answer = { message -> writable(message).also { setVersion(99) } }
        watch.sync.enable()
        wait(5_000)
        assertEquals(0, link.batches.size)
        assertEquals(stopped(StopReason.DATABASE), watch.status)
        assertNull(watch.settings.lastSuccess)
        setVersion(2)
    }

    @Test
    fun `samples stored during a sync are sent even when they are older`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(3)
        val earlier = NOW - 2 * DAY
        link.answer = { message ->
            if (message is Hello) writable(message) else {
                if (message.sequence == 1) watch.store(1, first = earlier)
                stored(message)
            }
        }
        watch.sync.enable()
        wait(5_000)
        assertEquals(listOf(earlier), link.batches.last().samples.map { it.time })
        assertEquals(4, watch.times(SyncState.CONFIRMED).size)
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
    }

    /** 通知也在主執行緒處理，資料庫不能擋住它。把表換成會回報「誰在讀寫」的檢視表，確認每一次都不在主執行緒。 */
    @Test
    fun `only sending happens on the main thread`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(50)
        val reads = mutableListOf<Boolean>()
        val writes = mutableListOf<Boolean>()
        val clocks = mutableListOf<Boolean>()
        val sends = mutableListOf<Boolean>()
        database.writableDatabase.apply {
            setCustomScalarFunction("reading") { reads += watch.isOnIo; "1" }
            setCustomScalarFunction("writing") { writes += watch.isOnIo; "1" }
            execSQL("ALTER TABLE background_heart_rate RENAME TO real")
            execSQL("CREATE VIEW background_heart_rate AS SELECT * FROM real WHERE reading(minute) = '1'")
            execSQL(
                """CREATE TRIGGER t INSTEAD OF UPDATE ON background_heart_rate BEGIN
                   UPDATE real SET sync = NEW.sync WHERE minute = OLD.minute AND writing('') = '1'; END"""
            )
        }
        watch.onClock = { clocks += watch.isOnIo }
        link.onSend = { sends += watch.isOnIo }
        watch.sync.enable()
        wait(5_000)
        assertEquals(SyncStatus.Completed(rejected = 0), watch.status)
        assertTrue(reads.size >= 50 && writes.size == 50 && clocks.isNotEmpty())
        assertEquals(setOf(true), (reads + writes + clocks).toSet())
        assertEquals(listOf(false, false, false), sends)
    }

    /** 編碼與解碼沒有地方可以攔截，所以看原始碼：每一次呼叫都要在交給 io 的那一行。 */
    @Test
    fun `encoding and decoding are handed to the background thread`() {
        val source = File("src/main/java/com/wearos/ancsbridge/health/sync/HealthSync.kt").readLines()
        val calls = source.filter { ".encode()" in it || "decodeSyncMessage(" in it }
        assertTrue(calls.size >= 3)
        assertEquals(emptyList<String>(), calls.filterNot { "withContext(io)" in it })
    }

    @Test
    fun `the log holds only the result, counts and the duration`() = runTest {
        val watch = watch()
        val link = connected(watch)
        watch.store(3, "Asia/Taipei")
        watch.sync.enable()
        wait(5_000)
        link.answer = { null }
        watch.sync.syncNow()
        wait(100_000)
        val logs = ShadowLog.getLogsForTag("HealthSync").map { it.msg.replace(Regex("""\d+ ms"""), "# ms") }
        assertEquals(
            listOf("completed: 3 stored, 0 rejected, # ms", "stopped: NO_RESPONSE, 0 stored, 0 rejected, # ms"),
            logs.map { it.removePrefix("Health sync ") }
        )
        assertTrue(ShadowLog.getLogsForTag("HealthSync").all { it.throwable == null })
    }
}
