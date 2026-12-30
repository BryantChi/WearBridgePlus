import Combine
import CoreBluetooth
import os

// MARK: - 服務

/// 健康同步的藍牙服務。只有使用者打開「寫入 Apple 健康」時才提供，與 `CompanionService` 互不影響。
/// 兩個特徵值都要求加密連線，也就是只有配對過的裝置能使用。
struct HealthSyncService {
    let service: CBMutableService
    let upload: CBMutableCharacteristic
    let reply: CBMutableCharacteristic

    init() {
        // 手錶用免回應寫入：需回應的寫入在 App 沒有回應時會拖住通知。
        // 兩種都支援，是為了實機上免回應不可靠時，只改手錶就能換回來
        upload = CBMutableCharacteristic(type: BLEConstants.healthUploadUUID, properties: [.write, .writeWithoutResponse],
                                         value: nil, permissions: [.writeEncryptionRequired])
        reply = CBMutableCharacteristic(type: BLEConstants.healthReplyUUID, properties: [.notifyEncryptionRequired],
                                        value: nil, permissions: [.readEncryptionRequired])
        service = CBMutableService(type: BLEConstants.healthServiceUUID, primary: true)
        service.characteristics = [upload, reply]
    }

    /// 沿用 iOS 在背景重新啟動 App 時還原的服務。少了特徵值，或有任何一個沒有要求加密，就不沿用
    init?(restoring service: CBMutableService) {
        guard service.uuid == BLEConstants.healthServiceUUID,
              let characteristics = service.characteristics as? [CBMutableCharacteristic],
              characteristics.allSatisfy({
                  $0.permissions.isDisjoint(with: [.readable, .writeable]) && $0.properties.isDisjoint(with: [.notify, .indicate])
              }),
              let upload = characteristics.first(where: { $0.uuid == BLEConstants.healthUploadUUID }),
              upload.properties.isSuperset(of: [.write, .writeWithoutResponse]), upload.permissions.contains(.writeEncryptionRequired),
              let reply = characteristics.first(where: { $0.uuid == BLEConstants.healthReplyUUID }),
              reply.properties.contains(.notifyEncryptionRequired)
        else { return nil }
        self.service = service
        self.upload = upload
        self.reply = reply
    }
}

// MARK: - 用到的系統功能

// CBCentral 與 CBATTRequest 不能自行建立，所以測試換成假的

/// 連進來的裝置
protocol SyncCentral: AnyObject {
    var identifier: UUID { get }
    var maximumUpdateValueLength: Int { get }
}

extension CBCentral: SyncCentral {}

protocol AttributeWrite {
    var characteristic: CBCharacteristic { get }
    var offset: Int { get }
    var value: Data? { get }
    var sender: any SyncCentral { get }
}

extension CBATTRequest: AttributeWrite {
    var sender: any SyncCentral { central }
}

protocol HealthSyncServer: AnyObject {
    func add(_ service: CBMutableService)
    func remove(_ service: CBMutableService)
    /// - Returns: false 代表佇列滿了，要等系統通知再送
    func notify(_ value: Data, for characteristic: CBMutableCharacteristic, to centrals: [any SyncCentral]) -> Bool
}

extension CBPeripheralManager: HealthSyncServer {
    func notify(_ value: Data, for characteristic: CBMutableCharacteristic, to centrals: [any SyncCentral]) -> Bool {
        // 不能傳 nil，那會送給所有訂閱的裝置
        updateValue(value, for: characteristic, onSubscribedCentrals: centrals.compactMap { $0 as? CBCentral })
    }
}

// MARK: - 藍牙與流程之間

/// 依開關加入與移除服務，並在藍牙與 `SyncSession` 之間轉交 bytes。
@MainActor
final class HealthSyncLink {
    let session: SyncSession
    weak var server: (any HealthSyncServer)?

    private static let logger = Logger(subsystem: "com.wearos.ancsbridge", category: "HealthSync")

    private var isEnabled = false
    private var isBluetoothOn = false
    /// 系統裡目前的服務。藍牙關閉時仍然留在系統裡
    private var published: HealthSyncService?
    /// 還原後不沿用的舊服務，等藍牙開啟時移除
    private var unusable: [CBMutableService] = []
    private var centrals: [UUID: any SyncCentral] = [:]
    /// 依先後送出。佇列滿了時留在這裡，確認才不會遺失
    private var outbox: [(device: UUID, bytes: Data)] = []
    private var isQueueFull = false
    private var settingsChange: AnyCancellable?

    init(settings: SettingsStore, session: SyncSession? = nil) {
        self.session = session ?? SyncSession(settings: settings)
        self.session.send = { [weak self] in self?.send($0, to: $1) ?? false }
        // 只在新的 HELLO 時呼叫。重新連線不一定有訂閱的回呼，所以這裡也要再試
        self.session.discardReplies = { [weak self] device in self?.dropReplies(to: device) }
        // 訂閱的當下就會收到目前的值。@Published 在改變之前通知，所以要用傳進來的值
        settingsChange = settings.$writeToHealth.sink { [weak self] isEnabled in
            MainActor.assumeIsolated { self?.setEnabled(isEnabled) }
        }
    }

    // MARK: 加入與移除

    private func setEnabled(_ enabled: Bool) {
        isEnabled = enabled
        if !enabled { dropConnections() }
        publish()
    }

