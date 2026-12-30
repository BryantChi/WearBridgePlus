import Combine
import HealthKit
import XCTest
@testable import AncsBridge

/// 訊息的編碼與解碼是真的，HealthKit、時間與藍牙是假的。數值都是虛構的。
/// 訊息含有心率，所以失敗訊息只寫結果碼與筆數。
@MainActor
final class SyncSessionTests: XCTestCase {

    private final class FakePermission: HealthAuthorizing {
        var isAvailable = true
        var status = HKAuthorizationStatus.sharingAuthorized
        func authorizationStatus(for type: HKObjectType) -> HKAuthorizationStatus {
            XCTAssertEqual(type, HKQuantityType(.heartRate))
            return status
        }
        func requestAuthorization(toShare typesToShare: Set<HKSampleType>, read typesToRead: Set<HKObjectType>) async throws {
            XCTFail("收到手錶的訊息時不能要求授權")
        }
    }

    /// 由測試決定每一次寫入何時完成、結果是什麼
    @MainActor private final class FakeWriter {
        private(set) var calls: [(batch: SyncMessage.HeartRateBatch, watch: WatchInfo)] = []
        private var pending: [CheckedContinuation<HealthWriteOutcome, Never>] = []
        private(set) var mostAtOnce = 0

        func write(_ batch: SyncMessage.HeartRateBatch, _ watch: WatchInfo) async -> HealthWriteOutcome {
            calls.append((batch, watch))
            return await withCheckedContinuation {
                pending.append($0)
                mostAtOnce = max(mostAtOnce, pending.count)
            }
        }

        var sequences: [UInt16] { calls.map(\.batch.sequence) }

        func finish(_ outcome: HealthWriteOutcome = .init(result: .ok)) async {
            guard !pending.isEmpty else { return XCTFail("沒有進行中的寫入") }
            pending.removeFirst().resume(returning: outcome)
            await settle()
        }
    }

    /// 手動前進的時間
    @MainActor private final class FakeTimers {
        private(set) var time = Duration.zero
        private var timers: [UUID: (at: Duration, action: @MainActor () -> Void)] = [:]

        func schedule(_ delay: Duration, _ action: @escaping @MainActor () -> Void) -> AnyCancellable {
            let id = UUID()
            timers[id] = (time + delay, action)
            return AnyCancellable { MainActor.assumeIsolated { self.timers[id] = nil } }
        }

        func advance(_ seconds: Int) {
            time += .seconds(seconds)
            for (id, timer) in timers where timer.at <= time {
                timers[id] = nil
                timer.action()
            }
        }
    }

    private struct Sent: Equatable {
        var message: SyncMessage
        var device: UUID
    }

    private let phone = UUID(), other = UUID()
    private let watchId = UUID(uuidString: "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0")!
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private let nowMillis: Int64 = 1_800_000_000_000
    private let permission = FakePermission()
    private let writer = FakeWriter()
    private let timers = FakeTimers()
    private var suite: String!
    private var settings: SettingsStore!
    private var session: SyncSession!
    private var sent: [Sent] = []
    private var discarded: [UUID] = []

    override func setUp() async throws {
        suite = "SyncSessionTests-\(UUID().uuidString)"
        settings = SettingsStore(defaults: UserDefaults(suiteName: suite)!)
        settings.writeToHealth = true
        settings.approvedWatches = [watchId]
        session = start(write: writer.write)
        session.subscribed(phone)
    }

    override func tearDown() async throws { UserDefaults().removePersistentDomain(forName: suite) }

    /// 相當於 App 重新啟動
    private func start(write: @escaping SyncSession.Write) -> SyncSession {
        let session = SyncSession(settings: settings, store: permission, write: write, now: { self.now }, schedule: timers.schedule)
        session.send = { [unowned self] bytes, device in
            guard case .message(let message) = SyncMessage.decode(bytes) else { XCTFail("送出的內容解不開"); return true }
            sent.append(.init(message: message, device: device))
            return true
        }
        session.discardReplies = { [unowned self] in discarded.append($0) }
        return session
    }

    // MARK: - 手錶送來的訊息

    private func hello(_ number: UInt32 = 7, versions: (UInt8, UInt8) = (1, 1), id: UUID? = nil, time: Int64? = nil,
                       pending: UInt32 = 100) -> Data {
        SyncMessage.hello(.init(session: number, minVersion: versions.0, maxVersion: versions.1, kinds: 1, watchId: id ?? watchId,
                                watchTime: time ?? nowMillis, pending: pending, manufacturer: "Xiaomi", model: "Xiaomi Watch 5",
                                appVersion: "1.0.13")).encoded()
    }

    private func batch(_ sequence: UInt16 = 1, session number: UInt32 = 7, remaining: UInt32 = 0, count: Int = 3, bpm: Double = 60) -> Data {
        SyncMessage.heartRateBatch(.init(sequence: sequence, session: number, remaining: remaining, zone: nil,
                                         samples: (0..<count).map { .init(time: nowMillis - Int64($0) * 60_000, bpm: bpm) })).encoded()
    }

    /// 開頭完整、內容錯誤
    private func broken(_ message: Data) -> Data { message + [0] }

    private func receive(_ bytes: Data, from device: UUID? = nil) async {
        session.receive(bytes, from: device ?? phone)
        await settle()
    }

