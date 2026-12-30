import SwiftUI

struct HealthSettingsView: View {
    @ObservedObject private var settings: SettingsStore
    @StateObject private var authorization: HealthAuthorization

    init(settings: SettingsStore) {
        self.settings = settings
        _authorization = StateObject(wrappedValue: HealthAuthorization(settings: settings))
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

            // 開關關閉而且還沒問過時，沒有狀態可以說明
            if settings.writeToHealth || authorization.status != .notAsked {
                Section {
                    LabeledContent("Heart Rate") { status }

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
            }
        }
        .navigationTitle("Apple Health")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { authorization.refresh() }
    }

    @ViewBuilder private var status: some View {
        switch authorization.status {
        case .allowed: Text("Allowed")
        case .denied: Text("Not allowed to write")
        case .notAsked where authorization.requestFailed: Text("Not completed. Please try again.")
        case .notAsked: Text("Authorization not finished")
        case .unavailable: Text("Not supported on this device")
        }
    }
}
