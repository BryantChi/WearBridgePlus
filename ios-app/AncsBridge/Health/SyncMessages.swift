import Foundation

/// 手錶與 iPhone 之間健康同步的訊息，只負責與 bytes 互相轉換。
/// 手錶端是 `wearos-app` 的 `health/sync/SyncMessages.kt`，兩端用同一份 `health-sync-vectors.json` 驗證，要改就一起改。
///
/// 整數一律 little-endian。每則訊息的開頭都是：版本 1 byte、類型 1、`sequence` 2、`session` 4。
/// 這 8 bytes 與 `Hello`、`HelloOk` 的格式永遠不能變，連結尾都不能加東西，否則新舊版本連協商都做不到。
/// 要擴充只能新增訊息類型。
///
/// `Hello`、`HelloOk`、`SyncNow` 開頭的版本永遠填 1，日後的新版也一樣：送出時可能還沒協商。`Commit` 照抄那一批的版本。
enum SyncMessage: Equatable {
    case hello(Hello)
    case heartRateBatch(HeartRateBatch)
    case helloOk(HelloOk)
    case commit(Commit)
    case syncNow(SyncNow)

    struct Hello: Equatable {
        static let kindHeartRate: UInt16 = 1

        /// 編碼時固定填 0
        var sequence: UInt16 = 0
        /// 手錶每次 HELLO 產生的亂數
        var session: UInt32
        var minVersion: UInt8
        var maxVersion: UInt8
        /// 資料種類的位元旗標。不認得的位元照原值保留
        var kinds: UInt16
        var watchId: UUID
        /// 手錶目前的時間，UTC 毫秒
        var watchTime: Int64
        /// 待傳筆數
        var pending: UInt32
        var manufacturer: String
        var model: String
        var appVersion: String
    }

    struct HeartRateBatch: Equatable {
        var sequence: UInt16
        var session: UInt32
        /// 這一批之後還有幾筆
        var remaining: UInt32
        /// nil 代表不知道
        var zone: String?
        var samples: [HeartRateSample]
    }

    struct HelloOk: Equatable {
        /// 編碼時固定填 0
        var sequence: UInt16 = 0
        /// 照抄 `Hello`
        var session: UInt32
        /// 不能是 `.partial`、`.permissionNotAsked`、`.permissionDenied`。權限一律用 `.ok` 加上 `permissions` 表示
        var result: SyncResult
        /// 採用的版本，沒有共同版本時是 0
        var version: UInt8
        /// iPhone 支援的範圍。沒有共同版本時，手錶靠它判斷該更新哪一邊
        var minVersion: UInt8
        var maxVersion: UInt8
        /// 第 n 個對應 `Hello.kinds` 的位元 n
        var permissions: [SyncPermission]
    }

    struct Commit: Equatable {
        var sequence: UInt16
        var session: UInt32
        var result: SyncResult
        /// 被拒收的是那一批的第幾筆，由 0 開始。只有 `.partial` 會有
        var rejected: [UInt8] = []
    }

    /// 使用者在 iPhone 按了「立即同步」。編碼時序號與工作階段固定填 0
    struct SyncNow: Equatable {
        var sequence: UInt16 = 0
        var session: UInt32 = 0
    }
}

/// `time` 是 UTC 毫秒
struct HeartRateSample: Equatable {
    var time: Int64
    var bpm: Double
}

enum SyncMessageType: UInt8 {
    case hello = 0x01
    case heartRateBatch = 0x02
    case helloOk = 0x81
    case commit = 0x82
    case syncNow = 0x83
}

enum SyncResult: UInt8, CaseIterable {
    case ok, partial, versionUnsupported, watchNotApproved, healthUnavailable, permissionNotAsked
    case permissionDenied, clockSkew, badMessage, sessionUnknown, temporary
}

enum SyncPermission: UInt8, CaseIterable {
    case notAsked, denied, writable
}

struct SyncHeader: Equatable {
    var type: SyncMessageType
    var sequence: UInt16
    var session: UInt32
}

enum DecodedSyncMessage: Equatable {
    case message(SyncMessage)
    /// 來自較新的版本，忽略即可
    case unknownType
    /// 不到 8 bytes 時沒有開頭，無法回覆
    case malformed(SyncHeader?)
}

// MARK: - 編碼

private let protocolVersion: UInt8 = 1
private let maxNameBytes = 32
private let maxZoneBytes = 64

extension SyncMessage {
    /// 內容放不進格式時會中止程式，因為那代表呼叫的程式寫錯
    func encoded() -> Data {
        switch self {
        case .hello(let message): message.encoded()
        case .heartRateBatch(let message): message.encoded()
        case .helloOk(let message): message.encoded()
        case .commit(let message): message.encoded()
        case .syncNow: Writer(.syncNow, sequence: 0, session: 0).data
        }
    }
}

