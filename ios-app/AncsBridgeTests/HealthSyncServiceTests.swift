import Combine
import CoreBluetooth
import HealthKit
import XCTest
@testable import AncsBridge

/// 服務的內容、收發與佇列，以及切換開關時真正送給系統的動作。藍牙是假的，`CBMutableService` 是真的。
@MainActor
final class HealthSyncServiceTests: XCTestCase {

    private final class FakeCentral: SyncCentral {
        let identifier = UUID()
        var maximumUpdateValueLength = 509
    }

    private struct FakeWrite: AttributeWrite {
        var characteristic: CBCharacteristic
        var offset = 0
        var value: Data?
        var sender: any SyncCentral
    }

    private final class FakeServer: HealthSyncServer {
        private(set) var added: [CBMutableService] = [], removed: [CBMutableService] = []
        private(set) var sent: [(message: DecodedSyncMessage, characteristic: CBMutableCharacteristic, centrals: [UUID])] = []
        private(set) var attempts = 0
        /// 佇列還放得下幾則
        var room = Int.max

        func add(_ service: CBMutableService) { added.append(service) }
        func remove(_ service: CBMutableService) { removed.append(service) }
        func notify(_ value: Data, for characteristic: CBMutableCharacteristic, to centrals: [any SyncCentral]) -> Bool {
            attempts += 1
            guard room > 0 else { return false }
            room -= 1
            sent.append((SyncMessage.decode(value), characteristic, centrals.map(\.identifier)))
            return true
        }

        var sessions: [UInt32] {
            sent.compactMap { if case .message(.helloOk(let ok)) = $0.message { ok.session } else { nil } }
        }
        var commits: [UInt16] {
            sent.compactMap { if case .message(.commit(let commit)) = $0.message { commit.sequence } else { nil } }
        }
    }

    private struct AlwaysAllowed: HealthAuthorizing {
        let isAvailable = true
        func authorizationStatus(for type: HKObjectType) -> HKAuthorizationStatus { .sharingAuthorized }
        func requestAuthorization(toShare: Set<HKSampleType>, read: Set<HKObjectType>) async throws {}
    }

    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private let watchId = UUID()
    private let server = FakeServer()
    private let watch = FakeCentral(), other = FakeCentral()
    private var outcome = HealthWriteOutcome(result: .ok)
    private var writes = 0
    private var suite: String!
    private var settings: SettingsStore!
    private var link: HealthSyncLink!

    override func setUp() async throws {
        suite = "HealthSyncServiceTests-\(UUID().uuidString)"
        settings = SettingsStore(defaults: UserDefaults(suiteName: suite)!)
        settings.approvedWatches = [watchId]
        link = makeLink()
    }

    override func tearDown() async throws { UserDefaults().removePersistentDomain(forName: suite) }

    private func makeLink() -> HealthSyncLink {
        let session = SyncSession(settings: settings, store: AlwaysAllowed(), write: { [unowned self] _, _ in write() },
                                  now: { self.now }, schedule: { _, _ in AnyCancellable {} })
        let link = HealthSyncLink(settings: settings, session: session)
        link.server = server
        return link
    }

    private func write() -> HealthWriteOutcome {
        writes += 1
        return outcome
    }

    /// 開關已打開、藍牙可用、手錶已訂閱
    private func connect() {
        settings.writeToHealth = true
        link.bluetoothOn(servicesRemoved: true)
        for central in [watch, other] { XCTAssertTrue(link.subscribed(central, to: reply)) }
    }

    private let upload = CBMutableCharacteristic(type: BLEConstants.healthUploadUUID, properties: [], value: nil, permissions: [])
    private let reply = CBMutableCharacteristic(type: BLEConstants.healthReplyUUID, properties: [], value: nil, permissions: [])
    private let quickReply = CBMutableCharacteristic(type: BLEConstants.quickReplyCharacteristicUUID, properties: [], value: nil, permissions: [])

    private func hello(_ session: UInt32) -> Data {
        SyncMessage.hello(.init(session: session, minVersion: 1, maxVersion: 1, kinds: 1, watchId: watchId, watchTime: 1_800_000_000_000,
                                pending: 5, manufacturer: "", model: "", appVersion: "")).encoded()
    }

