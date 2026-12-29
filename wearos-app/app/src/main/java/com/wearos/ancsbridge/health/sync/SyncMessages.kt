package com.wearos.ancsbridge.health.sync

import com.wearos.ancsbridge.health.HeartRateSample
import java.io.ByteArrayOutputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.util.UUID

private const val PROTOCOL_VERSION = 1
private const val HEADER_BYTES = 8
private const val MAX_NAME_BYTES = 32
private const val MAX_ZONE_BYTES = 64

/**
 * 手錶與 iPhone 之間健康同步的訊息，只負責與 bytes 互相轉換。
 * iPhone 端是 `ios-app/AncsBridge/Health/SyncMessages.swift`，兩端用同一份 `health-sync-vectors.json` 驗證，要改就一起改。
 *
 * 整數一律 little-endian。每則訊息的開頭都是：版本 1 byte、類型 1、[sequence] 2、[session] 4。
 * 這 8 bytes 與 [Hello]、[HelloOk] 的格式永遠不能變，連結尾都不能加東西，否則新舊版本連協商都做不到。
 * 要擴充只能新增訊息類型。
 *
 * [Hello]、[HelloOk]、[SyncNow] 開頭的版本永遠填 1，日後的新版也一樣：送出時可能還沒協商。[Commit] 照抄那一批的版本。
 */
sealed interface SyncMessage {
    /** 0～65535 */
    val sequence: Int

    /** 手錶每次 [Hello] 產生的亂數，無號 32 位元 */
    val session: Long

    /** @throws IllegalArgumentException 內容放不進格式，代表呼叫的程式寫錯 */
    fun encode(): ByteArray
}

/**
 * @param kinds 資料種類的位元旗標，[KIND_HEART_RATE] 是心率。不認得的位元照原值保留
 * @param watchTime 手錶目前的時間，UTC 毫秒
 * @param pending 待傳筆數，無號 32 位元
 * @param sequence 編碼時固定填 0
 */
data class Hello(
    override val session: Long,
    val minVersion: Int,
    val maxVersion: Int,
    val kinds: Int,
    val watchId: UUID,
    val watchTime: Long,
    val pending: Long,
    val manufacturer: String,
    val model: String,
    val appVersion: String,
    override val sequence: Int = 0
) : SyncMessage {
    override fun encode() = Writer(SyncMessageType.HELLO, sequence = 0, session).apply {
        unsigned(minVersion, 1)
        unsigned(maxVersion, 1)
        unsigned(kinds, 2)
        uuid(watchId)
        long(watchTime)
        unsigned(pending, 4)
        listOf(manufacturer, model, appVersion).forEach { text(it.utf8Prefix(MAX_NAME_BYTES)) }
    }.bytes()

    companion object {
        const val KIND_HEART_RATE = 1
    }
}

/**
 * @param remaining 這一批之後還有幾筆，無號 32 位元
 * @param zone null 代表不知道
 */
data class HeartRateBatch(
    override val sequence: Int,
    override val session: Long,
    val remaining: Long,
    val zone: String?,
    val samples: List<HeartRateSample>
) : SyncMessage {
    override fun encode(): ByteArray {
        require(samples.isNotEmpty())
        val base = samples.minOf { it.time }
        return Writer(SyncMessageType.HR_BATCH, sequence, session).apply {
            unsigned(samples.size, 1)
            unsigned(remaining, 4)
            long(base)
            // 太長的時區當成不知道。截斷的話會變成另一個名稱
            text(zone.orEmpty().toByteArray().takeIf { it.size <= MAX_ZONE_BYTES } ?: ByteArray(0))
            samples.forEach {
                unsigned(it.time - base, 4)
                long(it.bpm.toRawBits())
            }
        }.bytes()
    }
}

/**
 * @param session 照抄 [Hello]
 * @param result 不能是 PARTIAL、PERMISSION_NOT_ASKED、PERMISSION_DENIED。權限一律用 OK 加上 [permissions] 表示
 * @param version 採用的版本，沒有共同版本時是 0
 * @param minVersion iPhone 支援的最低版本。沒有共同版本時，手錶靠它與 [maxVersion] 判斷該更新哪一邊
 * @param permissions 第 n 個對應 [Hello.kinds] 的位元 n
 * @param sequence 編碼時固定填 0
 */
