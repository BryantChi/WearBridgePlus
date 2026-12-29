# 資安審查報告

- 審查日期：2026-12-28
- 審查對象：上游 `k97/WearBridge` 的 `main`，commit `9bd413b`，以及本專案在 `develop` 分支的修改
- 方法：逐檔閱讀 Kotlin 與 iOS 藍牙／資料層原始碼、檢查合併後的 Manifest 與實際編出的 APK、依賴漏洞比對（OSV）、密鑰掃描（Gitleaks，含完整 git 歷史）。核心程式與健康功能各做過一次獨立複查，找到的問題見〈獨立複查〉
- **沒有做的事**：沒有在實機上做滲透測試或藍牙封包側錄。凡是涉及藍牙實際行為的結論，都是由程式碼與官方文件推得

## 結論

| 等級 | 發現 | 已修復 | 未修復 |
|---|---|---|---|
| Critical | 0 | – | – |
| High | 2 | 2 | 0 |
| Medium | 7 | 7 | 0 |
| Low | 5 | 1 | 4 |
| Informational | 7 | – | 7 |

沒有已知未處理的 Critical 或 High 問題。兩個 High 都有自動化測試防止再犯，但 H-2 的修復尚未在實機驗證。

## High

### H-1 通知全文寫進 Logcat（系統記錄）——已修復

上游把通知標題、內文、來電者姓名、快速回覆內容寫進 Logcat，**正式版也一樣**（在編好的 APK 裡找得到對應字串）。任何接上 adb 或拿到 bug report 的人都讀得到訊息與驗證碼。

修復：
- 所有 Log 改為只寫編號、類別與長度。
- 正式版用 R8（編譯時的程式碼精簡工具）移除 `Log.v/d/i/w`。
- `LogPrivacyTest` 掃描原始碼，只要 Log 帶入標題、內文、來電者、裝置名稱或完整位址就會失敗。除錯版會記錄藍牙位址的末兩段，用來分辨配對時出現的多個位址；正式版會移除。
- `scripts/verify-apk.sh --release` 檢查正式版 APK 沒有殘留除錯訊息。

### H-2 iPhone App 的藍牙特徵值沒有要求加密——已修復，待實機驗證

iPhone App 提供三個自訂特徵值（藍牙裝置上可以讀寫的資料欄位）：連線狀態、快速回覆、通話狀態。上游三個都沒有要求加密，也就是**附近任何藍牙裝置不必配對就能使用**：

- 寫入快速回覆 → App 在前景時會直接執行「WearBridge Reply」捷徑，**以使用者的名義把任意內容傳給任意聯絡人**。
- 讀取或訂閱通話狀態 → 得知使用者何時正在通話。

修復：三個特徵值改為 `readEncryptionRequired`／`writeEncryptionRequired`／`notifyEncryptionRequired`，由 iOS 拒絕未配對的裝置；移除 `writeWithoutResponse`；iOS 在背景還原舊版留下的未加密服務時不沿用。三個 XCTest 覆蓋這些行為。

## Medium（全部已修復）

| 編號 | 問題 | 修復 |
|---|---|---|
| M-1 | 斷線重連後，舊通知上的按鈕可能操作到**另一則**通知（ANCS 的通知編號只在同一次連線內有效） | 按鈕帶連線識別碼，舊連線的按鈕會被拒絕並提示 |
| M-2 | `allowBackup=true`，App 資料會進入系統備份 | 關閉備份，並以 `dataExtractionRules` 排除裝置轉移 |
| M-3 | guava 33.3.1 有已知漏洞 CVE-2026-102554。本 App 沒有用到受影響的功能（Java 反序列化） | 限制為 33.7.2-android |
| M-4 | 沒有藍牙權限時，開機啟動服務可能閃退 | 先檢查權限與是否曾配對，再決定是否啟動 |
| M-5 | 遲到的封包會產生空白通知，或把一則通知的內容放到另一則 | 一次只處理一筆請求，編號不符就丟棄 |
| M-6 | 重新連線後 60 秒內的新通知全部遺失（訊息不見，使用者不知情） | 改為依通知時間判斷，只略過真正的舊通知 |
| M-7 | Gradle wrapper（下載編譯工具的啟動程式）沒有驗證雜湊；內附的 jar 是官方 8.10–8.12.1 的版本，與宣告的 8.13 不符 | 換成官方 8.13 的 jar，並加上 `distributionSha256Sum` |

M-7 補充：比對 394 個官方版本後，確認原本的 jar 是官方檔案，沒有被竄改。

## Low

| 編號 | 問題 | 狀態 |
|---|---|---|
| L-1 | 有 5 個用不到的權限：`BLUETOOTH`、`BLUETOOTH_ADMIN`、`WAKE_LOCK`、`DISABLE_KEYGUARD`，以及套件帶入的 `ACCESS_NETWORK_STATE` | 已移除，並以允許清單檢查 |
| L-2 | 「開始搜尋」會連上第一個廣播 WearBridge 服務代碼的裝置，附近的人可以冒充。後續仍需使用者在 iPhone 同意配對；冒充者若不是 iPhone 也不會有 ANCS | 未修復，見 [KNOWN_ISSUES](KNOWN_ISSUES.md) |
| L-3 | 「不裝 App 直接配對」的 2 分鐘內，會接受第一個連入的裝置 | 未修復，同上 |
| L-4 | Debug 版 APK 含有對外開放的 `PreviewActivity`（開發工具帶入） | 正式版沒有。日常使用請安裝正式版 |
| L-5 | 正式版沒有簽章設定，每個人要用自己的金鑰簽章 | 刻意如此：金鑰不可放進 Git |