    private func batch(_ sequence: UInt16, session: UInt32) -> Data {
        SyncMessage.heartRateBatch(.init(sequence: sequence, session: session, remaining: 0, zone: nil,
                                         samples: [.init(time: 1_799_999_999_000, bpm: 60)])).encoded()
    }

    /// 返回藍牙回應；沒有回應時是空的
    @discardableResult
    private func write(_ values: Data..., from central: FakeCentral? = nil, offset: Int = 0) async -> [CBATTError.Code] {
        var responses: [CBATTError.Code] = []
        _ = link.receive(values.map { FakeWrite(characteristic: upload, offset: offset, value: $0, sender: central ?? watch) }) { responses.append($1) }
        await settle()
        return responses
    }

    // MARK: - 服務的內容

    func testCharacteristicsMatchTheWatchAndRequireEncryption() throws {
        let health = HealthSyncService()
        XCTAssertEqual(health.service.uuid.uuidString, "57F3378D-898A-496F-8B8D-2DBC41DE98ED")
        XCTAssertTrue(health.service.isPrimary)
        XCTAssertEqual(health.service.characteristics?.map(\.uuid.uuidString),
                       ["A017EB87-32C3-4DB5-88EC-521636034D0A", "F4E05060-5235-49D9-9C50-8DDE5C34ED30"])
        // 手錶用免回應寫入；需回應的也支援，實機上不可靠時只改手錶就能換回來
        XCTAssertEqual(health.upload.properties, [.write, .writeWithoutResponse])
        XCTAssertEqual(health.upload.permissions, [.writeEncryptionRequired])
        // 與通話狀態相同的訂閱方式，手錶已經在用
        XCTAssertEqual(health.reply.properties, [.notifyEncryptionRequired])
        XCTAssertTrue(CompanionService().callState.properties.contains(.notifyEncryptionRequired))
        XCTAssertTrue(health.reply.permissions.isDisjoint(with: [.readable, .writeable]))
    }

    private func service(_ upload: (CBCharacteristicProperties, CBAttributePermissions)?,
                         _ reply: (CBCharacteristicProperties, CBAttributePermissions)?) -> CBMutableService {
        let service = CBMutableService(type: BLEConstants.healthServiceUUID, primary: true)
        service.characteristics = [(BLEConstants.healthUploadUUID, upload), (BLEConstants.healthReplyUUID, reply)].compactMap { id, content in
            content.map { CBMutableCharacteristic(type: id, properties: $0.0, value: nil, permissions: $0.1) }
        }
        return service
    }

    func testOnlyACompleteEncryptedServiceIsReused() {
        let current = HealthSyncService()
        XCTAssertTrue(HealthSyncService(restoring: current.service)?.reply === current.reply)
        let upload: (CBCharacteristicProperties, CBAttributePermissions) = ([.write, .writeWithoutResponse], [.writeEncryptionRequired])
        let reply: (CBCharacteristicProperties, CBAttributePermissions) = ([.notifyEncryptionRequired], [])
        XCTAssertNotNil(HealthSyncService(restoring: service(upload, reply)))
        let unusable = [
            service(nil, reply), service(upload, nil), service(nil, nil),
            service(([.write, .writeWithoutResponse], [.writeable]), reply),
            service(([.write, .writeWithoutResponse], [.writeable, .writeEncryptionRequired]), reply),
            service(([.write], [.writeEncryptionRequired]), reply), service(([.writeWithoutResponse], [.writeEncryptionRequired]), reply),
            service(upload, ([.notify], [])), service(upload, ([.notify, .notifyEncryptionRequired], [])),
            service(upload, ([.read, .notifyEncryptionRequired], [.readable]))]
        for (index, service) in unusable.enumerated() { XCTAssertNil(HealthSyncService(restoring: service), "\(index)") }
    }

    // MARK: - 收到寫入

    func testEveryWriteIsAnsweredOnceWithoutWaitingForHealthKit() async {
        connect()
        var responses: [CBATTError.Code] = []
        let accepted = link.receive([FakeWrite(characteristic: upload, value: hello(7), sender: watch)]) { responses.append($1) }
        XCTAssertEqual(accepted, true)
        XCTAssertEqual(responses, [.success])
        _ = link.receive([FakeWrite(characteristic: upload, value: batch(1, session: 7), sender: watch)]) { responses.append($1) }
        XCTAssertEqual(responses, [.success, .success])
        XCTAssertEqual(writes, 0, "這時還沒開始寫入")
        await settle()
        XCTAssertEqual(server.commits, [1])
        // 同一次回呼有兩則時也只回應一次，兩則都處理
        let two = await write(hello(8), batch(2, session: 8))
        XCTAssertEqual(two, [.success])
        XCTAssertEqual(server.commits, [1, 2])
        let empty = await write(Data())
        XCTAssertEqual(empty, [.success])
    }

