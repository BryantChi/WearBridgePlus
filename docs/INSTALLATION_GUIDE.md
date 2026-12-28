# 安裝指南

> 這個版本尚未在實體手錶上驗證。以下步驟依程式行為與官方文件撰寫，手錶選單的名稱可能略有不同。

## 開始之前

- 手錶：Wear OS 4 以上，已完成原廠設定。小米 Watch 5 的首次設定需要 Android 手機。
- 一台有 `adb` 的電腦（Android 官方工具，包含在 Android SDK 的 platform-tools）。
- 簽章過的 APK，做法見 [BUILD_GUIDE](BUILD_GUIDE.md)。
- 不需要 Root，也不需要解鎖 Bootloader。

## 1. 開啟手錶的無線偵錯

1. 設定 → 系統 → 關於 → 版本，連按「版本號碼」7 次，開啟開發人員選項。
2. 設定 → 開發人員選項 → 開啟「ADB 偵錯」和「無線偵錯」。手錶和電腦要在同一個 Wi‑Fi。
3. 在無線偵錯頁選「配對新裝置」，畫面會出現配對碼與位址。

## 2. 安裝

```bash
adb pair <手錶IP>:<配對埠>        # 輸入手錶顯示的配對碼
adb connect <手錶IP>:<連線埠>     # 連線埠在無線偵錯頁的上方，與配對埠不同
adb install -r WearBridgePlus.apk
```

如果出現 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，代表手錶上有用其他金鑰簽章的 WearBridge（例如原版），要先移除：`adb uninstall com.wearos.ancsbridge`。

安裝後請**關閉無線偵錯**：開著會增加耗電，也讓同網路的裝置有機會連線。

## 3. 授權

第一次開啟時，請允許「鄰近裝置」和「通知」。

Android 14 以上，來電全螢幕畫面可能需要另外授權。可以在「設定 → 診斷」查看「來電全螢幕顯示」是否正常，不正常時用電腦執行：

```bash
adb shell appops set com.wearos.ancsbridge USE_FULL_SCREEN_INTENT allow
```

## 4. 配對 iPhone

如果先前從手錶的系統藍牙設定配對過 iPhone，請先在**兩邊**解除配對。那種配對可能只有傳統藍牙，收不到通知。

### 方法 A：不裝 iPhone App

1. 手錶：配對新裝置 → 不裝 App 直接配對（有 2 分鐘）。
2. iPhone：設定 → 藍牙，點選手錶名稱。
   **iOS 26 可能不會在這裡列出手錶**（上游回報）。這時請在 iPhone 安裝任一個藍牙工具 App（例如 nRF Connect），找到手錶後按 Connect，只需要做這一次。
3. 在 iPhone 同意配對，並允許分享系統通知。

### 方法 B：使用 iPhone App

1. 在 iPhone 開啟 WearBridge → 新增手錶，停留在該頁面。
2. 手錶：配對新裝置 → 開始搜尋。
3. 在 iPhone 同意配對。

請在人少的地方配對，並確認 iPhone 上顯示的是自己的手錶。

## 5. 確認

- 手錶顯示「正在接收通知」。
- iPhone「設定 → 藍牙 → 手錶旁的 ⓘ」中，「分享系統通知」是開啟的。
- 請別人傳一則 LINE 給你。

收不到通知時見 [TROUBLESHOOTING](TROUBLESHOOTING.md)。

## 健康與運動（選用）

全部預設關閉，不使用就不會要求任何健康權限。

1. 手錶 App →「健康與運動 → 感測器支援」，先看這支手錶提供哪些項目。
2. 「記錄項目」逐項開啟。背景心率會詢問兩次：先允許感測器，再選擇「一律允許」。
3. 運動請按「開始運動」。戶外運動需要允許精確位置，才會有路線與距離。

睡眠紀錄要睡醒後才會出現。這些數值不能用於醫療。

## 快速回覆（選用）

拒接時傳送訊息，需要 iPhone App 和一個捷徑：

1. 在 iPhone「捷徑」App 建立名為 `WearBridge Reply` 的捷徑（名稱要完全相同）。
2. 依序加入：接收「文字」輸入 → 以自訂符號 `|` 分割文字 → 傳送訊息給「項目 1」，內容為「項目 2」。

App 不在前景時，iPhone 會先顯示一則通知，點一下才會傳送。這是 iOS 的限制。

## 更新

手錶 App →「設定 → 更新」。手錶要連上 Wi‑Fi。

| 自動檢查 | 作用 |
|---|---|
| 自動安裝 | 有新版本時自己下載並安裝 |
| 有新版本時通知我（預設） | 只通知，由你決定何時安裝 |
| 關閉 | App 不會自己連網，要更新時再按「檢查更新」 |

自動檢查每天一次，只在充電並連上 Wi‑Fi 時進行。運動進行中不會安裝。

第一次安裝時，手錶會要求開啟「允許這個來源」。如果手錶沒有這個設定頁，用電腦執行一次：

```bash
adb shell appops set com.wearos.ancsbridge REQUEST_INSTALL_PACKAGES allow
```

安裝時 App 會關閉幾秒鐘，完成後自動恢復與 iPhone 的連線，設定與紀錄都會保留。

## 移除

```bash
adb uninstall com.wearos.ancsbridge
```

再到 iPhone「設定 → 藍牙」忘記這支手錶。
