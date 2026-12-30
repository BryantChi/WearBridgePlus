import CoreBluetooth
import Combine
import UIKit
import os.log

/// Manages BLE for the WearBridge companion app.
///
/// Acts as both:
/// - CBPeripheralManager: advertises for initial watch pairing
/// - CBCentralManager: detects connected watches via system BLE connections
///
/// ANCS itself is system-managed — this class provides discoverability and
/// connection status tracking.
class PeripheralManager: NSObject, ObservableObject {

    private let logger = Logger(subsystem: "com.wearos.ancsbridge", category: "PeripheralManager")

    private var peripheralManager: CBPeripheralManager!
    private var centralManager: CBCentralManager!

    @Published var isAdvertising = false
    @Published var bluetoothState: CBManagerState = .unknown
    @Published var discoveredWatches: [DiscoveredWatch] = []

    let settingsStore: SettingsStore

    /// 健康同步的服務與訊息，與 companion 服務互不影響
    let healthLink: HealthSyncLink

    /// 已註冊到系統的服務；nil 表示尚未註冊
    private var companion: CompanionService?
    private var scanTimer: Timer?

    /// Monitors phone call state via CallKit for live call status sync
    let callStateObserver = CallStateObserver()

    /// Standard BLE service UUIDs to probe for connected devices.
    /// Wear OS watches expose these standard GATT services.
    private static let probeServiceUUIDs: [CBUUID] = [
        CBUUID(string: "180A"),  // Device Information
        CBUUID(string: "180F"),  // Battery Service
        CBUUID(string: "1800"),  // Generic Access
        CBUUID(string: "1805"),  // Current Time Service
    ]

    /// Known Wear OS watch name patterns
    private static let watchNamePatterns = [
        "pixel watch", "galaxy watch", "ticwatch", "fossil",
        "oppo watch", "oneplus watch", "xiaomi watch", "mobvoi", "wear os",
        "ancs"  // Our own app's advertised name during pairing
    ]

    static func isWatchName(_ name: String) -> Bool {
        let lower = name.lowercased()
        return watchNamePatterns.contains { lower.contains($0) }
    }

    /// - Parameter peripheralManager: 測試用。nil 時建立真正的
    init(settingsStore: SettingsStore = SettingsStore(), peripheralManager: CBPeripheralManager? = nil) {
        self.settingsStore = settingsStore
        healthLink = MainActor.assumeIsolated { HealthSyncLink(settings: settingsStore) }
        super.init()
        self.peripheralManager = peripheralManager ?? CBPeripheralManager(
            delegate: self,
            queue: nil,
            options: [
                CBPeripheralManagerOptionRestoreIdentifierKey: BLEConstants.restoreIdentifier
            ]
        )
        MainActor.assumeIsolated { healthLink.server = self.peripheralManager }
        centralManager = CBCentralManager(
            delegate: self,
            queue: nil,
            options: [
                CBCentralManagerOptionShowPowerAlertKey: false
            ]
        )

        // Wire up call state observer to push BLE notifications
        callStateObserver.onCallStateChanged = { [weak self] state in
            self?.notifyCallState(state)
        }
        // Start/stop based on setting
        updateCallStateObserving()
    }

    /// Start or stop call state observing based on the current setting.
    func updateCallStateObserving() {
        if settingsStore.liveCallStatus {
            callStateObserver.startObserving()
        } else {
            callStateObserver.stopObserving()
        }
    }

    /// Push call state to all subscribed watches via BLE notification.
    private func notifyCallState(_ state: UInt8) {
        guard let char = companion?.callState else { return }
        let data = Data([state])
        let sent = peripheralManager.updateValue(data, for: char, onSubscribedCentrals: nil)
        let stateStr: String
        switch state {
        case BLEConstants.callStateRinging: stateStr = "ringing"
        case BLEConstants.callStateActive: stateStr = "active"
        case BLEConstants.callStateEnded: stateStr = "ended"
        default: stateStr = "idle"
        }
        logger.info("Call state BLE notify: \(stateStr), sent=\(sent)")
    }

    // MARK: - Connected Watch Discovery

