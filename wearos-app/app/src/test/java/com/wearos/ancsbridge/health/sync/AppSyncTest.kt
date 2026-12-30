package com.wearos.ancsbridge.health.sync

import android.os.Build
import android.os.Looper
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.IntervalDataPoint
import androidx.health.services.client.data.SampleDataPoint
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.health.DailyMetric
import com.wearos.ancsbridge.health.FakeHealthProvider
import com.wearos.ancsbridge.health.HealthCapabilities
import com.wearos.ancsbridge.health.HealthProvider
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.PassiveDataService
import com.wearos.ancsbridge.health.Recording
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration
import java.util.Collections
import java.util.concurrent.CountDownLatch

/** 支援背景心率與每日活動的手錶。 */
internal class SyncApp : AncsApplication() {
    var refreshes = 0
    var onUnregister: suspend () -> Unit = {}

    val health = FakeHealthProvider()

    override fun createHealthProvider(): HealthProvider = object : HealthProvider by health {
        override suspend fun capabilities() = HealthCapabilities(
            daily = setOf(DailyMetric.STEPS), sleep = false, backgroundHeartRate = true, heartRate = true,
            workouts = health.capabilities().workouts
        )

        override suspend fun refreshPassive() {
            refreshes++
        }

        override suspend fun unregisterPassive() = onUnregister()
    }
}

/** 服務交給 App 的通道。是整個行程共用的，使用的測試要加上 [NothingConnected]。 */
internal val sharedLink: MutableStateFlow<HealthLink?>
    get() = ReflectionHelpers.getStaticField(AncsService::class.java, "_sharedHealthLink")

/** 通知的連線狀態，同樣是整個行程共用的。 */
internal val sharedConnection: MutableStateFlow<ConnectionState>
    get() = ReflectionHelpers.getStaticField(AncsService::class.java, "_sharedConnectionState")

/**
 * 從沒有連線開始。前面的測試停止服務時可能還連著，連線狀態就停在已連線，結果會隨著測試類別的執行順序改變。
 * 結束後還原連線狀態，不影響後面的測試；通道則一律清掉，和服務停止後相同。
 */
class NothingConnected : ExternalResource() {
    private lateinit var before: ConnectionState

    override fun before() {
        before = sharedConnection.value
        sharedConnection.value = ConnectionState.Idle
        sharedLink.value = null
    }

    override fun after() {
        sharedConnection.value = before
        sharedLink.value = null
    }
}

/** 一切正常的 iPhone，收到後馬上回覆。 */
internal class AnsweringLink(private val answer: (SyncMessage) -> SyncMessage? = { if (it is Hello) writable(it) else stored(it) }) :
    HealthLink {
    val received = mutableListOf<SyncMessage>()
    val samples get() = received.filterIsInstance<HeartRateBatch>().flatMap { it.samples }
    private val replies = Channel<ByteArray>(Channel.UNLIMITED)

    override val maxMessageBytes = 509
    override val incoming = replies.receiveAsFlow()

    /** iPhone 主動送來的訊息。 */
    fun push(message: SyncMessage) = replies.trySend(message.encode())

    override suspend fun send(message: ByteArray): Boolean {
        val decoded = (decodeSyncMessage(message) as DecodedSyncMessage.Message).message
        received += decoded
        answer(decoded)?.let { replies.trySend(it.encode()) }
        return true
    }
}

/** 主執行緒與資料庫的執行緒都是真的，輪流讓它們做完手上的事。 */
internal fun waitUntil(what: String, isTrue: () -> Boolean) {
    val giveUpAt = System.nanoTime() + 10_000_000_000
    while (!isTrue() && System.nanoTime() < giveUpAt) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(5)
    }
    assertTrue(what, isTrue())
}

