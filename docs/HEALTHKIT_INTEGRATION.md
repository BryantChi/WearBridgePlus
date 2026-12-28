# Apple Health 整合設計

> 狀態：**尚未實作**。這是 Phase 5 的設計依據。

## 簽章成本

**決定（2026-12-28）：以免費帳號為主。**

| | 免費 Apple 帳號 | Apple Developer Program（每年付費） |
|---|---|---|
| 安裝有效期 | 7 天，到期要重新安裝 | 1 年 |
| 裝置數、App 數 | 3 台裝置，每台 3 個 App | 較多 |
| HealthKit | 可以（Apple 文件，尚未實際簽章驗證） | 可以 |

依據：[Apple 方案比較](https://developer.apple.com/support/compare-memberships)、[iOS 各方案可用的能力](https://developer.apple.com/help/account/reference/supported-capabilities-ios)。通知功能不需要 iPhone App，完全免費。Apple Health 同步也可以免費，代價是 iPhone App 每 7 天要用電腦重新安裝一次；到期期間 App 打不開，手錶要保留尚未同步的資料，等重新安裝後補傳。

## 寫入規則

- 只寫入 HealthKit 開放寫入的型別，清單見 [HEALTH_CAPABILITY_MATRIX](HEALTH_CAPABILITY_MATRIX.md)。沒有對應型別就不寫，不用相近的指標代替。
- 每筆資料帶 `HKMetadataKeySyncIdentifier` 與 `HKMetadataKeySyncVersion`：同一筆重送不會重複，修正時以較大的版本取代。
- 時間以 UTC 傳送，另外記錄時區。
- `requestAuthorization` 回傳成功**不代表**使用者同意。寫入前以 `authorizationStatus(for:)` 逐項確認，並把結果顯示給使用者。
- 步數標示來源裝置為手錶，由 Apple Health 的來源優先順序避免與 iPhone 重複計算。

## 背景同步

iOS 可以因藍牙事件喚醒 App，但不保證時間；使用者從多工畫面滑掉 App 後就不會再喚醒。因此手錶要保留尚未確認的資料，等下次連線續傳，並提供手動同步。