    func testFragmentsAreRefusedAsAWhole() async {
        connect()
        var responses: [CBATTError.Code] = []
        let writes = [FakeWrite(characteristic: upload, value: hello(7), sender: watch),
                      FakeWrite(characteristic: upload, offset: 20, value: hello(8), sender: watch)]
        XCTAssertEqual(link.receive(writes) { responses.append($1) }, false)
        XCTAssertEqual(responses, [.invalidOffset])
        XCTAssertTrue(server.sent.isEmpty)
    }

    func testOtherCharacteristicsAreLeftToTheCompanionService() {
        connect()
        XCTAssertNil(link.receive([FakeWrite(characteristic: quickReply, offset: 3, value: Data(), sender: watch)]) { _, _ in XCTFail("不該回應") })
        XCTAssertFalse(link.subscribed(watch, to: CompanionService().callState))
        XCTAssertFalse(link.unsubscribed(watch, from: CompanionService().callState))
        XCTAssertNil(link.session.status, "還是連著")
    }

    // MARK: - 送出

    func testRepliesGoOnlyToTheSender() async {
        connect()
        await write(hello(7), from: other)
        await write(batch(1, session: 7), from: other)
        XCTAssertEqual(server.sent.map(\.centrals), [[other.identifier], [other.identifier]])
        XCTAssertTrue(server.sent.allSatisfy { $0.characteristic === server.added.first?.characteristics?.last })
    }

    /// 傳入 nil 會送給所有訂閱的裝置
    func testSystemCallNamesTheReceivers() {
        let system = FakePeripheralManager()
        let characteristic = HealthSyncService().reply
        XCTAssertTrue(system.notify(Data([1]), for: characteristic, to: []))
        XCTAssertEqual(system.updates.count, 1)
        XCTAssertNotNil(system.updates.first?.centrals)
        XCTAssertTrue(system.updates.first?.characteristic === characteristic)
    }

    func testReplyThatDoesNotFitIsNotSent() async {
        connect()
        watch.maximumUpdateValueLength = 13 // HELLO_OK 是 14 bytes
        await write(hello(7))
        XCTAssertEqual(server.attempts, 0)
        watch.maximumUpdateValueLength = 14
        await write(hello(7))
        XCTAssertEqual(server.sessions, [7])
    }

    func testRepliesWaitInOrderWhileTheQueueIsFull() async {
        connect()
        await write(hello(7))
        server.room = 0
        await write(batch(1, session: 7))
        await write(batch(2, session: 7))
        XCTAssertEqual(server.commits, [])
        XCTAssertEqual(server.attempts, 2, "已經知道滿了，等系統通知再試")
        server.room = 1
        link.readyToSend()
        XCTAssertEqual(server.commits, [1])
        // 又滿了，新的排在後面
        await write(batch(3, session: 7))
        server.room = .max
        link.readyToSend()
        XCTAssertEqual(server.commits, [1, 2, 3])
        await write(batch(4, session: 7))
        XCTAssertEqual(server.commits, [1, 2, 3, 4])
        link.readyToSend()
        XCTAssertEqual(server.commits, [1, 2, 3, 4], "不能重複送出")
    }

    func testOldRepliesAreDroppedForANewSession() async {
        connect()
        await write(hello(7))
        server.room = 0
        await write(batch(1, session: 7))
        await write(hello(3), from: other)
        await write(hello(8), from: other)
        await write(hello(9))
        server.room = .max
        link.readyToSend()
        XCTAssertEqual(server.commits, [])
        XCTAssertEqual(server.sessions, [7, 8, 9])
    }

    func testRepliesAreDroppedWhenTheWatchLeaves() async {
        connect()
        await write(hello(7))
        server.room = 0
        await write(batch(1, session: 7))
        XCTAssertTrue(link.unsubscribed(watch, from: reply))
        XCTAssertTrue(link.subscribed(watch, to: reply))
        server.room = .max
        link.readyToSend()
        XCTAssertEqual(server.commits, [])
        await write(batch(1, session: 7))
        XCTAssertEqual(writes, 1, "工作階段已經失效")
    }

