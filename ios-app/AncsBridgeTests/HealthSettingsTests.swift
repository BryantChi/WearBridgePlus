import HealthKit
import XCTest
@testable import AncsBridge

@MainActor
final class HealthSettingsTests: XCTestCase {

    private final class FakeStore: HealthAuthorizing {
        var isAvailable = true
        var status = HKAuthorizationStatus.notDetermined
        /// 使用者在授權畫面做了什麼：改變 `status`，或丟出錯誤
        var answer: (FakeStore) throws -> Void = { _ in }
        private(set) var requests: [(share: Set<HKSampleType>, read: Set<HKObjectType>)] = []

        func authorizationStatus(for type: HKObjectType) -> HKAuthorizationStatus {
            XCTAssertEqual(type, HKQuantityType(.heartRate))
            return status
        }

        func requestAuthorization(toShare typesToShare: Set<HKSampleType>, read typesToRead: Set<HKObjectType>) async throws {
            requests.append((typesToShare, typesToRead))
            await Task.yield()
            try answer(self)
        }
    }

    private struct TimedOut: Error {}

    private var suite: String!
    private var defaults: UserDefaults!
    private let store = FakeStore()
    private let notifications = NotificationCenter()

    override func setUp() async throws {
        suite = "HealthSettingsTests-\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suite)
    }

    override func tearDown() async throws { defaults.removePersistentDomain(forName: suite) }

    private func page(enabled: Bool = false) -> (settings: SettingsStore, authorization: HealthAuthorization) {
        let settings = SettingsStore(defaults: defaults)
        settings.writeToHealth = enabled
        return (settings, HealthAuthorization(settings: settings, store: store, notifications: notifications))
    }

    private func returnToForeground() {
        notifications.post(name: UIApplication.didBecomeActiveNotification, object: nil)
    }

    // MARK: - 儲存

    func testEverythingIsOffAndEmptyByDefault() {
        let settings = SettingsStore(defaults: defaults)
        XCTAssertFalse(settings.writeToHealth)
        XCTAssertNil(settings.lastHealthSync)
        XCTAssertEqual(settings.approvedWatches, [])
    }

    func testSettingsSurviveARestart() {
        let watch = UUID(), other = UUID()
        let time = Date(timeIntervalSince1970: 1_800_000_000)
        let settings = SettingsStore(defaults: defaults)
        settings.writeToHealth = true
        settings.lastHealthSync = time
        settings.approvedWatches = [watch, other]

        let reopened = SettingsStore(defaults: defaults)
        XCTAssertTrue(reopened.writeToHealth)
        XCTAssertEqual(reopened.lastHealthSync, time)
        XCTAssertEqual(reopened.approvedWatches, [watch, other])

        reopened.writeToHealth = false
        reopened.approvedWatches.remove(watch)
        let again = SettingsStore(defaults: defaults)
        XCTAssertFalse(again.writeToHealth)
        XCTAssertEqual(again.approvedWatches, [other])
    }

    // MARK: - 何時要求授權

    func testNothingIsRequestedWhileTheSwitchIsOff() async {
        let (settings, authorization) = page()
        authorization.refresh()
        returnToForeground()
        authorization.request()
        authorization.setEnabled(false)
        await authorization.pendingRequest?.value
        XCTAssertTrue(store.requests.isEmpty)
        XCTAssertFalse(settings.writeToHealth)
        XCTAssertEqual(authorization.status, .notAsked)
    }

    /// 重新安裝後可能是「開關已開啟、尚未詢問」，也要等使用者按下按鈕
    func testOpeningThePageNeverRequestsEvenIfTheSwitchIsOn() async {
        let (_, authorization) = page(enabled: true)
        authorization.refresh()
        returnToForeground()
        await authorization.pendingRequest?.value
        XCTAssertTrue(store.requests.isEmpty)
        XCTAssertEqual(authorization.status, .notAsked)
        XCTAssertFalse(authorization.requestFailed)
    }

    func testTurningOnRequestsOnlyWritingTheHeartRateOnce() async {
        store.answer = { $0.status = .sharingAuthorized }
        let (settings, authorization) = page()
        authorization.setEnabled(true)
        XCTAssertTrue(settings.writeToHealth)
        // 授權畫面還開著時再按一次
        authorization.request()
        await authorization.pendingRequest?.value
        XCTAssertEqual(store.requests.count, 1)
        XCTAssertEqual(store.requests.first?.share, [HKQuantityType(.heartRate)])
        XCTAssertEqual(store.requests.first?.read, [])
        XCTAssertEqual(authorization.status, .allowed)
        XCTAssertNil(authorization.pendingRequest)
    }