    private var helloResults: [SyncResult] {
        sent.compactMap { if case .helloOk(let ok) = $0.message { ok.result } else { nil } }
    }

    private var commits: [SyncMessage.Commit] {
        sent.compactMap { if case .commit(let commit) = $0.message { commit } else { nil } }
    }

    // MARK: - HELLO

    func testAcceptedHelloAnswersWithVersionAndPermission() async {
        await receive(hello(0xFFFF_FFFE))
        XCTAssertEqual(sent, [.init(message: .helloOk(.init(session: 0xFFFF_FFFE, result: .ok, version: 1, minVersion: 1, maxVersion: 1,
                                                            permissions: [.writable])), device: phone)])
        XCTAssertTrue(writer.calls.isEmpty)
    }

    /// 權限有問題也不用結果碼 5、6：手錶會把帶那兩種結果碼的 HELLO_OK 當成格式錯誤
    func testPermissionIsReadAgainForEveryHello() async {
        let expected: [(HKAuthorizationStatus, SyncPermission)] = [
            (.sharingAuthorized, .writable), (.sharingDenied, .denied), (.notDetermined, .notAsked), (.sharingAuthorized, .writable)]
        for (status, answer) in expected {
            permission.status = status
            await receive(hello())
            XCTAssertEqual(sent.last?.message, .helloOk(.init(session: 7, result: .ok, version: 1, minVersion: 1, maxVersion: 1, permissions: [answer])))
        }
    }

    /// 前一項不過就不看後面。每一種都不建立工作階段，所以接著送來的一批也不寫入
    func testFailedChecksAnswerInOrderAndNeverWrite() async {
        let stranger = UUID()
        permission.isAvailable = false
        let cases: [(Data, SyncResult, () -> Void)] = [
            (broken(hello(1, versions: (2, 2), id: stranger, time: 0)), .badMessage, {}),
            (hello(2, versions: (2, 2), id: stranger, time: 0), .versionUnsupported, {}),
            (hello(3, id: stranger, time: 0), .watchNotApproved, {}),
            (hello(4, time: 0), .healthUnavailable, { self.permission.isAvailable = true }),
            (hello(5, time: 0), .clockSkew, {})
        ]
        for (index, (bytes, result, then)) in cases.enumerated() {
            let number = UInt32(index + 1)
            await receive(bytes)
            XCTAssertEqual(sent.last?.message, .helloOk(.init(session: number, result: result, version: 0, minVersion: 1, maxVersion: 1, permissions: [])))
            await receive(batch(9, session: number))
            XCTAssertEqual(commits.last, .init(sequence: 9, session: number, result: .sessionUnknown), "\(result)")
            then()
        }
        XCTAssertTrue(writer.calls.isEmpty)
        XCTAssertNil(settings.lastHealthSync)
    }

    func testVersionRanges() async {
        let ranges: [((UInt8, UInt8), SyncResult)] = [
            ((1, 1), .ok), ((0, 1), .ok), ((1, 255), .ok), ((0, 0), .versionUnsupported), ((2, 3), .versionUnsupported),
            // 最低大於最高
            ((2, 1), .versionUnsupported), ((1, 0), .versionUnsupported), ((255, 0), .versionUnsupported)]
        for (versions, result) in ranges {
            await receive(hello(versions: versions))
            XCTAssertEqual(helloResults.last, result, "\(versions)")
        }
    }

    /// 手錶時間可以是任何 64 位元數值，拿來相減會溢位而閃退
    func testClockMustBeWithinFiveMinutes() async {
        let limit: Int64 = 5 * 60_000
        let times: [(Int64, SyncResult)] = [
            (nowMillis - limit, .ok), (nowMillis + limit, .ok), (nowMillis - limit - 1, .clockSkew), (nowMillis + limit + 1, .clockSkew),
            (.max, .clockSkew), (.min, .clockSkew), (0, .clockSkew), (-1, .clockSkew)]
        for (time, result) in times {
            await receive(hello(time: time))
            XCTAssertEqual(helloResults.last, result)
        }
    }

    /// 重送時手錶會重填時間，其他都相同。正在寫入的那一批與它的確認不受影響
    func testRepeatedHelloIsNotANewSync() async {
        await receive(hello())
        await receive(batch())
        await receive(hello(time: nowMillis + 10_000))
        XCTAssertEqual(helloResults, [.ok, .ok])
        XCTAssertTrue(discarded.filter { $0 == phone }.count <= 1, "重送時不能丟掉還沒送出的確認")
        await writer.finish()
        XCTAssertEqual(commits.map(\.result), [.ok])
    }

    /// 重送的內容壞掉、或這時檢查不過，也不結束目前的工作階段
    func testRepeatedHelloThatFailsKeepsTheSession() async {
        for repeated in [broken(hello()), hello(time: 0)] {
            await receive(hello())
            await receive(batch())
            await receive(repeated)
            XCTAssertNotEqual(helloResults.last, .ok)
            await writer.finish()
            XCTAssertEqual(commits.last?.result, .ok)
        }
        XCTAssertEqual(commits.count, 2)
    }

