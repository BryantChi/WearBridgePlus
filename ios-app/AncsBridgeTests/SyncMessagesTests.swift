import XCTest
@testable import AncsBridge

/// 標準答案 health-sync-vectors.json 與手錶的 SyncMessagesTest.kt 共用，由規格獨立算出，不是用這裡的程式產生的。
/// 失敗訊息只寫名稱，不寫出心率與時間。
final class SyncMessagesTests: XCTestCase {

    // MARK: - 標準答案

    private struct Vectors: Decodable {
        var messages: [Vector]
        var others: [Other]
    }

    private struct Vector: Decodable {
        var name: String
        var type: String
        var hex: String
        var fields: Fields
        /// 編碼前的輸入與解碼後的結果不同時（例如截斷），不同的欄位寫在這裡
        var input: Fields?
        var decodeOnly: Bool?
    }

    private struct Other: Decodable {
        var name: String
        var hex: String
        var result: String
        var header: Header?
    }

    private struct UnknownVectorType: Error {}

    private struct Header: Decodable {
        var type: String
        var sequence: UInt16
        var session: UInt32
    }

    private struct Sample: Decodable {
        var time: Int64
        var bpm: Double
    }

    private struct Fields: Decodable {
        var sequence: UInt16?
        var session: UInt32?
        var minVersion: UInt8?
        var maxVersion: UInt8?
        var kinds: UInt16?
        var watchId: UUID?
        var watchTime: Int64?
        var pending: UInt32?
        var manufacturer: String?
        var model: String?
        var appVersion: String?
        var remaining: UInt32?
        var zone: String?
        var samples: [Sample]?
        var result: String?
        var version: UInt8?
        var permissions: [String]?
        var rejected: [UInt8]?
    }

    private let types: [String: UInt8] = ["HELLO": 0x01, "HR_BATCH": 0x02, "HELLO_OK": 0x81, "COMMIT": 0x82, "SYNC_NOW": 0x83]

    private func type(_ name: String) throws -> SyncMessageType {
        try XCTUnwrap(types[name].flatMap(SyncMessageType.init))
    }