    /// Query the system for BLE peripherals currently connected that look like watches.
    /// Merges with persisted watches so offline ones still appear in the list.
    func refreshConnectedWatches() {
        guard centralManager.state == .poweredOn else { return }

        var found: [UUID: CBPeripheral] = [:]

        // Retrieve peripherals connected to the system with known services
        for serviceUUID in Self.probeServiceUUIDs {
            let peripherals = centralManager.retrieveConnectedPeripherals(withServices: [serviceUUID])
            for peripheral in peripherals {
                found[peripheral.identifier] = peripheral
            }
        }

        // Filter to likely watches by name
        var connectedWatchIds = Set<String>()
        var result: [DiscoveredWatch] = []

        for peripheral in found.values {
            guard let name = peripheral.name, !name.isEmpty else { continue }
            let isWatch = Self.isWatchName(name)
            let savedWatches = loadPersistedWatches()
            let wasPreviouslySeen = savedWatches.contains { $0.id == peripheral.identifier.uuidString }

            guard isWatch || wasPreviouslySeen else { continue }

            // Persist this watch
            savePersistedWatch(PersistedWatch(id: peripheral.identifier.uuidString, name: name))
            connectedWatchIds.insert(peripheral.identifier.uuidString)

            result.append(DiscoveredWatch(
                id: peripheral.identifier,
                name: name,
                isConnected: true,
                peripheral: peripheral
            ))
        }

        // Add offline (persisted but not currently connected) watches
        for saved in loadPersistedWatches() {
            if !connectedWatchIds.contains(saved.id), let uuid = UUID(uuidString: saved.id) {
                result.append(DiscoveredWatch(
                    id: uuid,
                    name: saved.name,
                    isConnected: false,
                    peripheral: nil
                ))
            }
        }

        DispatchQueue.main.async {
            // Connected watches first, then offline
            self.discoveredWatches = result.sorted { $0.isConnected && !$1.isConnected }
            let connected = result.filter { $0.isConnected }.count
            self.logger.info("Watches: \(connected) connected, \(result.count - connected) offline")
        }
    }

    // MARK: - Watch Persistence

    private static let persistedWatchesKey = "persistedWatches"

    private func loadPersistedWatches() -> [PersistedWatch] {
        guard let data = UserDefaults.standard.data(forKey: Self.persistedWatchesKey),
              let watches = try? JSONDecoder().decode([PersistedWatch].self, from: data) else {
            return []
        }
        return watches
    }

    private func savePersistedWatch(_ watch: PersistedWatch) {
        var watches = loadPersistedWatches()
        if let index = watches.firstIndex(where: { $0.id == watch.id }) {
            watches[index] = watch
        } else {
            watches.append(watch)
        }
        if let data = try? JSONEncoder().encode(watches) {
            UserDefaults.standard.set(data, forKey: Self.persistedWatchesKey)
        }
    }

    /// Start periodic scanning for connected watches
    func startWatchRefresh() {
        refreshConnectedWatches()
        scanTimer?.invalidate()
        scanTimer = Timer.scheduledTimer(withTimeInterval: 10, repeats: true) { [weak self] _ in
            self?.refreshConnectedWatches()
        }
    }

    func stopWatchRefresh() {
        scanTimer?.invalidate()
        scanTimer = nil
    }

    // MARK: - Advertising

    func startAdvertising() {
        guard peripheralManager.state == .poweredOn else {
            logger.warning("Cannot advertise: Bluetooth not powered on")
            return
        }

        if peripheralManager.isAdvertising {
            isAdvertising = true
            return
        }

        peripheralManager.startAdvertising([
            CBAdvertisementDataLocalNameKey: BLEConstants.advertisingLocalName,
            CBAdvertisementDataServiceUUIDsKey: [BLEConstants.companionServiceUUID]
        ])

        logger.info("Started advertising as '\(BLEConstants.advertisingLocalName)'")
    }

    func stopAdvertising() {
        peripheralManager.stopAdvertising()
        isAdvertising = false
        logger.info("Stopped advertising")
    }

    private func setupServices() {
        guard companion == nil else { return }
        // 清掉 iOS 還原的舊服務（可能是舊版 App 留下、未要求加密的）
        peripheralManager.removeAllServices()
        let companion = CompanionService()
        peripheralManager.add(companion.service)
        self.companion = companion
        logger.info("Companion service added")
    }
}

// MARK: - CBPeripheralManagerDelegate
extension PeripheralManager: CBPeripheralManagerDelegate {

    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        bluetoothState = peripheral.state
        logger.info("Peripheral Bluetooth state: \(peripheral.state.rawValue)")
        if peripheral.state != .poweredOn {
            // 低於 .poweredOff 的狀態，系統會清空所有服務，也會停止廣播（CBPeripheralManager.h）
            let removesServices = peripheral.state.rawValue < CBManagerState.poweredOff.rawValue
            // 不清掉的話，再次開啟時不會重新加入，通話狀態也會送給已經不在的特徵值
            if removesServices {
                companion = nil
                isAdvertising = false
            }
            MainActor.assumeIsolated { healthLink.bluetoothOff(servicesRemoved: removesServices) }
        }

