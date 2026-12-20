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

## 三分類與安全規則（v1.5.0 起）
- **交給我處理**：抱怨、殺價、退款、取消這類訊息不自動回，改跳「🙋 請親自回覆」通知給你（關鍵字可自訂；有本機模型時也會幫忙判斷）。
- **AI 回覆安全檢查**：全自動模式下，AI 寫的回覆只要提到金額、匯款帳號、連結，或答應保證、打折、退款，就改成擬稿讓你確認，避免 AI 亂報價、亂承諾。
- **轉真人＋安靜期**（v1.8.0 起）：客人說「真人」「專人」「找老闆」或觸發交給我處理時，先回一句「已通知師傅本人」（真的有通知你才這樣說），然後 AI 對這個人安靜 30 分鐘讓你接手；回完可在通知按「我回完了，恢復 AI」。想法參考 [nedctw/line-ai-cs](https://github.com/nedctw/line-ai-cs)（MIT）。
- **防機器人互回**：同一人 3 分鐘內自動回 5 次、或 AI 回得跟上一句一模一樣，就改擬稿。

## 各行各業通用（v1.10.0 起）

- **行業範本**：② 按「🏷️ 選行業範本」，一鍵帶入 AI 人設、歡迎語、外出訊息、轉真人回覆。內建：通用、到府服務（冷氣／水電／清潔／搬家）、美業、餐飲、補習課程、買賣網拍、業務。
- **🔗 連接其他 App**：讓你允許的 App 讀取「含它關鍵字」的 LINE 訊息，例如「冷氣師傅助手」自動收報修。每個 App 各自設定開關和關鍵字。

### 給開發者：讓你的 App 讀取 LINE 訊息

1. 使用者在「🔗 連接其他 App」→「＋ 加入其他 App」填你的套件名稱、打開開關、設定關鍵字（`*`＝全部訊息）。
2. 你的 App 在 AndroidManifest 加 `<queries><package android:name="tw.local.lineai" /></queries>`。
3. 讀取：

```kotlin
val uri = Uri.parse("content://tw.local.lineai.repairmsgs/messages?since=$lastTimeMs")
contentResolver.query(uri, null, null, null, null)?.use { c ->
    while (c.moveToNext()) {
        val time = c.getLong(0)      // 收到時間（毫秒）
        val sender = c.getString(1)  // LINE 顯示名稱
        val text = c.getString(2)    // 訊息文字
    }
}
```

- 唯讀；只回傳符合你關鍵字的訊息；開關沒開時回傳空的；不在名單上的 App 會收到 SecurityException。

### 給開發者：提供客人資料給 LINE AI 回覆（反方向，v1.11.0 起）

你的 App 可以開放一個 ContentProvider，讓 LINE AI 回覆擬稿時查「這位 LINE 好友在你那邊的紀錄」：

- 網址：`content://<你的 authority>/customer?name=<LINE 顯示名稱>`，回傳一欄 `context`（一段中文摘要，800 字以內）
- 只允許 `tw.local.lineai` 呼叫（用 `getCallingPackage()` 檢查），不要放電話、完整地址等不必要的個資
- 目前內建串接：冷氣師傅助手（`tw.local.aircon.lineai`）。想接上你的 App，請到 Issues 留言。
- 系統用呼叫者的套件名稱判斷身分，其他 App 冒充不了。

## 注意
- 不需要 Shizuku／root。
- 對個人 LINE 帳號自動代回可能違反 LINE 服務條款，請自行評估、保守使用。
- 本 App 只在本機處理；使用雲端 AI 時訊息內容會送到你設定的 AI 供應商，「只用本機」模式則完全不會送出。

## 下載
到 [Releases](../../releases/latest) 下載 `LineAiReply.apk`。

## 授權
本專案採 **GPLv3** 授權，為獨立開發。程式僅在本機運行；訊息內容會送到你自行設定的 AI 供應商（如 Google Gemini）以取得回覆，API 金鑰只存在你手機本機、不會上傳到其他地方。


## v1.14.0：和電腦版分工、客人資料給電腦版

- 電腦版（v1.5.0 以上）在監看而且是全自動時，手機版自動改成只擬稿，避免同一則回兩次（⑨ 可關）。
- ⑨「把連接其他 App 的客人資料同步給電腦版」：把冷氣師傅助手的客人摘要存到你自己的 Google 雲端（應用程式資料區），電腦版擬稿時參考。離開 App 時有變才上傳。冷氣師傅助手要 v1.9.25 以上。
- 決策分流設定也會跟電腦版同步。

## v1.13.0：決策模型分流（Gemini Decision 2）

③ 新增「🧭 決策模型分流」：訊息進來先用 Gemini Decision 2 分類（急件、報修、詢價、預約、閒聊、廣告，可自己增刪改名），不生成文字，約 0.1～0.2 秒。
- 急件機率 ≥ 門檻（預設 80%）→ 立刻推播急件提醒、跳過等待馬上處理。
- 閒聊／廣告機率 ≥ 門檻（預設 85%）→ 略過，不送大模型（有關鍵字規則的照回）。
- 最高機率 < 50% → 照原流程。
- 失敗、逾時 2 秒、沒網路 → 自動改用原本的關鍵字急件判斷與流程。
- 只用 Gemini Key；本機離線模式自動停用。第一次要選「付費層」或「了解風險用免費層」（免費層內容可能被 Google 用於改善產品）才會啟用。
- 分類結果記在 ⑤ 訊息備份；設定頁顯示本月呼叫次數、平均延遲，並有「跑 30 則驗收測試」按鈕。

## v1.12.0：Google 帳號登入、手機和電腦自動同步

- 在「⑨ Google 帳號同步・設定備份」按「🔑 用 Google 帳號登入」，會打開瀏覽器登入。登入時要**勾選「雲端硬碟中的設定資料」那一格**。
- 登入後設定會自動同步：打開 App 時下載雲端的新設定，離開 App 時上傳手機上改過的設定。電腦版（line-pc-reply）登入同一個 Google 帳號，兩邊就是同一份設定。
- 不需要 Google Play 服務，也不用裝 Google 雲端硬碟 App。
- 權限只有 `drive.appdata`：只能讀寫本 App 自己的設定檔，看不到你雲端硬碟裡的其他檔案。API 金鑰不會上傳。
- 隱私權說明：https://steve19860004.github.io/timeline-macrodroid-guide/privacy-lineai.html

## ☕ 支持開發・回報問題

本工具永久免費、不鎖功能，大部分改進來自網友回報。

- 覺得好用：[請開發者喝杯咖啡](https://steve19860004.github.io/timeline-macrodroid-guide/support.html?app=lineai)
- 遇到問題或想要新功能：[回報 bug／提建議](https://github.com/steve19860004/line-ai-reply/issues/new/choose)（請附上機型、系統版本與操作步驟）
