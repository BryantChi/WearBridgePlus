package com.wearos.ancsbridge.health.sync

import android.os.SystemClock
import android.util.Log
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.health.HealthDatabase
import com.wearos.ancsbridge.health.HealthUnavailableException
import com.wearos.ancsbridge.health.HeartRateSample
import com.wearos.ancsbridge.health.SyncState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "HealthSync"

/** 標示資料來自哪一支手錶。不包含使用者取的裝置名稱。 */
data class WatchInfo(val manufacturer: String, val model: String, val appVersion: String)

sealed interface SyncStatus {
    data object Off : SyncStatus
    data object NotConnected : SyncStatus

    /** 上次沒有清除完成，資料可能還在。再清除一次成功之前，不能開啟同步。 */
    data object NotCleared : SyncStatus

    /** 已連線，等下一次觸發。 */
    data object Waiting : SyncStatus

    /** @param remaining 還沒確認的筆數。null 代表正在請系統送出累積的資料，還不知道有幾筆 */
    data class Syncing(val remaining: Int?) : SyncStatus

    /** @param rejected 這一次被 iPhone 拒收的筆數，不會再傳 */
    data class Completed(val rejected: Int) : SyncStatus

    /** 沒有傳完的都還在手錶上，下一次觸發會再試。 */
    data class Stopped(val reason: StopReason) : SyncStatus
}

enum class StopReason {
    UPDATE_IPHONE_APP, UPDATE_WATCH_APP, WATCH_NOT_APPROVED, HEALTH_UNAVAILABLE, PERMISSION_NOT_ASKED, PERMISSION_DENIED,
    CLOCK_SKEW, BAD_MESSAGE, NO_RESPONSE, TEMPORARY, LIMIT_TOO_SMALL, DATABASE
}

/**
 * 決定什麼時候把背景心率傳到 iPhone，以及何時停止。一次同步的內容見 [SyncRun]。
 *
 * 所有方法都在主執行緒呼叫。資料庫、編碼與解碼交給 [io]，通知也在主執行緒處理，不能被擋住。
 *
 * @param link 可用的通道，沒有時是 null
 * @param refresh 請系統送出累積的資料
 * @param record 診斷頁的次數
 * @param scope 必須在主執行緒執行，而且活得比畫面久
 * @param io 必須一次只跑一件，並與寫入心率的共用同一個，讀到的筆數才不會中途改變
 * @param uptime 不受使用者調整時間影響的計時，單位毫秒
 * @param newSession 無號 32 位元的亂數
 * @param maxSequence 序號的上限，用完就換新的工作階段
 */