    /// 藍牙關閉後不會再有「可以送了」的通知，不能一直等下去
    func testFullQueueIsForgottenWhenBluetoothTurnsOff() async {
        connect()
        server.room = 0
        await write(hello(7))
        link.bluetoothOff(servicesRemoved: false)
        XCTAssertEqual(link.session.status, .nextConnection)
        server.room = .max
        link.bluetoothOn(servicesRemoved: false)
        XCTAssertTrue(link.subscribed(watch, to: reply))
        await write(hello(8))
        XCTAssertEqual(server.sessions, [8])
    }

    // 佇列滿了之後手錶斷線，Apple 沒有說明系統還會不會通知「可以送了」。以下都是沒有補通知的情況

    /// 第一則就送不出去，之後佇列有空間了，但系統沒有通知
    private func fillQueueWithoutNotice() async {
        connect()
        server.room = 0
        await write(hello(7))
        XCTAssertEqual(server.attempts, 1)
        server.room = .max
    }

    func testReconnectedWatchIsAnsweredWithoutANotice() async {
        await fillQueueWithoutNotice()
        XCTAssertTrue(link.unsubscribed(watch, from: reply))
        XCTAssertTrue(link.subscribed(watch, to: reply))
        await write(hello(8))
        await write(batch(1, session: 8))
        XCTAssertEqual(server.sessions, [8])
        XCTAssertEqual(server.commits, [1])
        link.readyToSend()
        XCTAssertEqual(server.sent.count, 2, "通知晚到也不能重複送出")
    }

    /// 重新連線時，不確定系統會不會再呼叫訂閱或取消訂閱
    func testNewSessionIsAnsweredWithoutAnySubscriptionCallback() async {
        await fillQueueWithoutNotice()
        await write(hello(8))
        XCTAssertEqual(server.sessions, [8])
        link.readyToSend()
        XCTAssertEqual(server.sent.count, 1)
    }

    func testSubscribingAgainSendsWhatIsWaiting() async {
        await fillQueueWithoutNotice()
        XCTAssertTrue(link.subscribed(watch, to: reply))
        XCTAssertEqual(server.sessions, [7])
        link.readyToSend()
        XCTAssertEqual(server.sent.count, 1)
    }

    /// 依序是：watch 的 HELLO_OK、other 的 HELLO_OK 與 COMMIT、watch 的 COMMIT
    private func fillQueueWithTwoWatches() async {
        connect()
        server.room = 0
        await write(hello(3))
        await write(hello(8), from: other)
        await write(batch(1, session: 8), from: other)
        await write(batch(2, session: 3))
        XCTAssertEqual(server.attempts, 2, "只有兩個新的 HELLO 會試")
    }

    private func assertOnlyTheOtherWatchWasAnswered(line: UInt = #line) {
        XCTAssertEqual(server.sent.map(\.centrals), [[other.identifier], [other.identifier]], line: line)
        XCTAssertEqual(server.sessions, [8], line: line)
        guard case .message(.commit(let commit)) = server.sent.last?.message else { return XCTFail("順序不對", line: line) }
        XCTAssertEqual(commit.sequence, 1, line: line)
    }

    func testLeavingWatchLetsTheOtherOneContinue() async {
        await fillQueueWithTwoWatches()
        server.room = .max
        XCTAssertTrue(link.unsubscribed(watch, from: reply))
        assertOnlyTheOtherWatchWasAnswered()
        link.readyToSend()
        assertOnlyTheOtherWatchWasAnswered()
    }

    /// 排在別的手錶後面的舊回覆，離開時要一起丟掉，不能送進下一次連線
    func testRepliesQueuedBehindAnotherWatchAreDroppedWhenTheWatchLeaves() async {
        await fillQueueWithTwoWatches()
        XCTAssertTrue(link.unsubscribed(watch, from: reply))
        XCTAssertTrue(link.subscribed(watch, to: reply))
        XCTAssertTrue(server.sent.isEmpty, "佇列還是滿的")
        server.room = .max
        link.readyToSend()
        assertOnlyTheOtherWatchWasAnswered()
        await write(hello(4))
        XCTAssertEqual(server.sessions, [8, 4])
        XCTAssertEqual(server.sent.count, 3)
    }

