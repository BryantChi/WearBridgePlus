import Combine
import Foundation
import HealthKit
import os

/// 健康同步在 iPhone 這一端的流程：檢查手錶的 HELLO，把每一批心率寫進 Apple 健康，**寫入有結果之後才回覆**。
///
/// 只處理 bytes 與裝置的識別碼，不接觸藍牙，藍牙在 `HealthSyncLink`。
/// 訊息含有心率與時間，log 只能記類型、結果碼、筆數與長度，不能寫出整個物件。
@MainActor
final class SyncSession: ObservableObject {
    enum Status: Equatable {
        /// 沒有手錶訂閱回覆，要等下次連線
        case nextConnection
        case waitingForWatch
        case syncing(remaining: Int)
        case upToDate
        case noResponse
        /// 手錶連著，但使用者還沒同意接收它的資料
        case needsApproval
        /// 上次手錶要同步時，心率不能寫入 Apple 健康。之後可能已經允許了，要不要請使用者再試由畫面決定
        case cannotWrite
        /// 其他原因，手錶上會說明
        case incomplete
    }

    typealias Write = (SyncMessage.HeartRateBatch, WatchInfo) async -> HealthWriteOutcome
    typealias Schedule = (Duration, @escaping @MainActor () -> Void) -> AnyCancellable

    /// nil 代表手錶已經連上，但還沒有同步過，沒有狀態可以說明
    @Published private(set) var status: Status? = .nextConnection
    /// 最近一支使用者還沒確認過的手錶
    @Published private(set) var unapprovedWatch: WatchInfo?

    /// 送給一個裝置。返回是否已送出或排進佇列
    var send: (Data, UUID) -> Bool = { _, _ in false }
    /// 丟掉還沒送給這個裝置的回覆
    var discardReplies: (UUID) -> Void = { _ in }

    /// 用物件本身判斷是不是同一次同步，不能只比號碼：重新連線後，號碼有可能剛好相同
    private final class Session {
        let device: UUID
        let number: UInt32
        let watch: WatchInfo

        init(device: UUID, number: UInt32, watch: WatchInfo) {
            self.device = device
            self.number = number
            self.watch = watch
        }
    }

    private struct Upload {
        let session: Session
        /// 用來認出重送。不能比較解碼後的內容：心率可能是 NaN，而 NaN 不等於自己
        let bytes: Data
        let batch: SyncMessage.HeartRateBatch
    }

    private static let logger = Logger(subsystem: "com.wearos.ancsbridge", category: "HealthSync")
    private static let version: UInt8 = 1
    private static let clockTolerance: TimeInterval = 5 * 60
    /// 手錶送出 HELLO 前，可能先花 10 秒請系統送出資料，再等 60 秒讓路給通知
    private static let responseTimeout = Duration.seconds(75)

    private let settings: SettingsStore
    private let store: HealthAuthorizing
    private let write: Write
    private let now: () -> Date
    private let schedule: Schedule

    private var subscribers: Set<UUID> = []
    /// 目前的狀態說的是哪一個裝置。nil 代表不屬於特定的一支，例如「立即同步」會送給全部
    private var statusDevice: UUID?
    /// 每個裝置最近一次送來、還沒同意的手錶識別碼。同意後才知道要請哪個裝置開始。
    /// 斷線時不清掉：連回來時裝置的識別碼不變，可能在送出新的 HELLO 之前就按了「同意」
    private var unapprovedDevices: [UUID: UUID] = [:]
    private var current: Session?
    /// 同時只有一個。剛開機時一次寫入可能要 30 秒，手錶 10 秒就會重送
    private var writing: Upload?
    private var waiting: Upload?
    private var timeout: AnyCancellable?

    init(settings: SettingsStore, store: HealthAuthorizing = HKHealthStore(), write: @escaping Write = HealthWriter().write,
         now: @escaping () -> Date = Date.init, schedule: @escaping Schedule = SyncSession.after) {
        self.settings = settings
        self.store = store
        self.write = write
        self.now = now
        self.schedule = schedule
    }

    // MARK: - 連線

    func subscribed(_ device: UUID) {
        subscribers.insert(device)
        if status == .nextConnection { show(nil) }
    }

    func unsubscribed(_ device: UUID) {
        subscribers.remove(device)
        if current?.device == device { replaceSession(with: nil) }
        if subscribers.isEmpty { return show(nil) }
        guard statusDevice == device else { return }
        switch status {
        // 別支手錶還連著，但要等的是這一支
        case .waitingForWatch, .needsApproval: show(.nextConnection, for: device)
        case .syncing, .cannotWrite: show(nil)
        default: break
        }
    }

    /// 藍牙關閉，或使用者關閉了開關
    func disconnectAll() {
        subscribers = []
        replaceSession(with: nil)
        show(nil)
    }

    /// 等待中的那一批屬於舊的工作階段，不再寫入。已經開始的會寫完，但結果不送出
    private func replaceSession(with session: Session?) {
        current = session
        waiting = nil
    }

