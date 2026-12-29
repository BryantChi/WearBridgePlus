package com.wearos.ancsbridge.health.sync

import android.app.Application
import com.wearos.ancsbridge.health.HeartRateSample
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * 標準答案 health-sync-vectors.json 與 iPhone 的 SyncMessagesTests.swift 共用，由規格獨立算出，不是用這裡的程式產生的。
 * 失敗訊息只寫名稱，不寫出心率與時間。
 */
@RunWith(RobolectricTestRunner::class) // org.json 在單純的 JVM 測試裡只有空殼
@Config(sdk = [35], application = Application::class)
class SyncMessagesTest {

    private val vectors = JSONObject(javaClass.getResource("/health-sync-vectors.json")!!.readText())
    private val messages = vectors.getJSONArray("messages").objects()
    private val others = vectors.getJSONArray("others").objects()

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
    private fun JSONObject.name(): String = getString("name")
    private fun JSONObject.bytes(): ByteArray = getString("hex").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** 開頭是固定的位置，不透過要測的程式。這裡的數字都由位移直接組出來。 */
    private fun ByteArray.unsigned(offset: Int, size: Int): Long =
        (0 until size).sumOf { (this[offset + it].toLong() and 0xFF) shl (8 * it) }

    /** 編碼前的輸入與解碼後的結果不同時（例如截斷），不同的欄位寫在 input。 */
    private fun JSONObject.input(): SyncMessage {
        val fields = JSONObject(getJSONObject("fields").toString())
        optJSONObject("input")?.let { input -> input.keys().forEach { fields.put(it, input.get(it)) } }
        return message(getString("type"), fields)
    }

    private fun JSONObject.expected() = message(getString("type"), getJSONObject("fields"))

    private fun message(type: String, fields: JSONObject): SyncMessage {
        val sequence = fields.getInt("sequence")
        val session = fields.getLong("session")
        return when (type) {
            "HELLO" -> Hello(
                session, fields.getInt("minVersion"), fields.getInt("maxVersion"), fields.getInt("kinds"),
                UUID.fromString(fields.getString("watchId")), fields.getLong("watchTime"), fields.getLong("pending"),
                fields.getString("manufacturer"), fields.getString("model"), fields.getString("appVersion"), sequence
            )
            "HR_BATCH" -> HeartRateBatch(
                sequence, session, fields.getLong("remaining"), if (fields.isNull("zone")) null else fields.getString("zone"),
                fields.getJSONArray("samples").objects().map { HeartRateSample(it.getLong("time"), it.getDouble("bpm")) }
            )
            "HELLO_OK" -> HelloOk(
                session, SyncResult.valueOf(fields.getString("result")), fields.getInt("version"),
                fields.getInt("minVersion"), fields.getInt("maxVersion"),
                fields.getJSONArray("permissions").let { list -> List(list.length()) { SyncPermission.valueOf(list.getString(it)) } },
                sequence
            )
            "COMMIT" -> Commit(
                sequence, session, SyncResult.valueOf(fields.getString("result")),
                fields.getJSONArray("rejected").let { list -> List(list.length(), list::getInt) }
            )
            "SYNC_NOW" -> SyncNow(sequence, session)
            else -> error("unknown type in the vectors: $type")
        }
    }

    /** 每一則都跑完才回報，才看得出錯在哪幾則。 */
    private fun List<JSONObject>.allPass(check: (JSONObject) -> Boolean) {
        assertTrue("no vectors", isNotEmpty())
        assertEquals(emptyList<String>(), filterNot(check).map { it.name() })
    }

    @Test
    fun `every message is encoded to the expected bytes`() =
        messages.filterNot { it.optBoolean("decodeOnly") }.allPass { it.input().encode().contentEquals(it.bytes()) }

    @Test
    fun `every message is decoded to the expected fields`() =
        messages.allPass { decodeSyncMessage(it.bytes()) == DecodedSyncMessage.Message(it.expected()) }