    func testUnavailableDeviceCannotTurnOn() async {
        store.isAvailable = false
        let (settings, authorization) = page()
        XCTAssertEqual(authorization.status, .unavailable)
        authorization.setEnabled(true)
        await authorization.pendingRequest?.value
        XCTAssertFalse(settings.writeToHealth)
        XCTAssertTrue(store.requests.isEmpty)
    }

    // MARK: - 授權狀態

    /// 使用者拒絕時，`requestAuthorization` 一樣回報成功
    func testDenialIsShownEvenThoughTheRequestSucceeds() async {
        store.answer = { $0.status = .sharingDenied }
        let (settings, authorization) = page()
        authorization.setEnabled(true)
        await authorization.pendingRequest?.value
        XCTAssertEqual(authorization.status, .denied)
        XCTAssertFalse(authorization.requestFailed)
        // 開關留在使用者選的位置
        XCTAssertTrue(settings.writeToHealth)
    }

    /// 已被拒絕時系統不會再跳出畫面，卻會回報成功
    func testDeniedIsNeverRequestedAgain() async {
        store.status = .sharingDenied
        let (_, authorization) = page()
        authorization.setEnabled(true)
        authorization.request()
        await authorization.pendingRequest?.value
        XCTAssertTrue(store.requests.isEmpty)
        XCTAssertEqual(authorization.status, .denied)
    }

    /// 例如授權畫面逾時：不是被拒絕，可以再試一次
    func testFailedRequestCanBeTriedAgain() async {
        store.answer = { _ in throw TimedOut() }
        let (_, authorization) = page()
        authorization.setEnabled(true)
        await authorization.pendingRequest?.value
        XCTAssertEqual(authorization.status, .notAsked)
        XCTAssertTrue(authorization.requestFailed)

        store.answer = { $0.status = .sharingAuthorized }
        authorization.request()
        XCTAssertFalse(authorization.requestFailed)
        await authorization.pendingRequest?.value
        XCTAssertEqual(store.requests.count, 2)
        XCTAssertEqual(authorization.status, .allowed)
        XCTAssertFalse(authorization.requestFailed)
    }

    func testStatusWinsOverAFailedRequest() async {
        store.answer = { $0.status = .sharingAuthorized; throw TimedOut() }
        let (_, authorization) = page()
        authorization.setEnabled(true)
        await authorization.pendingRequest?.value
        XCTAssertEqual(authorization.status, .allowed)
        XCTAssertFalse(authorization.requestFailed)
    }

    func testReturningToTheForegroundReadsTheStatusAgain() {
        store.status = .sharingAuthorized
        let (_, authorization) = page(enabled: true)
        XCTAssertEqual(authorization.status, .allowed)
        // 使用者到「設定」關掉
        store.status = .sharingDenied
        returnToForeground()
        XCTAssertEqual(authorization.status, .denied)
        // 重新安裝後，授權可能一分多鐘才重設
        store.status = .notDetermined
        returnToForeground()
        XCTAssertEqual(authorization.status, .notAsked)
        XCTAssertTrue(store.requests.isEmpty)
    }

    // MARK: - 文字

