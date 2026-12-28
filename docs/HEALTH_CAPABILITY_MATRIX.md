# 健康資料能力矩陣

這份文件回答：小米 Watch 5 的健康資料，有哪些能用公開、合法的方式送進 Apple Health？

> 手錶端已完成記錄功能（說明見 [HEALTH_SERVICES](HEALTH_SERVICES.md)），**Apple Health 同步還沒做**，而且全部項目都**尚未在小米 Watch 5 驗證**。拿到手錶後，先看「健康與運動 → 感測器支援」，它會列出這支手錶實際提供的項目。

## 先講結論

1. **讀不到小米原廠的紀錄。** 小米沒有公開的手錶資料 API。原廠睡眠分期、血氧、壓力等紀錄無法取得，也不會用破解方式取得。
2. **可以自己量測**步數、距離、熱量、心率、樓層、爬升、睡著與醒來的時間，以及運動紀錄，來源是 Wear OS 的 Health Services。其中睡眠是選配，小米 Watch 5 沒有提供（2026-12-29 實測）；其他項目手錶都回報有支援。
3. **原廠資料的替代路線需要 Android 手機。** Mi Fitness 可把部分資料送到 Android 的 Health Connect，但它不在手錶上執行，也不支援 iPhone。
4. **步數有重複計算的問題。** iPhone 本身也會計步，寫入時必須標明來源，由 Apple Health 的來源優先順序處理。

## 每日與身體資料

「必備」表示 Google 要求支援 Health Services 的手錶一定要提供；「選配」由廠商決定。

以下幾點每一項都相同，所以不另列欄位：

| 規格要求的欄位 | 所有項目的答案 |
|---|---|
| 資料來源 | 手錶的 Health Services |
| 需要 App 自行量測 | 是 |
| 能否讀取原廠紀錄 | 不能 |
| 準確性、耗電影響 | 沒有實測數據，不提供估計值 |
| 實際測試結果 | 待測，項目見 [TEST_PLAN](TEST_PLAN.md) F 節 |

| 資料 | 手錶可否取得 | 本版本 | API／資料型別 | 權限 | 即時或歷史 | 可否寫入 Apple Health | 限制 |
|---|---|---|---|---|---|---|---|
| 每日步數 | 可以（必備） | 已實作 | Passive `STEPS_DAILY` | 活動辨識 | 當日累計 | 可以 | 與 iPhone 計步重複 |
| 行走距離 | 可以（必備） | 已實作 | Passive `DISTANCE_DAILY` | 活動辨識 | 當日累計 | 可以 | 不分走路與跑步 |
| 跑步距離 | 可以（必備） | 已實作 | Exercise `DISTANCE` | 活動辨識、定位 | 運動中 | 可以 | 只有自行記錄的運動 |
| 活動時間 | 部分 | 已實作（運動時間） | 由運動時間計算 | 活動辨識 | 運動中 | 不可以（Apple 運動時間為唯讀） | 只能以運動紀錄呈現 |
| 活動熱量 | 不可以 | – | – | – | – | 可以 | 手錶只給**總**熱量，不能當成活動熱量寫入 |
| 總消耗熱量 | 可以（必備） | 已實作 | Passive `CALORIES_DAILY`、Exercise `TOTAL_CALORIES` | 活動辨識 | 當日累計、運動中 | 沒有對應型別 | 只能放在運動紀錄裡 |
| 即時心率 | 可以（必備） | 已實作 | Measure／Passive／Exercise `HEART_RATE_BPM` | 心率；背景另需背景感測器 | 即時、背景 | 可以 | 背景心率的間隔由手錶決定，本 App 每分鐘最多存一筆 |
| 平均、最高、最低心率 | 可以 | 已實作 | 由心率計算 | 心率 | 運動中 | 由 Apple Health 自行統計 | |
| 靜止心率 | 不可以 | – | – | – | – | 可以 | 自行推算不準確，不實作 |
| 心率變異度（HRV） | 不可以 | – | – | – | – | 可以 | 公開 API 沒有 |
| 血氧 | 不可以 | – | – | – | – | 可以 | 同上 |
| 呼吸頻率 | 不可以 | – | – | – | – | 可以 | 同上 |
| 睡眠時間 | 選配 | 已實作 | Passive `USER_ACTIVITY_ASLEEP` | 活動辨識 | 狀態變化 | 可以（未分期） | 只有睡著與醒來的時間。**小米 Watch 5 沒有提供** |
| 深層、淺層、REM、清醒 | 不可以 | – | – | – | – | 可以 | 公開 API 沒有分期 |
| 壓力指數 | 不可以 | – | – | – | – | 沒有對應型別 | |
| 皮膚溫度 | 不可以 | – | – | – | – | 不可以（唯讀） | 體溫是不同指標，不能互相代替 |
| 久坐 | 不可以 | – | – | – | – | 不可以（唯讀） | |
| 海拔 | 可以（爬升必備，絕對高度選配） | 已實作（爬升） | Passive `ELEVATION_GAIN_DAILY`、Exercise `ELEVATION_GAIN` | 活動辨識 | 當日累計、運動中 | 可以（放在路線裡） | |
| 樓層數 | 可以（必備） | 已實作 | Passive `FLOORS_DAILY` | 活動辨識 | 當日累計 | 可以 | |
| VO2 Max | 選配 | 已實作 | Exercise `VO2_MAX` | 活動辨識、心率 | 運動後 | 可以 | 小米是否提供未知 |

## 運動紀錄

| 運動 | Health Services 類型 | Apple Health 類型 |
|---|---|---|
| 戶外跑步、室內跑步 | `RUNNING`、`RUNNING_TREADMILL` | 跑步（標示室內或戶外） |
| 健走 | `WALKING` | 走路 |
| 登山 | `HIKING` | 健行 |
| 自行車 | `BIKING` | 騎車 |
| 游泳 | `SWIMMING_POOL`、`SWIMMING_OPEN_WATER` | 游泳 |
| 重量訓練 | `STRENGTH_TRAINING` | 傳統重量訓練 |
| 瑜伽 | `YOGA` | 瑜伽 |
| HIIT | `HIGH_INTENSITY_INTERVAL_TRAINING` | 高強度間歇訓練 |
| 自由訓練 | `WORKOUT` | 其他 |

可記錄：開始與結束時間、距離、總熱量、速度、配速、心率、GPS 路線、爬升。GPS 路線可以寫入 Apple Health（需同時取得運動紀錄的寫入權限）。

## Mi Fitness 可分享的資料（僅限 Android）

依 [Google Health 說明](https://support.google.com/googlehealth/answer/14236613)，Mi Fitness 透過 Health Connect：

- 有分享：運動中心率、每日步數／距離／熱量、睡眠時長與分期、運動摘要與路線、體重
- 沒有分享：HRV、呼吸率、血氧、皮膚溫度、非運動時的心率、VO2 max、心電圖

也就是說，**小米原廠的睡眠分期只有這條路拿得到**：手錶 → Mi Fitness（Android 手機）→ Health Connect → 另外開發的 Android 中繼 App → iPhone。這與「日常不依賴 Android 手機」的目標衝突，是否要做需要先決定。

## 依據

- Wear OS：[資料型別相容性](https://developer.android.com/health-and-fitness/health-services/compatibility)、[權限](https://developer.android.com/health-and-fitness/health-services/permissions)
- Apple Health 可否寫入：2026-12-28 在 iOS 18.0 模擬器以程式逐一測試。唯讀型別會丟出 `disallowed` 例外
- 耗電與準確度：沒有實測數據，不提供估計值