    @Test
    fun `the vectors cover every message, result and permission`() {
        assertEquals(setOf("HELLO", "HR_BATCH", "HELLO_OK", "COMMIT", "SYNC_NOW"), messages.map { it.getString("type") }.toSet())
        val encoded = messages.filterNot { it.optBoolean("decodeOnly") }.map { it.expected() }
        assertEquals(SyncResult.entries.toSet(), encoded.filterIsInstance<Commit>().map { it.result }.toSet())
        val malformed = others.mapNotNull { it.optJSONObject("header")?.getString("type") }
        assertEquals(SyncMessageType.entries.toSet(), malformed.map(SyncMessageType::valueOf).toSet())
        assertEquals(SyncPermission.entries.toSet(), encoded.filterIsInstance<HelloOk>().flatMap { it.permissions }.toSet())
    }

    /** 開頭完整時要帶回類型、序號與工作階段，iPhone 才能用對的訊息回覆 BAD_MESSAGE。 */
    @Test
    fun `malformed bytes and unknown types are told apart`() = others.allPass { vector ->
        val expected = when (vector.getString("result")) {
            "UNKNOWN_TYPE" -> DecodedSyncMessage.UnknownType
            else -> DecodedSyncMessage.Malformed(
                vector.optJSONObject("header")?.let {
                    SyncHeader(SyncMessageType.valueOf(it.getString("type")), it.getInt("sequence"), it.getLong("session"))
                }
            )
        }
        decodeSyncMessage(vector.bytes()) == expected
    }

    @Test
    fun `a message cut off anywhere is malformed`() = messages.allPass { vector ->
        val bytes = vector.bytes()
        val type = SyncMessageType.valueOf(vector.getString("type"))
        bytes.indices.all { size ->
            val header = if (size < 8) null else SyncHeader(type, bytes.unsigned(2, 2).toInt(), bytes.unsigned(4, 4))
            decodeSyncMessage(bytes.copyOf(size)) == DecodedSyncMessage.Malformed(header)
        }
    }

    /** 任何一個 byte 被改成任何值，都只能得到三種結果之一，不能丟出例外。 */
    @Test
    fun `no single wrong byte throws`() = messages.filter { it.bytes().size < 100 }.allPass { vector ->
        val bytes = vector.bytes()
        bytes.indices.all { at ->
            (0..255).all { value -> runCatching { decodeSyncMessage(bytes.copyOf().also { it[at] = value.toByte() }) }.isSuccess }
        }
    }

    /** 新舊版本靠這 8 bytes 互相認識，位置永遠不能變。 */
    @Test
    fun `the first 8 bytes never move`() {
        val expected = byteArrayOf(1, 0x02, 0x34, 0x12, 0x98.toByte(), 0xBA.toByte(), 0xDC.toByte(), 0xFE.toByte())
        assertArrayEquals(expected, batch(1).copy(sequence = 0x1234, session = 0xFEDCBA98).encode().copyOf(8))

        val sent = messages.filterNot { it.optBoolean("decodeOnly") }
        val types = mapOf("HELLO" to 0x01L, "HR_BATCH" to 0x02L, "HELLO_OK" to 0x81L, "COMMIT" to 0x82L, "SYNC_NOW" to 0x83L)
        sent.allPass {
            val bytes = it.input().encode()
            val fields = it.getJSONObject("fields")
            bytes.size >= 8 && bytes.unsigned(0, 1) == 1L && bytes.unsigned(1, 1) == types[it.getString("type")] &&
                bytes.unsigned(2, 2) == fields.getLong("sequence") && bytes.unsigned(4, 4) == fields.getLong("session")
        }
    }

    @Test
    fun `sequence and session that must be 0 are always sent as 0`() {
        val hello = messages.first().expected() as Hello
        assertArrayEquals(messages.first().bytes(), hello.copy(sequence = 5).encode())
        val ok = messages.first { it.name() == "hello ok, writable" }
        assertArrayEquals(ok.bytes(), (ok.expected() as HelloOk).copy(sequence = 5).encode())
        assertArrayEquals(byteArrayOf(1, 0x83.toByte(), 0, 0, 0, 0, 0, 0), SyncNow(sequence = 5, session = 6).encode())
    }