    func testNewSessionReplacesTheOldOne() async {
        await receive(hello(7))
        await receive(hello(8))
        XCTAssertEqual(discarded.last, phone, "舊的回覆不必再送")
        await receive(batch(1, session: 7))
        XCTAssertEqual(commits.last?.result, .sessionUnknown)
        await receive(batch(1, session: 8))
        await writer.finish()
        XCTAssertEqual(commits.last, .init(sequence: 1, session: 8, result: .ok))
        // 別的裝置也一樣，同時只有一個工作階段
        session.subscribed(other)
        await receive(hello(9), from: other)
        await receive(batch(2, session: 8))
        XCTAssertEqual(commits.last?.result, .sessionUnknown)
        XCTAssertEqual(writer.calls.count, 1)
    }

    func testFailedNewSessionEndsOnlyTheSameDevicesSession() async {
        session.subscribed(other)
        await receive(hello(7))
        for bytes in [hello(8, id: UUID()), broken(hello(8)), hello(8, time: 0)] {
            await receive(bytes, from: other)
        }
        await receive(batch(1, session: 7))
        XCTAssertEqual(writer.sequences, [1], "沒確認過的手錶不能中斷正在同步的那一支")
        await receive(hello(9, time: 0))
        await writer.finish()
        XCTAssertTrue(commits.isEmpty, "手錶已經放棄舊的工作階段")
    }

    // MARK: - HR_BATCH

    func testNothingIsConfirmedBeforeTheWriteFinishes() async {
        await receive(hello())
        await receive(batch(0xFFFF))
        XCTAssertEqual(writer.calls.count, 1)
        XCTAssertEqual(writer.calls.first?.watch, .init(id: watchId, manufacturer: "Xiaomi", model: "Xiaomi Watch 5", appVersion: "1.0.13"))
        XCTAssertTrue(commits.isEmpty)
        XCTAssertNil(settings.lastHealthSync)
        await writer.finish()
        XCTAssertEqual(sent.last, .init(message: .commit(.init(sequence: 0xFFFF, session: 7, result: .ok)), device: phone))
        XCTAssertEqual(settings.lastHealthSync, now)
    }

    func testCommitCarriesTheOutcome() async {
        let outcomes: [HealthWriteOutcome] = [
            .init(result: .partial, rejected: [0, 2]), .init(result: .partial, rejected: [0, 1, 2]), .init(result: .healthUnavailable),
            .init(result: .permissionNotAsked), .init(result: .permissionDenied), .init(result: .temporary), .init(result: .ok)]
        await receive(hello())
        for (index, outcome) in outcomes.enumerated() {
            settings.lastHealthSync = nil
            await receive(batch(UInt16(index)))
            await writer.finish(outcome)
            XCTAssertEqual(commits.last, .init(sequence: UInt16(index), session: 7, result: outcome.result, rejected: outcome.rejected))
            // 全部被拒收時，沒有任何一筆存進去
            XCTAssertEqual(settings.lastHealthSync != nil, outcome.result == .ok || outcome.rejected.count == 2, "\(outcome.result)")
        }
    }

    func testMalformedBatchIsAnsweredWithItsOwnNumbers() async {
        var newer = batch(5, session: 9)
        newer[0] = 2
        for bytes in [broken(batch(5, session: 9)), newer] {
            session.send = { [unowned self] bytes, _ in
                XCTAssertEqual(bytes.first, 1, "開頭的版本固定是 1")
                if case .message(let message) = SyncMessage.decode(bytes) { sent.append(.init(message: message, device: phone)) }
                return true
            }
            await receive(bytes)
            XCTAssertEqual(commits.last, .init(sequence: 5, session: 9, result: .badMessage))
        }
        XCTAssertTrue(writer.calls.isEmpty)
    }

    func testUnknownSessionsAreNeverWritten() async {
        await receive(batch(3, session: 7))
        await receive(hello(7))
        await receive(batch(4, session: 8))
        await receive(batch(5, session: 7), from: other)
        session = start(write: writer.write) // App 重新啟動
        await receive(batch(6, session: 7))
        XCTAssertEqual(commits.map(\.result), Array(repeating: .sessionUnknown, count: 4))
        XCTAssertEqual(commits.map(\.sequence), [3, 4, 5, 6])
        XCTAssertEqual(commits.map(\.session), [7, 8, 7, 7])
        XCTAssertTrue(writer.calls.isEmpty)
    }

    /// 已經完成的再送一次時重新寫入、重新確認。真的 `HealthWriter` 給的識別碼相同，Apple 健康才不會重複
    func testBatchReceivedTwiceIsConfirmedTwiceWithTheSameIdentity() async {
        final class Store: HealthSaving {
            let isAvailable = true
            var identities: [[String]] = []
            func earliestPermittedSampleDate() -> Date { Date(timeIntervalSince1970: 0) }
            func save(_ objects: [HKObject]) async throws {
                identities.append(objects.compactMap { $0.metadata?[HKMetadataKeySyncIdentifier] as? String })
            }
        }
        let store = Store()
        session = start(write: HealthWriter(store: store, now: { self.now }).write)
        await receive(hello())
        for count in 1...2 {
            await receive(batch())
            await eventually { self.commits.count == count }
        }
        XCTAssertEqual(commits.map(\.result), [.ok, .ok])
        XCTAssertEqual(store.identities.count, 2)
        XCTAssertEqual(Set(store.identities.first ?? []).count, 3)
        XCTAssertEqual(store.identities.first, store.identities.last)
    }