data class HelloOk(
    override val session: Long,
    val result: SyncResult,
    val version: Int,
    val minVersion: Int,
    val maxVersion: Int,
    val permissions: List<SyncPermission>,
    override val sequence: Int = 0
) : SyncMessage {
    internal val isConsistent
        get() = when (result) {
            SyncResult.OK -> version != 0 && version in minVersion..maxVersion && permissions.isNotEmpty()
            SyncResult.PARTIAL, SyncResult.PERMISSION_NOT_ASKED, SyncResult.PERMISSION_DENIED -> false
            else -> true
        }

    override fun encode(): ByteArray {
        require(isConsistent)
        return Writer(SyncMessageType.HELLO_OK, sequence = 0, session).apply {
            unsigned(result.code, 1)
            unsigned(version, 1)
            unsigned(minVersion, 1)
            unsigned(maxVersion, 1)
            unsigned(permissions.size, 1)
            permissions.forEach { unsigned(it.code, 1) }
        }.bytes()
    }
}

/** @param rejected 被拒收的是那一批的第幾筆，由 0 開始。只有 [SyncResult.PARTIAL] 會有 */
data class Commit(
    override val sequence: Int,
    override val session: Long,
    val result: SyncResult,
    val rejected: List<Int> = emptyList()
) : SyncMessage {
    override fun encode(): ByteArray {
        require((result == SyncResult.PARTIAL) == rejected.isNotEmpty())
        return Writer(SyncMessageType.COMMIT, sequence, session).apply {
            unsigned(result.code, 1)
            unsigned(rejected.size, 1)
            rejected.forEach { unsigned(it, 1) }
        }.bytes()
    }
}

/** 使用者在 iPhone 按了「立即同步」。編碼時序號與工作階段固定填 0。 */
data class SyncNow(override val sequence: Int = 0, override val session: Long = 0) : SyncMessage {
    override fun encode() = Writer(SyncMessageType.SYNC_NOW, sequence = 0, session = 0).bytes()
}

enum class SyncMessageType(val code: Int) {
    HELLO(0x01), HR_BATCH(0x02), HELLO_OK(0x81), COMMIT(0x82), SYNC_NOW(0x83)
}

enum class SyncResult(val code: Int) {
    OK(0), PARTIAL(1), VERSION_UNSUPPORTED(2), WATCH_NOT_APPROVED(3), HEALTH_UNAVAILABLE(4), PERMISSION_NOT_ASKED(5),
    PERMISSION_DENIED(6), CLOCK_SKEW(7), BAD_MESSAGE(8), SESSION_UNKNOWN(9), TEMPORARY(10);

    internal companion object {
        /** 不認得的當成暫時失敗，才不會誤以為已經存好。 */
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: TEMPORARY
    }
}

enum class SyncPermission(val code: Int) {
    NOT_ASKED(0), DENIED(1), WRITABLE(2);

    internal companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: NOT_ASKED
    }
}

sealed interface DecodedSyncMessage {
    data class Message(val message: SyncMessage) : DecodedSyncMessage

    /** 來自較新的版本，忽略即可。 */
    data object UnknownType : DecodedSyncMessage

    /** 不到 8 bytes 時沒有 [header]，無法回覆。 */
    data class Malformed(val header: SyncHeader?) : DecodedSyncMessage
}

data class SyncHeader(val type: SyncMessageType, val sequence: Int, val session: Long)

/** [bytes] 來自外部，任何內容都不會丟出例外。 */
fun decodeSyncMessage(bytes: ByteArray): DecodedSyncMessage {
    if (bytes.size < HEADER_BYTES) return DecodedSyncMessage.Malformed(null)
    val reader = Reader(bytes)
    val version = reader.unsigned(1).toInt()
    val code = reader.unsigned(1).toInt()
    val type = SyncMessageType.entries.firstOrNull { it.code == code } ?: return DecodedSyncMessage.UnknownType
    val header = SyncHeader(type, reader.unsigned(2).toInt(), reader.unsigned(4))
    // 這兩種的格式永遠不變，不檢查版本，版本不同時才能協商
    val isKnownFormat = version == PROTOCOL_VERSION || type == SyncMessageType.HELLO || type == SyncMessageType.HELLO_OK
    val message = try {
        if (isKnownFormat) reader.message(header) else null
    } catch (_: BufferUnderflowException) {
        null
    } catch (_: CharacterCodingException) {
        null
    }
    return if (message != null && reader.isAtEnd) DecodedSyncMessage.Message(message) else DecodedSyncMessage.Malformed(header)
}

private fun Reader.message(header: SyncHeader): SyncMessage? = when (header.type) {
    SyncMessageType.HELLO -> hello(header)
    SyncMessageType.HR_BATCH -> heartRateBatch(header)
    SyncMessageType.HELLO_OK -> helloOk(header)
    SyncMessageType.COMMIT -> commit(header)
    SyncMessageType.SYNC_NOW -> SyncNow(header.sequence, header.session)
}

