import HealthKit
import XCTest
@testable import AncsBridge

/// 只有 `save` 是假的，`HKQuantitySample` 與 `HKDevice` 都是真的：HealthKit 遇到不能接受的時間或時區會直接結束 App，
/// 換成假的物件就測不出來。數值都是虛構的。
final class HealthWriterTests: XCTestCase {

    private final class FakeStore: HealthSaving {
        var isAvailable = true
        var earliest = Date(timeIntervalSince1970: 0)
        /// 每次 `save` 收到的內容
        private(set) var calls: [[HKQuantitySample]] = []
        /// 依「第幾次呼叫、內容」決定錯誤，nil 代表成功
        var failure: (Int, [HKQuantitySample]) -> Error? = { _, _ in nil }

        func earliestPermittedSampleDate() -> Date { earliest }

        func save(_ objects: [HKObject]) async throws {
            let samples = objects.compactMap { $0 as? HKQuantitySample }
            XCTAssertEqual(samples.count, objects.count, "只能寫入 HKQuantitySample")
            calls.append(samples)
            if let error = failure(calls.count, samples) { throw error }
        }
    }

    private let watch = WatchInfo(id: UUID(uuidString: "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0")!,
                                  manufacturer: "Xiaomi", model: "Xiaomi Watch 5", appVersion: "1.0.12")
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private let nowMillis: Int64 = 1_800_000_000_000
    private let perMinute = HKUnit(from: "count/min")
    private let store = FakeStore()

    private func batch(_ samples: [HeartRateSample], zone: String? = nil) -> SyncMessage.HeartRateBatch {
        .init(sequence: 1, session: 7, remaining: 0, zone: zone, samples: samples)
    }

    /// 心率依序是 60、61、62…，用來辨認寫入的是哪一筆
    private func valid(_ count: Int) -> [HeartRateSample] {
        (0..<count).map { .init(time: nowMillis - Int64(count - $0) * 60_000, bpm: Double(60 + $0)) }
    }

    private func write(_ batch: SyncMessage.HeartRateBatch) async -> HealthWriteOutcome {
        await HealthWriter(store: store, now: { self.now }).write(batch, from: watch)
    }

    private func bpm(_ samples: [HKQuantitySample]) -> [Double] {
        samples.map { $0.quantity.doubleValue(for: perMinute) }
    }

    // MARK: - 每一筆的內容

    func testSampleCarriesTimeUnitAndSyncIdentity() async throws {
        let outcome = await write(batch([.init(time: 1_799_999_940_123, bpm: 72.5)], zone: "Asia/Taipei"))
        XCTAssertEqual(outcome, .init(result: .ok))
        let sample = try XCTUnwrap(store.calls.first?.first)
        XCTAssertEqual(sample.quantityType, HKQuantityType(.heartRate))
        XCTAssertEqual(sample.quantity.doubleValue(for: perMinute), 72.5)
        XCTAssertEqual(sample.startDate.timeIntervalSince1970, 1_799_999_940.123, accuracy: 0.000_01)
        XCTAssertEqual(sample.endDate, sample.startDate)
        // 寫死完整的字串：改變寫法後，Apple 健康會把以前寫過的當成不同的資料而重複
        let metadata = try XCTUnwrap(sample.metadata)
        XCTAssertEqual(metadata[HKMetadataKeySyncIdentifier] as? String,
                       "wearbridge/hr-bg/0F1E2D3C-4B5A-6978-8796-A5B4C3D2E1F0/1799999940123")
        XCTAssertEqual(metadata[HKMetadataKeySyncVersion] as? Int, 1)
        XCTAssertEqual(metadata[HKMetadataKeyTimeZone] as? String, "Asia/Taipei")
        // 手錶沒有提供活動或靜止，不能多出其他項目
        XCTAssertEqual(metadata.count, 3)
    }

    func testDeviceNamesThisAppAsTheSource() async throws {
        _ = await write(batch(valid(1)))
        let sample = try XCTUnwrap(store.calls.first?.first)
        let device = try XCTUnwrap(sample.device)
        XCTAssertEqual(device.name, "WearBridge")
        XCTAssertEqual(device.manufacturer, "Xiaomi")
        XCTAssertEqual(device.model, "Xiaomi Watch 5")
        XCTAssertEqual(device.softwareVersion, "1.0.12")
        XCTAssertNil(device.hardwareVersion)
        XCTAssertNil(device.firmwareVersion)
        XCTAssertNil(device.localIdentifier)
        XCTAssertNil(device.udiDeviceIdentifier)
        // 資料由本 App 量測，不能讓人以為來自小米健康
        let everything = "\(device) \(sample.metadata ?? [:])".lowercased()
        for name in ["小米健康", "小米运动健康", "小米運動健康", "mi fitness", "mi health", "xiaomi health"] {
            XCTAssertFalse(everything.contains(name), name)
        }
    }