    func testRetryKeepsTheQueueWhenItIsStillFull() async {
        await fillQueueWithTwoWatches()
        XCTAssertTrue(link.unsubscribed(watch, from: reply))
        XCTAssertEqual(server.attempts, 3, "只再試一次")
        XCTAssertTrue(server.sent.isEmpty)
        server.room = .max
        link.readyToSend()
        assertOnlyTheOtherWatchWasAnswered()
    }

    func testNewSessionDoesNotJumpTheQueue() async {
        await fillQueueWithTwoWatches()
        server.room = 2
        await write(hello(4))
        assertOnlyTheOtherWatchWasAnswered()
        server.room = .max
        link.readyToSend()
        XCTAssertEqual(server.sessions, [8, 4])
        XCTAssertEqual(server.sent.count, 3)
    }

    func testSyncNowReachesTheSubscribedWatches() {
        connect()
        XCTAssertTrue(link.unsubscribed(other, from: reply))
        link.session.syncNow()
        XCTAssertEqual(server.sent.map(\.message), [.message(.syncNow(.init()))])
        XCTAssertEqual(server.sent.map(\.centrals), [[watch.identifier]])
    }

    // MARK: - 開關

    func testServiceFollowsTheSwitch() {
        link.bluetoothOn(servicesRemoved: true)
        XCTAssertTrue(server.added.isEmpty)
        settings.writeToHealth = true
        settings.writeToHealth = true
        XCTAssertEqual(server.added.map(\.uuid), [BLEConstants.healthServiceUUID])
        settings.writeToHealth = false
        XCTAssertEqual(server.removed, server.added)
        settings.writeToHealth = true
        XCTAssertEqual(server.added.count, 2)
        XCTAssertEqual(server.removed.count, 1)
    }

    func testSwitchChangedWhileBluetoothIsOffWaits() {
        settings.writeToHealth = true
        XCTAssertTrue(server.added.isEmpty)
        link.bluetoothOn(servicesRemoved: true)
        XCTAssertEqual(server.added.count, 1)
        link.bluetoothOff(servicesRemoved: false)
        settings.writeToHealth = false
        XCTAssertTrue(server.removed.isEmpty)
        link.bluetoothOn(servicesRemoved: false)
        XCTAssertEqual(server.removed, server.added)
    }

    func testTurningOffEndsTheSyncAndIgnoresLateMessages() async {
        connect()
        await write(hello(7))
        _ = link.receive([FakeWrite(characteristic: upload, value: batch(1, session: 7), sender: watch)]) { _, _ in }
        settings.writeToHealth = false
        await settle()
        XCTAssertEqual(server.commits, [])
        XCTAssertEqual(link.session.status, .nextConnection)
        // 交回給原本的處理方式
        let late = await write(hello(8))
        XCTAssertEqual(late, [])
        XCTAssertFalse(link.subscribed(watch, to: reply))
        XCTAssertEqual(server.sessions, [7])
    }

    /// 藍牙重設後系統會清空服務；只是關閉再打開則不會
    func testServiceIsAddedAgainOnlyAfterTheSystemClearedIt() {
        connect()
        link.bluetoothOff(servicesRemoved: false)
        link.bluetoothOn(servicesRemoved: false)
        XCTAssertEqual(server.added.count, 1)
        link.bluetoothOff(servicesRemoved: true)
        link.bluetoothOn(servicesRemoved: false)
        XCTAssertEqual(server.added.count, 2)
        XCTAssertTrue(server.removed.isEmpty)
    }

    // MARK: - 還原

    func testRestoredServiceIsReusedWithItsSubscribers() async {
        settings.writeToHealth = true
        let restored = HealthSyncService()
        link.restore([CompanionService().service, restored.service]) { [watch] in
            XCTAssertTrue($0.service === restored.service)
            return [watch]
        }
        link.bluetoothOn(servicesRemoved: false)
        XCTAssertTrue(server.added.isEmpty)
        XCTAssertTrue(server.removed.isEmpty)
        XCTAssertNil(link.session.status, "手錶已經訂閱")
        link.session.syncNow()
        XCTAssertEqual(server.sent.map(\.centrals), [[watch.identifier]])
        XCTAssertTrue(server.sent.first?.characteristic === restored.reply)
    }