## Informational

- I-1：`BootReceiver` 與 `AncsConnectionService` 是 `exported=true`。前者必須如此才能收到開機廣播，而且只啟動自己的服務；後者受系統權限 `BIND_TELECOM_CONNECTION_SERVICE` 保護，一般 App 無法呼叫。
- I-2：iPhone App 的 `DEVELOPMENT_TEAM` 是上游作者的團隊代碼，不是機密，編譯時要換成自己的。
- I-3：repo 內有一個上游作者的 Xcode 使用者設定檔（`xcuserdata`），沒有機密內容。
- I-4：iPhone 端配對時的確認方式由 iOS 與手錶決定，App 無法強制要求輸入密碼。

- I-5：`PassiveDataService` 是 `exported=true`，系統的健康服務才能送資料進來。它受 `PASSIVE_DATA_BINDING` 權限保護，一般 App 無法呼叫。
- I-6：健康、運動與 GPS 路線存在 App 專屬空間的 SQLite 資料庫，沒有另外加密，也不進系統備份。要讀到它需要 Root，或解鎖後的 Debug 版 App。全部預設關閉，可隨時清除。
- I-7：連線紀錄存在 App 專屬空間的檔案 `connection_log`（`noBackupFilesDir`），沒有另外加密，也不進系統備份或裝置轉移。內容只有數字：最近 100 筆連線事件的代碼與時間、App 啟動的原因、上次結束的時間與原因代碼、手錶開機次數、App 更新時間；沒有藍牙位址、裝置名稱或通知內容。要讀到它需要 Root，或解鎖後的 Debug 版 App。看得出何時連上與離開 iPhone；固定開啟，「清除所有資料」會一併刪除。

## 獨立複查

由沒有參與開發的審查者重讀程式碼，結果如下，全部已修復並有自動化測試：

| 影響 | 問題 |
|---|---|
| 穩定 | 沒有藍牙權限時按「清除所有資料」會閃退 |
| 隱私 | 改成更嚴格的內容隱藏後，先前以完整內容記下的通知還留在「最近的通知」 |
| 隱私、耗電 | 關閉背景記錄時系統若沒有回應，感測器可能繼續量測（資料會被丟棄，但不會再嘗試關閉） |
| 隱私、耗電 | 在心率頁按錶冠回到錶面後，感測器沒有關閉 |
| 隱私、耗電 | 結束運動失敗時顯示已結束，GPS 可能仍在記錄 |
| 正確 | 運動時間沒有計入上次暫停之後的時間；運動途中 App 被關閉後接不回來；跨午夜的步數與睡眠漏算 |
| 正確 | 已在 iPhone 清除或已結束的來電，讀取途中仍會顯示或再次響鈴 |
| 正確 | 快速回覆與「拒接」同時寫入，幾乎每次都會遺失，而且沒有提示 |
| 耗電 | 看不到 iPhone 通知服務時，約每 2 秒重連一次 |

## 規格要求的 12 項確認

| # | 項目 | 結果 |
|---|---|---|
| 1 | INTERNET 權限 | 有，上游沒有。只為了檢查與下載新版本而加入，見第 2 項 |
| 2 | 對外連線 | 只有 `update/ReleaseServer.kt` 連到 `api.github.com` 與 `github.com`（下載會轉到 GitHub 的檔案主機），不送出任何使用者資料。`NetworkUseTest` 檢查其他程式沒有使用網路。加入這個權限後，系統不再替我們阻擋套件自行連網，因此更依賴 SBOM 與漏洞掃描 |
| 3 | 隱藏上傳 | 沒有發現 |
| 4 | 通知寫入 Logcat | 上游有（H-1），已修復 |
| 5 | 訊息存在未加密的資料庫 | 訊息不存入資料庫。「最近的通知」預設關閉，開啟後也只放在記憶體。健康資料有資料庫，見 I-6 |
| 6 | 不必要的權限 | 上游有 5 個，已移除。健康功能新增 7 個，使用該功能時才要求授權。更新功能新增 5 個，其中「安裝不明應用程式」要由使用者在系統設定開啟 |
| 7 | 不安全的 exported 元件 | 正式版沒有（見 I-1、L-4） |
| 8 | 不必要的系統備份 | 上游允許，已關閉 |
| 9 | 動態下載或執行程式碼 | 只下載整個安裝檔並交給系統安裝，不在 App 內載入程式碼 |
| 10 | 套件漏洞 | 114 個套件，目前 0 個已知漏洞 |
| 11 | 未授權藍牙裝置取得資料 | 上游的 iPhone App 有此問題（H-2），已修復，待實機驗證 |
| 12 | APK 與原始碼一致 | 本報告檢查的 APK 由審查過的原始碼在本機編出。尚未驗證「兩台電腦編出完全相同的檔案」，因此請自行編譯，或核對 CI 產生的 SHA-256 |

## 如何重新檢查

```bash
cd wearos-app
./gradlew testDebugUnitTest lintDebug detekt assembleRelease :app:cyclonedxDirectBom
../scripts/verify-apk.sh app/build/outputs/apk/release/app-release-unsigned.apk --release
python3 ../scripts/check-vulnerabilities.py app/build/reports/cyclonedx-direct/bom.json
```
