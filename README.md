<p align="center">
  <img src="ios-app/AncsBridge/Assets.xcassets/AppIcon.appiconset/AppIcon.png" width="120" alt="WearBridge 圖示" />
</p>

# WearBridge Plus

讓 Wear OS 手錶接收 iPhone 的通知、來電與音樂控制，並可在手錶上記錄步數、心率與運動。資料只在 iPhone 與手錶之間以藍牙傳輸，沒有雲端、帳號、廣告或訂閱。網路只用來從 GitHub 檢查與下載新版本，可以關閉。

修改自 [k97/WearBridge](https://github.com/k97/WearBridge)（MIT 授權，作者 Karthik Rajendran），主要目標是小米 Watch 5 國際版搭配 iPhone。

> **開發中，只在小米 Watch 5 上實測過配對、自動重連、訊息通知、在手錶上更新與連線紀錄；來電只測過用快速回覆拒接 1 次，其餘功能待測。** 訊息可能晚幾秒到十幾秒才出現，原因還在查。結果見 [測試結果](docs/TEST_RESULTS.md)。程式可以編譯，自動化測試也通過。小米官方不支援 Watch 5 搭配 iPhone，手錶首次設定需要 Android 手機。

*English: A fork of WearBridge that mirrors iPhone notifications, calls and media controls to Wear OS watches over Bluetooth (ANCS/AMS), and can record sleep times, heart rate and workouts on the watch (off by default, stored on the watch only in released versions; writing heart rate to Apple Health is not released yet). No cloud, no accounts; the network is only used to check GitHub for app updates. The UI is available in English and Traditional Chinese. Only pairing, automatic reconnection, message notifications, updating on the watch and the connection log have been tested on real hardware (Xiaomi Watch 5), plus declining one call with a quick reply; everything else is still to be tested. Messages can arrive several seconds to over ten seconds late, and the cause is still unknown.*

## 功能

| | |
|---|---|
| 通知 | LINE、WhatsApp、Messenger、簡訊、Gmail 等 iPhone 會顯示的通知；中文與 Emoji；與 iPhone 同步移除 |
| 過濾 | 每個 App 可設為正常、一律提醒、靜音或不顯示；靜音時段 |
| 隱私 | 預設遮住驗證碼；可只顯示 App 名稱；通知內容不寫入系統記錄 |
| 來電 | 來電畫面、接聽、拒接 |
| 音樂 | 歌名、播放、切歌、音量 |
| 健康（預設關閉） | 步數、睡眠時間、心率、11 種運動紀錄。由手錶自行量測，目前發布的版本只存在手錶上；能用哪些項目由手錶決定，**小米 Watch 5 的睡眠只有原廠 App 讀得到** |
| 連線 | 自動重連、開機啟動、診斷頁 |
| 更新 | 手錶直接檢查、下載並安裝新版本；可設為自動安裝、只通知或關閉 |

**做不到的事**：在手錶上輸入文字回覆 LINE 等訊息、用手錶講電話、讀取小米原廠的睡眠與血氧紀錄、顯示深睡或 REM。原因見 [已知問題](docs/KNOWN_ISSUES.md)。

**還沒有推出**：把背景心率寫入 iPhone 的 Apple 健康。程式已完成，自動化測試通過，尚未實機驗證；發布的版本沒有這個開關。其他健康資料的同步還沒做。見 [開發規劃](ROADMAP.md)。

與上游的逐項比較見 [功能對照表](docs/FEATURE_MATRIX.md)。

## 需要什麼

- Wear OS 4 以上的手錶，已完成原廠設定
- iPhone。**通知功能不需要安裝 iPhone App**；選用的 iPhone App 需要 iOS 26
- 一台電腦，用來編譯與安裝

### 費用

手錶 App 與通知功能不需要付費。選用的 iPhone App 必須由你自己簽章：免費 Apple 帳號可以長期使用，但 iPhone App 每 7 天要重新安裝一次；付費帳號的有效期較長。

## 開始使用

1. [編譯 APK](docs/BUILD_GUIDE.md)
2. [安裝並配對](docs/INSTALLATION_GUIDE.md)
3. 有問題時看 [疑難排解](docs/TROUBLESHOOTING.md)

```bash
cd wearos-app
./gradlew testDebugUnitTest assembleRelease
```

## 運作方式

```
iPhone                                   Wear OS 手錶
┌──────────────────────┐                ┌──────────────────────┐
│ ANCS（通知服務）      │── 已配對的藍牙 ─→│ 接收、過濾、顯示      │
│ AMS（音樂服務）       │←── 接聽、切歌 ──│                      │
│ iPhone App（選用）    │                │ 資料不上網            │
└──────────────────────┘                └──────────────────────┘
```

ANCS（Apple Notification Center Service）與 AMS（Apple Media Service）是 iOS 內建的藍牙服務，任何已配對的藍牙裝置都可以使用，不需要越獄或私有 API。

## 文件

| 主題 | 文件 |
|---|---|
| 進度 | [開發進度](docs/DEVELOPMENT_PROGRESS.md)、[開發規劃](ROADMAP.md)、[變更紀錄](CHANGELOG.md) |
| 使用 | [安裝](docs/INSTALLATION_GUIDE.md)、[疑難排解](docs/TROUBLESHOOTING.md)、[已知問題](docs/KNOWN_ISSUES.md)、[裝置相容性](docs/DEVICE_COMPATIBILITY.md)、[電池](docs/BATTERY_REPORT.md) |
| 安全與隱私 | [隱私權政策](docs/PRIVACY_POLICY.md)、[資安審查](docs/SECURITY_AUDIT.md)、[威脅模型](docs/THREAT_MODEL.md)、[依賴審查](docs/DEPENDENCY_AUDIT.md)、[回報漏洞](SECURITY.md) |
| 開發 | [專案分析](docs/PROJECT_ANALYSIS.md)、[架構](docs/ARCHITECTURE.md)、[編譯](docs/BUILD_GUIDE.md)、[ANCS 實作](docs/ANCS_IMPLEMENTATION.md)、[藍牙協定](docs/BLE_PROTOCOL.md)、[參與開發](CONTRIBUTING.md) |
| 測試 | [測試計畫](docs/TEST_PLAN.md)、[測試結果](docs/TEST_RESULTS.md) |
| 健康 | [能力矩陣](docs/HEALTH_CAPABILITY_MATRIX.md)、[Health Services](docs/HEALTH_SERVICES.md)、[HealthKit](docs/HEALTHKIT_INTEGRATION.md) |

## 授權

MIT，見 [LICENSE](LICENSE)。第三方素材與套件見 [THIRD_PARTY_NOTICES](THIRD_PARTY_NOTICES.md)。