    func testRestoredServiceIsRemovedWhenTheSwitchIsOff() {
        let restored = HealthSyncService()
        link.restore([restored.service]) { _ in XCTFail("不沿用"); return [] }
        XCTAssertTrue(server.removed.isEmpty, "藍牙還沒開啟時不能下指令")
        link.bluetoothOn(servicesRemoved: false)
        XCTAssertEqual(server.removed, [restored.service])
        XCTAssertTrue(server.added.isEmpty)
    }

    func testUnencryptedRestoredServiceIsReplaced() {
        settings.writeToHealth = true
        let old = service(([.write, .writeWithoutResponse], [.writeable]), ([.notify], []))
        link.restore([old])
        link.bluetoothOn(servicesRemoved: false)
        XCTAssertEqual(server.removed, [old])
        XCTAssertEqual(server.added.count, 1)
        XCTAssertFalse(server.added.first === old)
    }

    /// companion 不能沿用時，現有的程式會移除所有服務，還原的健康服務也不在了
    func testRestoredServiceIsAddedAgainAfterEverythingWasRemoved() {
        settings.writeToHealth = true
        let restored = HealthSyncService()
        link.restore([restored.service]) { [watch] _ in [watch] }
        link.bluetoothOn(servicesRemoved: true)
        XCTAssertTrue(server.removed.isEmpty)
        XCTAssertEqual(server.added.count, 1)
        XCTAssertFalse(server.added.first === restored.service)
        XCTAssertEqual(link.session.status, .nextConnection)
    }

    // MARK: - PeripheralManager 送給系統的動作

    /// 只記錄動作，不接觸系統
    private final class FakePeripheralManager: CBPeripheralManager {
        var current = CBManagerState.poweredOn
        private(set) var actions: [String] = []
        private(set) var updates: [(characteristic: CBMutableCharacteristic, centrals: [CBCentral]?)] = []
        /// 佇列還放得下幾則
        var room = Int.max

        override var state: CBManagerState { current }
        /// 系統是不是還在廣播
        var isOnAir = false
        override var isAdvertising: Bool { isOnAir }
        override func startAdvertising(_ advertisementData: [String: Any]?) { actions.append("advertise") }
        override func stopAdvertising() { actions.append("stop advertising") }
        override func add(_ service: CBMutableService) { actions.append("add \(name(service))") }
        override func remove(_ service: CBMutableService) { actions.append("remove \(name(service))") }
        override func removeAllServices() { actions.append("remove all") }
        override func updateValue(_ value: Data, for characteristic: CBMutableCharacteristic, onSubscribedCentrals centrals: [CBCentral]?) -> Bool {
            guard room > 0 else { return false }
            room -= 1
            updates.append((characteristic, centrals))
            return true
        }

        private func name(_ service: CBMutableService) -> String {
            service.uuid == BLEConstants.healthServiceUUID ? "health" : service.uuid == BLEConstants.companionServiceUUID ? "companion" : "?"
        }
    }

    private let system = FakePeripheralManager()

    private func manager(enabled: Bool) -> PeripheralManager {
        settings.writeToHealth = enabled
        settings.autoAdvertise = true
        return PeripheralManager(settingsStore: settings, peripheralManager: system)
    }

    private func change(_ manager: PeripheralManager, to state: CBManagerState) {
        system.current = state
        manager.peripheralManagerDidUpdateState(system)
    }

    func testNothingChangesForTheSystemWhileTheSwitchIsOff() {
        let manager = manager(enabled: false)
        change(manager, to: .poweredOn)
        change(manager, to: .poweredOff)
        change(manager, to: .poweredOn)
        XCTAssertEqual(system.actions, ["remove all", "add companion", "advertise", "advertise"])
    }

    func testSwitchTouchesOnlyTheHealthService() {
        let manager = manager(enabled: false)
        change(manager, to: .poweredOn)
        manager.settingsStore.writeToHealth = true
        manager.settingsStore.writeToHealth = false
        manager.settingsStore.writeToHealth = true
        XCTAssertEqual(system.actions, ["remove all", "add companion", "advertise", "add health", "remove health", "add health"])
    }

    func testHealthServiceIsAddedAfterTheCompanionService() {
        change(manager(enabled: true), to: .poweredOn)
        XCTAssertEqual(system.actions, ["remove all", "add companion", "add health", "advertise"])
    }