    func testOtherMessagesAreIgnored() async {
        await receive(hello())
        let count = sent.count
        let ignored: [Data] = [
            Data(), Data([1]), Data(hello().prefix(7)), Data([1, 0x7F, 0, 0, 0, 0, 0, 0]), Data([9, 0x03, 1, 0, 7, 0, 0, 0, 5]),
            SyncMessage.helloOk(.init(session: 7, result: .ok, version: 1, minVersion: 1, maxVersion: 1, permissions: [.writable])).encoded(),
            SyncMessage.commit(.init(sequence: 1, session: 7, result: .ok)).encoded(), SyncMessage.syncNow(.init()).encoded(),
            broken(SyncMessage.commit(.init(sequence: 1, session: 7, result: .ok)).encoded()), broken(SyncMessage.syncNow(.init()).encoded())]
        for bytes in ignored { await receive(bytes) }
        XCTAssertEqual(sent.count, count)
        XCTAssertTrue(writer.calls.isEmpty)
    }

    // MARK: - 寫入很慢

    /// 剛開機時第一次寫入可能要 30 秒，手錶 10 秒就重送，最多送 4 次
    func testBatchResentWhileWritingIsWrittenAndConfirmedOnce() async {
        await receive(hello())
        for _ in 1...4 { await receive(batch()) }
        XCTAssertEqual(writer.calls.count, 1)
        XCTAssertTrue(commits.isEmpty)
        await writer.finish()
        XCTAssertEqual(commits.map(\.result), [.ok])
        XCTAssertEqual(writer.calls.count, 1)
    }

    /// NaN 不等於自己，用解碼後的物件比較會當成不同的一批
    func testResentBatchWithNaNIsStillTheSameBatch() async {
        await receive(hello())
        for _ in 1...3 { await receive(batch(bpm: .nan)) }
        await writer.finish(.init(result: .partial, rejected: [0, 1, 2]))
        XCTAssertEqual(writer.calls.count, 1)
        XCTAssertEqual(commits.count, 1)
    }

    func testFailedBatchCanBeSentAgain() async {
        await receive(hello())
        await receive(batch())
        await writer.finish(.init(result: .temporary))
        XCTAssertEqual(commits.map(\.result), [.temporary])
        await receive(batch())
        await writer.finish()
        XCTAssertEqual(commits.map(\.result), [.temporary, .ok])
        XCTAssertEqual(writer.calls.count, 2)
    }

    func testOnlyOneWriteRunsAndOnlyTheLatestBatchWaits() async {
        await receive(hello())
        for sequence in 1...4 { await receive(batch(UInt16(sequence))) }
        await receive(batch(1)) // 正在寫入的那一批又來一次，不能取代等待中的
        XCTAssertEqual(writer.sequences, [1])
        await writer.finish()
        XCTAssertEqual(writer.sequences, [1, 4])
        await writer.finish()
        XCTAssertEqual(commits.map(\.sequence), [1, 4])
        XCTAssertEqual(writer.mostAtOnce, 1)
    }

    /// 號碼相同也不行：舊的結果屬於上一次連線
    func testResultOfAnOldConnectionIsNotSentToTheNewOne() async {
        for number: UInt32 in [7, 8] {
            let before = commits.count, writes = writer.calls.count
            await receive(hello(7))
            await receive(batch(1, session: 7))
            session.unsubscribed(phone)
            session.subscribed(phone)
            await receive(hello(number))
            await receive(batch(1, session: number))
            XCTAssertEqual(writer.calls.count, writes + 1, "前一個寫入還沒結束")
            await writer.finish()
            XCTAssertEqual(commits.count, before)
            XCTAssertEqual(settings.lastHealthSync, now, "資料確實寫入了")
            XCTAssertEqual(writer.calls.count, writes + 2)
            await writer.finish(.init(result: .temporary))
            XCTAssertEqual(commits.dropFirst(before).map(\.result), [.temporary])
        }
        XCTAssertEqual(writer.mostAtOnce, 1)
    }

    func testNothingWaitingIsWrittenAfterTheSessionEnds() async {
        let endings: [() async -> Void] = [
            { self.session.unsubscribed(self.phone) }, { self.session.disconnectAll() }, { await self.receive(self.hello(8)) }]
        for end in endings {
            session.subscribed(phone)
            await receive(hello())
            await receive(batch(1))
            await receive(batch(2))
            await end()
            await writer.finish()
        }
        XCTAssertEqual(writer.sequences, [1, 1, 1])
        XCTAssertTrue(commits.isEmpty)
    }

    /// 還沒真的開始寫入就斷線
    func testWriteThatHasNotStartedIsSkippedWhenTheSessionEnds() async {
        await receive(hello())
        session.receive(batch(), from: phone)
        session.disconnectAll()
        await settle()
        XCTAssertTrue(writer.calls.isEmpty)
        // 之後仍然能寫入
        session.subscribed(phone)
        await receive(hello(8))
        await receive(batch(1, session: 8))
        await writer.finish()
        XCTAssertEqual(commits.map(\.result), [.ok])
    }

