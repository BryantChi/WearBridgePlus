# 上游專案分析

分析對象：[k97/WearBridge](https://github.com/k97/WearBridge)，MIT 授權，`main` 分支 commit `9bd413bf4c938d69e5e65e0dcc2968c4a6ef4a78`（2026-12-07）。沒有 tag，也沒有 release。

## 基準測試（修改前）

| 檢查 | 結果 |
|---|---|
| 手錶單元測試 | 44 個通過 |
| Debug、Release 編譯 | 成功（65.6 MB、3.04 MB） |
| `lintDebug` | **失敗**：2 個錯誤、51 個警告。上游 CI 沒有執行 lint，所以沒發現 |
| iPhone App 無簽章裝置編譯 | 成功 |
| iPhone 測試（`xcodebuild test`） | 本機無法執行：App 需要 iOS 26，本機只有 iOS 18.0 模擬器。改把藍牙與資料層單獨編成測試包，5 個通過 |

## 架構

| 部分 | 內容 |
|---|---|
| `wearos-app/` | Kotlin 2.1.0、Compose for Wear OS、單一模組。`ble/` 負責連線，`ancs/` 解析協定與顯示通知，`ams/` 控制音樂，`ui/` 畫面 |
| `ios-app/` | Swift、SwiftUI，選用。提供配對時的廣播、快速回覆與即時通話狀態 |

架構清楚，協定解析與系統呼叫大致分離，所以沒有重寫，也沒有拆成多個模組：目前約 40 個檔案，拆分只會增加編譯設定。加入健康功能時再評估。

## README 說法與實際程式碼的落差

| 上游 README | 實際情況 |
|---|---|
| 依類別有不同震動（訊息 50ms、來電兩下） | 程式碼沒有實作，震動由系統頻道決定 |
| 「從裝置清單選擇 iPhone」 | 沒有清單，會自動連上第一個找到的裝置 |
| 60 秒寬限期避免震動風暴 | 有，但這 60 秒內的**新通知也會全部遺失** |
| 快速回覆 | 只有在 iPhone 裝了 App、建立同名捷徑，而且 App 在前景時才會自動送出；在背景時要點一下 iPhone 的通知 |
| iPhone App 可自訂回覆清單 | 手錶不會使用這份清單 |
| WhatsApp 來電偵測 | 只認得英文字樣 |
| 75 種以上 App 圖示 | 有，但沒有 LINE 和微信，而且數個代碼已失效（Telegram、Slack、Google Home、GitHub） |

## 處理方式

上游的問題清單與修復結果見 [SECURITY_AUDIT](SECURITY_AUDIT.md) 與 [CHANGELOG](../CHANGELOG.md)，功能對照見 [FEATURE_MATRIX](FEATURE_MATRIX.md)。