private fun Reader.hello(header: SyncHeader) = Hello(
    session = header.session,
    minVersion = unsigned(1).toInt(),
    maxVersion = unsigned(1).toInt(),
    kinds = unsigned(2).toInt(),
    watchId = uuid(),
    watchTime = long(),
    pending = unsigned(4),
    manufacturer = text(MAX_NAME_BYTES),
    model = text(MAX_NAME_BYTES),
    appVersion = text(MAX_NAME_BYTES),
    sequence = header.sequence
)

private fun Reader.heartRateBatch(header: SyncHeader): HeartRateBatch? {
    val count = unsigned(1).toInt()
    val remaining = unsigned(4)
    val base = long()
    val zone = text(MAX_ZONE_BYTES).ifEmpty { null }
    val samples = List(count) {
        val delta = unsigned(4)
        if (base > Long.MAX_VALUE - delta) return null
        HeartRateSample(base + delta, Double.fromBits(long()))
    }
    return if (samples.isEmpty()) null else HeartRateBatch(header.sequence, header.session, remaining, zone, samples)
}

private fun Reader.helloOk(header: SyncHeader): HelloOk? {
    val result = SyncResult.of(unsigned(1).toInt())
    val version = unsigned(1).toInt()
    val minVersion = unsigned(1).toInt()
    val maxVersion = unsigned(1).toInt()
    val permissions = List(unsigned(1).toInt()) { SyncPermission.of(unsigned(1).toInt()) }
    return HelloOk(header.session, result, version, minVersion, maxVersion, permissions, header.sequence).takeIf { it.isConsistent }
}

private fun Reader.commit(header: SyncHeader): Commit? {
    val result = SyncResult.of(unsigned(1).toInt())
    val rejected = List(unsigned(1).toInt()) { unsigned(1).toInt() }
    return when (result) {
        // 互相矛盾時不能猜：猜錯就會把沒存進去的資料標成已確認
        SyncResult.OK -> if (rejected.isEmpty()) Commit(header.sequence, header.session, result) else null
        SyncResult.PARTIAL -> if (rejected.isEmpty()) null else Commit(header.sequence, header.session, result, rejected)
        else -> Commit(header.sequence, header.session, result)
    }
}

/** 由尾端去掉整個碼位，不留下半個字。 */
private fun String.utf8Prefix(maxBytes: Int): ByteArray {
    val bytes = toByteArray()
    if (bytes.size <= maxBytes) return bytes
    var end = maxBytes
    // 10xxxxxx 是一個字的後續 byte，代表切在字的中間
    while (bytes[end].toInt() and 0xC0 == 0x80) end--
    return bytes.copyOf(end)
}

private class Writer(type: SyncMessageType, sequence: Int, session: Long) {
    private val out = ByteArrayOutputStream()

    init {
        unsigned(PROTOCOL_VERSION, 1)
        unsigned(type.code, 1)
        unsigned(sequence, 2)
        unsigned(session, 4)
    }

    fun unsigned(value: Int, size: Int) = unsigned(value.toLong(), size)

    /** @param size 最多 4 */
    fun unsigned(value: Long, size: Int) {
        require(value ushr (8 * size) == 0L)
        repeat(size) { out.write((value ushr (8 * it)).toInt()) }
    }

    fun long(value: Long) = repeat(8) { out.write((value ushr (8 * it)).toInt()) }

    fun text(utf8: ByteArray) {
        unsigned(utf8.size, 1)
        out.write(utf8, 0, utf8.size)
    }

    /** 順序與 UUID 的文字相同，不是 little-endian。 */
    fun uuid(value: UUID) =
        out.write(ByteBuffer.allocate(16).putLong(value.mostSignificantBits).putLong(value.leastSignificantBits).array(), 0, 16)

    fun bytes(): ByteArray = out.toByteArray()
}

/** 內容不夠讀時丟出 [BufferUnderflowException]，由 [decodeSyncMessage] 統一處理。 */
private class Reader(bytes: ByteArray) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val isAtEnd get() = !buffer.hasRemaining()

    /** @param size 最多 4 */
    fun unsigned(size: Int): Long = (0 until size).fold(0L) { value, i -> value or ((buffer.get().toLong() and 0xFF) shl (8 * i)) }

    fun long(): Long = buffer.getLong()

    /** 太長等同格式錯誤，與內容不夠讀的處理相同。 */
    fun text(maxBytes: Int): String {
        val size = unsigned(1).toInt()
        if (size > maxBytes || size > buffer.remaining()) throw BufferUnderflowException()
        val utf8 = buffer.slice().limit(size) as ByteBuffer
        buffer.position(buffer.position() + size)
        // String(bytes) 會把不合法的內容換成「�」，newDecoder 才會丟出例外
        return Charsets.UTF_8.newDecoder().decode(utf8).toString()
    }

    fun uuid(): UUID = ByteBuffer.allocate(16).also { buffer.get(it.array()) }.let { UUID(it.getLong(), it.getLong()) }
}