    func testAnotherDeviceDisconnectingChangesNothing() async {
        session.subscribed(other)
        await receive(hello())
        await receive(batch())
        session.unsubscribed(other)
        await writer.finish()
        XCTAssertEqual(commits.map(\.result), [.ok])
    }

    // MARK: - 確認手錶

    func testUnapprovedWatchIsShownUntilTheUserAgrees() async {
        let id = UUID()
        await receive(hello(1, versions: (2, 2), id: id))
        await receive(broken(hello(1, id: id)))
        XCTAssertNil(session.unapprovedWatch, "格式或版本不對時還不用確認")
        await receive(hello(1, id: id))
        let watch = WatchInfo(id: id, manufacturer: "Xiaomi", model: "Xiaomi Watch 5", appVersion: "1.0.13")
        XCTAssertEqual(session.unapprovedWatch, watch)
        XCTAssertEqual(settings.approvedWatches, [watchId])
        let count = sent.count
        session.approve(watch)
        XCTAssertNil(session.unapprovedWatch)
        XCTAssertEqual(settings.approvedWatches, [watchId, id])
        XCTAssertEqual(sent.dropFirst(count), [.init(message: .syncNow(.init()), device: phone)], "同意後直接開始同步")
        await receive(hello(2, id: id))
        XCTAssertEqual(helloResults.last, .ok)
    }

    /// 按下的瞬間畫面可能已經換成另一支，只能同意使用者看到的那一支
    func testApprovingKeepsAnotherWatchUnapproved() async throws {
        let first = UUID(), second = UUID()
        await receive(hello(1, id: first))
        let shown = try XCTUnwrap(session.unapprovedWatch)
        await receive(hello(2, id: second))
        XCTAssertEqual(session.status, .needsApproval)
        session.approve(shown)
        XCTAssertEqual(settings.approvedWatches, [watchId, first])
        XCTAssertEqual(session.status, .needsApproval, "畫面上的這一支還在等")
        XCTAssertEqual(syncNows, [], "這個裝置現在是另一支手錶")
        XCTAssertEqual(session.unapprovedWatch?.id, second)
    }

    // MARK: - 同意後直接開始同步

    private var syncNows: [UUID] {
        sent.compactMap { if case .syncNow = $0.message { $0.device } else { nil } }
    }

    /// 讓一支還沒同意過的手錶送來 HELLO，返回畫面上會顯示的內容
    private func unapproved(_ id: UUID = UUID(), number: UInt32 = 8, from device: UUID) async throws -> WatchInfo {
        await receive(hello(number, id: id), from: device)
        return try XCTUnwrap(session.unapprovedWatch)
    }

    func testApprovingAsksOnlyThatWatch() async throws {
        await receive(hello(pending: 0))
        session.subscribed(other)
        let watch = try await unapproved(from: other)
        XCTAssertEqual(session.status, .needsApproval, "前一支已經同步完")
        XCTAssertEqual(syncNows, [])
        session.approve(watch)
        XCTAssertEqual(syncNows, [other], "只請剛同意的那一支")
        XCTAssertEqual(session.status, .waitingForWatch)
        session.approve(watch)
        XCTAssertEqual(syncNows, [other], "連按兩下只送一次")
        timers.advance(74)
        XCTAssertEqual(session.status, .waitingForWatch)
        permission.status = .sharingDenied
        await receive(hello(9, id: watch.id, pending: 5), from: other)
        XCTAssertEqual(session.status, .cannotWrite)
        XCTAssertNil(session.unapprovedWatch, "不會又要求同意")
        permission.status = .sharingAuthorized
        await receive(hello(10, id: watch.id, pending: 5), from: other)
        XCTAssertEqual(helloResults, [.ok, .watchNotApproved, .ok, .ok])
        XCTAssertEqual(session.status, .syncing(remaining: 5))
        XCTAssertNil(session.unapprovedWatch)
    }

    func testApprovedWatchThatNeverAnswers() async throws {
        session.approve(try await unapproved(from: phone))
        timers.advance(75)
        XCTAssertEqual(session.status, .noResponse)
    }

    /// 前一支已經同步完，剛同意的這一支失敗時，不能一直顯示正在等它
    func testFailureAfterApprovingIsShown() async throws {
        await receive(hello(pending: 0))
        session.subscribed(other)
        let watch = try await unapproved(from: other)
        session.approve(watch)
        await receive(hello(9, id: watch.id, time: 0), from: other)
        XCTAssertEqual(session.status, .incomplete)
    }

    func testApprovingADisconnectedWatchWaitsForTheNextConnection() async throws {
        let watch = try await unapproved(from: phone)
        session.unsubscribed(phone)
        session.approve(watch)
        XCTAssertEqual(settings.approvedWatches, [watchId, watch.id])
        XCTAssertEqual(syncNows, [])
        XCTAssertEqual(session.status, .nextConnection)
    }

    /// 別支手錶連著，不代表同意的這一支會回應
    func testApprovingADisconnectedWatchWhileAnotherIsConnected() async throws {
        await receive(hello(pending: 0))
        session.subscribed(other)
        let watch = try await unapproved(from: other)
        session.unsubscribed(other)
        XCTAssertEqual(session.status, .nextConnection, "現在按「同意」也不會馬上開始")
        session.approve(watch)
        XCTAssertEqual(syncNows, [])
        XCTAssertEqual(session.status, .nextConnection)
        timers.advance(1000)
        XCTAssertEqual(session.status, .nextConnection)
        session.subscribed(other)
        XCTAssertNil(session.status)
        await receive(hello(9, id: watch.id), from: other)
        XCTAssertEqual(session.status, .syncing(remaining: 100))
    }

