# WearBridge (package: com.wearos.ancsbridge)

iPhone → Wear OS notification mirroring via BLE/ANCS. All local, no cloud relay.

This is **WearBridge Plus**, a fork of [k97/WearBridge](https://github.com/k97/WearBridge) (MIT). Primary target: Xiaomi Watch 5. **Nothing in the fork has been verified on hardware yet** — see `docs/DEVELOPMENT_PROGRESS.md`. User-facing docs are in Traditional Chinese under `docs/`.

**Display Name**: WearBridge (package names unchanged: `com.wearos.ancsbridge`)
**iOS Bundle ID**: `com.wearos.ancsbridge.companion`

## Commands

```bash
# Build + test Wear OS (JDK 17: Homebrew openjdk@17 or Android Studio's JBR; SDK via ANDROID_HOME)
cd wearos-app
export JAVA_HOME="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
./gradlew testDebugUnitTest lintDebug detekt assembleDebug assembleRelease
../scripts/verify-apk.sh app/build/outputs/apk/release/app-release-unsigned.apk --release

# Deploy to watch
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am force-stop com.wearos.ancsbridge
adb shell am start -n com.wearos.ancsbridge/.ui.MainActivity

# Build iOS companion (optional — ANCS works without it)
cd ios-app && xcodegen generate
xcodebuild -project AncsBridge.xcodeproj -scheme AncsBridge -sdk iphoneos build

# Logs
adb logcat --pid=$(adb shell pidof com.wearos.ancsbridge)
```

## Hardware (upstream's test devices, not re-tested on this fork)

- **Phone**: iPhone 17 Pro Max (iOS 26)
- **Primary Watch**: Google Pixel Watch 2 (Wear OS 5)
- **Secondary Watch**: Samsung Galaxy Watch 5 (Wear OS) — same APK, verified

## Critical Rules

- **Never use `setNotificationSilent()`** — kills heads-up overlays on Wear OS (sole exception: the call-in-progress ongoing notification)
- **Notification channels are versioned** (`_v7`) — bump version to change settings, Android caches permanently
- **Subscribe Data Source BEFORE Notification Source** — Apple ANCS requirement
- **Skip pre-existing notifications at NS event level** — prevents GATT writes which trigger system haptics
- **Never log notification text, caller names, device names or full addresses** — `LogPrivacyTest` fails the build; to tell devices apart use `BluetoothDevice.logId` (last two groups + type) in `Log.d/i` only; release strips `Log.v/d/i/w`
- **Only `update/ReleaseServer.kt` may use the network**, and only GitHub (`NetworkUseTest`); a new permission also needs an entry in `scripts/allowed-permissions.txt`
- **Releases**: tag `v<versionName>` + GitHub Release with a signed `.apk` via `scripts/release.sh`, only from the `release` branch (development happens on `develop`); the watch compares the tag with its own version. Never publish without the user's go-ahead
- **Health data is off by default, measured by us, never labelled as Xiaomi data**, and unmeasured values stay null (`docs/HEALTH_SERVICES.md`)
- **UI text goes in both `values/` and `values-zh-rTW/`** — `LocalizationTest` checks
- **Notification UIDs are only valid within one ANCS session** — actions carry the session ID (`AncsSession`)
- **macOS**: avoid `find ~` — triggers privacy permission dialogs

## Rules

- [BLE & ANCS Protocol](/.claude/rules/ble-ancs-protocol.md) — connection flow, Telecom calls, channels, icon mapping
- [Gotchas & Past Bugs](/.claude/rules/gotchas.md) — documented footguns
- [Future Work](/.claude/rules/future-work.md) — full-color icons, multi-device, health data

## Verification

After making changes:
- `cd wearos-app && ./gradlew testDebugUnitTest lintDebug detekt assembleRelease` — tests, static analysis, release build (env above). Screen tests save PNGs to `app/build/reports/screens/`
- CI (`.github/workflows/ci.yml`) runs the same on every PR, plus iOS simulator tests and an unsigned device build
- `cd ios-app && xcodebuild -project AncsBridge.xcodeproj -scheme AncsBridge -sdk iphoneos build` — Build iOS app
- `adb install -r app/build/outputs/apk/debug/app-debug.apk` — Deploy and test on watch