private extension SyncMessage.Hello {
    func encoded() -> Data {
        var writer = Writer(.hello, sequence: 0, session: session)
        writer.integer(minVersion)
        writer.integer(maxVersion)
        writer.integer(kinds)
        writer.uuid(watchId)
        writer.integer(watchTime)
        writer.integer(pending)
        for name in [manufacturer, model, appVersion] { writer.text(name.utf8Prefix(maxNameBytes)) }
        return writer.data
    }
}

private extension SyncMessage.HeartRateBatch {
    func encoded() -> Data {
        precondition((1...255).contains(samples.count))
        let base = samples.map(\.time).min()!
        var writer = Writer(.heartRateBatch, sequence: sequence, session: session)
        writer.integer(UInt8(samples.count))
        writer.integer(remaining)
        writer.integer(base)
        // 太長的時區當成不知道。截斷的話會變成另一個名稱
        let name = Array((zone ?? "").utf8)
        writer.text(name.count <= maxZoneBytes ? name : [])
        for sample in samples {
            writer.integer(UInt32(sample.time - base))
            writer.integer(sample.bpm.bitPattern)
        }
        return writer.data
    }
}

private extension SyncMessage.HelloOk {
    var isConsistent: Bool {
        switch result {
        // 不用 minVersion...maxVersion：最低大於最高時，建立範圍就會讓 App 閃退
        case .ok: version != 0 && minVersion <= version && version <= maxVersion && !permissions.isEmpty
        case .partial, .permissionNotAsked, .permissionDenied: false
        default: true
        }
    }

    func encoded() -> Data {
        precondition(isConsistent)
        var writer = Writer(.helloOk, sequence: 0, session: session)
        writer.integer(result.rawValue)
        writer.integer(version)
        writer.integer(minVersion)
        writer.integer(maxVersion)
        writer.integer(UInt8(permissions.count))
        for permission in permissions { writer.integer(permission.rawValue) }
        return writer.data
    }
}

private extension SyncMessage.Commit {
    func encoded() -> Data {
        precondition((result == .partial) == !rejected.isEmpty)
        var writer = Writer(.commit, sequence: sequence, session: session)
        writer.integer(result.rawValue)
        writer.integer(UInt8(rejected.count))
        for position in rejected { writer.integer(position) }
        return writer.data
    }
}

private extension String {
    /// 由尾端去掉整個碼位，不留下半個字。不能用 `Character` 截斷：一個表情符號可能由好幾個碼位組成，結果會和手錶不同
    func utf8Prefix(_ maxBytes: Int) -> [UInt8] {
        let bytes = Array(utf8)
        guard bytes.count > maxBytes else { return bytes }
        var end = maxBytes
        // 10xxxxxx 是一個字的後續 byte，代表切在字的中間
        while bytes[end] & 0xC0 == 0x80 { end -= 1 }
        return Array(bytes[..<end])
    }
}

private struct Writer {
    private(set) var data = Data()

    init(_ type: SyncMessageType, sequence: UInt16, session: UInt32) {
        integer(protocolVersion)
        integer(type.rawValue)
        integer(sequence)
        integer(session)
    }

    mutating func integer<T: FixedWidthInteger>(_ value: T) {
        withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) }
    }

    mutating func text(_ utf8: [UInt8]) {
        integer(UInt8(utf8.count))
        data.append(contentsOf: utf8)
    }

    /// 順序與 UUID 的文字相同，不是 little-endian
    mutating func uuid(_ value: UUID) {
        withUnsafeBytes(of: value.uuid) { data.append(contentsOf: $0) }
    }
}

// MARK: - 解碼

extension SyncMessage {
    /// `data` 來自外部，任何內容都不會中止程式
    static func decode(_ data: Data) -> DecodedSyncMessage {
        var reader = Reader(data)
        guard let version = try? reader.integer(UInt8.self), let code = try? reader.integer(UInt8.self),
              let sequence = try? reader.integer(UInt16.self), let session = try? reader.integer(UInt32.self) else {
            return .malformed(nil)
        }
        guard let type = SyncMessageType(rawValue: code) else { return .unknownType }
        let header = SyncHeader(type: type, sequence: sequence, session: session)
        // 這兩種的格式永遠不變，不檢查版本，版本不同時才能協商
        guard version == protocolVersion || type == .hello || type == .helloOk,
              let message = try? reader.message(header), reader.isAtEnd else { return .malformed(header) }
        return .message(message)
    }
}