    /// 這時畫面說的是另一支，不能讓人以為剛同意的這一支也同步完了
    func testApprovingADisconnectedWatchAfterAnotherFinished() async throws {
        session.subscribed(other)
        let watch = try await unapproved(from: other)
        session.unsubscribed(other)
        await receive(hello(pending: 0))
        XCTAssertEqual(session.status, .upToDate)
        session.approve(watch)
        XCTAssertEqual(session.status, .nextConnection)
        XCTAssertEqual(syncNows, [])
    }

    /// 連回來了，但還沒送新的 HELLO：它已經連著，不能說要等下次連線
    func testApprovingAWatchThatCameBack() async throws {
        session.subscribed(other)
        let watch = try await unapproved(from: other)
        for reconnect in [{ self.session.unsubscribed(self.other) }, { self.session.disconnectAll() }] {
            settings.approvedWatches = [watchId]
            sent = []
            reconnect()
            session.subscribed(other)
            session.approve(watch)
            XCTAssertEqual(syncNows, [other])
            XCTAssertEqual(session.status, .waitingForWatch)
        }
    }

    /// 訂閱已經取消、HELLO 才送達：它收不到我們的回覆，等於沒有連線
    func testApprovingAWatchThatNeverSubscribed() async throws {
        session.approve(try await unapproved(from: other))
        XCTAssertEqual(syncNows, [])
        XCTAssertEqual(session.status, .nextConnection)
    }

    func testDisconnectingAfterApprovingStopsWaiting() async throws {
        session.subscribed(other)
        session.approve(try await unapproved(from: other))
        XCTAssertEqual(session.status, .waitingForWatch)
        session.unsubscribed(phone)
        XCTAssertEqual(session.status, .waitingForWatch, "與另一支無關")
        session.subscribed(phone)
        session.unsubscribed(other)
        XCTAssertEqual(session.status, .nextConnection)
    }

    /// 一次只處理一支。請另一支開始，會取代正在進行的工作階段
    func testApprovingNeverInterruptsAnotherSync() async throws {
        session.subscribed(other)
        await receive(hello(pending: 10))
        let first = try await unapproved(from: other)
        timers.advance(70)
        session.approve(first)
        XCTAssertEqual(session.status, .syncing(remaining: 10))
        timers.advance(5)
        XCTAssertEqual(session.status, .noResponse, "也不能延長等待")

        await receive(hello(pending: 10))
        await receive(batch(1, remaining: 7))
        let second = try await unapproved(from: other)
        session.approve(second)
        XCTAssertEqual(session.status, .syncing(remaining: 10), "正在寫入")
        // 寫入期間又收到格式錯誤的一批，狀態變了，但寫入還沒有結束
        await receive(broken(batch(2, remaining: 7)))
        XCTAssertEqual(session.status, .incomplete)
        let third = try await unapproved(from: other)
        session.approve(third)
        XCTAssertEqual(session.status, .incomplete)

        XCTAssertEqual(syncNows, [])
        XCTAssertEqual(settings.approvedWatches, [watchId, first.id, second.id, third.id])
        await writer.finish()
        XCTAssertEqual(commits.last, .init(sequence: 1, session: 7, result: .ok, rejected: []))
        XCTAssertEqual(session.status, .syncing(remaining: 7))
        XCTAssertEqual(sent.last?.device, phone)
    }

    /// 沒有連線的那一支也一樣，不能蓋掉另一支的進度
    func testApprovingADisconnectedWatchKeepsAnotherWatchsProgress() async throws {
        session.subscribed(other)
        let watch = try await unapproved(from: other)
        session.unsubscribed(other)
        await receive(hello(pending: 10))
        session.approve(watch)
        XCTAssertEqual(session.status, .syncing(remaining: 10))
        XCTAssertEqual(syncNows, [])
    }

    /// 沒有真的送出，就不能顯示正在等
    func testApprovingWithoutBeingAbleToSend() async throws {
        let watch = try await unapproved(from: phone)
        session.send = { _, _ in false }
        session.approve(watch)
        XCTAssertNil(session.status)
        XCTAssertEqual(settings.approvedWatches, [watchId, watch.id])
    }

    /// 同意的那一支不在，但另一支連著而且也在等同意
    func testApprovingADisconnectedWatchKeepsAskingAboutAnother() async throws {
        let first = try await unapproved(from: phone)
        session.subscribed(other)
        let second = try await unapproved(from: other)
        session.unsubscribed(phone)
        session.approve(first)
        XCTAssertEqual(session.unapprovedWatch, second)
        XCTAssertEqual(session.status, .needsApproval)
    }

    // MARK: - 立即同步與狀態

    func testSyncNowWithoutAWatchSendsNothing() async {
        session.unsubscribed(phone)
        XCTAssertEqual(session.status, .nextConnection)
        session.syncNow()
        XCTAssertTrue(sent.isEmpty)
        XCTAssertEqual(session.status, .nextConnection)
        timers.advance(100)
        XCTAssertEqual(session.status, .nextConnection)
    }

