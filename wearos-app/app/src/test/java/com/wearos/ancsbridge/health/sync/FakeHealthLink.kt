package com.wearos.ancsbridge.health.sync

import android.content.Context
import com.wearos.ancsbridge.diagnostics.Diagnostics
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.SyncState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource
import kotlin.coroutines.CoroutineContext

internal const val MINUTE = 60_000L
internal const val DAY = 24 * 60 * MINUTE

/** 測試開始時手錶的時間。 */
internal const val NOW = 1_800_000_000_000L

internal fun writable(hello: SyncMessage) =
    HelloOk(hello.session, SyncResult.OK, version = 1, minVersion = 1, maxVersion = 1, listOf(SyncPermission.WRITABLE))

internal fun stored(batch: SyncMessage) = Commit(batch.sequence, batch.session, SyncResult.OK)

/**
 * 同時進行中的 [HealthLink.send] 有幾則，所有通道合計：換成新的通道時，舊的那一則可能還在寫入。
 * 當成 JUnit 的規則使用，每一項測試結束時都會確認從來沒有超過 1 則。
 */
internal object Sending : ExternalResource() {
    var now = 0
        private set
    var most = 0
        private set

    override fun before() {
        now = 0
        most = 0
    }

    override fun after() = assertTrue("$most messages at the same time", most <= 1)

    suspend fun <T> count(block: suspend () -> T): T {
        most = maxOf(most, ++now)
        try {
            return block()
        } finally {
            now--
        }
    }
}

/** 已經交給藍牙的寫入無法收回，取消後仍要等它有結果。 */
internal suspend fun writeThatCannotBeCancelled(millis: Long = 5_000) = withContext(NonCancellable) {
    delay(millis)
    true
}

/** 一次連線，加上另一端的 iPhone。預設一切正常：收到後 [replyDelay] 毫秒回覆。 */
internal class FakeHealthLink(private val test: TestScope, override val maxMessageBytes: Int = 509) : HealthLink {

    /** 真的寫入的訊息，與寫入的時間。還在等通知讓路的不算。 */
    val written = mutableListOf<ByteArray>()
    val writtenAt = mutableListOf<Long>()
    val messages get() = written.map { (decodeSyncMessage(it) as DecodedSyncMessage.Message).message }
    val hellos get() = messages.filterIsInstance<Hello>()
    val batches get() = messages.filterIsInstance<HeartRateBatch>()

    /** iPhone 對每則訊息的回覆，null 代表沒有回覆。 */
    var answer: (SyncMessage) -> SyncMessage? = { if (it is Hello) writable(it) else stored(it) }
    var replyDelay = 50L

    /** 輪到寫入之前的等待，返回 false 代表沒有寫入。 */
    var waitForTurn: suspend () -> Boolean = { true }

    /** 寫入之後，到 [send] 返回為止。 */
    var afterWrite: suspend () -> Boolean = { true }
    var onSend: () -> Unit = {}

    private val replies = Channel<ByteArray>(Channel.UNLIMITED)
    override val incoming = replies.consumeAsFlow() // 收集第二次就會丟出例外

    fun reply(bytes: ByteArray) = replies.trySend(bytes)
    fun reply(message: SyncMessage) = reply(message.encode())
    fun end() = replies.close()

    override suspend fun send(message: ByteArray): Boolean = Sending.count {
        onSend()
        waitForTurn() && write(message)
    }

    private suspend fun write(message: ByteArray): Boolean {
        assertTrue("too long", message.size <= maxMessageBytes)
        written += message
        writtenAt += test.testScheduler.currentTime
        answer((decodeSyncMessage(message) as DecodedSyncMessage.Message).message)?.let { reply ->
            test.backgroundScope.launch {
                delay(replyDelay)
                reply(reply)
            }
        }
        return afterWrite()
    }
}

/** 手錶這一端：真的資料庫與設定，時間是虛擬的。 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FakeWatch(private val test: TestScope, context: Context, val database: HealthDatabase, maxSequence: Int = 0xFFFF) {

    /** 現在執行的是不是資料庫那個執行緒的工作。 */
    var isOnIo = false
        private set
    var onIoTask: () -> Unit = {}

    /** 這件工作已經有結果，但主執行緒還沒接續。 */
    var afterIoTask: () -> Unit = {}
    private val main = StandardTestDispatcher(test.testScheduler)
    private val io = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (ioBusy == 0L) return main.dispatch(context) { run(block) }
            test.backgroundScope.launch(main) {
                delay(ioBusy)
                run(block)
            }
        }

        private fun run(block: Runnable) {
            isOnIo = true
            try {
                onIoTask()
                block.run()
            } finally {
                isOnIo = false
            }
            afterIoTask()
        }
    }

    /** 背景執行緒正忙，每件工作要等多久才輪到。 */
    var ioBusy = 0L

    val link = MutableStateFlow<HealthLink?>(null)
    val settings = SyncSettings(context)
    var refresh: suspend () -> Unit = {}
    val diagnostics = Diagnostics()
    var sessions = 0L
    var onClock: () -> Unit = {}

    val sync = HealthSync(
        link, database, settings, WatchInfo("Xiaomi", "Watch 5", "1.0.13"), { refresh() }, { diagnostics.record(it) },
        test.backgroundScope, io,
        clock = {
            onClock()
            NOW + test.testScheduler.currentTime
        },
        uptime = { test.testScheduler.currentTime },
        newSession = { 0xFFFF_FFF0L + ++sessions }, // 用到最高位元，確認沒有當成有號數
        maxSequence = maxSequence
    )
    val status get() = sync.status.value

    fun connect(maxMessageBytes: Int = 509) = FakeHealthLink(test, maxMessageBytes).also { link.value = it }

    /** [count] 筆，每分鐘一筆，由 [first] 開始。 */
    fun store(count: Int, zone: String? = "Asia/Taipei", first: Long = NOW - DAY): List<HeartRateSample> {
        val samples = List(count) { HeartRateSample(first + it * MINUTE + it % 7, 60 + it / 3.0) }
        database.addBackgroundHeartRates(samples, zone, SyncSettings.KEEP_PENDING_MS)
        return samples
    }

    fun times(state: SyncState): List<Long> = database.readableDatabase.rawQuery(
        "SELECT time FROM background_heart_rate WHERE sync = ${state.code} ORDER BY time", null
    ).use { row -> buildList { while (row.moveToNext()) add(row.getLong(0)) } }
}
