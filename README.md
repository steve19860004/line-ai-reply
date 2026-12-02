# LINE AI 回覆（LineAiReply）

免 root 的手機端 LINE 自動回覆：讀到 LINE 新訊息 → 交給雲端 AI 產生回覆 → 用通知自帶的「回覆」動作（RemoteInput）直接送出，**不用打開 LINE**。

## 運作方式
1. **通知讀取權限** 讀到 LINE 新訊息（需 LINE 開通知且開「顯示訊息內容」）。
2. 交給 **AI**（Gemini 或 OpenAI 相容端點，你提供金鑰）依你的語氣產生回覆。
3. 兩種模式：
   - **全自動送出**：直接用 RemoteInput 回覆。
   - **擬稿待確認**：AI 擬好草稿發成通知，你按「送出」才發（較安全）。

可設白名單、群組是否回、防洗版延遲。

## 本機 AI（v1.2.0 起）
- 可下載 Gemma 4 E2B（約 2.6 GB，使用 Google LiteRT-LM）在手機上離線產生回覆：不用網路、不用金鑰、不吃 API 額度。
- 回覆來源可選：只用雲端／雲端優先（額度用完自動改本機）／本機優先／只用本機。
- 智慧過濾：客套話（好、謝謝、收到）、純表情先在手機上略過，不送 AI；有本機模型時再用它判斷要不要回。有急件關鍵字的一律照常處理。
- 建議手機記憶體 6 GB 以上。

## 注意
- 不需要 Shizuku／root。
- 對個人 LINE 帳號自動代回可能違反 LINE 服務條款，請自行評估、保守使用。
- 本 App 只在本機處理；使用雲端 AI 時訊息內容會送到你設定的 AI 供應商，「只用本機」模式則完全不會送出。

## 下載
到 [Releases](../../releases/latest) 下載 `LineAiReply.apk`。

## 授權
本專案採 **GPLv3** 授權，為獨立開發。程式僅在本機運行；訊息內容會送到你自行設定的 AI 供應商（如 Google Gemini）以取得回覆，API 金鑰只存在你手機本機、不會上傳到其他地方。

## ☕ 支持開發・回報問題

本工具永久免費、不鎖功能，大部分改進來自網友回報。

- 覺得好用：[請開發者喝杯咖啡](https://steve19860004.github.io/timeline-macrodroid-guide/support.html?app=lineai)
- 遇到問題或想要新功能：[回報 bug／提建議](https://github.com/steve19860004/line-ai-reply/issues/new/choose)（請附上機型、系統版本與操作步驟）