    // MARK: - 收到訊息

    func receive(_ bytes: Data, from device: UUID) {
        switch SyncMessage.decode(bytes) {
        case .message(.hello(let hello)): answer(hello, number: hello.session, from: device)
        case .malformed(let header?) where header.type == .hello: answer(nil, number: header.session, from: device)
        case .message(.heartRateBatch(let batch)): receive(batch, bytes, from: device)
        case .malformed(let header?) where header.type == .heartRateBatch:
            commit(header.sequence, header.session, .init(result: .badMessage), to: device)
            if !isAnotherWatchSyncing(device) { show(.incomplete, for: device) }
        default:
            // 不認得的類型來自較新的版本；其他的不該由手錶送來
            Self.logger.info("Ignored a message, \(bytes.count) bytes")
        }
    }

    /// 另一支手錶的狀態，不能蓋掉正在同步的那一支。已經同步完的不算，雖然它的工作階段還在
    /// - Parameter device: nil 代表要問的那一支沒有連線
    private func isAnotherWatchSyncing(_ device: UUID?) -> Bool {
        if let current, current.device == device { return false }
        if case .syncing = status, statusDevice != device { return true }
        // 寫入期間收到格式錯誤的訊息時，狀態已經不是正在同步，但還欠它一次確認
        return current != nil && (writing?.session === current || waiting != nil)
    }

    /// - Parameter hello: 格式錯誤時是 nil
    private func answer(_ hello: SyncMessage.Hello?, number: UInt32, from device: UUID) {
        let result = hello.map(check) ?? .badMessage
        if result == .watchNotApproved { unapprovedDevices[device] = hello?.watchId }
        // 手錶 10 秒沒有收到回覆就會重送。不能當成新的同步，否則正在寫入的那一批就得不到確認
        let isRepeated = current?.device == device && current?.number == number
        if !isRepeated {
            discardReplies(device)
            if result == .ok, let hello {
                replaceSession(with: Session(device: device, number: number, watch: WatchInfo(hello)))
            } else if current?.device == device {
                // 手錶已經放棄舊的工作階段
                replaceSession(with: nil)
            }
        }
        let permission = permission()
        Self.logger.info("Hello: result \(result.rawValue), permission \(permission.rawValue), \(hello?.pending ?? 0) pending")
        _ = send(SyncMessage.helloOk(.init(
            session: number, result: result, version: result == .ok ? Self.version : 0, minVersion: Self.version, maxVersion: Self.version,
            permissions: result == .ok ? [permission] : [])).encoded(), device)

        guard !isAnotherWatchSyncing(device) else { return }
        if result == .watchNotApproved { return show(.needsApproval, for: device) }
        guard result == .ok, let hello else { return show(.incomplete, for: device) }
        guard permission == .writable else { return show(.cannotWrite, for: device) }
        switch status {
        // 重送的 HELLO 帶著當初的筆數，進度不能往回
        case .syncing where isRepeated: restartTimeout()
        case .upToDate where isRepeated: break
        default: show(hello.pending == 0 ? .upToDate : .syncing(remaining: Int(hello.pending)), for: device)
        }
    }

    /// 前一項不過就不看後面。權限不在這裡：它不用結果碼表示
    private func check(_ hello: SyncMessage.Hello) -> SyncResult {
        guard hello.minVersion <= Self.version, hello.maxVersion >= Self.version else { return .versionUnsupported }
        guard settings.approvedWatches.contains(hello.watchId) else {
            unapprovedWatch = WatchInfo(hello)
            return .watchNotApproved
        }
        guard store.isAvailable else { return .healthUnavailable }
        // 先算好上下限再比較。手錶時間可能是任何 64 位元數值，拿來加減會溢位而閃退
        let earliest = milliseconds(now().addingTimeInterval(-Self.clockTolerance))
        let latest = milliseconds(now().addingTimeInterval(Self.clockTolerance))
        guard hello.watchTime >= earliest, hello.watchTime <= latest else { return .clockSkew }
        return .ok
    }