@Suppress("LongParameterList") // 時間、亂數與執行緒由外面提供，測試才不必真的等
class HealthSync(
    private val link: StateFlow<HealthLink?>,
    private val database: HealthDatabase,
    private val settings: SyncSettings,
    private val watch: WatchInfo,
    private val refresh: suspend () -> Unit,
    private val record: (DiagnosticEvent) -> Unit,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val uptime: () -> Long = SystemClock::elapsedRealtime,
    private val newSession: () -> Long,
    private val maxSequence: Int = 0xFFFF
) {
    private class Connection(val link: HealthLink, val scope: CoroutineScope, val since: Long)

    private var connection: Connection? = null
    private var job: Job? = null

    /**
     * 每一次同步從頭到尾都要持有。取消後，已經交給藍牙的那一則仍要等到有結果才會放開，所以同時最多只有一則。
     * 不能改成等前一個 [job]：還沒開始就被取消的工作會立刻算結束，更早的那一則卻可能還在寫入。
     */
    private val turn = Mutex()
    private var clearing = 0 // 正在進行的清除，可能同時不只一次
    private var replies = Channel<SyncMessage>(Channel.UNLIMITED)
    private var lastStart: Long? = null

    private val _status = MutableStateFlow(idleStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private fun idleStatus() = when {
        settings.isNotCleared && clearing == 0 -> SyncStatus.NotCleared
        !settings.isEnabled -> SyncStatus.Off
        connection == null -> SyncStatus.NotConnected
        else -> SyncStatus.Waiting
    }

    /** App 啟動時呼叫一次。 */
    fun start() {
        scope.launch {
            // 換成別的物件時，collectLatest 會先停止舊的，包括進行中的同步，等它結束才開始新的
            link.collectLatest {
                connection = null
                if (it == null) _status.value = idleStatus() else use(it)
            }
        }
    }

    private suspend fun use(link: HealthLink) = coroutineScope {
        connection = Connection(link, this, uptime())
        _status.value = idleStatus()
        launch {
            delay(START_DELAY_MS)
            sync(isRequested = false)
        }
        // 只能收集一次，所以沒有同步時也由這裡收，再轉交給進行中的同步
        link.incoming.collect(::receive)
        // 回覆結束代表通道已經作廢，不能等到逾時，也不能再用
        connection = null
        coroutineContext.cancelChildren()
        _status.value = idleStatus()
    }

    private suspend fun receive(bytes: ByteArray) {
        if (!settings.isEnabled) return
        val decoded = withContext(io) { decodeSyncMessage(bytes) }
        // 格式錯誤或不認得的不回覆，等同沒有收到
        val message = (decoded as? DecodedSyncMessage.Message)?.message ?: return
        if (message is SyncNow) sync(isRequested = true) else replies.trySend(message)
    }

    /**
     * @return 是否已開啟。以下情況不會開啟，也不會改變任何設定：
     * - 正在清除，否則清除完又會無聲變回關閉
     * - 上次沒有清除完成（[SyncStatus.NotCleared]），否則會送出使用者要求刪除的資料。要先再 [clear] 一次成功
     */
    fun enable(): Boolean {
        if (clearing > 0 || settings.isNotCleared) return false
        settings.enable()
        // 新的同步可能要等舊的寫入有結果，開關要馬上顯示已開啟；已經在同步時不能蓋掉狀態
        if (_status.value == SyncStatus.Off) _status.value = idleStatus()
        sync(isRequested = true)
        return true
    }

    /** 立即停止。待傳的資料不會刪除，但之後的保留期限和沒有開啟同步時一樣。 */
    fun disable() {
        settings.disable()
        job?.cancel()
        _status.value = idleStatus()
    }

    /** 使用者按了「立即同步」。沒有待傳資料時也會問 iPhone，使用者才知道它有沒有回應。 */
    fun syncNow() = sync(isRequested = true)

    /** 存入新的背景心率後呼叫。 */
    fun onNewData() {
        val connectedAt = connection?.since ?: return
        val now = uptime()
        val isTooSoon = lastStart?.let { now - it < INTERVAL_MS } ?: false
        if (now - connectedAt >= START_DELAY_MS && !isTooSoon) sync(isRequested = false)
    }

    /**
     * 停止同步，忘記所有設定（包括開關與識別碼），並刪除資料。返回後不會再送出資料，也不會再寫入設定。
     *
     * 要用 App 的 scope 呼叫，不要用畫面的：可能要等已經交給藍牙的那一則寫完，這時畫面一關，清除就會跟著取消。
     *
     * 刪除失敗、丟出例外或中途被取消，都是沒有完成，資料可能還在（取消時已經刪除成功的話除外）。這會記在設定檔裡，App 重新啟動後仍然有效：
     * 狀態是 [SyncStatus.NotCleared]，不會送出任何資料，也不能開啟，直到再呼叫一次並且成功為止。
     * 設定檔寫不進去時除外：記號只留在記憶體裡，資料又沒有刪掉的話，App 重新啟動後會變回清除前的樣子，原本開啟的同步也會繼續。
     * 不會自動再刪一次，否則會連失敗之後新記錄的資料一起刪掉。
     *
     * @param deleteData 在 [io] 執行，返回資料是否真的都刪除了。要放在這裡面刪除，返回後才刪的話，
     * 中間又開啟同步就會送出使用者剛要求清除的資料
     * @return 資料與設定是否都確定清掉了。false 時要告訴使用者，請他再清除一次。[deleteData] 的例外會照常丟出
     */
    suspend fun clear(deleteData: () -> Boolean): Boolean {
        clearing++
        // 等待時可能被取消，App 也可能被系統結束，所以一開始就當成沒有完成
        settings.startClearing()
        try {
            disable()
            // 舊的寫入可能要等很久，先寫進檔案。不用等的話，下面刪除之前就會寫
            if (turn.isLocked) withContext(io) { settings.save() }
            return turn.withLock {
                withContext(io) {
                    // 重疊的另一次清除可能剛清掉記號，但這一次還沒有刪除。寫不進檔案也要繼續，資料能刪掉最重要
                    settings.startClearing()
                    settings.save()
                    deleteData() && settings.clear()
                }
            }
        } finally {
            clearing--
            _status.value = idleStatus()
        }
    }

    /** @param isRequested 使用者要求的，不是自動觸發 */
    private fun sync(isRequested: Boolean) {
        val connection = connection ?: return
        if (!settings.isEnabled || job?.isActive == true) return
        val replies = Channel<SyncMessage>(Channel.UNLIMITED)
        this.replies = replies
        job = connection.scope.launch {
            turn.withLock { SyncRun(connection.link, replies).run(isRequested) }
        }
    }

    /** 結束這一次同步。沒有訊息，因為例外訊息可能被寫進 log。 */
    private class Stop(val reason: StopReason) : Exception()

    private class Batch(val pending: Int, val zone: String?, val samples: List<HeartRateSample>)

    /**
     * 一次同步：HELLO，然後一次一批，收到 COMMIT 才標記並送下一批。
     * 取消後不會再開始送出，也不會改變狀態；已經交給藍牙的那一則仍會寫完。
     */
    @Suppress("ThrowsCount") // 任何一步都可能要結束整次同步，用例外才不必一層一層傳回來
    private inner class SyncRun(private val link: HealthLink, private val replies: Channel<SyncMessage>) {

        private var stored = 0
        private var rejected = 0

        suspend fun run(isRequested: Boolean) {
            val startedAt = uptime()
            val outcome = try {
                if (link.maxMessageBytes < MIN_MESSAGE_BYTES) throw Stop(StopReason.LIMIT_TOO_SMALL)
                if (isRequested) {
                    _status.value = SyncStatus.Syncing(remaining = null)
                    requestAccumulated()
                }
                if (withContext(io) { pendingCount() } == 0 && !isRequested) {
                    // 沒有問過 iPhone，所以不算成功，不能清掉 lastStop：「還沒同意」之類的原因可能還在
                    if (_status.value !is SyncStatus.Completed) _status.value = SyncStatus.Waiting
                    return
                }
                lastStart = uptime()
                transfer()
                SyncStatus.Completed(rejected)
            } catch (e: Stop) {
                SyncStatus.Stopped(e.reason)
            }
            // 背景工作正常結束時，協程接續前會檢查取消；以例外結束時不會，所以剛被關閉也會走到這裡
            currentCoroutineContext().ensureActive()
            // 先存再改狀態，畫面看到新狀態時才讀得到
            if (outcome is SyncStatus.Stopped) {
                settings.lastStop = outcome.reason
                if (outcome.reason == StopReason.BAD_MESSAGE) record(DiagnosticEvent.HEALTH_MESSAGE_REFUSED)
            }
            _status.value = outcome
            val result = if (outcome is SyncStatus.Stopped) "stopped: ${outcome.reason}," else "completed:"
            Log.i(TAG, "Health sync $result $stored stored, $rejected rejected, ${uptime() - startedAt} ms")
        }

        private suspend fun requestAccumulated() = try {
            refresh()
        } catch (_: HealthUnavailableException) {
            // 手錶上已經存下的還是可以傳
        }

        /** 在 [io] 呼叫。 */
        private fun pendingCount(): Int = database.pendingHeartRateCount() ?: throw Stop(StopReason.DATABASE)

        private suspend fun transfer() {
            var session = greet()
            var sequence = 1
            var mayGreetAgain = true
            while (true) {
                val batch = withContext(io) { nextBatch() } ?: return
                _status.value = SyncStatus.Syncing(batch.pending)
                if (sequence > maxSequence) {
                    session = greet()
                    sequence = 1
                }
                val commit = send(batch, sequence, session)
                when (commit.result) {
                    SyncResult.OK, SyncResult.PARTIAL -> {
                        // 標記不了就要停止，否則下一批會取到相同的資料，一直重送
                        if (!withContext(io) { mark(batch, commit.rejected.toSet()) }) throw Stop(StopReason.DATABASE)
                        sequence++
                    }
                    SyncResult.SESSION_UNKNOWN -> {
                        // iPhone App 重新啟動過。只試一次，免得一直來回
                        if (!mayGreetAgain) throw Stop(StopReason.TEMPORARY)
                        mayGreetAgain = false
                        session = greet()
                        sequence = 1
                    }
                    else -> throw Stop(commit.result.stopReason())
                }
            }
        }

        /** @return 新的工作階段，iPhone 已經同意接收心率 */
        private suspend fun greet(): Long {
            val hello = withContext(io) {
                // 設定可能在別的地方被清掉了
                val watchId = settings.watchId ?: throw Stop(StopReason.TEMPORARY)
                Hello(
                    session = newSession(), minVersion = MIN_VERSION, maxVersion = MAX_VERSION, kinds = Hello.KIND_HEART_RATE,
                    watchId = watchId, watchTime = 0, pending = pendingCount().toLong(),
                    manufacturer = watch.manufacturer, model = watch.model, appVersion = watch.appVersion
                )
            }
            val answer = exchange(
                // 每次送出前可能等很久，舊的時間會被 iPhone 當成手錶時間不對
                message = { withContext(io) { hello.copy(watchTime = clock()).encode() } },
                accept = { (it as? HelloOk)?.takeIf { ok -> ok.session == hello.session } }
            )
            when {
                answer.result == SyncResult.VERSION_UNSUPPORTED -> throw Stop(answer.versionProblem())
                answer.result != SyncResult.OK -> throw Stop(answer.result.stopReason())
                answer.version !in MIN_VERSION..MAX_VERSION -> throw Stop(answer.versionProblem())
            }
            when (answer.permissions.first()) { // 第 0 個是心率
                SyncPermission.WRITABLE -> return hello.session
                SyncPermission.DENIED -> throw Stop(StopReason.PERMISSION_DENIED)
                SyncPermission.NOT_ASKED -> throw Stop(StopReason.PERMISSION_NOT_ASKED)
            }
        }

        /**
         * 在 [io] 呼叫。筆數與內容在同一件工作裡讀，中間才不會有新資料存入。
         *
         * @return 全部傳完時是 null，並記下時間
         */
        private fun nextBatch(): Batch? {
            val pending = pendingCount()
            if (pending == 0) {
                settings.lastSuccess = clock()
                return null
            }
            val next = database.nextPendingHeartRates(MAX_SAMPLES) ?: throw Stop(StopReason.DATABASE)
            val first = next.samples.first().time
            val samples = next.samples.take(capacity(link.maxMessageBytes, next.zone)).takeWhile { it.time - first <= MAX_SPAN_MS }
            return Batch(pending, next.zone, samples)
        }

        private suspend fun send(batch: Batch, sequence: Int, session: Long): Commit {
            val count = batch.samples.size
            val message = HeartRateBatch(sequence, session, (batch.pending - count).toLong(), batch.zone, batch.samples)
            val bytes = withContext(io) { message.encode() }
            return exchange(
                message = { bytes },
                accept = {
                    // 位置超出這一批時整則都不可信，猜錯會把沒存進去的標成已確認
                    (it as? Commit)?.takeIf { commit ->
                        commit.session == session && commit.sequence == sequence && commit.rejected.all { index -> index < count }
                    }
                }
            )
        }

        /** 在 [io] 呼叫。 */
        private fun mark(batch: Batch, refused: Set<Int>): Boolean {
            val (no, yes) = batch.samples.indices.partition { it in refused }
            fun save(indices: List<Int>, state: SyncState) =
                indices.isEmpty() || database.markHeartRates(indices.map { batch.samples[it].time }, state)
            if (!save(no, SyncState.REJECTED)) return false
            rejected += no.size
            if (!save(yes, SyncState.CONFIRMED)) return false
            stored += yes.size
            return true
        }

        /**
         * 送出並等待有效的回覆，沒有等到就重送。
         *
         * 收到有效的回覆就以它為準，不管 [HealthLink.send] 返回什麼：重送的那次可能為了讓路等很久後失敗，
         * 但前一次的回覆在這段時間已經到了。
         *
         * @param message 每次送出前都會重新呼叫
         * @param accept 不是在等的回覆時返回 null
         */
        private suspend fun <T : Any> exchange(message: suspend () -> ByteArray, accept: (SyncMessage) -> T?): T = coroutineScope {
            val reply = async { firstReply(accept) }
            repeat(MAX_ATTEMPTS) {
                val bytes = message()
                if (reply.isCompleted) return@coroutineScope reply.await()
                val sending = async { link.send(bytes) }
                select {
                    reply.onJoin {}
                    sending.onJoin {}
                }
                if (!reply.isCompleted) {
                    val isWritten = sending.await()
                    // 失敗時，回覆可能已經收到但還在解碼，所以再等一下下
                    withTimeoutOrNull(if (isWritten) REPLY_TIMEOUT_MS else DECODING_MS) { reply.join() }
                    if (!isWritten && !reply.isCompleted) throw Stop(StopReason.TEMPORARY)
                }
                if (reply.isCompleted) {
                    sending.cancel() // 還在等待讓路的重送不必寫入了
                    return@coroutineScope reply.await()
                }
            }
            throw Stop(StopReason.NO_RESPONSE)
        }

        private suspend fun <T : Any> firstReply(accept: (SyncMessage) -> T?): T {
            while (true) accept(replies.receive())?.let { return it }
        }
    }

    private companion object {
        /** 剛連上時要先補讀錯過的通知。 */
        const val START_DELAY_MS = 60_000L
        const val INTERVAL_MS = 15 * 60_000L

        /** 由寫入成功開始算，等待讓路的時間不算。 */
        const val REPLY_TIMEOUT_MS = 10_000L
        const val DECODING_MS = 1_000L
        const val MAX_ATTEMPTS = 4

        const val MIN_VERSION = 1
        const val MAX_VERSION = 1

        /** 最長的 HELLO。 */
        const val MIN_MESSAGE_BYTES = 139

        /** 心率以外的部分，不含時區：開頭 8、筆數 1、剩餘 4、基準時間 8、時區長度 1。 */
        const val BATCH_BYTES = 22
        const val SAMPLE_BYTES = 12
        const val MAX_ZONE_BYTES = 64
        const val MAX_SAMPLES = 255 // 筆數只有 1 byte
        const val MAX_SPAN_MS = 0xFFFF_FFFFL // 與第一筆的時間差是無號 32 位元

        /** @return 一批最多幾筆。訊息的編碼不檢查總長度，所以要先算好 */
        fun capacity(maxMessageBytes: Int, zone: String?): Int {
            // 太長的時區會當成不知道，不佔空間，見 HeartRateBatch.encode
            val zoneBytes = zone.orEmpty().toByteArray().size.takeIf { it <= MAX_ZONE_BYTES } ?: 0
            return (maxMessageBytes - BATCH_BYTES - zoneBytes) / SAMPLE_BYTES
        }

        fun HelloOk.versionProblem() = when {
            maxVersion < MIN_VERSION -> StopReason.UPDATE_IPHONE_APP
            minVersion > MAX_VERSION -> StopReason.UPDATE_WATCH_APP
            else -> StopReason.BAD_MESSAGE
        }

        fun SyncResult.stopReason() = when (this) {
            SyncResult.WATCH_NOT_APPROVED -> StopReason.WATCH_NOT_APPROVED
            SyncResult.HEALTH_UNAVAILABLE -> StopReason.HEALTH_UNAVAILABLE
            SyncResult.PERMISSION_NOT_ASKED -> StopReason.PERMISSION_NOT_ASKED
            SyncResult.PERMISSION_DENIED -> StopReason.PERMISSION_DENIED
            SyncResult.CLOCK_SKEW -> StopReason.CLOCK_SKEW
            // COMMIT 不該帶 VERSION_UNSUPPORTED，它沒有版本範圍，無法判斷該更新哪一邊
            SyncResult.BAD_MESSAGE, SyncResult.VERSION_UNSUPPORTED -> StopReason.BAD_MESSAGE
            SyncResult.OK, SyncResult.PARTIAL, SyncResult.SESSION_UNKNOWN, SyncResult.TEMPORARY -> StopReason.TEMPORARY
        }
    }
}