private extension SyncResult {
    /// 不認得的當成暫時失敗，才不會誤以為已經存好
    init(code: UInt8) { self = SyncResult(rawValue: code) ?? .temporary }
}

private struct MalformedMessage: Error {}

private struct Reader {
    /// 複製成陣列：收到的 Data 可能是別的 Data 的一段，索引不是從 0 開始
    private var rest: ArraySlice<UInt8>

    init(_ data: Data) { rest = Array(data)[...] }

    var isAtEnd: Bool { rest.isEmpty }

    mutating func bytes(_ count: Int) throws -> ArraySlice<UInt8> {
        guard rest.count >= count else { throw MalformedMessage() }
        defer { rest = rest.dropFirst(count) }
        return rest.prefix(count)
    }

    mutating func integer<T: FixedWidthInteger>(_: T.Type) throws -> T {
        // 低位元組在前，所以從最後一個 byte 開始組
        try bytes(T.bitWidth / 8).reversed().reduce(0) { $0 << 8 | T(truncatingIfNeeded: $1) }
    }

    mutating func text(max: Int) throws -> String {
        let count = Int(try integer(UInt8.self))
        guard count <= max, let text = String(validating: try bytes(count), as: UTF8.self) else { throw MalformedMessage() }
        return text
    }

    mutating func uuid() throws -> UUID {
        let bytes = Array(try bytes(16))
        return bytes.withUnsafeBytes { UUID(uuid: $0.loadUnaligned(as: uuid_t.self)) }
    }

    mutating func message(_ header: SyncHeader) throws -> SyncMessage {
        switch header.type {
        case .hello: .hello(try hello(header))
        case .heartRateBatch: .heartRateBatch(try heartRateBatch(header))
        case .helloOk: .helloOk(try helloOk(header))
        case .commit: .commit(try commit(header))
        case .syncNow: .syncNow(.init(sequence: header.sequence, session: header.session))
        }
    }

    private mutating func hello(_ header: SyncHeader) throws -> SyncMessage.Hello {
        // 參數由左到右依序讀取，順序就是格式的順序
        .init(
            sequence: header.sequence, session: header.session,
            minVersion: try integer(UInt8.self), maxVersion: try integer(UInt8.self), kinds: try integer(UInt16.self),
            watchId: try uuid(), watchTime: try integer(Int64.self), pending: try integer(UInt32.self),
            manufacturer: try text(max: maxNameBytes), model: try text(max: maxNameBytes), appVersion: try text(max: maxNameBytes))
    }

    private mutating func heartRateBatch(_ header: SyncHeader) throws -> SyncMessage.HeartRateBatch {
        let count = try integer(UInt8.self)
        let remaining = try integer(UInt32.self)
        let base = try integer(Int64.self)
        let zone = try text(max: maxZoneBytes)
        guard count > 0 else { throw MalformedMessage() }
        let samples = try (0..<count).map { _ in
            // 直接相加的話，溢位會讓 App 閃退
            let (time, overflow) = base.addingReportingOverflow(Int64(try integer(UInt32.self)))
            guard !overflow else { throw MalformedMessage() }
            return HeartRateSample(time: time, bpm: Double(bitPattern: try integer(UInt64.self)))
        }
        return .init(sequence: header.sequence, session: header.session, remaining: remaining,
                     zone: zone.isEmpty ? nil : zone, samples: samples)
    }

    private mutating func helloOk(_ header: SyncHeader) throws -> SyncMessage.HelloOk {
        let result = SyncResult(code: try integer(UInt8.self))
        let version = try integer(UInt8.self)
        let minVersion = try integer(UInt8.self)
        let maxVersion = try integer(UInt8.self)
        let permissions = try bytes(Int(try integer(UInt8.self))).map { SyncPermission(rawValue: $0) ?? .notAsked }
        let message = SyncMessage.HelloOk(
            sequence: header.sequence, session: header.session, result: result, version: version,
            minVersion: minVersion, maxVersion: maxVersion, permissions: permissions)
        guard message.isConsistent else { throw MalformedMessage() }
        return message
    }

    private mutating func commit(_ header: SyncHeader) throws -> SyncMessage.Commit {
        let result = SyncResult(code: try integer(UInt8.self))
        let rejected = Array(try bytes(Int(try integer(UInt8.self))))
        // 互相矛盾時不能猜：猜錯的話，手錶會把沒存進去的資料標成已確認
        if result == .ok && !rejected.isEmpty || result == .partial && rejected.isEmpty { throw MalformedMessage() }
        return .init(sequence: header.sequence, session: header.session, result: result,
                     rejected: result == .partial ? rejected : [])
    }
}
