import CoreBluetooth

/// BLE constants for the WearBridge companion app.
/// Note: ANCS itself is system-managed. These are for our custom companion service.
enum BLEConstants {
    /// Custom service UUID for the companion app (not ANCS — that's system-managed)
    static let companionServiceUUID = CBUUID(string: "A0E3D5B1-4C6F-4E8A-9B2D-7F1E3A5C8D0B")

    /// Characteristic: connection status (readable, notifiable)
    static let connectionStatusUUID = CBUUID(string: "A0E3D5B2-4C6F-4E8A-9B2D-7F1E3A5C8D0B")

    /// Characteristic: quick reply (writable by watch)
    static let quickReplyCharacteristicUUID = CBUUID(string: "A0E3D5B3-4C6F-4E8A-9B2D-7F1E3A5C8D0B")

    /// Characteristic: call state (readable, notifiable — pushes call state to watch)
    static let callStateCharacteristicUUID = CBUUID(string: "A0E3D5B4-4C6F-4E8A-9B2D-7F1E3A5C8D0B")

    /// 健康同步的服務。手錶端在 `AncsConstants.kt`，兩端必須完全相同
    static let healthServiceUUID = CBUUID(string: "57F3378D-898A-496F-8B8D-2DBC41DE98ED")

    /// 手錶寫入 HELLO 與心率
    static let healthUploadUUID = CBUUID(string: "A017EB87-32C3-4DB5-88EC-521636034D0A")

    /// 手錶訂閱，iPhone 送出 HELLO_OK、COMMIT、SYNC_NOW
    static let healthReplyUUID = CBUUID(string: "F4E05060-5235-49D9-9C50-8DDE5C34ED30")

    /// Call state values sent over BLE
    static let callStateIdle: UInt8 = 0x00
    static let callStateRinging: UInt8 = 0x01
    static let callStateActive: UInt8 = 0x02
    static let callStateEnded: UInt8 = 0x03

    /// State restoration identifier
    static let restoreIdentifier = "com.wearos.ancsbridge.peripheral"

    /// Local name advertised to the watch
    static let advertisingLocalName = "WearBridge"
}
