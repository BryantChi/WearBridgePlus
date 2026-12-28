# 安全政策

## 回報安全問題

請**不要**在公開的 Issue 張貼安全漏洞的細節。請使用 GitHub 的 **Security → Report a vulnerability** 私下回報；如果該選項沒有開啟，請開一個不含細節的 Issue，請維護者提供私下聯絡方式。

回報時請包含：受影響的版本或 commit、重現步驟、可能的影響。**不要附上**真實的通知內容、藍牙位址或金鑰。

這是個人維護的開源專案，沒有獎金，也無法承諾回覆時間。

## 支援的版本

目前沒有正式發布的版本，只處理最新的原始碼。

如果問題同樣存在於上游 [k97/WearBridge](https://github.com/k97/WearBridge)，也請一併通知上游。

## 設計原則

- 你的資料只經由已配對的藍牙連線傳輸。手錶 App 只有檢查與下載新版本時會連網，而且只連 GitHub。
- 通知內容不寫入系統記錄，預設也不保存。
- 加密使用藍牙與作業系統內建的機制，不自行設計加密方法。
- 金鑰與憑證不放進 Git，每次檢查都會掃描。

細節見 [SECURITY_AUDIT](docs/SECURITY_AUDIT.md)、[THREAT_MODEL](docs/THREAT_MODEL.md) 與 [PRIVACY_POLICY](docs/PRIVACY_POLICY.md)。
