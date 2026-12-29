# ANCS 實作說明

ANCS（Apple Notification Center Service）是 iOS 內建的藍牙服務，配對過的裝置可以收到 iPhone 的通知，不需要安裝 iPhone App。官方規格：[ANCS Specification](https://developer.apple.com/library/archive/documentation/CoreBluetooth/Reference/AppleNotificationCenterServiceSpecification/Introduction/Introduction.html)。

## 流程

```
事件（8 bytes：新增／更新／移除、類別、通知編號）
  → AncsService 排入佇列，並記下屬於哪一次連線
  → AncsRequester 向 iPhone 查詢內容（一次一筆，5 秒逾時；沒讀到最多再試 2 次）
  → DataSourceAssembler 重組分段的回應
  → 是否為重連後補送的舊通知？ → 收過的略過；斷線期間漏掉的只放進清單，不提醒
  → NotificationSettings 決定：提醒／靜音／不顯示
  → planNotification 決定實際顯示的文字（套用隱私設定）
  → 手錶系統通知
```

## ANCS 能做與不能做的事

| | |
|---|---|
| 取得 | App 代碼與名稱、標題、副標題、內文、日期、兩個按鈕的文字 |
| 操作 | 每則通知最多一個「正面」與一個「負面」操作（例如接聽／拒接、清除） |
| **不能** | 輸入文字回覆、取得聊天紀錄、讀取圖片、取得 App 圖示、讀取 App 內部資料 |
| 限制 | 內文是 iPhone 通知上看得到的文字。iPhone 設定為不顯示預覽時，手錶也只會拿到同樣的內容（待實機驗證） |

## 重要的設計決定

**通知編號只在同一次連線內有效。** 斷線後，同一個編號可能代表另一則通知。因此每次連線都有識別碼，舊連線的按鈕會被拒絕，避免操作到別則通知。

**重連後不再丟棄 60 秒內的通知。** 上游為了避免震動，會丟掉重連後 60 秒內所有通知。現在改為比較通知時間：比連線時間早 2 分鐘以上才視為補送的舊通知。代價是重連後可能多一些查詢；上游紀錄曾提到查詢會引發系統震動，需要實機確認。

**斷線期間的訊息用時間找出來。** iPhone 每次連線都會重送通知中心裡的所有通知，而且編號全部換新。手錶只記住「處理到哪個時間」，比它新的就是漏掉的；不保存任何通知內容。還有訊息沒處理完時不更新這個時間，否則中途斷線就會漏掉。

**內文上限 1024 bytes。** 中文一個字佔 3 bytes，上游的 255 bytes 只有 85 個字。回應長度等於上限時加上「…」，表示訊息沒有顯示完。

**App 名稱向 iPhone 查詢。** 名稱會跟 iPhone 的語言一致。最多等 1.5 秒，逾時先用內建名稱；查到的結果留在記憶體。

**一次只處理一筆請求。** ANCS 回應沒有可靠的對應方式，同時送出多筆會讓內容錯置。
