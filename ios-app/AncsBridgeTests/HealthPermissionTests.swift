import XCTest

/// 使用者只同意「寫入心率」。這些設定多一項或少一句，編譯都會成功，要到使用者打開開關才會發現。
final class HealthPermissionTests: XCTestCase {

    private static let update = "NSHealthUpdateUsageDescription"
    /// 測試時的 App 套件，不是測試套件
    private let app = Bundle.main
    private let sources = URL(filePath: #filePath).deletingLastPathComponent().deletingLastPathComponent()

    private let purposes = [
        "en": "WearBridge writes the heart rate measured by your watch to Apple Health so you can see it in the Health app.",
        "zh-Hant": "WearBridge 會把手錶量測的心率寫入 Apple 健康，讓你在健康 App 中查看。"
    ]

    /// 用途說明太短時，一要求授權 App 就會閃退，而且程式攔不到
    func testPurposeIsAFullSentenceInBothLanguages() throws {
        for (language, purpose) in purposes {
            let bundle = try XCTUnwrap(app.path(forResource: language, ofType: "lproj").flatMap(Bundle.init(path:)), language)
            XCTAssertEqual(bundle.localizedString(forKey: Self.update, value: nil, table: "InfoPlist"), purpose)
        }
        XCTAssertEqual(app.infoDictionary?[Self.update] as? String, purposes["en"])
    }

    /// XcodeGen 會用 project.yml 重新產生 Info-Generated.plist，兩邊不同的話，用途說明會在那時消失
    func testProjectFileKeepsTheSamePurpose() throws {
        let project = try String(contentsOf: sources.appending(path: "project.yml"), encoding: .utf8)
        XCTAssertTrue(project.contains("\(Self.update): \"\(purposes["en"]!)\"\n"))
        XCTAssertFalse(project.contains("NSHealthShare"))
    }

    func testReadingHealthDataIsNeverRequested() throws {
        XCTAssertNil(app.object(forInfoDictionaryKey: "NSHealthShareUsageDescription"))
        XCTAssertNil(app.object(forInfoDictionaryKey: "NSHealthClinicalHealthRecordsShareUsageDescription"))
        XCTAssertEqual(app.infoDictionary?["UIBackgroundModes"] as? [String], ["bluetooth-peripheral"])
        // 寫成必要條件的話，沒有「健康」的裝置就不能安裝，連快速回覆都用不了
        XCTAssertNil(app.object(forInfoDictionaryKey: "UIRequiredDeviceCapabilities"))
    }

    /// 測試沒有簽章，讀不到 App 裡的 entitlements，所以檢查原始檔
    func testHealthKitIsTheOnlyEntitlement() throws {
        let data = try Data(contentsOf: sources.appending(path: "AncsBridge/AncsBridge.entitlements"))
        let entitlements = try XCTUnwrap(PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any])
        XCTAssertEqual(entitlements as NSDictionary, ["com.apple.developer.healthkit": true])
    }

    /// Apple 健康用識別碼區分資料來源。改掉的話授權要重來，以前寫的資料也可能重複
    func testBundleIdentifierStaysTheSame() {
        XCTAssertEqual(app.bundleIdentifier, "com.wearbridgeplus.companion")
    }

    /// 上面只看得到編譯出來的 App。XcodeGen 會用 project.yml 重新產生專案，只有那裡寫錯時，識別碼會在那時變回去
    func testProjectFileKeepsTheSameBundleIdentifiers() throws {
        let project = try String(contentsOf: sources.appending(path: "project.yml"), encoding: .utf8)
        let identifiers = project.matches(of: /PRODUCT_BUNDLE_IDENTIFIER: *(\S+)/).map { String($0.output.1) }
        // 依序是 App 與測試 target
        XCTAssertEqual(identifiers, ["com.wearbridgeplus.companion", "com.wearbridgeplus.companion.tests"])
    }
}
