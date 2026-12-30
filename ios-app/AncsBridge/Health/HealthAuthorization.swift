import Combine
import HealthKit
import UIKit

/// `HealthAuthorization` 用到的 HealthKit 功能，測試換成假的
protocol HealthAuthorizing {
    var isAvailable: Bool { get }
    func authorizationStatus(for type: HKObjectType) -> HKAuthorizationStatus
    /// 成功只代表問完了，使用者拒絕時也一樣成功
    func requestAuthorization(toShare typesToShare: Set<HKSampleType>, read typesToRead: Set<HKObjectType>) async throws
}

extension HKHealthStore: HealthAuthorizing {}

/// 能不能把心率寫進 Apple 健康。只有使用者打開開關或按下按鈕時，才會跳出授權畫面。
///
/// 使用者隨時可以在「設定」更改，所以每次都重新讀取，不沿用之前的結果。
@MainActor
final class HealthAuthorization: ObservableObject {
    enum Status { case unavailable, notAsked, denied, allowed }

    @Published private(set) var status = Status.unavailable
    /// 上次要求授權沒有完成（例如授權畫面逾時），仍然可以再問一次。與被拒絕不同
    @Published private(set) var requestFailed = false
    /// 授權畫面還沒有結束
    @Published private(set) var pendingRequest: Task<Void, Never>?

    private let heartRate = HKQuantityType(.heartRate)
    private let settings: SettingsStore
    private let store: HealthAuthorizing
    private var foreground: AnyCancellable?

    init(settings: SettingsStore, store: HealthAuthorizing = HKHealthStore(), notifications: NotificationCenter = .default) {
        self.settings = settings
        self.store = store
        refresh()
        foreground = notifications.publisher(for: UIApplication.didBecomeActiveNotification)
            .sink { [weak self] _ in self?.refresh() }
    }

    func refresh() {
        status = currentStatus()
        if status != .notAsked { requestFailed = false }
    }

    func setEnabled(_ enabled: Bool) {
        refresh()
        settings.writeToHealth = enabled && status != .unavailable
        request()
    }

    /// 被拒絕後不再要求：系統不會跳出畫面，卻會回報成功
    func request() {
        refresh()
        guard settings.writeToHealth, status == .notAsked, pendingRequest == nil else { return }
        requestFailed = false
        pendingRequest = Task {
            do {
                try await store.requestAuthorization(toShare: [heartRate], read: [])
            } catch {
                requestFailed = true
            }
            pendingRequest = nil
            // 有沒有允許一律以狀態為準，不看上面的結果
            refresh()
        }
    }

    private func currentStatus() -> Status {
        guard store.isAvailable else { return .unavailable }
        return switch store.authorizationStatus(for: heartRate) {
        case .sharingAuthorized: .allowed
        case .sharingDenied: .denied
        default: .notAsked
        }
    }
}
