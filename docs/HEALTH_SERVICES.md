# 手錶健康與運動功能

> 狀態：**程式已完成並通過自動化測試，實際量測的數值還沒有在任何手錶上測過。** 在小米 Watch 5 上只看過「感測器支援」頁：手錶回報支援心率、背景心率、步數、距離、總熱量、樓層、爬升與 11 種運動，不支援「睡著或醒著」（見 [TEST_RESULTS](TEST_RESULTS.md) 的〈實機測試〉）。

資料由手錶上的 Health Services（Google 提供給手錶 App 的感測器服務）自行量測，**不是**小米 App 的紀錄，來源一律標示為「WearBridge 自行量測」。

## 能記錄什麼

所有項目預設關閉，在「健康與運動」裡逐項開啟，開啟時才要求權限。

| 項目 | 何時量測 | 使用的介面 | 權限 | 保存多久 |
|---|---|---|---|---|
| 每日活動：步數、距離、總熱量、樓層、爬升 | 背景 | `PassiveMonitoringClient` | 活動辨識 | 直到你清除 |
| 睡眠時間：何時睡著、何時醒來 | 背景 | 同上（`USER_ACTIVITY_ASLEEP`） | 活動辨識 | 直到你清除 |
| 背景心率：每分鐘最多一筆 | 背景 | 同上 | 感測器、背景感測器 | 30 天；開啟同步時，還沒傳到 iPhone 的最多 90 天（還沒有推出） |
| 即時心率 | 只在心率頁開著時 | `MeasureClient` | 感測器 | 不儲存 |
| 運動紀錄：11 種 | 你按下開始之後 | `ExerciseClient` | 活動辨識、感測器；戶外運動另需定位 | 直到你刪除 |

手錶是否真的支援每一項，由廠商決定。「健康與運動 → 感測器支援」會列出這支手錶回報的結果，不支援的項目無法開啟。

## 睡眠：能做到與做不到的

**能做到**：入睡與醒來時間、實際睡著的時間、中途醒來的次數與分鐘數、睡著時的平均心率（需要同時開啟背景心率）。

**做不到**：深睡、淺睡、REM、睡眠分數。Health Services 只回報「睡著」或「醒著」，而且這一項是選配。**小米 Watch 5 沒有開放給 App**（2026-12-29 在「感測器支援」頁確認，權限都已允許），所以這支手錶不能用本 App 記錄睡眠。手錶的原廠 App 仍會記錄，要另外接，做法見 [能力矩陣](HEALTH_CAPABILITY_MATRIX.md)。

規則：

- 醒來不到 60 分鐘又睡著，算同一次睡眠。
- 日期以醒來那天為準。
- 手錶漏報「醒來」時，那一段的長度無從得知，**整段捨棄，不自己填時間**。超過 16 小時也視為漏報。
- 睡眠平均心率不是靜止心率，畫面上不會這樣稱呼。

## 運動紀錄

戶外跑步、跑步機、健走、登山、自行車、泳池游泳、開放水域游泳、重量訓練、瑜伽、高強度間歇訓練、自由訓練。

記錄開始與結束時間、時區、實際運動時間（不含暫停）、距離、總熱量、平均與最高心率、最高速度、爬升、最大攝氧量（VO2 Max）、逐筆心率與 GPS 路線。沒有量到的項目顯示為沒有資料，不會補 0。

- **同一時間只有一個 App 能記錄運動。** 小米原廠 App 正在記錄時，會先問你要不要結束它。本 App 絕不自動開始運動。
- 泳池游泳不記錄距離：要先知道池長，用猜的會得到錯誤的距離。
- 每 10 秒存檔一次。App 中途被系統關閉時，重開後會接回仍在進行的運動；已經停止的，以最後更新的時間結束。
- 結束失敗時會明白告訴你「手錶仍在記錄」，不會假裝已經結束。

## 程式怎麼分工

```
畫面（HealthScreens）
   │ 只接收狀態
   ▼
BackgroundRecording（背景項目的開關）   WorkoutController（一次運動的狀態）
   │                                        │
   ▼                                        ▼
HealthProvider（資料來源的介面）◄── HealthServicesProvider（目前唯一的實作）
   ▲
   │ 系統送來背景資料
PassiveDataService ──► HealthDatabase（手錶上的 SQLite）
```

`HealthProvider` 可以替換：測試用假的來源，日後若有其他合法來源，也只要新增一個實作。

## 開發時要知道的平台行為

| 行為 | 對策 |
|---|---|
| 手錶沒有 Health Services 時，函式庫丟出 `CancellationException`。協程把它當成「正常取消」，會無聲結束 | 所有呼叫都經過 `healthCall { }`，轉成 `HealthUnavailableException`，並加上 10 秒逾時 |
| 系統每個 App 只保留**一份**背景註冊，後者取代前者 | 每次都送出全部開啟中的項目 |
| 重新開機後註冊消失，服務可能要 10 秒以上才回應 | App 啟動時重新註冊，最多重試 5 次 |
| `activeDuration` 是上次開始或暫停那一刻的累計值 | 進行中要再加上之後經過的時間，見 `activeMillis()` |
| 背景資料批次送達，同一批可能同時有昨天和今天 | 依「日期＋項目」各取最新的一筆 |
| 健康類型的前景服務至少需要一項感測器權限 | 沒有權限就不啟動，否則會閃退 |

## 還沒推出與還沒做

- **背景心率傳到 iPhone、寫入 Apple 健康**：程式已寫好，自動化測試通過，**尚未實機驗證，也還沒有推出**。做法見 [HEALTHKIT_INTEGRATION](HEALTHKIT_INTEGRATION.md)。
- 其他健康資料的同步還沒做。
- target SDK 目前是 35。升到 36 時，心率權限要改用 `READ_HEART_RATE` 與 `READ_HEALTH_DATA_IN_BACKGROUND`。

## 依據

[背景監測](https://developer.android.com/health-and-fitness/health-services/monitor-background)、[權限](https://developer.android.com/health-and-fitness/health-services/permissions)、[資料型別相容性](https://developer.android.com/health-and-fitness/health-services/compatibility)，以及 `health-services-client` 1.1.0 的原始碼。
