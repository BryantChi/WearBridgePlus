# 編譯指南

## 手錶 App

需要：JDK 17、Android SDK（platform 35、build-tools）。不需要手錶或模擬器就能編譯和測試。

```bash
cd wearos-app
export ANDROID_HOME=$HOME/Library/Android/sdk     # 依你的安裝位置調整

./gradlew testDebugUnitTest lintDebug detekt      # 測試、Android Lint、Kotlin 靜態分析
./gradlew assembleRelease                         # 正式版（尚未簽章）
```

畫面測試會把每一頁的截圖存到 `app/build/reports/screens/`。

### 檢查 APK

```bash
../scripts/verify-apk.sh app/build/outputs/apk/release/app-release-unsigned.apk --release
```

檢查權限是否超出允許清單、有沒有 INTERNET、備份是否關閉、有沒有殘留除錯訊息，並印出 SHA-256。

### 簽章

交付新的安裝檔之前，先把 `app/build.gradle.kts` 的 `versionCode` 加 1，否則從手錶上分不出是哪一版。

Android 只接受簽章過的 APK。第一次先建立自己的金鑰（會要求設定密碼）：

```bash
mkdir -p ~/keys
keytool -genkeypair -keystore ~/keys/wearbridge.jks -alias wearbridge \
  -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=WearBridge"
```

> 請備份這個檔案和密碼，**不要放進 Git**。遺失後就不能更新已安裝的 App，只能移除重裝。

每次編譯後簽章：

```bash
BT=$(ls -d $ANDROID_HOME/build-tools/* | sort -V | tail -1)
"$BT/zipalign" -f -p 4 app/build/outputs/apk/release/app-release-unsigned.apk WearBridgePlus.apk
"$BT/apksigner" sign --ks ~/keys/wearbridge.jks WearBridgePlus.apk
"$BT/apksigner" verify --print-certs WearBridgePlus.apk
```

### SBOM 與漏洞檢查

```bash
./gradlew :app:cyclonedxDirectBom
python3 ../scripts/check-vulnerabilities.py app/build/reports/cyclonedx-direct/bom.json
```

這一步需要網路，只會送出公開套件的名稱與版本。

## iPhone App（選用）

需要：Xcode（iOS 26 SDK 以上）。

不簽章，只確認能編譯：

```bash
cd ios-app
xcodebuild build -project AncsBridge.xcodeproj -scheme AncsBridge -configuration Release \
  -sdk iphoneos -destination 'generic/platform=iOS' \
  CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY= DEVELOPMENT_TEAM=
```

執行測試（需要 iOS 26 以上的模擬器）：

```bash
xcodebuild test -project AncsBridge.xcodeproj -scheme AncsBridge \
  -destination 'platform=iOS Simulator,name=iPhone 17 Pro' CODE_SIGNING_ALLOWED=NO
```

安裝到自己的 iPhone：在 Xcode 開啟專案 → 選 `AncsBridge` target → Signing & Capabilities → Team 改成自己的帳號、Bundle Identifier 改成自己的名稱 → 選擇 iPhone 後按執行。免費帳號安裝的 App 7 天後到期，要重新安裝。
