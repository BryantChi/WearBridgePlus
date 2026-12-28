# 依賴套件審查

審查日期：2026-12-28。資料由 `./gradlew :app:cyclonedxDirectBom` 產生的 SBOM（軟體物料清單）取得，只列出會打包進 APK 的套件。

## 結果

| 項目 | 結果 |
|---|---|
| 套件數 | 114（上游 119） |
| 授權 | 113 個 Apache-2.0，1 個 BSD-3-Clause（Health Services 內附的 protobuf） |
| 已知漏洞（OSV） | 0 |
| 付費、廣告、分析、追蹤 SDK | 沒有 |
| 原生函式庫（.so） | 只有 AndroidX 內附的（繪圖用） |
| 套件來源 | 只有 Google Maven 與 Maven Central |

iPhone App 沒有使用任何第三方套件。

## 直接依賴

| 套件 | 版本 | 用途 |
|---|---|---|
| androidx.wear:wear-ongoing | 1.0.0 | 錶面上的「通話中」圖示 |
| androidx.compose（BOM） | 2024.12.01 | 畫面 |
| androidx.wear.compose | 1.5.6 | 手錶畫面元件與導覽 |
| androidx.activity、androidx.lifecycle | 1.9.3、2.8.7 | 畫面與狀態管理 |
| kotlinx-coroutines-android | 1.11.0 | 非同步處理 |
| androidx.media3:media3-session | 1.5.1 | 音樂控制 |
| androidx.core:core-ktx | 1.15.0 | 通知相容層 |
| androidx.health:health-services-client | 1.1.0 | 步數、睡眠、心率與運動。只與手錶內的系統服務溝通，沒有帶入網路權限 |

只用於開發、不會進入 APK：JUnit 4.13.2、Robolectric 4.18.1（在電腦上模擬 Android 執行測試）、Compose UI Test、Detekt 1.23.8（含 ktlint 規則）、CycloneDX 3.6.1。

## 相對上游的變更

- 移除用不到的 `play-services-wearable`、`coroutines-play-services` 與 fragment 釘版。Google Play 服務套件會帶入網路相關權限。
- guava 由 33.3.1 升到 33.7.2-android（CVE-2026-102554）。

## 供應鏈防護

- 已有：Gradle 下載檔雜湊驗證、GitHub Actions 固定 commit SHA、Dependabot 每週檢查、每次 PR 與每週的漏洞及密鑰掃描。
- 還沒有：Gradle 依賴雜湊驗證（`verification-metadata.xml`）。它能防止套件來源被竄改，但每次更新套件都要重新產生，與 Dependabot 自動更新衝突，留待正式發布前決定。