    /// 只加入或移除健康服務，不能動到其他服務，也不影響廣播
    private func publish() {
        guard isBluetoothOn, let server else { return }
        if isEnabled, published == nil {
            let new = HealthSyncService()
            published = new
            server.add(new.service)
            Self.logger.info("Health service added")
        } else if !isEnabled, let old = published {
            published = nil
            server.remove(old.service)
            Self.logger.info("Health service removed")
        }
    }

    /// - Parameter subscribers: 還原的服務目前有哪些裝置訂閱
    func restore(_ services: [CBMutableService],
                 subscribers: (HealthSyncService) -> [any SyncCentral] = { $0.reply.subscribedCentrals ?? [] }) {
        let restored = services.filter { $0.uuid == BLEConstants.healthServiceUUID }
        published = isEnabled ? restored.lazy.compactMap(HealthSyncService.init(restoring:)).first : nil
        unusable = restored.filter { $0 !== published?.service }
        if let published { subscribers(published).forEach(add) }
    }

    /// - Parameter servicesRemoved: 剛剛呼叫過 `removeAllServices()`，還原的服務也不在了
    func bluetoothOn(servicesRemoved: Bool) {
        if servicesRemoved {
            forgetServices()
        } else {
            unusable.forEach { server?.remove($0) }
            unusable = []
        }
        isBluetoothOn = true
        publish()
    }

    /// - Parameter servicesRemoved: 低於 `.poweredOff` 的狀態會清空系統裡的服務，要重新加入（CBPeripheralManager.h）
    func bluetoothOff(servicesRemoved: Bool) {
        isBluetoothOn = false
        dropConnections()
        if servicesRemoved { forgetServices() }
    }

    private func forgetServices() {
        published = nil
        unusable = []
        dropConnections()
    }

    private func dropConnections() {
        centrals = [:]
        outbox = []
        // 連線沒了就不會再有「可以送了」的通知
        isQueueFull = false
        session.disconnectAll()
    }

    // MARK: 訂閱與寫入

    /// - Returns: 是不是健康服務的特徵值
    func subscribed(_ central: any SyncCentral, to characteristic: CBCharacteristic) -> Bool {
        guard published != nil, characteristic.uuid == BLEConstants.healthReplyUUID else { return false }
        add(central)
        readyToSend()
        Self.logger.info("Watch subscribed, limit \(central.maximumUpdateValueLength) bytes")
        return true
    }

    private func add(_ central: any SyncCentral) {
        centrals[central.identifier] = central
        session.subscribed(central.identifier)
    }

    func unsubscribed(_ central: any SyncCentral, from characteristic: CBCharacteristic) -> Bool {
        guard published != nil, characteristic.uuid == BLEConstants.healthReplyUUID else { return false }
        centrals[central.identifier] = nil
        session.unsubscribed(central.identifier)
        dropReplies(to: central.identifier)
        Self.logger.info("Watch unsubscribed")
        return true
    }

    /// 馬上回應藍牙，不等 HealthKit：有沒有存進 Apple 健康只用 COMMIT 表示。
    ///
    /// 公開的 API 不會說是哪一種寫入，而 CBPeripheralManager.h 說明不論哪一種，每次回呼都要回應一次，要不要真的送出由系統決定。
    ///
    /// - Returns: 有沒有處理。nil 代表不是健康服務的，還沒有回應
    func receive<Write: AttributeWrite>(_ writes: [Write], respond: (Write, CBATTError.Code) -> Void) -> Bool? {
        let uploads = writes.filter { $0.characteristic.uuid == BLEConstants.healthUploadUUID }
        guard published != nil, !uploads.isEmpty, let first = writes.first else { return nil }
        // 一次寫入就是一則完整的訊息。分段的只能整組拒絕
        guard uploads.allSatisfy({ $0.offset == 0 }) else {
            Self.logger.error("Refused a fragmented write")
            respond(first, .invalidOffset)
            return false
        }
        respond(first, .success)
        for upload in uploads {
            centrals[upload.sender.identifier] = upload.sender
            session.receive(upload.value ?? Data(), from: upload.sender.identifier)
        }
        return true
    }

    // MARK: 送出

    private func send(_ bytes: Data, to device: UUID) -> Bool {
        guard published != nil, centrals[device] != nil else { return false }
        outbox.append((device, bytes))
        flush()
        return true
    }

    /// 丟掉一個裝置的舊回覆，其他裝置的照原順序再試一次
    private func dropReplies(to device: UUID) {
        outbox.removeAll { $0.device == device }
        readyToSend()
    }

    /// 系統通知可以送了，或連線有變動時呼叫。
    ///
    /// 佇列滿了之後手錶斷線，Apple 沒有說明還會不會通知，只等通知可能永遠不再送出。
    /// 還是滿的話，再試一次只會得到 false，內容留在原位；系統也會因此在有空間時再通知。
    func readyToSend() {
        isQueueFull = false
        flush()
    }

    private func flush() {
        guard let server, let published else { return }
        while !isQueueFull, let next = outbox.first {
            if let central = centrals[next.device] {
                let limit = central.maximumUpdateValueLength
                if next.bytes.count > limit {
                    // 系統會無聲截斷，所以不送。手錶等不到回覆會自己停止
                    Self.logger.error("Reply not sent: \(next.bytes.count) bytes, limit \(limit)")
                } else if !server.notify(next.bytes, for: published.reply, to: [central]) {
                    isQueueFull = true
                    return
                }
            }
            outbox.removeFirst()
        }
    }
}
