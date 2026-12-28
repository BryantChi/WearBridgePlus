# 參與開發

歡迎回報問題、提供裝置相容性結果或提交修正。

## 開始之前

- 先搜尋既有的 Issue，避免重複。
- 回報問題時請附上裝置型號、系統版本、重現步驟，以及手錶「設定 → 診斷」的內容。
- 較大的功能或相容性變更，請先開 Issue 討論。小修正與文件可以直接提交 PR。

## 修改原則

1. 從最新的 `develop` 建立分支，名稱要能看出用途，例如 `fix/ancs-reconnect`。
2. 一個 PR 只做一件事。
3. 行為有變更時要加入或更新測試。先寫會失敗的測試，再修改程式。
4. 介面文字放在 `values/` 與 `values-zh-rTW/`，兩種語言都要有，測試會檢查。
5. **不要**把真實的通知內容、完整的藍牙位址、個人資料或金鑰放進程式、Log 或 PR。

需要維持的限制：

- 不加入分析、廣告、帳號或付費套件。網路只能用在 `update/`（檢查與下載新版本），`NetworkUseTest` 會檢查。
- 新增權限時，同時更新 `scripts/allowed-permissions.txt` 並說明理由。
- 平台做不到的功能要標示不支援，不使用假資料。

## 執行檢查

手錶 App（JDK 17、Android SDK 35）：

```bash
cd wearos-app
./gradlew testDebugUnitTest lintDebug detekt assembleRelease :app:cyclonedxDirectBom
../scripts/verify-apk.sh app/build/outputs/apk/release/app-release-unsigned.apk --release
python3 ../scripts/check-vulnerabilities.py app/build/reports/cyclonedx-direct/bom.json
```

`detekt-baseline.xml` 記錄的是上游既有的寫法。新的程式碼請直接修正，不要加進 baseline。

iPhone App（Xcode 26 以上）：

```bash
cd ios-app
xcodebuild test -project AncsBridge.xcodeproj -scheme AncsBridge \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' CODE_SIGNING_ALLOWED=NO
xcodebuild build -project AncsBridge.xcodeproj -scheme AncsBridge \
  -configuration Release -sdk iphoneos -destination 'generic/platform=iOS' \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= DEVELOPMENT_TEAM=
```

`project.yml` 是 XcodeGen 的設定。修改專案結構時，`project.yml` 與 `project.pbxproj` 要保持一致。

更多說明見 [編譯指南](docs/BUILD_GUIDE.md)。

## 提交 PR

- 說明問題、做法與取捨，列出實際執行過的檢查。
- 裝置測試要寫明手錶型號、Wear OS 版本、iPhone 型號、iOS 版本、配對方式與結果。
- 沒有做的裝置測試請標示「未測試」。**編譯成功不代表裝置相容。**
- 如果影響藍牙權限、連線、隱私、耗電或通知處理，請特別說明。
- CI 通過並經維護者檢查後才會合併。

安全漏洞請依 [SECURITY.md](SECURITY.md) 私下回報。