    /// 直接讀手錶專案裡的同一個檔案。複製一份的話，兩端遲早會不同
    private func vectors() throws -> Vectors {
        let repository = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let file = repository.appendingPathComponent("wearos-app/app/src/test/resources/health-sync-vectors.json")
        let vectors = try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: file))
        XCTAssertGreaterThan(vectors.messages.count, 0)
        XCTAssertGreaterThan(vectors.others.count, 0)
        return vectors
    }

    private func bytes(_ hex: String) throws -> Data {
        let digits = Array(hex)
        XCTAssertTrue(digits.count.isMultiple(of: 2))
        return Data(try stride(from: 0, to: digits.count, by: 2).map {
            try XCTUnwrap(UInt8(String(digits[$0...$0 + 1]), radix: 16))
        })
    }

    /// 標準答案寫 VERSION_UNSUPPORTED，這裡的名稱是 versionUnsupported
    private func named<T: CaseIterable>(_ name: String?) throws -> T {
        let plain = try XCTUnwrap(name).replacingOccurrences(of: "_", with: "").lowercased()
        return try XCTUnwrap(T.allCases.first { "\($0)".lowercased() == plain })
    }

    private func message(_ type: String, _ fields: Fields, input: Fields? = nil) throws -> SyncMessage {
        let sequence = try XCTUnwrap(fields.sequence)
        let session = try XCTUnwrap(fields.session)
        switch type {
        case "HELLO":
            return .hello(.init(
                sequence: sequence, session: session,
                minVersion: try XCTUnwrap(fields.minVersion), maxVersion: try XCTUnwrap(fields.maxVersion),
                kinds: try XCTUnwrap(fields.kinds), watchId: try XCTUnwrap(fields.watchId),
                watchTime: try XCTUnwrap(fields.watchTime), pending: try XCTUnwrap(fields.pending),
                manufacturer: try XCTUnwrap(input?.manufacturer ?? fields.manufacturer),
                model: try XCTUnwrap(input?.model ?? fields.model),
                appVersion: try XCTUnwrap(input?.appVersion ?? fields.appVersion)))
        case "HR_BATCH":
            return .heartRateBatch(.init(
                sequence: sequence, session: session, remaining: try XCTUnwrap(fields.remaining),
                zone: input?.zone ?? fields.zone,
                samples: try XCTUnwrap(fields.samples).map { HeartRateSample(time: $0.time, bpm: $0.bpm) }))
        case "HELLO_OK":
            return .helloOk(.init(
                sequence: sequence, session: session, result: try named(fields.result),
                version: try XCTUnwrap(fields.version),
                minVersion: try XCTUnwrap(fields.minVersion), maxVersion: try XCTUnwrap(fields.maxVersion),
                permissions: try XCTUnwrap(fields.permissions).map { try named($0) }))
        case "COMMIT":
            return .commit(.init(
                sequence: sequence, session: session, result: try named(fields.result),
                rejected: try XCTUnwrap(fields.rejected)))
        case "SYNC_NOW":
            return .syncNow(.init(sequence: sequence, session: session))
        default:
            throw UnknownVectorType()
        }
    }

    // MARK: - 測試

    func testEveryMessageIsEncodedToTheExpectedBytes() throws {
        for vector in try vectors().messages where vector.decodeOnly != true {
            let message = try message(vector.type, vector.fields, input: vector.input)
            XCTAssertTrue(message.encoded() == (try bytes(vector.hex)), vector.name)
        }
    }

    func testEveryMessageIsDecodedToTheExpectedFields() throws {
        for vector in try vectors().messages {
            let data = try bytes(vector.hex)
            let decoded = SyncMessage.decode(data)
            XCTAssertTrue(decoded == .message(try message(vector.type, vector.fields)), vector.name)
            // Swift 比較字串時，寫法不同但看起來相同的字也算相等，所以再編碼一次比對 bytes
            if vector.decodeOnly != true, case .message(let message) = decoded {
                XCTAssertTrue(message.encoded() == data, vector.name)
            }
        }
    }

    func testVectorsCoverEveryMessageResultAndPermission() throws {
        let vectors = try vectors()
        let messages = vectors.messages
        XCTAssertEqual(Set(vectors.others.compactMap(\.header?.type)), Set(types.keys))
        XCTAssertEqual(Set(messages.map(\.type)), ["HELLO", "HR_BATCH", "HELLO_OK", "COMMIT", "SYNC_NOW"])
        let sent = messages.filter { $0.decodeOnly != true }
        let results: [SyncResult] = try sent.filter { $0.type == "COMMIT" }.map { try named($0.fields.result) }
        XCTAssertEqual(Set(results), Set(SyncResult.allCases))
        let permissions: [SyncPermission] = try sent.flatMap { $0.fields.permissions ?? [] }.map { try named($0) }
        XCTAssertEqual(Set(permissions), Set(SyncPermission.allCases))
    }

    /// 開頭完整時要帶回類型、序號與工作階段，iPhone 才能用對的訊息回覆 BAD_MESSAGE
    func testMalformedBytesAndUnknownTypesAreToldApart() throws {
        for vector in try vectors().others {
            let header = try vector.header.map { SyncHeader(type: try type($0.type), sequence: $0.sequence, session: $0.session) }
            let expected: DecodedSyncMessage = vector.result == "UNKNOWN_TYPE" ? .unknownType : .malformed(header)
            XCTAssertTrue(SyncMessage.decode(try bytes(vector.hex)) == expected, vector.name)
        }
    }

    func testMessageCutOffAnywhereIsMalformed() throws {
        for vector in try vectors().messages {
            let data = try bytes(vector.hex)
            for size in 0..<data.count {
                let header = size < 8 ? nil : SyncHeader(
                    type: try type(vector.type),
                    sequence: UInt16(unsigned(data, 2, 2)), session: UInt32(unsigned(data, 4, 4)))
                XCTAssertTrue(SyncMessage.decode(data.prefix(size)) == .malformed(header), "\(vector.name), \(size) bytes")
            }
        }
    }

    /// 任何一個 byte 被改成任何值，都只能得到三種結果之一。Swift 的溢位與越界會直接閃退，測試程式也會跟著結束
    func testNoSingleWrongByteCrashes() throws {
        for vector in try vectors().messages {
            let data = try bytes(vector.hex)
            guard data.count < 100 else { continue }
            for index in data.indices {
                for value in UInt8.min...UInt8.max {
                    var wrong = data
                    wrong[index] = value
                    _ = SyncMessage.decode(wrong)
                }
            }
        }
    }

    /// 收到的 Data 可能是別的 Data 的一段，索引不是從 0 開始
    func testSliceIsDecodedLikeAWholeMessage() throws {
        for vector in try vectors().messages {
            let data = try bytes(vector.hex)
            let slice = (Data([0xAA, 0xBB, 0xCC]) + data + Data([0xDD]))[3..<(3 + data.count)]
            XCTAssertEqual(slice.startIndex, 3)
            XCTAssertTrue(SyncMessage.decode(slice) == .message(try message(vector.type, vector.fields)), vector.name)
            let short = slice.dropLast()
            guard case .malformed = SyncMessage.decode(short) else {
                XCTFail("\(vector.name), short slice")
                continue
            }
        }
    }

    /// 不透過要測的程式，由位移直接組出數字
    private func unsigned(_ data: Data, _ offset: Int, _ size: Int) -> UInt64 {
        let bytes = Array(data)
        return (0..<size).reduce(0) { $0 | UInt64(bytes[offset + $1]) << (8 * UInt64($1)) }
    }

    /// 新舊版本靠這 8 bytes 互相認識，位置永遠不能變
    func testFirst8BytesNeverMove() throws {
        var known = batch(1)
        known.sequence = 0x1234
        known.session = 0xFEDC_BA98
        XCTAssertEqual(Array(SyncMessage.heartRateBatch(known).encoded().prefix(8)), [1, 0x02, 0x34, 0x12, 0x98, 0xBA, 0xDC, 0xFE])

        for vector in try vectors().messages where vector.decodeOnly != true {
            let data = try message(vector.type, vector.fields, input: vector.input).encoded()
            guard data.count >= 8 else {
                XCTFail(vector.name)
                continue
            }
            XCTAssertEqual(unsigned(data, 0, 1), 1, vector.name)
            XCTAssertEqual(unsigned(data, 1, 1), types[vector.type].map(UInt64.init), vector.name)
            XCTAssertEqual(unsigned(data, 2, 2), vector.fields.sequence.map(UInt64.init), vector.name)
            XCTAssertEqual(unsigned(data, 4, 4), vector.fields.session.map(UInt64.init), vector.name)
        }
    }

    func testSequenceAndSessionThatMustBe0AreAlwaysSentAs0() throws {
        let first = try XCTUnwrap(try vectors().messages.first)
        guard case .hello(var hello) = try message(first.type, first.fields) else { return XCTFail("not a hello") }
        hello.sequence = 5
        XCTAssertTrue(SyncMessage.hello(hello).encoded() == (try bytes(first.hex)))
        let writable = try XCTUnwrap(try vectors().messages.first { $0.name == "hello ok, writable" })
        guard case .helloOk(var ok) = try message(writable.type, writable.fields) else { return XCTFail("not a hello ok") }
        ok.sequence = 5
        XCTAssertTrue(SyncMessage.helloOk(ok).encoded() == (try bytes(writable.hex)))
        XCTAssertEqual(Array(SyncMessage.syncNow(.init(sequence: 5, session: 6)).encoded()), [1, 0x83, 0, 0, 0, 0, 0, 0])
    }

    private func batch(_ count: Int) -> SyncMessage.HeartRateBatch {
        .init(sequence: 1, session: 1, remaining: 0, zone: "Asia/Taipei",
              samples: (0..<count).map { HeartRateSample(time: Int64($0) * 60_000, bpm: 60.5) })
    }

    /// 小米 Watch 5 一次最多傳 509 bytes
    func test39SamplesInTaipeiFitInOneWriteAnd40DoNot() {
        XCTAssertEqual(SyncMessage.heartRateBatch(batch(39)).encoded().count, 501)
        XCTAssertGreaterThan(SyncMessage.heartRateBatch(batch(40)).encoded().count, 509)
    }

    func testUnknownZoneHasLength0() throws {
        var unknown = batch(1)
        unknown.zone = nil
        let data = Array(SyncMessage.heartRateBatch(unknown).encoded())
        XCTAssertEqual(try XCTUnwrap(data.indices.contains(21) ? data[21] : nil), 0)
    }

    /// 不檢查心率的範圍，所以連不是數字的值也要逐位元保留。JSON 寫不出這些值，只能在兩端各自測
    func testEveryHeartRateKeepsItsExactBits() {
        let bits: [UInt64] = [0x7FF8_0000_0000_0001, 0x7FF0_0000_0000_0000, 1 << 63, 1, (72.5).bitPattern, (61.3).bitPattern]
        var sent = batch(1)
        sent.samples = bits.enumerated().map { HeartRateSample(time: Int64($0.offset), bpm: Double(bitPattern: $0.element)) }
        guard case .message(.heartRateBatch(let received)) = SyncMessage.decode(SyncMessage.heartRateBatch(sent).encoded()) else {
            return XCTFail("not a batch")
        }
        XCTAssertTrue(received.samples.map(\.bpm.bitPattern) == bits)
    }
}
