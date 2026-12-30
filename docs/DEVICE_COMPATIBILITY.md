# 裝置相容性

> **這個版本只在小米 Watch 5 上實測過，而且只有部分功能**，結果見 [TEST_RESULTS](TEST_RESULTS.md)。上游在其他手錶上的測試結果，不代表修改後的版本可用。

標示方式（依規格）：已實機驗證／已自動化測試／原始碼支援／理論可行／尚未驗證／不支援。

## 手錶

| 裝置 | 本版本 | 上游版本的紀錄 | 說明 |
|---|---|---|---|
| 小米 Watch 5 國際版 | **部分已實機驗證**：配對、自動重連、訊息通知、在手錶上更新、連線紀錄；來電只測過用快速回覆拒接 1 次。其餘待測 | 無 | 訊息會晚約 1～14 秒，原因未確認。1.0.7～1.0.9 休眠時常常不震動，1.0.10 起實測的 4 則都有震動，清單接近 20 則時還沒測。使用者遇過一次離開範圍後沒有自動連回，原因未確認。其他見下方 |
| Google Pixel Watch 2（Wear OS 5） | 尚未驗證 | 上游作者主要測試機 | |
| Samsung Galaxy Watch 5 | 尚未驗證 | 上游作者次要測試機 | 彈出通知要用 MessagingStyle 才會顯示內文 |
| OnePlus Watch 2（Wear OS 5） | 尚未驗證 | 社群回報可用 | 沒有系統來電功能，改用 App 自己的來電畫面 |
| 其他 Wear OS 4 以上（API 33+） | 原始碼支援 | – | 需要藍牙 LE |
| Wear OS 3 以下 | 不支援 | – | `minSdk` 是 33 |

## iPhone

| 裝置 | 狀態 |
|---|---|
| iPhone 17 Pro Max（iOS 27.3） | **部分已實機驗證**：搭配小米 Watch 5，裝好 iPhone App 後，打開它之前與之後、手錶重開藍牙後、滑掉它之後，手錶都收得到訊息（1.0.12，每種情況 1 則）。其餘待測。上游作者使用同款測試，系統是 iOS 26 |
| 其他 iPhone | 通知功能理論可行（ANCS 是 iOS 內建服務）；iPhone App 需要 iOS 26 |

## 小米 Watch 5：已知與未知

| 項目 | 內容 | 依據 |
|---|---|---|
| 官方是否支援 iPhone | **不支援**，官方要求 Android 手機 | 小米官網（搜尋摘要；官網拒絕自動讀取，請自行確認） |
| 系統 | Wear OS 6 | 媒體報導（Notebookcheck、TechRadar） |
| 晶片 | Snapdragon W5 Gen 1 加 BES2800 | 同上 |
| 螢幕 | 1.54 吋圓形、480×480 | 同上。本專案的畫面測試使用這個尺寸 |
| 藍牙 | 5.4 | 同上 |
| Android API Level | 尚未確認 | 需要實機 |
| Health Services 支援項目 | 手錶回報支援心率、背景心率、步數、距離、總熱量、樓層、爬升與 11 種運動；**睡著或醒著沒有開放**。這只是手錶回報有支援，數值還沒有測 | 實機的「健康與運動 → 感測器支援」頁，見 [TEST_RESULTS](TEST_RESULTS.md) |
| 系統來電功能（Telecom） | 尚未確認 | 沒有也能用，會改用 App 的來電畫面 |

官方不支援 iPhone，代表**手錶首次設定與 Mi Fitness 仍然需要一支 Android 手機**。本專案要做到的是設定完成後，日常通知不再依賴它。

另外，小米 Watch **S5** 支援 iOS，但那是不同產品、不同系統，不能互相參考。

### 拿到手錶後先收集這些資訊

```bash
adb shell getprop ro.build.version.sdk          # API Level
adb shell getprop ro.build.version.release
adb shell pm list features | grep -E 'telecom|bluetooth_le|sensor|watch'
```

再開啟手錶 App 的「設定 → 診斷」，記下每個檢查項目的結果。完整清單見 [TEST_PLAN](TEST_PLAN.md)。
