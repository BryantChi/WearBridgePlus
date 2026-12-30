import HealthKit
import SwiftUI

struct HealthSettingsView: View {
    @ObservedObject private(set) var settings: SettingsStore
    @StateObject private var authorization: HealthAuthorization
    @ObservedObject private(set) var sync: SyncSession

    init(settings: SettingsStore, sync: SyncSession, store: @autoclosure @escaping () -> HealthAuthorizing = HKHealthStore()) {
        self.settings = settings
        self.sync = sync
        _authorization = StateObject(wrappedValue: HealthAuthorization(settings: settings, store: store()))
    }

    var body: some View {
        List {
            Section {
                Toggle("Write to Apple Health", isOn: Binding(
                    get: { settings.writeToHealth },
                    set: { authorization.setEnabled($0) }
                ))
                .disabled(authorization.status == .unavailable)
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Only the heart rate measured by your watch is written.")
                    Text("Turning this off doesn't delete data already written to Apple Health.")
                    Text("If you sync Health with iCloud, Apple also syncs this data to your other devices.")
                }
            }

            if settings.writeToHealth, let watch = sync.unapprovedWatch {
                Section {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: Self.name(of: watch))
                        if !watch.manufacturer.isEmpty {
                            Text(verbatim: watch.manufacturer)
                                .font(.caption)
                                .foregroundColor(.secondary)
                        }
                    }
                    // 同意的是畫面上這一支，按下的瞬間可能已經換成別支
                    Button("Allow") { sync.approve(watch) }
                } header: {
                    Text("Receive health data from this watch?")
                        .textCase(nil)
                }
            }

            // 開關關閉而且還沒問過時，沒有狀態可以說明
            if settings.writeToHealth || authorization.status != .notAsked {
                Section {
                    LabeledContent("Heart Rate") {
                        Text(Self.text(for: authorization.status, requestFailed: authorization.requestFailed))
                    }

                    if authorization.status == .notAsked {
                        Button("Finish Authorization") { authorization.request() }
                            .disabled(authorization.pendingRequest != nil)
                    }
                } footer: {
                    if authorization.status == .denied {
                        Text("To allow it, go to Settings → Privacy & Security → Health → WearBridge.")
                    }
                }
            }

            Section {
                LabeledContent("Last Sync") {
                    if let time = settings.lastHealthSync {
                        Text(time, format: .dateTime)
                    } else {
                        Text("Not synced yet")
                    }
                }
                if settings.writeToHealth {
                    if let status = sync.status {
                        LabeledContent("Sync Status") { Text(Self.text(for: status, authorization: authorization.status)) }
                    }
                    Button("Sync Now") { sync.syncNow() }
                }
            } footer: {
                if settings.writeToHealth, let status = sync.status,
                   let hint = Self.hint(for: status, authorization: authorization.status, needsApproval: sync.unapprovedWatch != nil) {
                    Text(hint)
                }
            }
        }
        .navigationTitle("Apple Health")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { authorization.refresh() }
    }

    // MARK: - 狀態的文字

    // 畫面只能用這裡的文字，測試才抓得到狀態與文字對錯

    static func text(for status: HealthAuthorization.Status, requestFailed: Bool) -> LocalizedStringResource {
        switch status {
        case .allowed: "Allowed"
        case .denied: "Not allowed to write"
        case .notAsked where requestFailed: "Not completed. Please try again."
        case .notAsked: "Authorization not finished"
        case .unavailable: "Not supported on this device"
        }
    }

    static func text(for status: SyncSession.Status, authorization: HealthAuthorization.Status) -> LocalizedStringResource {
        switch status {
        case .nextConnection: "Starts at the next connection"
        case .waitingForWatch: "Waiting for your watch"
        case .syncing(let remaining): "Syncing, \(remaining) left"
        case .upToDate: "Up to date"
        case .noResponse: "No response from your watch"
        case .needsApproval: "Needs your approval"
        // 狀態是上次同步時的結果，之後可能已經允許了
        case .cannotWrite where authorization == .allowed: "Ready to sync"
        case .cannotWrite: "Can't write heart rate"
        case .incomplete: "Not completed"
        }
    }

    static func hint(for status: SyncSession.Status, authorization: HealthAuthorization.Status, needsApproval: Bool) -> LocalizedStringResource? {
        switch status {
        case .needsApproval: "Tap Allow above to start syncing."
        case .nextConnection where needsApproval: "After you tap Allow, syncing starts the next time your watch connects."
        case .nextConnection: "Syncing starts the next time your watch connects."
        case .noResponse: "Sync may be turned off on your watch."
        case .cannotWrite:
            switch authorization {
            case .denied: "Allow it as described above, then tap Sync Now."
            case .notAsked: "Tap Finish Authorization, then tap Sync Now."
            case .allowed: "Tap Sync Now to start."
            case .unavailable: nil
            }
        case .incomplete: "Check your watch for the reason."
        case .waitingForWatch, .syncing, .upToDate: nil
        }
    }

    static func name(of watch: WatchInfo) -> String {
        let model = watch.model.trimmingCharacters(in: .whitespacesAndNewlines)
        return model.isEmpty ? String(localized: "This watch") : model
    }
}

extension PeripheralManager {
    /// 畫面一定要用藍牙正在用的那一份設定與同步狀態。接到另一份也能正常開啟，只是永遠看不到進度，所以集中在這裡並由測試確認
    @MainActor func healthSettingsView() -> HealthSettingsView {
        HealthSettingsView(settings: settingsStore, sync: healthLink.session)
    }
}