    private fun batch(count: Int) =
        HeartRateBatch(1, 1, 0, "Asia/Taipei", List(count) { HeartRateSample(it * 60_000L, 60.5) })

    /** 小米 Watch 5 一次最多傳 509 bytes。 */
    @Test
    fun `39 samples in Taipei fit in one write and 40 do not`() {
        assertEquals(501, batch(39).encode().size)
        assertTrue(batch(40).encode().size > 509)
    }

    @Test
    fun `an unknown zone has length 0`() = assertEquals(0, batch(1).copy(zone = null).encode()[21].toInt())

    /** 不檢查心率的範圍，所以連不是數字的值也要逐位元保留。JSON 寫不出這些值，只能在兩端各自測。 */
    @Test
    fun `every heart rate keeps its exact bits`() {
        val bits = listOf(0x7FF8000000000001, 0x7FF0000000000000, Long.MIN_VALUE, 1L, 72.5.toRawBits(), 61.3.toRawBits())
        val sent = batch(1).copy(samples = bits.mapIndexed { i, bpm -> HeartRateSample(i.toLong(), Double.fromBits(bpm)) })
        val received = (decodeSyncMessage(sent.encode()) as DecodedSyncMessage.Message).message as HeartRateBatch
        assertEquals(bits, received.samples.map { it.bpm.toRawBits() })
    }

    @Test
    fun `input that does not fit the format is a programming error`() {
        val hello = messages.first().expected() as Hello
        val ok = HelloOk(1, SyncResult.OK, 2, 1, 3, listOf(SyncPermission.WRITABLE))
        val late = 0x1_0000_0000L
        val wrong: Map<String, SyncMessage> = mapOf(
            "no samples" to batch(0),
            "256 samples" to batch(256),
            "too far apart" to batch(1).copy(samples = listOf(HeartRateSample(0, 60.0), HeartRateSample(late, 60.0))),
            "as far apart as possible" to
                batch(1).copy(samples = listOf(HeartRateSample(Long.MIN_VALUE, 60.0), HeartRateSample(Long.MAX_VALUE, 60.0))),
            "sequence" to batch(1).copy(sequence = 65_536),
            "negative sequence" to batch(1).copy(sequence = -1),
            "session" to batch(1).copy(session = late),
            "negative remaining" to batch(1).copy(remaining = -1),
            "version" to hello.copy(maxVersion = 256),
            "kinds" to hello.copy(kinds = 65_536),
            "OK with a list" to Commit(1, 1, SyncResult.OK, listOf(1)),
            "PARTIAL without a list" to Commit(1, 1, SyncResult.PARTIAL),
            "TEMPORARY with a list" to Commit(1, 1, SyncResult.TEMPORARY, listOf(1)),
            "position" to Commit(1, 1, SyncResult.PARTIAL, listOf(256)),
            "256 positions" to Commit(1, 1, SyncResult.PARTIAL, List(256) { 0 }),
            "OK without permissions" to ok.copy(permissions = emptyList()),
            "OK without a version" to ok.copy(version = 0, minVersion = 0),
            "OK below the lowest version" to ok.copy(minVersion = 3),
            "OK above the highest version" to ok.copy(maxVersion = 1),
            "hello ok, PARTIAL" to ok.copy(result = SyncResult.PARTIAL),
            "hello ok, PERMISSION_NOT_ASKED" to ok.copy(result = SyncResult.PERMISSION_NOT_ASKED),
            "hello ok, PERMISSION_DENIED" to ok.copy(result = SyncResult.PERMISSION_DENIED)
        )
        assertEquals("only the changes below make it invalid", 14, ok.encode().size)
        wrong.forEach { (name, message) -> assertThrows(name, IllegalArgumentException::class.java) { message.encode() } }
    }
}