    func testBluetoothResetAddsTheHealthServiceAgain() {
        let manager = manager(enabled: true)
        change(manager, to: .poweredOn)
        change(manager, to: .resetting)
        change(manager, to: .poweredOn)
        XCTAssertEqual(system.actions, ["remove all", "add companion", "add health", "advertise",
                                        "remove all", "add companion", "add health", "advertise"])
    }

    /// 低於 `.poweredOff` 的狀態都會清空系統裡的服務（CBPeripheralManager.h）
    private let clearingStates: [CBManagerState] = [.unknown, .resetting, .unsupported, .unauthorized]

    func testEveryClearingStateAddsBothServicesOnceInOrder() {
        let manager = manager(enabled: true)
        let added = ["remove all", "add companion", "add health", "advertise"]
        change(manager, to: .poweredOn)
        for state in clearingStates {
            change(manager, to: state)
            change(manager, to: .poweredOn)
        }
        XCTAssertEqual(system.actions, Array(repeating: added, count: 5).flatMap { $0 })
        // 連續幾次，中間也關閉過，結果相同
        (clearingStates + [.poweredOff, .resetting, .poweredOff]).forEach { change(manager, to: $0) }
        change(manager, to: .poweredOn)
        XCTAssertEqual(system.actions, Array(repeating: added, count: 6).flatMap { $0 })
    }

    func testBluetoothResetAddsOnlyTheCompanionServiceWhileTheSwitchIsOff() {
        let manager = manager(enabled: false)
        change(manager, to: .poweredOn)
        change(manager, to: .resetting)
        change(manager, to: .poweredOn)
        XCTAssertEqual(system.actions, ["remove all", "add companion", "advertise", "remove all", "add companion", "advertise"])
    }

    func testTurningBluetoothOffAndOnKeepsBothServices() {
        let manager = manager(enabled: true)
        change(manager, to: .poweredOn)
        change(manager, to: .poweredOff)
        change(manager, to: .poweredOn)
        XCTAssertEqual(system.actions, ["remove all", "add companion", "add health", "advertise", "advertise"])
    }

    func testRestoredServicesClearedBeforeBluetoothTurnsOnAreAddedAgain() {
        let manager = manager(enabled: true)
        manager.peripheralManager(system, willRestoreState: [
            CBPeripheralManagerRestoredStateServicesKey: [HealthSyncService().service, CompanionService().service]])
        change(manager, to: .resetting)
        change(manager, to: .poweredOn)
        XCTAssertEqual(system.actions, ["remove all", "add companion", "add health", "advertise"])
    }

    func testCallStateIsNotSentUntilTheCompanionServiceIsBack() throws {
        let manager = manager(enabled: true)
        let callStateChanged = try XCTUnwrap(manager.callStateObserver.onCallStateChanged)
        change(manager, to: .poweredOn)
        callStateChanged(BLEConstants.callStateRinging)
        XCTAssertEqual(system.updates.count, 1)
        change(manager, to: .resetting)
        callStateChanged(BLEConstants.callStateActive)
        XCTAssertEqual(system.updates.count, 1, "特徵值已經不在系統裡")
        change(manager, to: .poweredOn)
        callStateChanged(BLEConstants.callStateEnded)
        XCTAssertEqual(system.updates.map(\.characteristic.uuid), Array(repeating: BLEConstants.callStateCharacteristicUUID, count: 2))
        XCTAssertFalse(system.updates.first?.characteristic === system.updates.last?.characteristic, "要送到重新加入的那一個")
    }

    // MARK: 廣播狀態

    private var advertisements: Int { system.actions.filter { $0 == "advertise" }.count }

    /// 藍牙已開啟、沒有自動廣播，由使用者在「新增手錶」頁開始
    private func advertisingManager() -> PeripheralManager {
        let manager = manager(enabled: false)
        settings.autoAdvertise = false
        change(manager, to: .poweredOn)
        startAdvertising(manager)
        return manager
    }

    private func startAdvertising(_ manager: PeripheralManager, line: UInt = #line) {
        let before = system.actions
        manager.startAdvertising()
        XCTAssertEqual(system.actions, before + ["advertise"], "只能送出一次", line: line)
        manager.peripheralManagerDidStartAdvertising(system, error: nil)
        XCTAssertTrue(manager.isAdvertising, line: line)
    }

