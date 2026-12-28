# 第三方授權聲明

## WearBridge

本專案修改自 [k97/WearBridge](https://github.com/k97/WearBridge)，MIT 授權，Copyright (c) 2026 Karthik Rajendran。原始授權全文保留在 [LICENSE](LICENSE)，散布本專案（包含 APK）時必須一併附上。

App 圖示與 `master-docs/` 的研究筆記也來自上游。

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

其餘通知圖示沿用上游。上游說明為 Material Design 圖示（Apache License 2.0），但比對後發現部分品牌圖示來自 [Simple Icons](https://simpleicons.org)（CC0 1.0）：

| 圖示 | 比對結果（Simple Icons 12.0.0） |
|---|---|
| Gmail、Slack | 路徑完全相同 |
| Instagram、Telegram、WhatsApp | 開頭相同，應為不同版本 |
| Discord、Messenger、Signal、Threads、YouTube | 不相同，來源未確認 |

## 商標

WhatsApp、Gmail、Slack、LINE、iPhone、Apple Health、Wear OS、Xiaomi 等名稱與標誌屬於各自的所有者，本專案只用來標示通知來源或相容性，與這些公司沒有關係，也未獲其背書。