        switch peripheral.state {
        case .poweredOn:
            // setupServices() 可能移除所有服務，所以健康服務要在它之後加入
            let removesAllServices = companion == nil
            setupServices()
            MainActor.assumeIsolated { healthLink.bluetoothOn(servicesRemoved: removesAllServices) }
            if settingsStore.autoAdvertise {
                startAdvertising()
            }
        case .poweredOff:
            isAdvertising = false
            discoveredWatches = []
        default:
            break
        }
    }

    func peripheralManagerDidStartAdvertising(_ peripheral: CBPeripheralManager, error: Error?) {
        if let error = error {
            logger.error("Failed to start advertising: \(error.localizedDescription)")
            isAdvertising = false
        } else {
            isAdvertising = true
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didSubscribeTo characteristic: CBCharacteristic) {
        if MainActor.assumeIsolated({ healthLink.subscribed(central, to: characteristic) }) { return }
        logger.info("Central subscribed: \(central.identifier)")
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFrom characteristic: CBCharacteristic) {
        if MainActor.assumeIsolated({ healthLink.unsubscribed(central, from: characteristic) }) { return }
        logger.info("Central unsubscribed: \(central.identifier)")
    }

    func peripheralManagerIsReady(toUpdateSubscribers peripheral: CBPeripheralManager) {
        MainActor.assumeIsolated { healthLink.readyToSend() }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error { logger.error("Failed to add a service: \((error as NSError).code)") }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveRead request: CBATTRequest) {
        if request.characteristic.uuid == BLEConstants.connectionStatusUUID {
            request.value = Data([0x01])
            peripheral.respond(to: request, withResult: .success)
        } else if request.characteristic.uuid == BLEConstants.callStateCharacteristicUUID {
            request.value = Data([callStateObserver.currentState])
            peripheral.respond(to: request, withResult: .success)
        } else {
            peripheral.respond(to: request, withResult: .attributeNotFound)
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        let isHealth = MainActor.assumeIsolated {
            healthLink.receive(requests) { peripheral.respond(to: $0, withResult: $1) }
        }
        // 整組都不能處理，或已經回應過
        if isHealth == false { return }
        for request in requests {
            if request.characteristic.uuid == BLEConstants.quickReplyCharacteristicUUID,
               let data = request.value,
               let payload = String(data: data, encoding: .utf8) {
                logger.info("Quick reply received")
                handleQuickReply(payload)
            }
            if isHealth == nil { peripheral.respond(to: request, withResult: .success) }
        }
    }

    private func handleQuickReply(_ payload: String) {
        DispatchQueue.main.async {
            QuickReplyLauncher.shared.deliver(payload)
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, willRestoreState dict: [String: Any]) {
        logger.info("Restoring peripheral manager state")
        if let services = dict[CBPeripheralManagerRestoredStateServicesKey] as? [CBMutableService] {
            companion = CompanionService(restoring: services)
            MainActor.assumeIsolated { healthLink.restore(services) }
        }
        if peripheral.isAdvertising {
            isAdvertising = true
        }
    }
}

// MARK: - CBCentralManagerDelegate
extension PeripheralManager: CBCentralManagerDelegate {

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        logger.info("Central Bluetooth state: \(central.state.rawValue)")

        if central.state == .poweredOn {
            startWatchRefresh()
        } else {
            stopWatchRefresh()
            DispatchQueue.main.async {
                self.discoveredWatches = []
            }
        }
    }
}

// MARK: - DiscoveredWatch Model
struct DiscoveredWatch: Identifiable {
    let id: UUID
    let name: String
    let isConnected: Bool
    let peripheral: CBPeripheral?
}

// MARK: - Persisted Watch (for offline display)
struct PersistedWatch: Codable {
    let id: String // UUID string
    let name: String
}

// MARK: - Companion GATT Service

/// 提供給手錶的自訂服務。每個特徵值都要求加密連線，也就是只有配對過的裝置能讀寫。
///
/// 快速回覆會執行使用者的「WearBridge Reply」捷徑來傳訊息。若不要求加密，
/// 附近任何藍牙裝置都能冒充手錶，用使用者的名義傳送任意內容。
/// 手錶在完成 ANCS 配對後才存取這些特徵值，因此正常使用時不會多跳配對視窗。
struct CompanionService {
    let service: CBMutableService
    let callState: CBMutableCharacteristic

    init() {
        let status = CBMutableCharacteristic(
            type: BLEConstants.connectionStatusUUID,
            properties: [.read, .notifyEncryptionRequired],
            value: nil,
            permissions: [.readEncryptionRequired]
        )
        // 不提供 writeWithoutResponse：未加密的寫入要能明確被拒絕，而不是無聲消失
        let quickReply = CBMutableCharacteristic(
            type: BLEConstants.quickReplyCharacteristicUUID,
            properties: [.write],
            value: nil,
            permissions: [.writeEncryptionRequired]
        )
        callState = CBMutableCharacteristic(
            type: BLEConstants.callStateCharacteristicUUID,
            properties: [.read, .notifyEncryptionRequired],
            value: nil,
            permissions: [.readEncryptionRequired]
        )
        service = CBMutableService(type: BLEConstants.companionServiceUUID, primary: true)
        service.characteristics = [status, quickReply, callState]
    }

    /// 沿用 iOS 在背景重新啟動 App 時還原的服務。只要有任何特徵值未要求加密就不沿用。
    init?(restoring services: [CBMutableService]) {
        guard let service = services.first(where: { $0.uuid == BLEConstants.companionServiceUUID }),
              let characteristics = service.characteristics as? [CBMutableCharacteristic],
              characteristics.allSatisfy({ $0.permissions.isDisjoint(with: [.readable, .writeable]) }),
              let callState = characteristics.first(where: { $0.uuid == BLEConstants.callStateCharacteristicUUID })
        else { return nil }
        self.service = service
        self.callState = callState
    }
}
