import Foundation
import HealthKit
import os

/// `HealthWriter` 用到的 HealthKit 功能。測試換成假的，因為沒有簽章時無法真的寫入
protocol HealthSaving {
    var isAvailable: Bool { get }
    func earliestPermittedSampleDate() -> Date
    /// 沒有丟出錯誤才代表已經存好
    func save(_ objects: [HKObject]) async throws
}

extension HKHealthStore: HealthSaving {
    var isAvailable: Bool { Self.isHealthDataAvailable() }
}

struct WatchInfo: Equatable {
    /// 手錶第一次開啟同步時產生的亂數，不是藍牙位址或序號
    var id: UUID
    var manufacturer: String
    var model: String
    var appVersion: String
}

struct HealthWriteOutcome: Equatable {
    var result: SyncResult
    /// 被拒收的是那一批的第幾筆，由 0 開始、由小到大。只有 `.partial` 會有
    var rejected: [UInt8] = []
}

/// 把手錶量到的一批心率寫進 Apple 健康。
///
/// HealthKit 遇到不能接受的時間或時區會直接結束 App，Swift 攔不到，手錶下次又會送來同一批。
/// 所以每一筆都要**先檢查，再建立 HealthKit 物件**。
struct HealthWriter {
    private static let logger = Logger(subsystem: "com.wearos.ancsbridge", category: "HealthWriter")
    private static let perMinute = HKUnit.count().unitDivided(by: .minute())
    /// 手錶的時鐘可以比 iPhone 快多少
    private static let clockTolerance: TimeInterval = 5 * 60

    var store: HealthSaving = HKHealthStore()
    var now: () -> Date = Date.init

    func write(_ batch: SyncMessage.HeartRateBatch, from watch: WatchInfo) async -> HealthWriteOutcome {
        let start = ContinuousClock.now
        let outcome = await checkAndSave(batch, from: watch)
        // 只記結果碼、筆數與花費時間。batch 含有心率與時間，不能寫進 log
        let milliseconds = Int((ContinuousClock.now - start) / .milliseconds(1))
        Self.logger.info("Heart rate write: result \(outcome.result.rawValue), \(batch.samples.count) samples, \(outcome.rejected.count) rejected, \(milliseconds) ms")
        return outcome
    }

    private func checkAndSave(_ batch: SyncMessage.HeartRateBatch, from watch: WatchInfo) async -> HealthWriteOutcome {
        guard store.isAvailable else { return .init(result: .healthUnavailable) }

        // 上下限先換算成毫秒，不拿收到的時間去加減：它可能是任何 64 位元數值，會溢位
        let earliest = max(0, milliseconds(store.earliestPermittedSampleDate(), .up))
        let latest = milliseconds(now().addingTimeInterval(Self.clockTolerance), .down)
        let zone = knownTimeZone(batch.zone)
        let device = HKDevice(name: "WearBridge", manufacturer: watch.manufacturer, model: watch.model, hardwareVersion: nil,
                              firmwareVersion: nil, softwareVersion: watch.appVersion, localIdentifier: nil, udiDeviceIdentifier: nil)

        var accepted: [(position: UInt8, sample: HKQuantitySample)] = []
        var rejected: [UInt8] = []
        // 一批最多 255 筆（格式的筆數是 1 byte），所以位置放得進 UInt8
        for (index, sample) in batch.samples.enumerated() {
            let position = UInt8(index)
            // HealthKit 不檢查心率的數值，0 與負數都照收
            if sample.time >= earliest, sample.time <= latest, sample.bpm.isFinite, sample.bpm > 0 {
                accepted.append((position, healthSample(sample, zone: zone, watch: watch, device: device)))
            } else {
                rejected.append(position)
            }
        }

        if !accepted.isEmpty {
            switch await save(accepted.map(\.sample)) {
            case .saved: break
            case .failed(let result): return .init(result: result)
            case .invalid:
                // 整批重送也不會成功，會一直卡在這一批，所以逐筆找出存不進去的。已經存好的靠相同的識別碼避免重複
                for (position, sample) in accepted {
                    switch await save([sample]) {
                    case .saved: break
                    case .invalid: rejected.append(position)
                    case .failed(let result): return .init(result: result)
                    }
                }
            }
        }
        return rejected.isEmpty ? .init(result: .ok) : .init(result: .partial, rejected: rejected.sorted())
    }

    private enum SaveResult {
        case saved
        /// 內容不被接受，重送也不會成功
        case invalid
        case failed(SyncResult)
    }

    private func save(_ samples: [HKQuantitySample]) async -> SaveResult {
        do {
            try await store.save(samples)
            return .saved
        } catch let error as HKError {
            switch error.code {
            case .errorInvalidArgument: return .invalid
            case .errorAuthorizationDenied: return .failed(.permissionDenied)
            case .errorAuthorizationNotDetermined: return .failed(.permissionNotAsked)
            default: return .failed(.temporary)
            }
        } catch {
            return .failed(.temporary)
        }
    }

    private func healthSample(_ sample: HeartRateSample, zone: String?, watch: WatchInfo, device: HKDevice) -> HKQuantitySample {
        let date = Date(timeIntervalSince1970: Double(sample.time) / 1000)
        var metadata: [String: Any] = [
            // 重送時靠它避免重複。第一次寫入後就不能再改寫法，否則會被當成不同的資料
            HKMetadataKeySyncIdentifier: "wearbridge/hr-bg/\(watch.id.uuidString)/\(sample.time)",
            // 背景心率存下後不會修改，所以固定是 1
            HKMetadataKeySyncVersion: 1
        ]
        metadata[HKMetadataKeyTimeZone] = zone
        return HKQuantitySample(type: HKQuantityType(.heartRate), quantity: HKQuantity(unit: Self.perMinute, doubleValue: sample.bpm),
                                start: date, end: date, device: device, metadata: metadata)
    }

    /// 不認得的時區寫進 HealthKit 會讓 App 閃退，當成不知道
    private func knownTimeZone(_ name: String?) -> String? {
        // 先檢查字元：`TimeZone(identifier:)` 本身遇到 `GMT+08:Z0`、`GMT+08.a3` 這類名稱也會閃退
        guard let name, name.utf8.allSatisfy(isTimeZoneCharacter), TimeZone(identifier: name) != nil else { return nil }
        return name
    }

    private func isTimeZoneCharacter(_ byte: UInt8) -> Bool {
        switch byte {
        case UInt8(ascii: "A")...UInt8(ascii: "Z"), UInt8(ascii: "a")...UInt8(ascii: "z"), UInt8(ascii: "0")...UInt8(ascii: "9"),
             UInt8(ascii: "/"), UInt8(ascii: "_"), UInt8(ascii: "+"), UInt8(ascii: "-"): true
        default: false
        }
    }

    private func milliseconds(_ date: Date, _ rule: FloatingPointRoundingRule) -> Int64 {
        Int64((date.timeIntervalSince1970 * 1000).rounded(rule))
    }
}