    private func milliseconds(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000).rounded()) }

    /// 使用者隨時可以更改，所以每次都重新讀取
    private func permission() -> SyncPermission {
        switch store.authorizationStatus(for: HKQuantityType(.heartRate)) {
        case .sharingAuthorized: .writable
        case .sharingDenied: .denied
        default: .notAsked
        }
    }

    private func receive(_ batch: SyncMessage.HeartRateBatch, _ bytes: Data, from device: UUID) {
        let progress = Status.syncing(remaining: Int(batch.remaining) + batch.samples.count)
        guard let current, current.device == device, current.number == batch.session else {
            commit(batch.sequence, batch.session, .init(result: .sessionUnknown), to: device)
            // 手錶會自己重新 HELLO，所以仍然算是正在同步
            if !isAnotherWatchSyncing(device) { show(progress, for: device) }
            return
        }
        if let writing, writing.session === current, writing.bytes == bytes {
            // 寫完會送出一次確認，手錶就能得到正確的結果
            Self.logger.info("Batch received again while writing, \(bytes.count) bytes")
            return
        }
        // 只留最新的一批：手錶會重送沒有得到確認的
        waiting = Upload(session: current, bytes: bytes, batch: batch)
        show(progress, for: device)
        writeNext()
    }

    // MARK: - 寫入

    private func writeNext() {
        guard writing == nil, let next = waiting else { return }
        waiting = nil
        writing = next
        restartTimeout()
        Task {
            // 還沒開始就斷線的不用寫
            let outcome = next.session === current ? await write(next.batch, next.session.watch) : nil
            finish(next, outcome)
        }
    }

    private func finish(_ upload: Upload, _ outcome: HealthWriteOutcome?) {
        writing = nil
        restartTimeout()
        if let outcome {
            let isStored = outcome.result == .ok || outcome.result == .partial
            // 斷線了也要更新，因為資料確實寫入了
            if isStored, outcome.rejected.count < upload.batch.samples.count { settings.lastHealthSync = now() }
            if upload.session === current {
                commit(upload.batch.sequence, upload.session.number, outcome, to: upload.session.device)
                // 還有一批在等的話，已經顯示它的進度了
                if waiting == nil { show(Self.status(after: outcome.result, remaining: Int(upload.batch.remaining)), for: upload.session.device) }
            }
        }
        writeNext()
    }

    private static func status(after result: SyncResult, remaining: Int) -> Status {
        switch result {
        case .ok, .partial: remaining == 0 ? .upToDate : .syncing(remaining: remaining)
        case .permissionDenied, .permissionNotAsked: .cannotWrite
        default: .incomplete
        }
    }

    private func commit(_ sequence: UInt16, _ session: UInt32, _ outcome: HealthWriteOutcome, to device: UUID) {
        Self.logger.info("Commit: result \(outcome.result.rawValue), \(outcome.rejected.count) rejected")
        _ = send(SyncMessage.commit(.init(sequence: sequence, session: session, result: outcome.result, rejected: outcome.rejected)).encoded(), device)
    }

    // MARK: - 使用者的操作

    /// 只同意畫面上顯示的那一支，也只請那一支開始同步
    func approve(_ watch: WatchInfo) {
        if unapprovedWatch?.id == watch.id { unapprovedWatch = nil }
        // 連按兩下時，第二次不用再送
        guard settings.approvedWatches.insert(watch.id).inserted else { return }
        let device = subscribers.first { unapprovedDevices[$0] == watch.id }
        // 一次只處理一支，現在請它開始會打斷另一支。等它下次自己同步，或使用者按「立即同步」
        guard !isAnotherWatchSyncing(device) else { return }
        guard let device else {
            // 還有另一支連著的在等同意時，畫面上問的是那一支
            if status != .needsApproval { show(.nextConnection) }
            return
        }
        // 沒有送出時，原本的「等你同意」已經不對了
        if !requestSync(from: [device], for: device) { show(nil) }
    }

    func syncNow() { requestSync(from: subscribers) }

    /// - Parameter device: 等待的狀態說的是哪一個裝置，見 `statusDevice`
    /// - Returns: 是否至少送出一則
    @discardableResult
    private func requestSync(from devices: Set<UUID>, for device: UUID? = nil) -> Bool {
        let message = SyncMessage.syncNow(.init()).encoded()
        let sent = devices.filter { send(message, $0) }.count
        Self.logger.info("Sync now: sent to \(sent) of \(devices.count)")
        guard sent > 0 else { return false }
        if case .syncing = status {
            // 手錶正在同步時會忽略 SYNC_NOW，不會重新 HELLO
            restartTimeout()
        } else {
            show(.waitingForWatch, for: device)
        }
        return true
    }

    // MARK: - 狀態

    /// - Parameter device: 狀態說的是哪一個裝置。它沒有連線時，不管別支有沒有連著，都要等下次連線
    private func show(_ new: Status?, for device: UUID? = nil) {
        let isConnected = device.map(subscribers.contains) ?? !subscribers.isEmpty
        status = isConnected ? new : .nextConnection
        statusDevice = device
        restartTimeout()
    }

    /// 正在寫入時手錶是在等我們，不能算它沒有回應
    private func restartTimeout() {
        timeout = nil
        guard writing == nil else { return }
        switch status {
        case .waitingForWatch, .syncing: timeout = schedule(Self.responseTimeout) { [weak self] in self?.timedOut() }
        default: break
        }
    }

    private func timedOut() { show(.noResponse, for: statusDevice) }

    nonisolated static func after(_ delay: Duration, _ action: @escaping @MainActor () -> Void) -> AnyCancellable {
        let task = Task { @MainActor in
            try? await Task.sleep(for: delay)
            if !Task.isCancelled { action() }
        }
        return AnyCancellable { task.cancel() }
    }
}

private extension WatchInfo {
    init(_ hello: SyncMessage.Hello) {
        self.init(id: hello.watchId, manufacturer: hello.manufacturer, model: hello.model, appVersion: hello.appVersion)
    }
}
