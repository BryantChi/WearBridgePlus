# Apple Health 整合設計

> 狀態：**背景心率的寫入已完成，自動化測試通過，尚未實機驗證，也還沒有推出。** 已發布的版本沒有這個功能。傳輸協定見 [BLE_PROTOCOL](BLE_PROTOCOL.md)。

## 簽章成本

**決定（2026-12-28）：以免費帳號為主。**

| | 免費 Apple 帳號 | Apple Developer Program（每年付費） |
|---|---|---|
| 安裝有效期 | 7 天，到期要重新安裝 | 1 年 |
| 裝置數、App 數 | 3 台裝置，每台 3 個 App；10 個 App ID，7 天後到期 | 較多 |
| HealthKit | 可以。簽章、安裝與授權已實測；寫入資料還沒有 | 可以 |

依據：[Apple 開發者帳號說明](https://developer.apple.com/help/account/basics/about-your-developer-account)（2026-12-30 查閱）、[iOS 各方案可用的能力](https://developer.apple.com/help/account/reference/supported-capabilities-ios/)（2026-12-29 查閱）。

實測：2026-12-29 用免費帳號與空白的測試專案，在 iPhone 17 Pro Max（iOS 27.3、Xcode 27.3）上簽章、安裝並完成授權。到期前覆蓋安裝同一版，授權有保留（1 次）。**到期後重新安裝，授權還在不在，未確認。**

通知功能不需要 iPhone App，完全免費。Apple Health 同步也可以免費，代價是 iPhone App 每 7 天要用電腦重新安裝一次；到期期間 App 打不開，手錶會保留尚未同步的資料，等重新安裝後補傳。

## 安裝

- 要用 Xcode 簽章安裝。沒有 HealthKit 權限的安裝檔打得開，但打開「寫入 Apple 健康」只會一直顯示「沒有完成，請再試一次」。CI 產生的 IPA 沒有簽章，就是這種情況。
- 用 AltStore 等工具重新簽章後能不能用 HealthKit：**未確認**。
- 第一次寫入 Apple 健康後，不要再改 iPhone App 的識別碼。系統會當成另一個 App，新舊資料的來源不同，重送時也可能重複。
- 移除 iPhone App 時，iOS 會另外詢問要不要一併刪除它寫入的健康資料（iOS 27.3 模擬器，2026-12-30）。

## 寫入規則

- 目前**只寫入心率**，來源是手錶的背景心率。不寫步數、睡眠、運動與路線，也不讀取任何資料。
- 只寫入 HealthKit 開放寫入的型別，清單見 [HEALTH_CAPABILITY_MATRIX](HEALTH_CAPABILITY_MATRIX.md)。沒有對應型別就不寫，不用相近的指標代替。
- 每筆資料帶 `HKMetadataKeySyncIdentifier`（固定識別碼）與 `HKMetadataKeySyncVersion`（版本，目前固定 1）：同一筆重送不會重複。
- 時間以 UTC 傳送；知道時區時，寫在 `HKMetadataKeyTimeZone`。
- 來源裝置標示為手錶，附上廠牌、型號與 App 版本。
- `requestAuthorization` 回傳成功**不代表**使用者同意。寫入前以 `authorizationStatus(for:)` 確認，並把結果顯示給使用者。
- 權限只由使用者打開開關或按「完成授權」時要求，打開頁面不會跳出授權畫面。
- Apple 健康確定存好之後，才通知手錶。

## 背景同步

iOS 可以因藍牙事件喚醒 App，但不保證時間；使用者從多工畫面滑掉 App 後就不會再喚醒。因此手錶會保留尚未確認的資料，等下次連線續傳，也可以按「立即同步」。

- 尚未確認的資料最多保留 90 天，細節見 [PRIVACY_POLICY](PRIVACY_POLICY.md)。
- 沒有使用 HealthKit 的背景傳送權限（`healthkit.background-delivery`）：App 只寫入，不需要。
- App 在背景或 iPhone 鎖定時實際收不收得到、寫入要多久：**未確認**，是 [TEST_PLAN](TEST_PLAN.md) 的 H2、H3。