    func testResendingWritesTheSameIdentity() async {
        let same = batch(valid(3), zone: "Asia/Taipei")
        _ = await write(same)
        _ = await write(same)
        let identities = store.calls.map { $0.map { "\($0.metadata?[HKMetadataKeySyncIdentifier] ?? "") \($0.metadata?[HKMetadataKeySyncVersion] ?? "")" } }
        XCTAssertEqual(identities.count, 2)
        XCTAssertEqual(Set(identities.first ?? []).count, 3)
        XCTAssertEqual(identities.first, identities.last)
    }

    // MARK: - 時區

    func testKnownTimeZonesAreWritten() async {
        for zone in ["Asia/Taipei", "America/New_York", "UTC", "Etc/GMT+8"] {
            let outcome = await write(batch(valid(1), zone: zone))
            XCTAssertEqual(outcome, .init(result: .ok), zone)
            XCTAssertEqual(store.calls.last?.first?.metadata?[HKMetadataKeyTimeZone] as? String, zone)
        }
    }

    func testUnknownTimeZonesAreLeftOutAndTheHeartRateIsKept() async {
        let zones: [String?] = [nil, "", "zzz", "Mars/Base", "asia/taipei", "+08:00", "Z", "GMT+08:Z0", "GMT+08.a3", "GMT+08:00",
                                "Ａsia/Taipei", "Asia/Taipeí", "亞洲/台北"]
        for zone in zones {
            let calls = store.calls.count
            let outcome = await write(batch(valid(2), zone: zone))
            XCTAssertEqual(outcome, .init(result: .ok), zone ?? "nil")
            XCTAssertEqual(store.calls.count, calls + 1, zone ?? "nil")
            XCTAssertEqual(store.calls.last?.count, 2, zone ?? "nil")
            XCTAssertNil(store.calls.last?.first?.metadata?[HKMetadataKeyTimeZone], zone ?? "nil")
        }
    }

    // MARK: - 寫入前的檢查