/** 由系統送來心率開始，到 iPhone 收下為止，走完 App 裡真正的那條路。心率都是假的。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = SyncApp::class)
class AppSyncTest {

    @get:Rule
    val nothingConnected = NothingConnected()

    private val app = RuntimeEnvironment.getApplication() as SyncApp
    private val service = Robolectric.buildService(PassiveDataService::class.java).get()
    private val settings = SyncSettings(app)
    private val link = AnsweringLink()

    @After
    fun stop() {
        sharedLink.value = null
        shadowOf(Looper.getMainLooper()).idle()
        app.healthDatabase.close()
    }

    private fun record(vararg items: Recording) = runBlocking { items.forEach { assertTrue(app.backgroundRecording.enable(it)) } }

    private fun connect(new: HealthLink? = link) {
        sharedLink.value = new
        settle()
    }

    /** 連線滿 60 秒之後才會自動同步。 */
    private fun passFirstMinute() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        settle()
    }

    /** 已經排隊的工作都做完，包括資料庫做完後才交回主執行緒的。 */
    private fun settle() = repeat(20) {
        shadowOf(Looper.getMainLooper()).idle()
        runBlocking(app.healthDispatcher) {}
    }

    private fun beat(minute: Long, bpm: Double) = SampleDataPoint(DataType.HEART_RATE_BPM, bpm, Duration.ofMinutes(minute))
    private fun deliver(vararg beats: SampleDataPoint<Double>) = service.onNewDataPointsReceived(DataPointContainer(beats.toList()))
    private fun pending() = runBlocking(app.healthDispatcher) { app.healthDatabase.pendingHeartRateCount() }
    private fun saved() = runBlocking(app.healthDispatcher) { app.healthDatabase.backgroundHeartRates(0, Long.MAX_VALUE) }

    @Test
    fun `new heart rates reach the iPhone exactly as they were stored`() {
        record(Recording.HEART_RATE)
        settings.enable()
        connect()
        passFirstMinute()
        assertEquals("nothing to send yet", emptyList<SyncMessage>(), link.received)

        deliver(beat(10, 71.25), beat(11, 88.0), beat(12, 64.5))
        waitUntil("completed") { app.healthSync.status.value is SyncStatus.Completed }
        val stored: List<HeartRateSample> = saved()
        assertEquals(listOf(71.25, 88.0, 64.5), stored.map { it.bpm })
        assertEquals(stored, link.samples)
        assertEquals(0, pending())
    }

    /**
     * 斷線重連後，App 要改收新通道的回覆，不管中間有沒有看到 null。
     * 只有這裡同時有 App 自己的收集與服務交出來的通道：`HealthLinkTest` 會先停掉 App 的同步。
     */
    @Test
    fun `after a reconnection the app listens to the new link only`() {
        settings.enable()
        val beats = List(3) { HeartRateSample(NOW + it * 60_000L, 70.0 + it) }
        app.onHealthThread { app.healthDatabase.addBackgroundHeartRates(beats, "Asia/Taipei") }
        var expected = beats
        for (seesNull in listOf(false, true)) {
            val old = AnsweringLink { null }
            connect(old)
            old.push(SyncNow())
            waitUntil("the old link is listened to") { old.received.size == 1 }
            if (seesNull) connect(null)
            val new = AnsweringLink()
            connect(new)
            old.push(SyncNow())
            settle()
            assertEquals("the old link is over", 1, old.received.size)
            assertEquals("60 seconds from the new link", 0, new.received.size)

            new.push(SyncNow())
            waitUntil("the new link is listened to") { app.healthSync.status.value is SyncStatus.Completed }
            assertEquals("each one once", expected, new.samples)
            assertEquals(0, pending())
            expected = emptyList()
        }
    }

    /** 更新後第一次執行、使用者還沒有開啟時，一則都不能送。 */
    @Test
    fun `without turning it on nothing leaves the watch`() {
        record(Recording.HEART_RATE)
        connect()
        passFirstMinute()
        deliver(beat(10, 70.0))
        passFirstMinute()
        assertEquals(emptyList<SyncMessage>(), link.received)
        assertEquals(SyncStatus.Off, app.healthSync.status.value)
        assertEquals(1, pending())
    }

    /** 每日活動不會同步，所以不該觸發。先放一筆待傳的心率，觸發了就一定看得到。 */
    @Test
    fun `daily activity alone does not start a sync`() {
        record(Recording.HEART_RATE, Recording.ACTIVITY)
        settings.enable()
        connect()
        passFirstMinute()
        app.onHealthThread { app.healthDatabase.addBackgroundHeartRates(listOf(HeartRateSample(NOW, 70.0)), "Asia/Taipei") }
        val steps = IntervalDataPoint(DataType.STEPS_DAILY, 1_200L, Duration.ofMinutes(1), Duration.ofMinutes(30))
        service.onNewDataPointsReceived(DataPointContainer(listOf(steps)))
        settle()
        assertTrue("stored", runBlocking(app.healthDispatcher) { app.healthDatabase.changes.value } == 2)
        assertEquals(emptyList<SyncMessage>(), link.received)

        deliver(beat(10, 71.0))
        waitUntil("heart rate does") { link.samples.size == 2 }
    }

    /** 同步如果用另一個執行緒讀資料庫，讀到的筆數可能中途改變。 */
    @Test
    fun `reading for a sync waits its turn behind other health data`() {
        settings.enable()
        connect()
        val release = CountDownLatch(1)
        app.onHealthThread { release.await() }
        try {
            app.healthSync.syncNow()
            repeat(20) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertEquals(emptyList<SyncMessage>(), link.received)
        } finally {
            release.countDown()
        }
        waitUntil("goes on afterwards") { link.received.size == 1 }
    }

    /** 沒有在記錄心率時，不必叫醒健康服務，只開每日活動也一樣。 */
    @Test
    fun `accumulated data is only requested while heart rate is recorded`() {
        settings.enable()
        connect()
        app.healthSync.syncNow()
        waitUntil("first sync") { app.healthSync.status.value is SyncStatus.Completed }
        assertEquals(0, app.refreshes)

        record(Recording.ACTIVITY)
        app.healthSync.syncNow()
        waitUntil("sync with steps only") { link.received.size == 2 && app.healthSync.status.value is SyncStatus.Completed }
        assertEquals("steps are not synced", 0, app.refreshes)

        record(Recording.HEART_RATE)
        app.healthSync.syncNow()
        waitUntil("third sync") { app.refreshes == 1 && app.healthSync.status.value is SyncStatus.Completed }
    }

    /** 同步只能在主執行緒呼叫，否則兩次觸發可能同時改到它的狀態。也要等存好了才通知。 */
    @Test
    fun `the sync is told on the main thread after the data is stored`() {
        val steps = Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        val isMain = { Looper.myLooper() == Looper.getMainLooper() }
        app.onHealthThread(then = { steps += "told" to isMain() }) { steps += "stored" to isMain() }
        waitUntil("both are done") { steps.size == 2 }
        assertEquals(listOf("stored" to false, "told" to true), steps)
    }

    @Test
    fun `the watch introduces itself without a device name`() {
        settings.enable()
        connect()
        app.healthSync.syncNow()
        waitUntil("HELLO") { link.received.isNotEmpty() }
        val hello = link.received.first() as Hello
        assertEquals(Build.MANUFACTURER to Build.MODEL, hello.manufacturer to hello.model)
        assertEquals(app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty(), hello.appVersion)
        assertEquals(settings.watchId, hello.watchId)
    }

    @Test
    fun `a message the iPhone cannot read is counted without a log entry`() {
        val refusing = AnsweringLink { HelloOk(it.session, SyncResult.BAD_MESSAGE, 1, 1, 1, listOf(SyncPermission.WRITABLE)) }
        val log = app.diagnostics.state.value.log
        settings.enable()
        connect(refusing)
        app.healthSync.syncNow()
        waitUntil("stopped") { app.healthSync.status.value == SyncStatus.Stopped(StopReason.BAD_MESSAGE) }
        assertEquals(1, app.diagnostics.state.value.counts[DiagnosticEvent.HEALTH_MESSAGE_REFUSED])
        assertEquals(log, app.diagnostics.state.value.log)
    }
}
