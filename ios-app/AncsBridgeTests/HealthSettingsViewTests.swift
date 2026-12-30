import Combine
import HealthKit
import SwiftUI
import Vision
import XCTest
@testable import AncsBridge

/// 把真的頁面放進視窗，操作真的開關，再辨識畫面上的文字。
/// 只測 `HealthAuthorization` 的話，畫面接錯（例如把「未允許」顯示成「已允許」）不會被發現。
@MainActor
final class HealthSettingsViewTests: XCTestCase {

    private final class FakeStore: HealthAuthorizing {
        var isAvailable = true
        var status = HKAuthorizationStatus.notDetermined
        private(set) var requests = 0
        func authorizationStatus(for type: HKObjectType) -> HKAuthorizationStatus { status }
        func requestAuthorization(toShare: Set<HKSampleType>, read: Set<HKObjectType>) async throws {
            requests += 1
            status = .sharingAuthorized
        }
    }

    private let store = FakeStore()
    private let watchId = UUID(), device = UUID()
    private var suite: String!
    private var settings: SettingsStore!
    private var sync: SyncSession!
    private var window: UIWindow?
    private var sent = 0

    override func setUp() async throws {
        suite = "HealthSettingsViewTests-\(UUID().uuidString)"
        settings = SettingsStore(defaults: UserDefaults(suiteName: suite)!)
        sync = SyncSession(settings: settings, store: store, write: { _, _ in .init(result: .ok) }, schedule: { _, _ in AnyCancellable {} })
        sync.send = { [unowned self] _, _ in sent += 1; return true }
    }

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
        UserDefaults().removePersistentDomain(forName: suite)
    }

    private func open() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        // 固定用英文，辨識結果才不會隨模擬器的語言改變
        window.rootViewController = UIHostingController(rootView: NavigationStack {
            HealthSettingsView(settings: settings, sync: sync, store: self.store)
        }.environment(\.locale, Locale(identifier: "en")))
        window.makeKeyAndVisible()
        self.window = window
        await eventually { self.toggle != nil }
        await redraw()
    }

    private func redraw() async {
        for _ in 0..<10 {
            window?.layoutIfNeeded()
            try? await Task.sleep(for: .milliseconds(20))
        }
    }

    private var toggle: UISwitch? { find() }

    private func find<T: UIView>() -> T? {
        var views: [UIView] = window.map { [$0] } ?? []
        while let view = views.popLast() {
            if let found = view as? T { return found }
            views += view.subviews
        }
        return nil
    }

    /// 和使用者按下時一樣，由開關元件通知畫面
    private func setSwitch(_ isOn: Bool) async throws {
        let toggle = try XCTUnwrap(toggle)
        toggle.setOn(isOn, animated: false)
        toggle.sendActions(for: .valueChanged)
        await settle()
        await redraw()
    }

    /// SwiftUI 的按鈕底下沒有 `UIButton`。它在清單裡時，觸發那一列的主要動作就會執行按鈕的動作。
    /// 由畫面上的文字找出是哪一列，所以按鈕沒有顯示時也會失敗
    private func tap(_ title: String) async throws {
        let list: UICollectionView = try XCTUnwrap(find())
        let texts = try recognize()
        let box = try XCTUnwrap(texts.first { $0.text == title }, "找不到「\(title)」：\(texts.map(\.text))").box
        let row = try XCTUnwrap(list.indexPathForItem(at: list.convert(CGPoint(x: box.midX, y: box.midY), from: window)))
        try XCTUnwrap(list.delegate?.collectionView(_:performPrimaryActionForItemAt:))(list, row)
        await settle()
        await redraw()
    }

    private func texts() throws -> [String] { try recognize().map(\.text) }

    /// 文字與它在視窗裡的位置
    private func recognize() throws -> [(text: String, box: CGRect)] {
        let window = try XCTUnwrap(window)
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in window.drawHierarchy(in: window.bounds, afterScreenUpdates: true) }
        let request = VNRecognizeTextRequest()
        request.recognitionLanguages = ["en-US"]
        try VNImageRequestHandler(cgImage: XCTUnwrap(image.cgImage)).perform([request])
        return (request.results ?? []).compactMap { result in
            // Vision 的座標是 0～1，而且由下往上
            let box = result.boundingBox.applying(.init(translationX: 0, y: 1).scaledBy(x: 1, y: -1))
                .applying(.init(scaleX: window.bounds.width, y: window.bounds.height))
            return result.topCandidates(1).first.map { ($0.string, box) }
        }
    }

    // MARK: - 開關與授權

    func testOpeningThePageNeverRequestsAuthorization() async throws {
        settings.writeToHealth = true
        try await open()
        XCTAssertEqual(store.requests, 0)
        XCTAssertEqual(toggle?.isOn, true)
        XCTAssertTrue(try texts().contains("Finish Authorization"))
    }

    func testSwitchGoesThroughAuthorization() async throws {
        try await open()
        XCTAssertEqual(toggle?.isOn, false)
        try await setSwitch(true)
        XCTAssertEqual(store.requests, 1, "打開時要要求授權")
        XCTAssertTrue(settings.writeToHealth)
        try await setSwitch(false)
        XCTAssertFalse(settings.writeToHealth)
        XCTAssertEqual(store.requests, 1)
    }

    func testDeniedIsNeverShownAsAllowed() async throws {
        settings.writeToHealth = true
        store.status = .sharingDenied
        try await open()
        let denied = try texts()
        XCTAssertTrue(denied.contains("Not allowed to write"), "\(denied)")
        XCTAssertFalse(denied.contains("Allowed"))
        store.status = .sharingAuthorized
        try await open()
        let allowed = try texts()
        XCTAssertTrue(allowed.contains("Allowed"), "\(allowed)")
    }

    // MARK: - 按鈕

    func testFinishAuthorizationButton() async throws {
        settings.writeToHealth = true
        try await open()
        try await tap("Finish Authorization")
        XCTAssertEqual(store.requests, 1)
        let after = try texts()
        XCTAssertTrue(after.contains("Allowed"), "\(after)")
    }

    func testAllowButton() async throws {
        settings.writeToHealth = true
        store.status = .sharingAuthorized
        sync.subscribed(device)
        hello(watchId)
        try await open()
        let before = sent
        try await tap("Allow")
        XCTAssertEqual(settings.approvedWatches, [watchId])
        XCTAssertEqual(sent, before + 1)
        let after = try texts()
        XCTAssertTrue(after.joined(separator: " ").contains("Waiting for your watch"), "\(after)")
        XCTAssertFalse(after.contains("Example Watch"), "\(after)")
    }

    func testSyncNowButton() async throws {
        settings.writeToHealth = true
        store.status = .sharingAuthorized
        sync.subscribed(device)
        try await open()
        try await tap("Sync Now")
        XCTAssertEqual(sent, 1)
        XCTAssertEqual(sync.status, .waitingForWatch)
    }

    // MARK: - 確認手錶與同步狀態

    private func hello(_ id: UUID, pending: UInt32 = 12) {
        sync.receive(SyncMessage.hello(.init(session: .random(in: 1...9999), minVersion: 1, maxVersion: 1, kinds: 1, watchId: id,
                                             watchTime: Int64(Date().timeIntervalSince1970 * 1000), pending: pending, manufacturer: "Example Maker",
                                             model: "Example Watch", appVersion: "1.0.13")).encoded(), from: device)
    }

    func testSyncSectionsAppearOnlyWhileTheSwitchIsOn() async throws {
        store.status = .sharingAuthorized
        try await open()
        sync.subscribed(device)
        hello(watchId)
        await redraw()
        let off = try texts()
        for text in ["Sync Now", "Sync Status", "Example Watch"] { XCTAssertFalse(off.contains(text), text) }

        settings.writeToHealth = true
        await redraw()
        let on = try texts()
        for text in ["Sync Now", "Needs your approval", "Tap Allow above to start syncing.", "Example Watch", "Example Maker", "Receive health data from this watch?"] {
            XCTAssertTrue(on.contains(text), "\(text)：\(on)")
        }
        XCTAssertFalse(on.joined().uppercased().contains(watchId.uuidString.prefix(8)), "不顯示識別碼")
        XCTAssertEqual(settings.approvedWatches, [], "沒有按就不接收")

        settings.approvedWatches = [watchId]
        hello(watchId)
        await redraw()
        let syncing = try texts()
        XCTAssertTrue(syncing.contains("Syncing, 12 left"), "\(syncing)")
    }

    /// 從系統設定回來後要自己更新，不用離開這一頁
    func testStatusFollowsThePermission() async throws {
        settings.writeToHealth = true
        settings.approvedWatches = [watchId]
        store.status = .sharingDenied
        sync.subscribed(device)
        hello(watchId)
        try await open()
        let denied = try texts().joined(separator: " ")
        for text in ["Can't write heart rate", "Allow it as described above, then tap Sync Now."] {
            XCTAssertTrue(denied.contains(text), "\(text)：\(denied)")
        }
        store.status = .sharingAuthorized
        NotificationCenter.default.post(name: UIApplication.didBecomeActiveNotification, object: nil)
        await redraw()
        let allowed = try texts().joined(separator: " ")
        for text in ["Ready to sync", "Tap Sync Now to start."] { XCTAssertTrue(allowed.contains(text), "\(text)：\(allowed)") }
        XCTAssertFalse(allowed.contains("Can't write heart rate"))
        sync.unsubscribed(device)
        await redraw()
        let left = try texts().joined(separator: " ")
        XCTAssertTrue(left.contains("Starts at the next connection"), "\(left)")
    }

    /// 斷線後按「同意」不會馬上開始，說明要不一樣
    func testApprovalHintAfterTheWatchLeft() async throws {
        settings.writeToHealth = true
        store.status = .sharingAuthorized
        sync.subscribed(device)
        hello(watchId)
        sync.unsubscribed(device)
        try await open()
        let before = try texts().joined(separator: " ")
        XCTAssertTrue(before.contains("After you tap Allow, syncing starts"), before)
        sync.approve(try XCTUnwrap(sync.unapprovedWatch))
        await redraw()
        let after = try texts().joined(separator: " ")
        XCTAssertTrue(after.contains("Syncing starts the next time"), after)
        XCTAssertFalse(after.contains("After you tap Allow"), after)
    }

    // MARK: - 文字

    private let authorizationTexts: [(HealthAuthorization.Status, Bool, String)] = [
        (.allowed, false, "Allowed"), (.denied, false, "Not allowed to write"), (.notAsked, false, "Authorization not finished"),
        (.notAsked, true, "Not completed. Please try again."), (.unavailable, false, "Not supported on this device")]

    /// 心率的權限、有沒有手錶在等同意，會影響同一個狀態的文字
    private let syncTexts: [(SyncSession.Status, HealthAuthorization.Status, Bool, String, String?)] = [
        (.needsApproval, .allowed, true, "Needs your approval", "Tap Allow above to start syncing."),
        (.nextConnection, .allowed, true, "Starts at the next connection", "After you tap Allow, syncing starts the next time your watch connects."),
        (.nextConnection, .allowed, false, "Starts at the next connection", "Syncing starts the next time your watch connects."),
        (.waitingForWatch, .allowed, false, "Waiting for your watch", nil),
        (.syncing(remaining: 3), .allowed, false, "Syncing, %lld left", nil), (.upToDate, .allowed, false, "Up to date", nil),
        (.noResponse, .allowed, false, "No response from your watch", "Sync may be turned off on your watch."),
        (.cannotWrite, .denied, false, "Can't write heart rate", "Allow it as described above, then tap Sync Now."),
        (.cannotWrite, .notAsked, false, "Can't write heart rate", "Tap Finish Authorization, then tap Sync Now."),
        (.cannotWrite, .allowed, false, "Ready to sync", "Tap Sync Now to start."),
        (.incomplete, .allowed, false, "Not completed", "Check your watch for the reason.")]

    func testEveryStatusHasItsOwnText() {
        for (status, failed, text) in authorizationTexts {
            XCTAssertEqual(HealthSettingsView.text(for: status, requestFailed: failed).key, text)
        }
        for (status, authorization, needsApproval, text, hint) in syncTexts {
            XCTAssertEqual(HealthSettingsView.text(for: status, authorization: authorization).key, text)
            XCTAssertEqual(HealthSettingsView.hint(for: status, authorization: authorization, needsApproval: needsApproval)?.key, hint)
        }
    }

    /// 這些文字由函式提供，既有的翻譯測試只看得到直接寫在 `Text("…")` 裡的
    func testEveryStatusIsTranslated() throws {
        let path = try XCTUnwrap(Bundle.main.path(forResource: "zh-Hant", ofType: "lproj"))
        let chinese = try XCTUnwrap(Bundle(path: path))
        for key in authorizationTexts.map(\.2) + syncTexts.flatMap({ [$0.3, $0.4] }).compactMap({ $0 }) + ["This watch"] {
            XCTAssertNotEqual(chinese.localizedString(forKey: key, value: "missing", table: nil), "missing", key)
        }
    }

    func testWatchWithoutAModelStillHasAName() {
        func name(_ model: String) -> String {
            HealthSettingsView.name(of: .init(id: watchId, manufacturer: "Example Maker", model: model, appVersion: ""))
        }
        XCTAssertEqual(name("Example Watch"), "Example Watch")
        for empty in ["", " \n"] { XCTAssertEqual(name(empty), String(localized: "This watch")) }
    }
}