    func testTimesOutsideTheAllowedRangeAreRejected() async {
        store.earliest = Date(timeIntervalSince1970: 1_000_000_000)
        let latest = nowMillis + 5 * 60_000
        let times: [Int64] = [.max, 1_000_000_000_000, .min, 999_999_999_999, latest, -1, latest + 1, nowMillis, 0]
        let outcome = await write(batch(times.enumerated().map { .init(time: $1, bpm: Double(60 + $0)) }))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [0, 2, 3, 5, 6, 8]))
        XCTAssertEqual(store.calls.map(bpm), [[61, 64, 67]])
    }

    func testTimesBefore1970AreRejectedEvenIfHealthKitAllowsThem() async {
        store.earliest = .distantPast
        let outcome = await write(batch([.init(time: -1, bpm: 60), .init(time: 0, bpm: 61), .init(time: .min, bpm: 62)]))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [0, 2]))
        XCTAssertEqual(store.calls.map(bpm), [[61]])
    }

    /// 上下限由真的 `HKHealthStore` 提供時也要算得出來，不能因為換算而閃退
    func testRealEarliestDateIsUsable() async {
        store.earliest = HKHealthStore().earliestPermittedSampleDate()
        let outcome = await write(batch([.init(time: .min, bpm: 60), .init(time: nowMillis, bpm: 61), .init(time: .max, bpm: 62)]))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [0, 2]))
        XCTAssertEqual(store.calls.map(bpm), [[61]])
    }

    func testImpossibleHeartRatesAreRejected() async {
        let rates: [Double] = [0, 60, -1, .nan, 61, .infinity, -.infinity, -0.0, 0.5]
        let outcome = await write(batch(rates.map { .init(time: nowMillis, bpm: $0) }))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [0, 2, 3, 5, 6, 7]))
        XCTAssertEqual(store.calls.map(bpm), [[60, 61, 0.5]])
    }

    func testFirstAndLastOfAFullBatchCanBeRejected() async {
        var samples = valid(255)
        samples[0].bpm = 0
        samples[254].time = .max
        let outcome = await write(batch(samples))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [0, 254]))
        XCTAssertEqual(store.calls.map(\.count), [253])
    }

    func testFullBatchIsSavedAtOnce() async {
        let outcome = await write(batch(valid(255)))
        XCTAssertEqual(outcome, .init(result: .ok))
        XCTAssertEqual(store.calls.map(\.count), [255])
    }

    func testNothingIsSavedWhenEverySampleIsRejected() async {
        let outcome = await write(batch([.init(time: nowMillis, bpm: 0), .init(time: .max, bpm: 60)]))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [0, 1]))
        XCTAssertTrue(store.calls.isEmpty)
    }

    // MARK: - 寫入結果

    func testHealthUnavailable() async {
        store.isAvailable = false
        let outcome = await write(batch(valid(2)))
        XCTAssertEqual(outcome, .init(result: .healthUnavailable))
        XCTAssertTrue(store.calls.isEmpty)
    }

    /// 只有 `errorInvalidArgument` 值得逐筆重試。其他錯誤整批留在手錶，也不能帶拒收位置，否則手錶會丟掉那幾筆
    func testOtherErrorsKeepTheWholeBatchWithoutRetrying() async {
        let expected: [(Error, SyncResult)] = [
            (HKError(.errorAuthorizationDenied), .permissionDenied),
            (HKError(.errorAuthorizationNotDetermined), .permissionNotAsked),
            (HKError(.errorDatabaseInaccessible), .temporary),
            (HKError(.errorHealthDataUnavailable), .temporary),
            (HKError(.errorUserCanceled), .temporary),
            (NSError(domain: "com.apple.healthkit", code: 100), .temporary),
            (CocoaError(.fileWriteOutOfSpace), .temporary),
            // 其他來源的相同號碼不是 HealthKit 的權限錯誤
            (NSError(domain: NSCocoaErrorDomain, code: 4), .temporary),
            (CancellationError(), .temporary)
        ]
        for (error, result) in expected {
            let calls = store.calls.count
            store.failure = { _, _ in error }
            var samples = valid(3)
            samples[1].bpm = 0
            let outcome = await write(batch(samples))
            XCTAssertEqual(outcome, .init(result: result), "\(error)")
            XCTAssertEqual(store.calls.count, calls + 1, "\(error)")
        }
    }

    // MARK: - 逐筆寫入

    /// 整批一定失敗；逐筆時由心率決定哪一筆失敗
    private func failOneByOne(_ errors: [Double: HKError.Code]) {
        store.failure = { [self] call, samples in
            if call == 1 { return HKError(.errorInvalidArgument) }
            return errors[bpm(samples)[0]].map { HKError($0) }
        }
    }

    func testInvalidArgumentIsRetriedOneByOne() async {
        failOneByOne([61: .errorInvalidArgument])
        let outcome = await write(batch(valid(3)))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [1]))
        XCTAssertEqual(store.calls.map(bpm), [[60, 61, 62], [60], [61], [62]])
    }

    func testOneByOneCanSaveEverything() async {
        failOneByOne([:])
        let outcome = await write(batch(valid(2)))
        XCTAssertEqual(outcome, .init(result: .ok))
        XCTAssertEqual(store.calls.count, 3)
    }

    func testOneByOneCanRejectEverything() async {
        failOneByOne([60: .errorInvalidArgument, 61: .errorInvalidArgument])
        let outcome = await write(batch(valid(2)))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [0, 1]))
        XCTAssertEqual(store.calls.count, 3)
    }

    /// 位置是原本那一批的位置，不是去掉不合格之後的位置，而且由小到大
    func testRejectionsFromBothStepsUseTheOriginalPositions() async {
        var samples = valid(6)
        samples[0].bpm = 0
        samples[3].time = .max
        failOneByOne([62: .errorInvalidArgument, 65: .errorInvalidArgument])
        let outcome = await write(batch(samples))
        XCTAssertEqual(outcome, .init(result: .partial, rejected: [0, 2, 3, 5]))
        XCTAssertEqual(store.calls.map(bpm), [[61, 62, 64, 65], [61], [62], [64], [65]])
    }

    func testOtherErrorsWhileWritingOneByOneStopTheWholeBatch() async {
        let expected: [(HKError.Code, SyncResult)] = [
            (.errorAuthorizationDenied, .permissionDenied),
            (.errorAuthorizationNotDetermined, .permissionNotAsked),
            (.errorDatabaseInaccessible, .temporary)
        ]
        for (code, result) in expected {
            let store = FakeStore()
            store.failure = { call, _ in
                switch call {
                case 1, 2: HKError(.errorInvalidArgument)
                case 4: HKError(code)
                default: nil
                }
            }
            let outcome = await HealthWriter(store: store, now: { self.now }).write(batch(valid(4)), from: watch)
            XCTAssertEqual(outcome, .init(result: result))
            XCTAssertEqual(store.calls.count, 4, "遇到其他錯誤就停止")
        }
    }
}
