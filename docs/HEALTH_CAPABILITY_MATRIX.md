# 健康資料能力矩陣

這份文件回答：小米 Watch 5 的健康資料，有哪些能用公開、合法的方式送進 Apple Health？

> 手錶端已完成記錄功能（說明見 [HEALTH_SERVICES](HEALTH_SERVICES.md)），**Apple Health 同步只做了背景心率，自動化測試通過，還沒有推出**，而且全部項目都**尚未在小米 Watch 5 驗證**。拿到手錶後，先看「健康與運動 → 感測器支援」，它會列出這支手錶實際提供的項目。

## 先講結論

1. **讀不到小米原廠的紀錄。** 小米沒有公開的手錶資料 API。本 App 無法直接取得原廠的睡眠、血氧、壓力等紀錄，也不會用破解方式取得。
2. **可以自己量測**步數、距離、熱量、心率、樓層、爬升、睡著與醒來的時間，以及運動紀錄，來源是 Wear OS 的 Health Services。其中睡眠是選配，小米 Watch 5 沒有開放給 App（2026-12-29 實測）；其他項目手錶都回報有支援。**手錶的原廠 App 本身會記錄睡眠**，做法見下方〈小米睡眠資料怎麼接〉。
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
| 總消耗熱量 | 可以（必備） | 已實作 | Passive `CALORIES_DAILY`、Exercise `TOTAL_CALORIES` | 活動辨識 | 當日累計、運動中 | 沒有對應型別 | 包含基礎代謝，**也不能放進運動紀錄**：Apple 的[運動熱量欄位](https://developer.apple.com/documentation/healthkit/hkworkout/totalenergyburned)要的是活動熱量（2026-12-30 查閱） |
| 即時心率 | 可以（必備） | 已實作 | Measure／Passive／Exercise `HEART_RATE_BPM` | 心率；背景另需背景感測器 | 即時、背景 | 可以 | 背景心率的間隔由手錶決定，本 App 每分鐘最多存一筆 |
| 平均、最高、最低心率 | 可以 | 已實作 | 由心率計算 | 心率 | 運動中 | 由 Apple Health 自行統計 | |
| 靜止心率 | 不可以 | – | – | – | – | 可以 | 自行推算不準確，不實作 |
| 心率變異度（HRV） | 不可以 | – | – | – | – | 可以 | 公開 API 沒有 |
| 血氧 | 不可以 | – | – | – | – | 可以 | 同上 |
| 呼吸頻率 | 不可以 | – | – | – | – | 可以 | 同上 |
| 睡眠時間 | 選配 | 已實作 | Passive `USER_ACTIVITY_ASLEEP` | 活動辨識 | 狀態變化 | 可以（未分期） | 只有睡著與醒來的時間。**小米 Watch 5 沒有開放給 App** |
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

## 小米睡眠資料怎麼接

手錶上有小米原廠的睡眠 App（套件 `com.xiaomi.miwear.sleep`，附一張睡眠資訊卡），[評測](https://www.gsmarena.com/xiaomi_watch_5_review-news-72156.php)提到它有 REM、深睡與淺睡。以下是 2026-12-29 查到的做法，**除了 F，其他都還沒有實際試過**：

| 做法 | 拿得到什麼 | 限制 |
|---|---|---|
| A. Android 手機中繼：Mi Fitness → Health Connect → 另外開發的中繼 App → iPhone | 睡眠時長、分期與作息 | 需要 Android 手機定期同步，與「日常不依賴 Android 手機」衝突；要開發中繼 App 與 iPhone App |
| B. 手錶自己用動作與心率推算 | 大概的入睡與醒來時間，沒有分期 | 必須標明是推算值；準確度與耗電要實測好幾晚 |
| D. iPhone 版 Mi Fitness 用同一個小米帳號登入，再寫入 Apple Health | 可能有睡眠總時長 | 不確定資料會不會跨到 iPhone；手錶仍要和 Android 手機同步，資料經過小米雲端 |
| E. 從小米帳號網站下載 Mi Fitness 資料 | CSV 檔，可能含睡眠 | 要手動下載，另外要寫匯入功能 |
| F. 手錶上的原廠睡眠 App 有沒有公開資料給其他 App | 最近一次睡眠的起訖時間與各分期的總時長 | 沒有任何權限的測試 App 讀到資料了（1 次），但**資料沒有日期**，見下方。小米沒有公開說明這個介面，要不要使用由使用者決定；不破解 |

不採用：登入小米帳號抓資料的第三方工具，因為要交出帳號登入。

建議順序：先試 D，同時查 F；都不行再從 A 或 B 選。

### F 的第一次檢查（2026-12-29，睡眠 App 6.2.4）

- **有線索**：它有兩個資料提供者 `SleepStatusProvider`、`SleepWidgetProvider`，並宣告了 `com.xiaomi.miwear.sleep.provider.permission`，等級是 `normal`（一般 App 宣告後就會自動取得）。
- **兩個都對外開放**（設定檔 `exported=true`）：前者需要上面那個權限，後者沒有任何權限限制。
- **還不能確定**：裡面有哪些資料，以及程式內會不會另外檢查是誰在讀。名稱看起來是「目前狀態」和資訊卡用的資料，不一定有睡眠紀錄或分期。
- **原廠的資料來源拿不到**：它使用 `OEM_OPAQUE_DATA_ACCESS`，從名稱看是給手錶廠商用的權限，不在公開介面裡。
- **就算能讀也有風險**：小米沒有公開說明這個介面，系統更新後可能隨時失效。

查到的欄位（來自程式，單位與格式未確認）：

| 來源 | 內容 |
|---|---|
| `SleepWidgetProvider` `/sleepStructure` | 總時長、深睡／淺睡／REM 的時長與比例、清醒次數 |
| `SleepWidgetProvider` `/longSleepData` | 入睡時間、醒來時間、總時長 |
| `SleepWidgetProvider` `/allDaySleepData` | 全天睡眠的起訖、入睡所需時間、臥床時間 |
| `SleepStatusProvider` `/sleep_status` | 一個狀態值，意義不明 |

- **這一次沒有讀到資料**：三個路徑都沒有被拒絕，但都是 0 筆。使用者前一晚沒有戴手錶睡覺，可能是這個原因。隔天戴著睡過就有資料，見下方〈F 的第二次檢查〉。
- **沒有看到歷史紀錄**，可能只有最近一晚，要每天讀取並自己保存。
- **只有各分期的總時長，沒有看到每一段的起訖時間**。寫進 Apple Health 時只能寫整段睡眠，不能自己編出分期的時間。
- 還不知道一般 App 讀取時會不會得到相同結果。

它沒有公開說明，屬於小米的內部介面，而規格要求不使用未授權的私有 API。使用者於 2026-12-29 同意**查一次欄位名稱**，數值全部遮掉、不繞過權限；是否做成正式功能，看結果再決定。

### F 的第二次檢查（2026-12-30 13:45）

使用者前一晚戴著手錶睡覺，再用公司電腦的 adb 查一次。**三個路徑各有 1 筆，都沒有被拒絕。** 只看欄位有沒有值，數值全部遮掉，沒有保存。

| 結果 | 欄位 |
|---|---|
| 有值 | 入睡時間、醒來時間、總時長、淺睡的時與分、深睡的分、REM 的分、全天睡眠的起訖、入睡所需時間、臥床時間 |
| 值是 0 | 深睡的「時」、清醒次數 |

還沒確認：

- 一般 App 讀不讀得到：這次是 adb 的身分（shell），權限和一般 App 不同。同一天晚上已確認，見下一節。
- 資料是哪一天的。推論是前一晚，沒有核對日期。
- 數值的單位與格式。
- 第 1 次執行沒有輸出，結束碼 255，原因不明；第 2 次才成功。

### F 的第三次檢查：一般 App（2026-12-30 21:20）

安裝一個沒有任何權限的測試 App，讀一次後移除。**三個路徑都讀得到，各 1 筆。** 數字在畫面上都換成 9，沒有保存數值。

| 路徑 | 有值的欄位（格式） | 值是 0 |
|---|---|---|
| `longSleepData` | 總時長的時（整數）與分（整數）、入睡與醒來時間（文字，`99:99`）、`sleepStatistics`（二進位資料，4187 位元組，沒有解析） | – |
| `sleepStructure` | 深睡、淺睡、REM 的比例（小數，`9.999999`）、深睡分、淺睡時與分、REM 分、總時長的時與分 | 深睡的「時」、清醒次數 |
| `allDaySleepData` | 入睡所需時間（小數）、總時長的時與分、`allDaySleepStart`、`firstSleepMiddle`、`allDaySleepEnd`（文字，`99:99`） | 臥床時間、`fallAsleepPosition`、`outSleepPosition` |

- **每一欄都沒有日期**，只有幾點幾分，所以分不出是昨晚還是更早的資料。寫進 Apple Health 需要完整的日期，這是做成功能的主要障礙。`sleepStatistics` 裡有沒有日期不知道。
- 臥床時間這次是 0，下午那次記為有值，原因不明。
- 只測了一次。小米沒有公開說明這個介面，系統更新後可能失效。

目前**沒有做成功能**，是否要做由使用者決定。

## 依據

- Wear OS：[資料型別相容性](https://developer.android.com/health-and-fitness/health-services/compatibility)、[權限](https://developer.android.com/health-and-fitness/health-services/permissions)
- Apple Health 可否寫入：2026-12-28 在 iOS 18.0 模擬器以程式逐一測試。唯讀型別會丟出 `disallowed` 例外
- 耗電與準確度：沒有實測數據，不提供估計值
