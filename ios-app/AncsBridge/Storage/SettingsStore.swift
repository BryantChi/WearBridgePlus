import Foundation

/// UserDefaults-backed settings storage.
class SettingsStore: ObservableObject {
    private let defaults: UserDefaults

    private enum Keys {
        static let autoAdvertise = "autoAdvertise"
        static let pairedDevices = "pairedDevices"
        static let liveCallStatus = "liveCallStatus"
        static let writeToHealth = "writeToHealth"
        static let lastHealthSync = "lastHealthSync"
        static let approvedWatches = "approvedWatches"
    }

    @Published var autoAdvertise: Bool {
        didSet { defaults.set(autoAdvertise, forKey: Keys.autoAdvertise) }
    }

    /// When enabled, uses CallKit to monitor phone call state and pushes
    /// real-time updates to the watch over BLE. Off by default — requires
    /// the companion app to be running during calls.
    @Published var liveCallStatus: Bool {
        didSet { defaults.set(liveCallStatus, forKey: Keys.liveCallStatus) }
    }

    /// 使用者選擇的開關，預設關閉。打開不代表 Apple 健康已經允許寫入，那要看 `HealthAuthorization`
    @Published var writeToHealth: Bool {
        didSet { defaults.set(writeToHealth, forKey: Keys.writeToHealth) }
    }

    /// 上次成功寫入 Apple 健康的時間，nil 代表還沒有同步過
    @Published var lastHealthSync: Date? {
        didSet { defaults.set(lastHealthSync, forKey: Keys.lastHealthSync) }
    }

    /// 使用者同意接收健康資料的手錶。識別碼由手錶自己產生，不是密碼，只能擋掉誤送的資料
    @Published var approvedWatches: Set<UUID> {
        didSet { defaults.set(approvedWatches.map(\.uuidString), forKey: Keys.approvedWatches) }
    }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.autoAdvertise = defaults.bool(forKey: Keys.autoAdvertise)
        self.liveCallStatus = defaults.bool(forKey: Keys.liveCallStatus)
        self.writeToHealth = defaults.bool(forKey: Keys.writeToHealth)
        self.lastHealthSync = defaults.object(forKey: Keys.lastHealthSync) as? Date
        self.approvedWatches = Set((defaults.stringArray(forKey: Keys.approvedWatches) ?? []).compactMap(UUID.init(uuidString:)))
        // Default to false — discoverability only via Add New Watch flow
        if !defaults.contains(key: Keys.autoAdvertise) {
            self.autoAdvertise = false
        }
        // Default to false — opt-in for live call status
        if !defaults.contains(key: Keys.liveCallStatus) {
            self.liveCallStatus = false
        }
    }

    func savePairedDevice(_ device: PairedDevice) {
        var devices = loadPairedDevices()
        if let index = devices.firstIndex(where: { $0.id == device.id }) {
            devices[index] = device
        } else {
            devices.append(device)
        }
        if let data = try? JSONEncoder().encode(devices) {
            defaults.set(data, forKey: Keys.pairedDevices)
        }
    }

    func loadPairedDevices() -> [PairedDevice] {
        guard let data = defaults.data(forKey: Keys.pairedDevices),
              let devices = try? JSONDecoder().decode([PairedDevice].self, from: data) else {
            return []
        }
        return devices
    }

    func removePairedDevice(id: String) {
        var devices = loadPairedDevices()
        devices.removeAll { $0.id == id }
        if let data = try? JSONEncoder().encode(devices) {
            defaults.set(data, forKey: Keys.pairedDevices)
        }
    }
}

private extension UserDefaults {
    func contains(key: String) -> Bool {
        return object(forKey: key) != nil
    }
}