    /// 一般關閉與會清空服務的狀態，廣播都停了
    func testAdvertisingIsOffUntilStartedAgainAfterBluetoothStops() {
        let manager = advertisingManager()
        for state in clearingStates + [.poweredOff] {
            let started = advertisements
            change(manager, to: state)
            XCTAssertFalse(manager.isAdvertising, "\(state.rawValue)")
            change(manager, to: .poweredOn)
            XCTAssertFalse(manager.isAdvertising, "\(state.rawValue)")
            XCTAssertEqual(advertisements, started, "不能自己開始廣播：\(state.rawValue)")
            startAdvertising(manager)
        }
    }

    func testAutomaticAdvertisingStartsOnceAfterBluetoothStops() {
        let manager = manager(enabled: false)
        for (index, state) in (clearingStates + [.poweredOff, .poweredOff]).enumerated() {
            change(manager, to: .poweredOn)
            XCTAssertEqual(advertisements, index + 1)
            manager.peripheralManagerDidStartAdvertising(system, error: nil)
            XCTAssertTrue(manager.isAdvertising)
            change(manager, to: state)
            XCTAssertFalse(manager.isAdvertising, "\(state.rawValue)")
        }
    }

    func testRestoredAdvertisingIsKept() {
        for isAutomatic in [false, true] {
            let manager = manager(enabled: false)
            settings.autoAdvertise = isAutomatic
            system.isOnAir = true
            restore(manager, [CompanionService().service])
            XCTAssertTrue(manager.isAdvertising)
            XCTAssertEqual(system.actions, [], "已經在廣播，不用再開始")
        }
    }

    func testRestoredAdvertisingIsOffWhenBluetoothIsResetFirst() {
        let manager = manager(enabled: false)
        settings.autoAdvertise = false
        system.isOnAir = true
        manager.peripheralManager(system, willRestoreState: [CBPeripheralManagerRestoredStateServicesKey: [CompanionService().service]])
        XCTAssertTrue(manager.isAdvertising)
        system.isOnAir = false
        change(manager, to: .resetting)
        change(manager, to: .poweredOn)
        XCTAssertFalse(manager.isAdvertising)
    }

    private func restore(_ manager: PeripheralManager, _ services: [CBMutableService]) {
        manager.peripheralManager(system, willRestoreState: [CBPeripheralManagerRestoredStateServicesKey: services])
        change(manager, to: .poweredOn)
    }

    func testBothRestoredServicesAreReused() {
        restore(manager(enabled: true), [HealthSyncService().service, CompanionService().service])
        XCTAssertEqual(system.actions, ["advertise"])
    }

    func testRestoredServicesAreJudgedSeparately() {
        restore(manager(enabled: false), [HealthSyncService().service, CompanionService().service])
        XCTAssertEqual(system.actions, ["remove health", "advertise"])
    }

    /// 只有健康服務能沿用。順序錯的話，健康服務會跟著一起被移除
    func testHealthServiceIsAddedLastWhenTheCompanionServiceCannotBeReused() {
        restore(manager(enabled: true), [HealthSyncService().service])
        XCTAssertEqual(system.actions, ["remove all", "add companion", "add health", "advertise"])
    }

    func testNoticeFromTheSystemSendsWhatIsWaitingOnce() {
        let manager = manager(enabled: true)
        change(manager, to: .poweredOn)
        XCTAssertTrue(manager.healthLink.subscribed(watch, to: reply))
        system.room = 0
        manager.healthLink.session.syncNow()
        system.room = .max
        XCTAssertTrue(system.updates.isEmpty)
        manager.peripheralManagerIsReady(toUpdateSubscribers: system)
        XCTAssertEqual(system.updates.map(\.characteristic.uuid), [BLEConstants.healthReplyUUID])
        manager.peripheralManagerIsReady(toUpdateSubscribers: system)
        XCTAssertEqual(system.updates.count, 1)
    }

    func testViewsUseTheSameSettingsAndSession() {
        let manager = manager(enabled: true)
        change(manager, to: .poweredOn)
        XCTAssertEqual(manager.healthLink.session.status, .nextConnection)
        XCTAssertTrue(manager.settingsStore === settings)
    }

    /// 接到另一份的話，畫面照樣能開、按鈕也能按，只是手錶的進度永遠不會出現
    func testHealthPageUsesTheSessionOfTheConnection() {
        let manager = manager(enabled: true)
        let page = manager.healthSettingsView()
        XCTAssertTrue(page.sync === manager.healthLink.session)
        XCTAssertTrue(page.settings === settings)
    }
}