    func testSyncNowAsksEverySubscribedWatch() async {
        XCTAssertNil(session.status, "已連線、還沒有同步過")
        session.subscribed(other)
        session.syncNow()
        XCTAssertEqual(Set(sent.map(\.device)), [phone, other])
        XCTAssertEqual(sent.map(\.message), [.syncNow(.init(sequence: 0, session: 0)), .syncNow(.init(sequence: 0, session: 0))])
        XCTAssertEqual(session.status, .waitingForWatch)
        timers.advance(74)
        XCTAssertEqual(session.status, .waitingForWatch)
        timers.advance(1)
        XCTAssertEqual(session.status, .noResponse)
    }

    /// 送給全部時，其中一支離開不影響等待
    func testSyncNowKeepsWaitingWhenOneWatchLeaves() async {
        session.syncNow()
        session.subscribed(other)
        session.unsubscribed(phone)
        XCTAssertEqual(session.status, .waitingForWatch)
    }

    func testStatusFollowsTheSync() async {
        session.syncNow()
        await receive(hello(pending: 10))
        XCTAssertEqual(session.status, .syncing(remaining: 10))
        await receive(batch(1, remaining: 7))
        XCTAssertEqual(session.status, .syncing(remaining: 10))
        await writer.finish()
        XCTAssertEqual(session.status, .syncing(remaining: 7))
        await receive(batch(2, remaining: 0, count: 7))
        XCTAssertEqual(session.status, .syncing(remaining: 7), "還沒確認")
        await writer.finish(.init(result: .partial, rejected: [1]))
        XCTAssertEqual(session.status, .upToDate)
        timers.advance(1000)
        XCTAssertEqual(session.status, .upToDate)
    }

    func testNothingPendingIsUpToDate() async {
        await receive(hello(pending: 0))
        XCTAssertEqual(session.status, .upToDate)
        await receive(hello(8, pending: .max))
        XCTAssertEqual(session.status, .syncing(remaining: Int(UInt32.max)))
        await receive(batch(1, session: 8, remaining: .max))
        XCTAssertEqual(session.status, .syncing(remaining: Int(UInt32.max) + 3))
    }

    /// 重送的 HELLO 帶著當初的筆數，不能把進度往回撥
    func testRepeatedHelloKeepsTheProgress() async {
        await receive(hello(pending: 10))
        await receive(batch(1, remaining: 7))
        await writer.finish()
        await receive(hello(pending: 10))
        XCTAssertEqual(session.status, .syncing(remaining: 7))
        await receive(batch(2, remaining: 0, count: 7))
        await writer.finish()
        await receive(hello(pending: 10))
        XCTAssertEqual(session.status, .upToDate)
    }

    func testFailuresAreShownAsIncomplete() async {
        permission.status = .sharingDenied
        await receive(hello(1, pending: 0))
        XCTAssertEqual(session.status, .cannotWrite, "沒有寫入權限")
        permission.status = .notDetermined
        await receive(hello(2))
        XCTAssertEqual(session.status, .cannotWrite)
        permission.status = .sharingAuthorized
        await receive(hello(3))
        XCTAssertEqual(session.status, .syncing(remaining: 100))
        await receive(hello(4, time: 0))
        XCTAssertEqual(session.status, .incomplete)
        await receive(hello(5))
        await receive(batch(1, session: 5, remaining: 4))
        await writer.finish(.init(result: .temporary))
        XCTAssertEqual(session.status, .incomplete)
        await receive(hello(6))
        await receive(broken(batch(1, session: 6)))
        XCTAssertEqual(session.status, .incomplete)
        timers.advance(1000)
        XCTAssertEqual(session.status, .incomplete)
    }

    /// 除了等使用者同意與不能寫入，其他原因都要看手錶
    func testOnlyReasonsOnThisPageAreExplained() async {
        await receive(hello(1, versions: (2, 2)))
        XCTAssertEqual(session.status, .incomplete)
        await receive(hello(2, id: UUID()))
        XCTAssertEqual(session.status, .needsApproval)
        await receive(broken(hello(3)))
        XCTAssertEqual(session.status, .incomplete)
        permission.isAvailable = false
        await receive(hello(4))
        XCTAssertEqual(session.status, .incomplete)
    }

    /// 同步到一半才被關掉權限
    func testPermissionLostWhileWriting() async {
        for (index, result) in [SyncResult.permissionDenied, .permissionNotAsked].enumerated() {
            await receive(hello(UInt32(index + 1)))
            await receive(batch(1, session: UInt32(index + 1)))
            await writer.finish(.init(result: result))
            XCTAssertEqual(session.status, .cannotWrite)
            XCTAssertEqual(commits.last?.result, result)
        }
    }

