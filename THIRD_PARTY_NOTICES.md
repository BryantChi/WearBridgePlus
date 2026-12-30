# 第三方授權聲明

## WearBridge

本專案修改自 [k97/WearBridge](https://github.com/k97/WearBridge)，MIT 授權，Copyright (c) 2026 Karthik Rajendran。原始授權全文保留在 [LICENSE](LICENSE)，散布本專案（包含 APK）時必須一併附上。

目前 App 使用的圖示由本專案自行製作。仍留在專案裡的上游舊圖示（`ios-app/AncsBridge/Assets.xcassets/AppIcon.icon/` 與 `master-docs/`），以及 `master-docs/` 的研究筆記，都來自上游。

## 打包進 APK 的套件

共 114 個，其中 113 個採用 Apache License 2.0（全文見 [licenses/Apache-2.0.txt](licenses/Apache-2.0.txt)），主要包括：

- AndroidX、Jetpack Compose、Wear Compose、Media3、Health Services、Material Icons — The Android Open Source Project
- Kotlin 標準函式庫、kotlinx.coroutines — JetBrains s.r.o. 與貢獻者
- Guava — Google

另外 1 個採用 BSD 3-Clause：

- `health-services-client-external-protobuf`（Protocol Buffers）— Copyright 2008 Google Inc. All rights reserved. 條款全文見 [licenses/protobuf-BSD-3-Clause.txt](licenses/protobuf-BSD-3-Clause.txt)（取自套件內附的檔案）。散布 APK 時要一併附上。

完整清單與版本可用 `./gradlew :app:cyclonedxDirectBom` 產生。iPhone App 沒有使用第三方套件。

Gradle Wrapper（`wearos-app/gradlew`、`gradle-wrapper.jar`）採用 Apache License 2.0，只用於編譯。

## 圖示

### Lucide

`ic_call_answer`、`ic_call_decline`、`ic_chat_reply` 來自 [Lucide](https://lucide.dev)，ISC 授權：

> ISC License
>
> Copyright (c) 2026 Lucide Icons and Contributors
>
> Permission to use, copy, modify, and/or distribute this software for any purpose with or without fee is hereby granted, provided that the above copyright notice and this permission notice appear in all copies.
>
> THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.

### 通知圖示

| 來源 | 授權 | 用在 |
|---|---|---|
| [Simple Icons](https://simpleicons.org) 16.42.0 | CC0 1.0 | 228 個品牌圖示（`ic_line`、`ic_wechat` 等），以及圖示的顏色。Slack 沿用上游，路徑與 12.0.0 相同 |
| [gilbarbara/logos](https://github.com/gilbarbara/logos)（`@iconify-json/logos` 1.2.21） | CC0 1.0 | 31 個多色標誌（`logo_*.png`）。其中 Instagram 的形狀取自 Simple Icons，另外加上漸層色 |
| [Material Design Icons](https://fonts.google.com/icons)（`@material-design-icons/svg` 0.14.15 與上游沿用的圖示） | Apache License 2.0 | 用途圖示（`ic_bank`、`ic_train` 等）與類別圖示。改成 Android 向量格式，並加上留白 |

Simple Icons 裡另有使用條款的圖示（豆瓣、Webex）沒有採用。CC0 只放棄著作權，不包含商標權，見下一節。

## 商標

WhatsApp、Gmail、Slack、LINE、iPhone、Apple Health、Wear OS、Xiaomi 等名稱，以及所有品牌圖示與標誌，都屬於各自的所有者。本專案只用來標示通知來自哪個 App 或說明相容性，與這些公司沒有關係，也未獲其背書。