    /// 漏掉翻譯時不會有編譯錯誤，中文畫面會直接出現英文
    func testEveryTextOnTheSettingsPagesHasATranslation() throws {
        let path = try XCTUnwrap(Bundle.main.path(forResource: "zh-Hant", ofType: "lproj"))
        let chinese = try XCTUnwrap(Bundle(path: path))
        let views = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "AncsBridge/Views")
        for file in ["HealthSettingsView.swift", "SettingsView.swift"] {
            let source = try String(contentsOf: views.appending(path: file), encoding: .utf8)
            let texts = source.matches(of: /(?:Text|Label|LabeledContent|Button|Toggle|navigationTitle)\("([^"]+)"/).map { String($0.output.1) }
            XCTAssertGreaterThan(texts.count, 5, file)
            for text in texts {
                XCTAssertNotEqual(chinese.localizedString(forKey: text, value: "missing", table: nil), "missing", text)
            }
        }
    }

    /// 心率寫進 Apple 健康後，可能經由 iCloud 離開這支 iPhone，所以只能保證通知，不能說「所有資料」。
    /// 手錶 App 也會用網路檢查更新，所以不能說「完全在本機」「只使用藍牙」
    func testPrivacyTextsOnlyPromiseWhatIsTrue() throws {
        let path = try XCTUnwrap(Bundle.main.path(forResource: "zh-Hant", ofType: "lproj"))
        let chinese = try XCTUnwrap(Bundle(path: path))
        let views = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "AncsBridge/Views")
        for (file, texts) in [
            "SettingsView.swift": ["WearBridge uses Apple's ANCS to forward notifications over Bluetooth. It never sends your data to a server of ours."],
            "StatusView.swift": [
                "Never miss a call, message, or alert while your phone is across the room. WearBridge mirrors your iPhone notifications to your Wear OS watch in real time — directly over Bluetooth, and their content never leaves your devices.",
                "Notifications go direct — no servers, no cloud",
                "No Cloud Relay",
                "WearBridge has no cloud or server of its own, and no account is needed. Notifications go directly over Bluetooth, and their content never leaves your devices."],
            "HowItWorksView.swift": ["Notifications go straight from your iPhone to your watch over a direct Bluetooth connection. They are not sent to any server, cloud, or third party. The companion app is optional — ANCS works at the iOS system level once devices are bonded."]] {
            let source = try String(contentsOf: views.appending(path: file), encoding: .utf8)
            for claim in ["All data stays local", "nothing leaving your devices", "End-to-end local", "Your data never leaves",
                          "Everything stays between", "No data is sent", "Fully Local", "Direct Bluetooth Low Energy only"] {
                XCTAssertFalse(source.contains(claim), "\(file)：\(claim)")
            }
            for text in texts {
                XCTAssertTrue(source.contains(text), text)
                let translated = chinese.localizedString(forKey: text, value: "missing", table: nil)
                XCTAssertNotEqual(translated, "missing", text)
                for claim in ["資料不會離開", "完全在本機", "本機", "所有資料", "只使用藍牙"] { XCTAssertFalse(translated.contains(claim), translated) }
            }
        }
    }

    /// 列在這裡的手錶會被當成保證，所以只能有這個版本實際測過的，見 `docs/TEST_RESULTS.md` 的〈實機測試〉
    func testOnlyTestedWatchesAreListed() throws {
        let app = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appending(path: "AncsBridge")
        let source = try String(contentsOf: app.appending(path: "Views/StatusView.swift"), encoding: .utf8)
        let catalog = try String(contentsOf: app.appending(path: "Localizable.xcstrings"), encoding: .utf8)
        XCTAssertTrue(source.contains("Xiaomi Watch 5"))
        for untested in ["Pixel Watch", "Galaxy Watch", "OnePlus", "TicWatch", "Fossil", "Montblanc"] {
            XCTAssertFalse(source.contains(untested), untested)
            XCTAssertFalse(catalog.contains(untested), untested)
        }
        for old in ["Supported Devices", "Not verified", "Tested (original WearBridge)", "Results come from the original WearBridge project"] {
            XCTAssertFalse(source.contains(old), old)
            XCTAssertFalse(catalog.contains(old), old)
        }

        let path = try XCTUnwrap(Bundle.main.path(forResource: "zh-Hant", ofType: "lproj"))
        let chinese = try XCTUnwrap(Bundle(path: path))
        for (text, english, translated) in [
            ("Tested Watches", ["Tested"], ["已實測"]),
            ("Needs Wear OS 4 or later. Other watches use the same standard methods but have not been tested. Some features, including health sync, have not been tested yet.",
             ["Wear OS 4", "Other watches", "health sync, have not been tested"], ["Wear OS 4", "其他手錶", "沒有實測", "健康同步"])] {
            XCTAssertTrue(source.contains(text), text)
            for part in english { XCTAssertTrue(text.contains(part), part) }
            let value = chinese.localizedString(forKey: text, value: "missing", table: nil)
            for part in translated { XCTAssertTrue(value.contains(part), "\(part)：\(value)") }
            XCTAssertFalse(value.contains("支援"), value)
        }
    }
}