    /// 權限之後允許了，畫面會說可以同步，所以這個狀態不能留到下一次連線或同步
    func testCannotWriteNeverOutlivesTheConnection() async {
        func refuse() async {
            permission.status = .sharingDenied
            await receive(hello(.random(in: 1...9999)))
            XCTAssertEqual(session.status, .cannotWrite)
            permission.status = .sharingAuthorized
        }
        await refuse()
        session.unsubscribed(phone)
        XCTAssertEqual(session.status, .nextConnection)
        session.subscribed(phone)
        XCTAssertNil(session.status)
        await refuse()
        session.subscribed(other)
        session.unsubscribed(phone)
        XCTAssertNil(session.status, "別支還連著")
        session.subscribed(phone)
        await refuse()
        session.syncNow()
        XCTAssertEqual(session.status, .waitingForWatch)
        await receive(hello(10_000, pending: 0))
        XCTAssertEqual(session.status, .upToDate)
    }

    /// 手錶收到 SESSION_UNKNOWN 會自己重新 HELLO，不必請使用者去看手錶
    func testUnknownSessionKeepsShowingSyncing() async {
        await receive(batch(1, session: 9, remaining: 5))
        XCTAssertEqual(commits.last?.result, .sessionUnknown)
        XCTAssertEqual(session.status, .syncing(remaining: 8))
        timers.advance(75)
        XCTAssertEqual(session.status, .noResponse)
    }

    /// 另一支手錶的失敗不能蓋掉正在同步的狀態，也不能延長等待
    func testAnotherWatchDoesNotChangeTheStatus() async {
        session.subscribed(other)
        await receive(hello(pending: 10))
        timers.advance(70)
        for bytes in [hello(8, id: UUID()), broken(hello(8)), batch(1, session: 8), broken(batch(1, session: 8))] {
            await receive(bytes, from: other)
            XCTAssertEqual(session.status, .syncing(remaining: 10))
        }
        XCTAssertNotNil(session.unapprovedWatch)
        timers.advance(5)
        XCTAssertEqual(session.status, .noResponse)
    }

    /// 等待由最後一次收到訊息或寫入完成算起，寫入期間不算沒有回應
    func testNoResponseIsCountedFromTheLastActivity() async {
        session.syncNow()
        timers.advance(74)
        await receive(hello())
        timers.advance(74)
        XCTAssertEqual(session.status, .syncing(remaining: 100))
        await receive(batch(remaining: 5))
        timers.advance(500)
        XCTAssertEqual(session.status, .syncing(remaining: 8), "正在寫入")
        await writer.finish()
        timers.advance(74)
        XCTAssertEqual(session.status, .syncing(remaining: 5))
        timers.advance(1)
        XCTAssertEqual(session.status, .noResponse)
        // 遲到的訊息仍然算數
        await receive(batch(2, remaining: 0))
        await writer.finish()
        XCTAssertEqual(session.status, .upToDate)
    }

    /// 前一次連線的寫入還沒結束時按下，也不能說沒有回應
    func testOldWriteStillRunningIsNotNoResponse() async {
        await receive(hello())
        await receive(batch())
        session.unsubscribed(phone)
        session.subscribed(phone)
        XCTAssertNil(session.status)
        session.syncNow()
        timers.advance(200)
        XCTAssertEqual(session.status, .waitingForWatch)
        await writer.finish()
        XCTAssertEqual(session.status, .waitingForWatch)
        timers.advance(75)
        XCTAssertEqual(session.status, .noResponse)
    }

    func testSyncNowDuringASyncKeepsShowingProgress() async {
        await receive(hello(pending: 10))
        timers.advance(70)
        session.syncNow()
        XCTAssertEqual(sent.last?.message, .syncNow(.init()))
        XCTAssertEqual(session.status, .syncing(remaining: 10))
        timers.advance(74)
        XCTAssertEqual(session.status, .syncing(remaining: 10))
        // 沒有真的送出，就不重新計算
        session.send = { _, _ in false }
        session.syncNow()
        timers.advance(1)
        XCTAssertEqual(session.status, .noResponse)
        session.syncNow()
        XCTAssertEqual(session.status, .noResponse, "沒有送出就不能顯示正在等")
    }

    func testDisconnectingNeverLeavesProgressOnScreen() async {
        session.syncNow()
        session.unsubscribed(phone)
        XCTAssertEqual(session.status, .nextConnection)
        session.subscribed(phone)
        XCTAssertNil(session.status)
        await receive(hello())
        session.disconnectAll()
        XCTAssertEqual(session.status, .nextConnection)
        // 還有另一支連著
        session.subscribed(phone)
        session.subscribed(other)
        await receive(hello())
        session.unsubscribed(phone)
        XCTAssertNil(session.status)
        // 斷線後才送達的訊息
        session.unsubscribed(other)
        await receive(batch())
        await receive(hello())
        XCTAssertEqual(session.status, .nextConnection)
    }

    func testDefaultTimerFiresAndCanBeCancelled() async {
        var fired: [Int] = []
        let kept = SyncSession.after(.milliseconds(20)) { fired.append(1) }
        SyncSession.after(.milliseconds(10)) { fired.append(2) }.cancel()
        await eventually { !fired.isEmpty }
        XCTAssertEqual(fired, [1])
        kept.cancel()
    }
}

/// 讓主執行緒上已經排好的工作都做完
@MainActor func settle() async {
    for _ in 0..<20 { await Task.yield() }
}

@MainActor func eventually(_ condition: () -> Bool) async {
    for _ in 0..<2000 where !condition() { try? await Task.sleep(for: .milliseconds(1)) }
    XCTAssertTrue(condition(), "等不到")
}
