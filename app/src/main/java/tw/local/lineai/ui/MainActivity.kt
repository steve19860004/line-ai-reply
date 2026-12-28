package tw.local.lineai.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import tw.local.lineai.App
import tw.local.lineai.core.Ai
import tw.local.lineai.core.LineListener
import tw.local.lineai.core.Prefs

class MainActivity : Activity() {

    private val pad by lazy { dp(16) }
    private lateinit var root: LinearLayout

    companion object { private const val REQ_IMPORT = 7001; private const val REQ_SAVE_CFG = 7002; private const val REQ_LOAD_CFG = 7003 }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        scroll.addView(root); setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        if (notifAccessOn() && !LineListener.connected) rebindListener()  // 被系統停掉就自動叫回來
        tw.local.lineai.core.KeepAlive.sync(this)
        tw.local.lineai.core.FollowUp.schedule(this)
        build()
        val G = tw.local.lineai.core.GDrive
        if (G.signedIn(this) && G.autoSync) Thread {
            runCatching { if (G.yieldToPc) G.fetchPc(this) }
            val msg = runCatching { G.pullIfNewer(this) }.getOrNull()
            if (msg != null) runOnUiThread { toast(msg); build() }
        }.start()
    }

    override fun onPause() {
        super.onPause()
        val G = tw.local.lineai.core.GDrive
        if (G.signedIn(this) && G.autoSync) Thread {
            runCatching { G.pushIfChanged(applicationContext) }
            runCatching { G.pushCustomersIfChanged(applicationContext) }
        }.start()
    }

    /** 在背景跑 Google 雲端動作，跑完顯示結果。 */
    private fun gdo(okMsg: String?, work: () -> Any?) {
        Thread {
            val r = runCatching { work() }
            runOnUiThread {
                r.onSuccess { toast(okMsg ?: (it as? String) ?: "完成") }.onFailure { toast(it.message ?: "失敗") }
                build()
            }
        }.start()
    }

    private fun build() {
        root.removeAllViews()
        title("LINE AI 回覆")
        hint("讀到 LINE 新訊息 → 交給 AI → 用通知的「回覆」直接送出，不用打開 LINE。需要通知讀取權限與 AI 金鑰。對個人帳號自動代回請斟酌使用。")

        // 1. 通知權限
        card("① 通知讀取權限") {
            val ok = notifAccessOn()
            text(if (ok) "狀態：已開啟 ✓" else "狀態：未開啟 ✗（必要）", color = if (ok) sub else bad)
            button(if (ok) "重新設定通知讀取" else "前往開啟通知讀取", primary = !ok) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            if (ok) {
                // 權限開著但服務被系統殺掉（小米、vivo 常見）：開關看起來是開的，其實收不到 LINE 通知
                val live = LineListener.connected
                text(if (live) "通知監聽：運作中 ✓" else "通知監聽：被系統停掉了 ✗（收不到 LINE 通知）", color = if (live) sub else bad)
                if (!live) button("重新連線通知監聽", primary = true) { rebindListener(); toast("已要求重新連線，幾秒後回來看狀態"); }
            }
            val nmOk = getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
            text(if (nmOk) "本 App 發通知：允許 ✓" else "本 App 發通知：被關掉 ✗（草稿通知跳不出來）", color = if (nmOk) sub else bad)
            if (!nmOk && Build.VERSION.SDK_INT >= 33) button("允許本 App 發通知", primary = true) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7002)
            }
            button("草稿通知設定（打開「懸浮通知」「鎖定畫面」）") {
                LineListener.ensureChannel(this@MainActivity)
                val i = if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, LineListener.CHANNEL)
                else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                runCatching { startActivity(i) }.onFailure {
                    startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
            switch("常駐保護（通知列常駐一個小圖示，避免系統在背景把自動回覆停掉；小米／vivo 建議開）", Prefs.keepAlive) {
                Prefs.keepAlive = it; tw.local.lineai.core.KeepAlive.sync(this@MainActivity)
            }
            val crash = Prefs.lastCrash
            if (crash.isNotEmpty()) {
                text("⚠️ 上次當掉的紀錄（請截圖回報）：\n$crash", color = bad)
                button("清除當掉紀錄") { Prefs.lastCrash = ""; build() }
            }
            if (isXiaomi()) {
                text("小米／紅米／POCO（HyperOS、MIUI）還要開這幾個，否則背景會被停掉、懸浮窗跳不出來：", bold = true)
                text("1. 自啟動：打開\n2. 省電策略：無限制\n3. 其他權限：「顯示懸浮窗」「背景彈出介面」「鎖定畫面顯示」都允許\n4. 草稿通知設定：打開「懸浮通知」\n5. 多工畫面把本 App 往下拉「鎖定」，清理背景時才不會被關", color = sub)
                button("開自啟動") { openMiui("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity") }
                button("其他權限（懸浮窗、背景彈出）") {
                    runCatching {
                        startActivity(Intent("miui.intent.action.APP_PERM_EDITOR")
                            .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                            .putExtra("extra_pkgname", packageName))
                    }.onFailure { openAppDetails() }
                }
                button("省電策略（App 資訊 → 省電策略 → 無限制）") { openAppDetails() }
            }
        }

        // 2. AI 設定
        card("② AI 設定") {
            text("供應商", bold = true)
            rowButtons(listOf("Gemini" to "gemini", "OpenAI 相容" to "openai"), Prefs.provider) { Prefs.provider = it; build() }
            field("API 金鑰", Prefs.apiKey, password = true) { Prefs.apiKey = it.trim() }
            field("模型（留空用預設：${if (Prefs.provider == "gemini") "gemini-3.5-flash-lite" else "gpt-4o-mini"}）", prefsModelRaw()) { Prefs.model = it.trim() }
            if (Prefs.provider == "openai")
                field("OpenAI 相容端點", Prefs.endpoint) { Prefs.endpoint = it.trim() }
            val ind = tw.local.lineai.core.IndustryTemplates.find(Prefs.industry)
            text(if (ind != null) "行業範本：${ind.name}" else "還沒選行業範本：第一次使用建議先選一個，會自動帶入人設、歡迎語和要問客人的資料。", color = if (ind != null) sub else bad)
            button("🏷️ 選行業範本", primary = ind == null) { pickIndustry() }
            field("語氣／人設（給 AI 的指示）", Prefs.persona, lines = 4) { Prefs.persona = it }
            button("套用人設範例（只換口氣）") { pickPersonaTemplate() }
            button("用 AI 幫我產生人設") { generatePersona() }
            switch("📚 擬稿時參考這位聯絡人以前的對話（自動累積，只存手機）", Prefs.useContext) { Prefs.useContext = it }
            button("匯入 LINE 聊天記錄（可一次選多個）") { importChat() }
            val (cp, cn) = tw.local.lineai.core.ChatLog.stats(this@MainActivity)
            if (cp > 0) {
                text("已記住 $cp 位聯絡人、共 $cn 則訊息。擬稿時只挑相關的幾段；用雲端 AI 時這幾段會送到你選的 AI 服務。", color = sub)
                button("清除全部對話記錄") {
                    android.app.AlertDialog.Builder(this@MainActivity).setMessage("要刪除本 App 記住的全部對話嗎？（LINE 裡的對話不受影響）")
                        .setPositiveButton("刪除") { _, _ -> tw.local.lineai.core.ChatLog.clearAll(this@MainActivity); toast("已清除"); build() }
                        .setNegativeButton("取消", null).show()
                }
            } else text("想讓 AI 看更早的紀錄：LINE 對話右上角 ≡ → 設定 → 傳送聊天記錄 → 存成檔案，再到這裡匯入。", color = sub)
            val imp = tw.local.lineai.core.CtxStore.contacts(this@MainActivity)
            if (imp.isNotEmpty()) {
                text("舊版匯入的前後文：${imp.joinToString("、")}", color = sub)
                button("清除匯入的前後文") { tw.local.lineai.core.CtxStore.clearAll(this@MainActivity); toast("已清除"); build() }
            }
            button("測試 AI（擬一句回覆）") {
                toast("測試中…")
                App.bg {
                    val r = Ai.reply("在嗎？晚上有空嗎", "測試好友")
                    App.ui { showText("測試結果（${Ai.lastEngine}）", r.getOrElse { "失敗：${it.message}" }.ifBlank { "(AI 回空字串＝不回)" }) }
                }
            }
        }

        // 2b. 本機 AI
        card("②-2 本機 AI（Gemma 4・離線、不吃額度）") {
            text("模型下載到手機後，不用網路、不用金鑰也能回；雲端額度用完（429）時也能自動接手。", color = sub)
            val ready = tw.local.lineai.core.LocalLlm.isReady(this@MainActivity)
            val dling = tw.local.lineai.core.LocalLlm.isDownloading(this@MainActivity)
            text("狀態：" + tw.local.lineai.core.LocalLlm.statusText(this@MainActivity),
                color = if (ready) sub else if (dling) sub else bad)
            val ram = tw.local.lineai.core.LocalLlm.totalRamGb(this@MainActivity)
            if (ram < 5.5) text("⚠️ 這支手機記憶體約 ${"%.1f".format(ram)} GB，建議 6 GB 以上，可能跑不動或很慢。", color = bad)
            when {
                dling -> {
                    button("重新整理進度") { build() }
                    button("取消下載") { tw.local.lineai.core.LocalLlm.cancelDownload(this@MainActivity); toast("已取消"); build() }
                }
                ready -> {
                    button("測試本機模型（擬一句回覆）") {
                        toast("本機模型載入中，第一次約 10～30 秒…")
                        App.bg {
                            val t0 = System.currentTimeMillis()
                            val r = runCatching {
                                tw.local.lineai.core.LocalLlm.generate(this@MainActivity,
                                    Prefs.persona + "\n一律使用繁體中文，只輸出要傳給對方的那句話。", testSample(), 200)
                            }
                            val sec = (System.currentTimeMillis() - t0) / 1000.0
                            App.ui { showText("本機測試（${"%.1f".format(sec)} 秒・${tw.local.lineai.core.LocalLlm.backendName}）",
                                r.getOrElse { "失敗：${it.message}" }.ifBlank { "(回空字串＝不回)" }); build() }
                        }
                    }
                    button("刪除本機模型（釋放約 2.6 GB）") {
                        android.app.AlertDialog.Builder(this@MainActivity).setTitle("刪除本機模型？")
                            .setMessage("刪除後要用本機 AI 得重新下載。")
                            .setPositiveButton("刪除") { _, _ -> tw.local.lineai.core.LocalLlm.delete(this@MainActivity); toast("已刪除"); build() }
                            .setNegativeButton("取消", null).show()
                    }
                }
                else -> button("下載本機模型（約 2.6 GB）", primary = true) { askDownload() }
            }
            text("回覆來源", bold = true)
            rowButtons(listOf("只用雲端" to "cloud", "雲端優先（推薦）" to "cloud_local"), Prefs.aiMode) { Prefs.aiMode = it; build() }
            rowButtons(listOf("本機優先" to "local_cloud", "只用本機" to "local"), Prefs.aiMode) { Prefs.aiMode = it; build() }
            text(when (Prefs.aiMode) {
                "cloud" -> "只用雲端 AI（原本的方式）。"
                "local_cloud" -> "先用本機模型回，失敗才用雲端：最省額度，回得比雲端慢一點、口氣稍弱。"
                "local" -> "只用本機模型：完全不連 AI 伺服器、不用金鑰。"
                else -> "平常用雲端（品質最好），額度用完或斷線時自動改用本機；沒下載模型就跟原本一樣。"
            }, color = sub)
            field("模型下載網址（進階，下載失敗時可換鏡像）", Prefs.localModelUrl) { Prefs.localModelUrl = it.trim() }
        }

        // 3. 回覆模式與範圍
        card("③ 回覆模式與範圍") {
            switch("全自動送出（關＝只擬稿待你按送出）", Prefs.autoSend) { Prefs.autoSend = it }
            switch("草稿用懸浮視窗顯示（可當場編輯，比通知好用）", Prefs.useOverlay) { Prefs.useOverlay = it; build() }
            if (Prefs.useOverlay) {
                val ov = Settings.canDrawOverlays(this@MainActivity)
                text(if (ov) "懸浮窗權限：已開 ✓" else "懸浮窗權限：未開 ✗（擬稿卡才跳得出來）", color = if (ov) sub else bad)
                if (!ov) button("前往開啟懸浮窗權限", primary = true) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
                } else button("測試懸浮窗（顯示假草稿）") {
                    if (tw.local.lineai.core.Overlay.canShow(this@MainActivity)) tw.local.lineai.core.Overlay.showTest(this@MainActivity)
                    else toast("懸浮窗權限未開")
                }
            }
            switch("智慧過濾（客套話、純表情不送 AI，省額度）", Prefs.triageEnabled) { Prefs.triageEnabled = it; build() }
            if (Prefs.triageEnabled) {
                switch("用本機模型先判斷要不要回（需先下載本機模型）", Prefs.triageLocal) { Prefs.triageLocal = it }
                text("例如「好」「謝謝」「收到」、純貼圖表情、廣告會直接略過；有急件關鍵字或關鍵字規則的一律照常處理。拿不準時一律會回。", color = sub)
            }
            decisionUi()
            switch("🙋 交給我處理（找真人、抱怨、殺價、退款、取消不自動回，改通知你）", Prefs.handoffEnabled) { Prefs.handoffEnabled = it; build() }
            if (Prefs.handoffEnabled) {
                field("交給我的關鍵字（逗號分隔）", Prefs.handoffKeywords, lines = 2) { Prefs.handoffKeywords = it }
                button("還原預設關鍵字") { Prefs.handoffKeywords = Prefs.DEFAULT_HANDOFF; toast("已還原"); build() }
                switch("轉真人時先回客人一句（例：已通知本人）", Prefs.handoffAck) { Prefs.handoffAck = it; build() }
                if (Prefs.handoffAck)
                    field("先回客人的話", Prefs.handoffAckText, lines = 2) { Prefs.handoffAckText = it }
                field("安靜期：轉真人後 AI 對這個人先安靜幾分鐘（0＝不安靜）", Prefs.handoffMinutes.toString(), number = true) {
                    Prefs.handoffMinutes = it.toIntOrNull()?.coerceIn(0, 1440) ?: 30
                }
                val muted = Prefs.mutedMap()
                if (muted.isNotEmpty()) {
                    val now = System.currentTimeMillis()
                    text("真人接手中（AI 安靜）：" + muted.entries.joinToString("、") { "${it.key}（剩 ${(it.value - now) / 60000 + 1} 分）" }, color = sub)
                    button("全部恢復 AI") { Prefs.unmuteAll(); toast("已全部恢復"); build() }
                }
                text("訊息裡有這些字，AI 就不碰，直接跳「🙋 請親自回覆」通知給你（外出模式也一樣）。有下載本機模型時，本機模型也會幫忙認出抱怨、議價這類訊息。", color = sub)
            }
            switch("🛡️ AI 回覆安全檢查（提到金額、匯款、連結、保證、打折、沒確認的時間 → 改成擬稿）", Prefs.replyGuard) { Prefs.replyGuard = it; build() }
            if (Prefs.replyGuard)
                text("開著「全自動送出」時才有作用：AI 寫的回覆只要提到價錢、匯款帳號、連結，或答應保證、打折、退款，就不會自動送，改成擬稿給你看過再送，避免 AI 亂報價、亂承諾。時間或價格要對方明確答應過（例如「可以」「好」）才算已確認，只是問過的不會自動送。你自己設定的關鍵字回覆不受影響。\n※ 如果你用「報價口氣」人設，帶價錢的回覆都會改成擬稿，這是正常的。", color = sub)
            switch("無障礙備援（通知回覆沒送成功時，自動開 LINE 對話打字送出）", Prefs.a11yFallback) { Prefs.a11yFallback = it; build() }
            if (Prefs.a11yFallback) {
                val on = tw.local.lineai.core.LineA11y.isOn()
                text(if (on) "無障礙備援：已開啟 ✓" else "無障礙備援：未開啟 ✗（到無障礙設定打開「LINE AI 回覆（無障礙備援）」）",
                    color = if (on) sub else bad)
                if (!on) button("前往開啟無障礙", primary = true) {
                    runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }
                text("※ 開關是灰色按不了：到「設定 → 應用 → LINE AI 回覆」右上角 ⋮ →「允許受限制的設定」，再回來開。\n※ 螢幕要亮著、沒鎖才送得出去；鎖屏時會改跳通知請你手動送。\n※ 只會在畫面上看到同名對話才送，避免送錯人。vivo／小米請開本 App「自啟動」，避免無障礙被系統關掉。", color = sub)
            }
            if (Prefs.a11yFallback) {
                switch("Shizuku 加強模式（螢幕關著也能補送、無障礙被關自動打開）", Prefs.shizukuBoost) { Prefs.shizukuBoost = it; build() }
                if (Prefs.shizukuBoost) {
                    val ok = tw.local.lineai.core.Shz.ready()
                    text("Shizuku：" + tw.local.lineai.core.Shz.status(this@MainActivity), color = if (ok) sub else bad)
                    if (tw.local.lineai.core.Shz.running() && !ok) button("授權 Shizuku 給本 App", primary = true) {
                        tw.local.lineai.core.Shz.requestPermission(); toast("請在跳出的視窗按「允許」")
                    }
                    if (!ok) {
                        text("※ 建議用 Shizuku-Next（Shizuku 的強化分支，相容本 App，可開機自動啟動）。Android 17 用官方版 Shizuku，可能會授權不了、授權清單空白。\n※ 它與官方版簽章不同，已裝官方版要先解除安裝，裝好後各 App 要重新授權。", color = sub)
                        button("下載 Shizuku-Next") { openUrl("https://github.com/rushiranpise/Shizuku-Next/releases") }
                    }
                    if (ok && !tw.local.lineai.core.LineA11y.isOn()) button("用 Shizuku 一鍵打開無障礙") {
                        App.bg { val r = tw.local.lineai.core.Shz.ensureA11y(this@MainActivity)
                            App.ui { toast(if (r) "已打開無障礙" else "打開失敗，請手動到無障礙設定開"); build() } }
                    }
                    text("※ 需要的時候會自動叫醒螢幕、解開「滑動解鎖」，送完再關螢幕。有設密碼／圖形／指紋鎖的手機無法自動解鎖（Android 安全設計），鎖著時會改跳通知請你手動送。\n※ 重開機後 Shizuku 要重新啟動；用 Shizuku-Next 並開「開機自動啟動」就不用每次手動開。", color = sub)
                }
            }
            switch("也自動回群組", Prefs.replyGroups) { Prefs.replyGroups = it }
            switch("只回白名單聯絡人", Prefs.onlyWhitelist) { Prefs.onlyWhitelist = it }
            field("白名單（對話名稱，用逗號分隔）", Prefs.whitelist.joinToString("，")) {
                Prefs.whitelist = it.split('，', ',').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }.toSet()
            }
            field("同一對話最短間隔／延遲（秒）", Prefs.delaySec.toString(), number = true) {
                Prefs.delaySec = it.toIntOrNull()?.coerceIn(1, 600) ?: 5
            }
        }

        // 4. 關鍵字自動回（免 AI）
        card("④ 關鍵字自動回（免 AI）") {
            switch("啟用關鍵字自動回", Prefs.keywordEnabled) { Prefs.keywordEnabled = it; build() }
            if (Prefs.keywordEnabled) {
                switch("命中關鍵字就不再問 AI（省費用、更可控）", Prefs.keywordSkipAi) { Prefs.keywordSkipAi = it }
                field("規則（每行一條，格式：關鍵字=回覆；關鍵字可用逗號放多個）", Prefs.keywordRules, lines = 5) { Prefs.keywordRules = it }
                text("比對模式（加在關鍵字最前面）：\n・無標記＝包含即命中\n・[完全]在嗎=…（整句相同才命中）\n・[開頭]你好=…（開頭符合）\n・[任意]=…（任何訊息都回，放最後一行）\n回覆可用變數：{名字} {時間} {日期}", color = sub)
                text("範例：\n報價，多少錢，費用=洗一台室內機 1200 起，到府看更準喔\n地址={名字}您好，方便給我地址和樓層嗎？", color = sub)
            }
        }

        // 5. 進階自動回規則
        card("⑤ 進階（時段／只回一次／安全煞車）") {
            switch("只在指定時段才自動送出", Prefs.hoursEnabled) { Prefs.hoursEnabled = it; build() }
            if (Prefs.hoursEnabled) {
                field("開始（0-23 時）", Prefs.hoursStart.toString(), number = true) {
                    Prefs.hoursStart = it.toIntOrNull()?.coerceIn(0, 23) ?: 18
                }
                field("結束（0-23 時，可跨午夜）", Prefs.hoursEnd.toString(), number = true) {
                    Prefs.hoursEnd = it.toIntOrNull()?.coerceIn(0, 23) ?: 8
                }
                text("目前：${Prefs.hoursStart} 點～${Prefs.hoursEnd} 點自動送出，其餘時間只擬稿。例如 18～8＝晚上到隔天早上自動回。", color = sub)
            }
            switch("每個對話只自動回一次（之後交給你）", Prefs.replyOnce) { Prefs.replyOnce = it; build() }
            if (Prefs.replyOnce && Prefs.repliedContacts.isNotEmpty()) {
                text("已自動回過：${Prefs.repliedContacts.joinToString("、")}", color = sub)
                button("清除「已回一次」紀錄") { Prefs.repliedContacts = emptySet(); toast("已清除"); build() }
            }
            switch("安全煞車（短時間回太多次自動切回擬稿，保護 LINE）", Prefs.safetyBrake) { Prefs.safetyBrake = it }
            switch("防機器人互回（同一人 3 分鐘內自動回 5 次，或 AI 回得跟上一句一樣 → 改擬稿）", Prefs.loopGuard) { Prefs.loopGuard = it }
            field("黑名單（永不自動回，逗號分隔）", Prefs.blacklist.joinToString("，")) {
                Prefs.blacklist = it.split('，', ',').map { s -> s.trim() }.filter { s -> s.isNotEmpty() }.toSet()
            }
            field("同一人每天自動回上限（次）", Prefs.maxPerContactPerDay.toString(), number = true) {
                Prefs.maxPerContactPerDay = it.toIntOrNull()?.coerceIn(1, 999) ?: 30
            }
            switch("急件關鍵字提醒（出現時另外通知你本人，不受白名單限制）", Prefs.urgentEnabled) { Prefs.urgentEnabled = it; build() }
            if (Prefs.urgentEnabled)
                field("急件關鍵字（逗號分隔）", Prefs.urgentKeywords) { Prefs.urgentKeywords = it }
            switch("新朋友自動歡迎語（第一次密你時先回一句）", Prefs.welcomeEnabled) { Prefs.welcomeEnabled = it; build() }
            if (Prefs.welcomeEnabled) {
                field("歡迎語（可用變數 {名字} {時間}）", Prefs.welcomeText, lines = 3) { Prefs.welcomeText = it }
                if (Prefs.knownContacts.isNotEmpty())
                    button("清除「已認識名單」（目前 ${Prefs.knownContacts.size} 人，清除後會重新歡迎）") {
                        Prefs.knownContacts = emptySet(); toast("已清除"); build()
                    }
            }
        }

        // 6. 總開關
        card("📋 待回追蹤・每日早晨摘要") {
            val F = tw.local.lineai.core.FollowUp
            text("AI 沒有自動送出、要你處理的對話（急件、要你親自回、擬稿還沒送）會記在這裡。每天固定時間發一則「還有誰沒回」，沒標已處理的隔天繼續提醒。AI 之後有自動回到、或你按了擬稿的送出／略過，會自動拿掉。", color = sub)
            switch("每天發待回摘要", F.enabled) { F.enabled = it; build() }
            if (F.enabled) field("幾點發（0～23 點）", F.hour.toString(), number = true) { F.hour = it.toIntOrNull() ?: 8 }
            val l = F.items()
            if (l.isEmpty()) text("目前沒有待回的對話 ✓", color = sub)
            else {
                val tf = java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.TAIWAN)
                text("還有 ${l.size} 位沒回：")
                for (x in l.take(20)) {
                    text("・${x.title}（${x.why}，${tf.format(java.util.Date(x.at))}）\n　${x.text}", color = sub)
                    button("　✓ ${x.title} 已處理") { F.done(x.title); build() }
                }
                button("現在發一次摘要通知") { F.post(this@MainActivity); toast("已發送") }
                button("全部標為已處理") { F.clearAll(); build() }
            }
        }

        card("⑥ 總開關") {
            switch("外出／忙碌模式（期間一律回下方固定訊息）", Prefs.awayEnabled) { Prefs.awayEnabled = it; build() }
            if (Prefs.awayEnabled) field("外出訊息（可用 {名字}）", Prefs.awayText, lines = 2) { Prefs.awayText = it }
            val listenerOk = notifAccessOn() && LineListener.connected
            switch("啟用 LINE AI 回覆", Prefs.enabled) { on ->
                if (on && !notifAccessOn()) { toast("請先開啟通知讀取權限"); Prefs.enabled = false; build(); return@switch }
                Prefs.enabled = on
                tw.local.lineai.core.KeepAlive.sync(this@MainActivity)
            }
            text(
                if (Prefs.enabled && listenerOk) "運作中：" + (if (Prefs.autoSend) "全自動送出" else "擬稿待確認")
                else if (Prefs.enabled) "已啟用，但通知監聽尚未連上（到①開啟並重開 App）"
                else "未啟用", color = sub
            )
            val pm = getSystemService(android.os.PowerManager::class.java)
            val exempt = pm.isIgnoringBatteryOptimizations(packageName)
            text(if (exempt) "省電限制：已關閉（休眠也能回）✓" else "省電限制：仍在限制 ✗（休眠可能收不到/不回）", color = if (exempt) sub else bad)
            if (!exempt) button("關閉省電限制（背景常駐，休眠也能回）", primary = true) {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName")))
            }
            text("※ 想在睡覺／螢幕關閉時也自動回，請：開「全自動送出」＋關省電限制；vivo／小米另到設定開本 App 的「自啟動」。", color = sub)
        }
        // 7. 訊息備份／收回救回
        card("⑦ 訊息備份／收回救回") {
            text("自動存下每一則收到的文字訊息，對方「收回」後這裡仍看得到原文。常駐，不受總開關影響。", color = sub)
            switch("LINE 開著時也備份（讀畫面補抓，系統沒跳通知也收得到）", Prefs.screenBackup) { Prefs.screenBackup = it; build() }
            if (Prefs.screenBackup && !tw.local.lineai.core.LineA11y.isOn())
                text("※ 要先在 ③ 打開「無障礙備援」，補抓才會動作。", color = bad)
            button("重新整理") { build() }
            val msgs = tw.local.lineai.core.MsgStore.recent(this@MainActivity, 30)
            if (msgs.isEmpty()) text("（還沒有備份。收到 LINE 文字訊息後會自動出現。）", color = sub)
            else {
                text("共備份 ${tw.local.lineai.core.MsgStore.count(this@MainActivity)} 則，顯示最近 30 則：", color = sub)
                val tf = java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.US)
                for (m in msgs) text("${tf.format(java.util.Date(m.time))}  ${m.sender}：${m.text}" + if (m.tag.isNotEmpty()) "　〔${m.tag}〕" else "", color = sub)
                button("匯出備份（複製全部）") {
                    val txt = tw.local.lineai.core.MsgStore.exportText(this@MainActivity)
                    (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                        .setPrimaryClip(android.content.ClipData.newPlainText("lineai_msgs", txt))
                    toast("已複製 ${tw.local.lineai.core.MsgStore.count(this@MainActivity)} 則到剪貼簿")
                }
                button("清空備份") { tw.local.lineai.core.MsgStore.clear(this@MainActivity); toast("已清空"); build() }
            }
        }

        // 8. 最近事件（除錯）
        card("⑧ 最近事件（除錯用）") {
            button("重新整理") { build() }
            val evs = LineListener.events.toList()
            if (evs.isEmpty()) text("（還沒有事件。請白名單的人傳一句 LINE，再回來按重新整理。）", color = sub)
            else for (e in evs.take(50)) text(e, color = sub)
        }

        // 連接其他 App
        card("🔗 連接其他 App") {
            text("讓你信任的 App 讀取「符合它關鍵字」的 LINE 訊息，例如冷氣師傅助手自動收報修、預約 App 自動收預約。只有你打開開關的 App 讀得到，而且只讀得到含關鍵字的訊息。", color = sub)
            val ps = tw.local.lineai.core.Partners.load(this@MainActivity)
            for (p in ps) {
                val inst = tw.local.lineai.core.Partners.installed(this@MainActivity, p.pkg)
                switch("允許「${p.name}」讀取訊息", p.enabled) { on ->
                    tw.local.lineai.core.Partners.update(this@MainActivity, p.pkg) { it.copy(enabled = on) }; build()
                }
                when {
                    inst -> text("✅ 已安裝（${p.pkg}）", color = sub)
                    p.preset -> text("※ 這支手機沒偵測到「${p.name}」（${p.pkg}），裝好後才讀得到", color = bad)
                    else -> text("套件名稱：${p.pkg}（系統不讓本 App 確認它有沒有安裝，不影響讀取）", color = sub)
                }
                field("「${p.name}」讀得到的關鍵字（逗號分隔；填 * ＝全部訊息）", p.keywords, lines = 2) { v ->
                    tw.local.lineai.core.Partners.update(this@MainActivity, p.pkg) { it.copy(keywords = v) }
                }
                if (p.ctxAuthority.isNotBlank())
                    switch("擬稿時參考「${p.name}」的客人資料（例：他有哪幾台機器、上次服務日期）", p.useCtx) { on ->
                        tw.local.lineai.core.Partners.update(this@MainActivity, p.pkg) { it.copy(useCtx = on) }; build()
                    }
                if (p.preset && p.pkg == tw.local.lineai.core.Partners.AIRCON)
                    button("還原冷氣師傅助手的預設關鍵字") {
                        tw.local.lineai.core.Partners.update(this@MainActivity, p.pkg) { it.copy(keywords = tw.local.lineai.core.Partners.AIRCON_KW) }; toast("已還原"); build()
                    }
                if (!p.preset) button("移除「${p.name}」") { tw.local.lineai.core.Partners.remove(this@MainActivity, p.pkg); build() }
            }
            button("＋ 加入其他 App") { addPartner() }
            button("測試：查一位客人的資料") { testPartnerContext() }
            text("給開發者：讀取網址 content://tw.local.lineai.repairmsgs/messages?since=毫秒，欄位 time、sender、text；提供客人資料的方式也寫在 GitHub README。", color = sub)
        }

        // 9. 設定備份
        card("⑨ Google 帳號同步・設定備份") {
            val G = tw.local.lineai.core.GDrive
            if (G.signedIn(this@MainActivity)) {
                text("✅ 已登入 Google：${G.email(this@MainActivity).ifBlank { "（帳號）" }}")
                val ls = G.lastSync(this@MainActivity)
                text(if (ls > 0) "上次同步：" + java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.TAIWAN).format(java.util.Date(ls)) else "還沒同步過", color = sub)
                text("「全自動送出／擬稿」每台裝置各自設定，不會同步。", color = sub)
                switch("自動同步（打開 App 時下載、離開 App 時上傳）", G.autoSync) { G.autoSync = it }
                button("⬆️ 現在上傳到雲端", primary = true) { gdo("已上傳到 Google 雲端") { G.pushNow(this@MainActivity) } }
                button("⬇️ 從雲端下載設定") { gdo(null) { if (G.pullNow(this@MainActivity)) "已從 Google 雲端套用設定" else "雲端上還沒有設定，先按「上傳」" } }
                switch("和電腦版分工：電腦先回，沒回才由手機補位（避免同一則回兩次）", G.yieldToPc) { G.yieldToPc = it; build() }
                if (G.yieldToPc) field("最多等電腦版幾秒（20～180）", G.pcWaitSec.toString(), number = true) { G.pcWaitSec = it.toIntOrNull() ?: 45 }
                if (G.yieldToPc) text(if (G.pcLooksActive()) "🖥️ 電腦版監看中（最近回報 " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.TAIWAN).format(java.util.Date(G.pcLastSeen)) + "）" else "🖥️ 電腦版目前沒有在自動回覆（或還沒檢查到）", color = sub)
                switch("把「🔗 連接其他 App」的客人資料同步給電腦版（存到你自己的 Google 雲端）", G.shareCustomers) { G.shareCustomers = it }
                button("登出 Google") { G.signOut(this@MainActivity); toast("已登出"); build() }
            } else {
                text("用 Google 帳號登入後，手機版和電腦版會自動同步同一份設定（人設、關鍵字回覆、轉真人、不回名單…）。不需要裝 Google 雲端硬碟。", color = sub)
                text("登入時 Google 會列出一個勾選框「查看、建立及刪除此應用程式本身在您 Google 雲端硬碟中的設定資料」，一定要打勾再按「繼續」。", color = sub)
                button("🔑 用 Google 帳號登入", primary = true) {
                    toast("會打開瀏覽器：選 Google 帳號 → 勾選「雲端硬碟中的設定資料」→ 按「繼續」")
                    G.signIn(this@MainActivity) { err ->
                        runOnUiThread {
                            if (err != null) toast(err) else {
                                toast("登入成功，正在同步…")
                                gdo(null) { if (G.pullNow(this@MainActivity)) "已套用雲端上的設定" else { G.pushNow(this@MainActivity); "已把手機設定上傳到雲端" } }
                            }
                            build()
                        }
                    }
                }
            }
            text("只會存取本 App 自己的設定檔（Google 雲端硬碟的「應用程式資料」），看不到你雲端硬碟裡的其他檔案。API 金鑰不會上傳。", color = sub)
            text("────── 手動備份 ──────", color = sub)
            button("☁️ 存成檔案（可選 Google 雲端）", primary = true) {
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, "LINE-AI-設定.json")
                try { startActivityForResult(i, REQ_SAVE_CFG) } catch (e: Exception) { toast("找不到檔案選擇器") }
            }
            button("☁️ 從檔案匯入（可選 Google 雲端）") {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                try { startActivityForResult(i, REQ_LOAD_CFG) } catch (e: Exception) { toast("找不到檔案選擇器") }
            }
            text("存檔案時不含 API 金鑰；匯入時會保留手機上原本的金鑰。下面的「複製到剪貼簿」才會包含金鑰，請妥善保管、勿外流。", color = sub)
            button("匯出設定（複製到剪貼簿）") {
                val js = Prefs.exportJson()
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("lineai", js))
                showText("已複製設定（可貼到記事本保存）", js)
            }
            button("匯入設定（貼上文字）") {
                val et = EditText(this@MainActivity).apply {
                    hint = "貼上先前匯出的設定文字"
                    setLines(6); gravity = Gravity.TOP
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                }
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("匯入設定").setView(et)
                    .setPositiveButton("匯入") { _, _ ->
                        if (Prefs.importJson(et.text.toString())) { toast("匯入成功"); build() }
                        else toast("格式錯誤，匯入失敗")
                    }
                    .setNegativeButton("取消", null).show()
            }
        }

        card("☕ 支持開發・回報問題") {
            text("本 App 永久免費、不鎖功能。大部分改進來自網友回報；覺得好用的話，歡迎請開發者喝杯咖啡，讓工具繼續更新。", color = sub)
            button("☕ 支持開發（贊助）", primary = true) { openUrl("https://steve19860004.github.io/timeline-macrodroid-guide/support.html?app=lineai") }
            button("🐞 回報 bug") { openUrl("https://github.com/steve19860004/line-ai-reply/issues/new?template=bug.yml") }
            button("💡 提功能建議") { openUrl("https://github.com/steve19860004/line-ai-reply/issues/new?template=feature.yml") }
        }

        hint("提醒：LINE 要開通知且開「顯示訊息內容」，否則讀不到內文。對個人帳號自動代回可能違反 LINE 條款，請自行評估。")
    }

    private fun prefsModelRaw(): String =
        getSharedPreferences("lineai", MODE_PRIVATE).getString("model", "") ?: ""

    private fun isXiaomi() = Build.MANUFACTURER.lowercase().let { it.contains("xiaomi") || it.contains("redmi") || it.contains("poco") }

    private fun openAppDetails() = runCatching {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
    }

    private fun openMiui(pkg: String, cls: String) {
        runCatching { startActivity(Intent().setClassName(pkg, cls)) }.onFailure { openAppDetails(); toast("找不到這個設定頁，請在 App 資訊裡找") }
    }

    private fun rebindListener() {
        if (Build.VERSION.SDK_INT >= 24) runCatching {
            android.service.notification.NotificationListenerService.requestRebind(
                android.content.ComponentName(this, LineListener::class.java))
        }
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        build()
    }

    private fun notifAccessOn(): Boolean {
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return flat.split(':').any { it.contains(packageName) }
    }

    // ---------- 小 UI 工具 ----------
    private val sub get() = Color.parseColor("#8899AA")
    private val bad get() = Color.parseColor("#C0504D")
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun title(t: String) = root.addView(TextView(this).apply { text = t; textSize = 20f; setPadding(0, 0, 0, dp(8)) })
    private fun hint(t: String) = root.addView(TextView(this).apply {
        text = t; textSize = 12.5f; setTextColor(sub); setPadding(dp(4), dp(4), dp(4), dp(8))
    })
    private fun card(t: String, body: LinearLayout.() -> Unit) {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawableCard()
        }
        c.addView(TextView(this).apply { text = t; textSize = 16f; setPadding(0, 0, 0, dp(6)) })
        c.body()
        root.addView(c, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
    }
    @Suppress("FunctionName")
    private fun GradientDrawableCard() = android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = dp(12).toFloat(); setColor(Color.parseColor("#1A000000"))
    }
    private fun LinearLayout.text(t: String, bold: Boolean = false, color: Int? = null) =
        addView(TextView(this@MainActivity).apply {
            text = t; textSize = 13.5f; if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            if (color != null) setTextColor(color); setPadding(0, dp(2), 0, dp(2))
        })
    private fun LinearLayout.button(label: String, primary: Boolean = false, onClick: () -> Unit) =
        addView(Button(this@MainActivity).apply {
            text = label; isAllCaps = false
            if (primary) { setBackgroundColor(Color.parseColor("#3A7BD5")); setTextColor(Color.WHITE) }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) }
            setOnClickListener { onClick() }
        })
    private fun LinearLayout.switch(label: String, value: Boolean, onChange: (Boolean) -> Unit) =
        addView(Switch(this@MainActivity).apply {
            text = label; textSize = 13.5f; isChecked = value
            setPadding(0, dp(6), 0, dp(6))
            setOnCheckedChangeListener { _, b -> onChange(b) }
        })
    private fun LinearLayout.field(label: String, value: String, password: Boolean = false, number: Boolean = false, lines: Int = 1, onSet: (String) -> Unit) {
        text(label, bold = true)
        val et = EditText(this@MainActivity).apply {
            setText(value); textSize = 13.5f
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                number -> InputType.TYPE_CLASS_NUMBER
                lines > 1 -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                else -> InputType.TYPE_CLASS_TEXT
            }
            if (lines > 1) { setLines(lines); gravity = Gravity.TOP }
        }
        addView(et, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(Button(this@MainActivity).apply {
            text = "儲存"; isAllCaps = false; textSize = 12f
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
            setOnClickListener { onSet(et.text.toString()); toast("已儲存") }
        })
    }
    private fun LinearLayout.rowButtons(opts: List<Pair<String, String>>, cur: String, onPick: (String) -> Unit) {
        val rowL = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, v) in opts) rowL.addView(Button(this@MainActivity).apply {
            text = label; isAllCaps = false; textSize = 13f
            if (v == cur) { setBackgroundColor(Color.parseColor("#3A7BD5")); setTextColor(Color.WHITE) }
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
            setOnClickListener { onPick(v) }
        })
        addView(rowL)
    }
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            .onFailure { toast("找不到瀏覽器") }
    }
    private fun showText(t: String, b: String) =
        android.app.AlertDialog.Builder(this).setTitle(t).setMessage(b).setPositiveButton("好", null).show()

    // 下載本機模型：選 Wi-Fi 或允許行動網路
    private fun askDownload() {
        android.app.AlertDialog.Builder(this)
            .setTitle("下載本機模型（約 2.6 GB）")
            .setMessage("會交給系統下載管理員，通知列看得到進度，斷線會自動續傳。檔案很大，建議用 Wi-Fi。")
            .setPositiveButton("只用 Wi-Fi 下載") { _, _ -> startDl(true) }
            .setNeutralButton("允許行動網路") { _, _ -> startDl(false) }
            .setNegativeButton("取消", null).show()
    }
    private fun startDl(wifiOnly: Boolean) {
        tw.local.lineai.core.LocalLlm.startDownload(this, wifiOnly)
            .onSuccess { toast("開始下載，可回來按「重新整理進度」"); build() }
            .onFailure { toast("無法開始下載：${it.message}") }
    }

    // 測試用的客人訊息：依行業範本
    private fun testSample() = tw.local.lineai.core.IndustryTemplates.find(Prefs.industry)?.sample ?: "你好，請問有營業嗎？"

    // 選行業範本：帶入人設、歡迎語、外出訊息
    private fun pickIndustry() {
        val list = tw.local.lineai.core.IndustryTemplates.list
        android.app.AlertDialog.Builder(this)
            .setTitle("選行業範本")
            .setItems(list.map { it.name }.toTypedArray()) { _, i ->
                val ind = list[i]
                android.app.AlertDialog.Builder(this)
                    .setTitle("套用「${ind.name}」？")
                    .setMessage("會換掉目前的：AI 人設、新朋友歡迎語、外出訊息、轉真人時先回的那句話。\n\nAI 會主動問：${ind.ask}\n\n關鍵字自動回、名單、金鑰等其他設定不會動。")
                    .setPositiveButton("套用") { _, _ ->
                        Prefs.industry = ind.id
                        Prefs.persona = tw.local.lineai.core.IndustryTemplates.persona(ind)
                        Prefs.welcomeText = ind.welcome
                        Prefs.awayText = ind.away
                        Prefs.handoffAckText = ind.ack
                        var msg = "已套用：${ind.name}"
                        if (ind.partner.isNotEmpty() && tw.local.lineai.core.Partners.installed(this, ind.partner))
                            msg += "\n偵測到可以串接的 App，可以到「🔗 連接其他 App」打開"
                        toast(msg); build()
                    }
                    .setNegativeButton("取消", null).show()
            }
            .setNegativeButton("取消", null).show()
    }

    // 測試反方向：輸入 LINE 名稱，看連接的 App 回了什麼客人資料
    private fun testPartnerContext() {
        val e = EditText(this).apply { hint = "客人的 LINE 名稱（例：王小姐）" }
        android.app.AlertDialog.Builder(this).setTitle("查客人資料").setView(e)
            .setPositiveButton("查詢") { _, _ ->
                val n = e.text.toString().trim(); if (n.isEmpty()) return@setPositiveButton
                App.bg {
                    val r = tw.local.lineai.core.Partners.customerContext(this, n)
                    App.ui { showText("「$n」的客人資料", r.ifBlank { "查不到。請確認：連接的 App 有打開、有勾「擬稿時參考客人資料」，而且那邊的客戶名稱跟 LINE 名稱一樣。" }) }
                }
            }.setNegativeButton("取消", null).show()
    }

    // 加入其他 App（填套件名稱）
    private fun addPartner() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val nm = EditText(this).apply { hint = "App 名稱（例：美甲預約助手）" }
        val pk = EditText(this).apply { hint = "套件名稱（例：com.example.app）"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        box.addView(nm); box.addView(pk)
        android.app.AlertDialog.Builder(this)
            .setTitle("加入其他 App").setView(box)
            .setMessage("請填那個 App 開發者提供的套件名稱。加入後要再打開開關、填關鍵字才讀得到訊息。")
            .setPositiveButton("加入") { _, _ ->
                val p = pk.text.toString().trim()
                if (!Regex("^[a-zA-Z][\\w]*(\\.[a-zA-Z][\\w]*)+$").matches(p)) { toast("套件名稱格式不對"); return@setPositiveButton }
                tw.local.lineai.core.Partners.add(this, p, nm.text.toString().trim()); build()
            }
            .setNegativeButton("取消", null).show()
    }

    // 選內建人設範例
    private fun pickPersonaTemplate() {
        val tpl = tw.local.lineai.core.PersonaTemplates.list
        val names = tpl.map { it.first }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("選一個人設範例")
            .setItems(names) { _, i ->
                Prefs.persona = tpl[i].second
                toast("已套用：${names[i]}"); build()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // 匯入 LINE 匯出的聊天記錄 .txt 當前後文
    private fun importChat() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { startActivityForResult(i, REQ_IMPORT) } catch (e: Exception) { toast("找不到檔案選擇器") }
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (res == RESULT_OK && req == REQ_SAVE_CFG) {
            val uri = data?.data ?: return
            val js = try { org.json.JSONObject(Prefs.exportJson()).apply { remove("apiKey") }.toString(2) } catch (e: Exception) { Prefs.exportJson() }
            val ok = try { contentResolver.openOutputStream(uri, "wt")?.use { it.write(js.toByteArray(Charsets.UTF_8)) }; true } catch (e: Exception) { false }
            toast(if (ok) "已存好設定檔" else "存檔失敗")
            return
        }
        if (res == RESULT_OK && req == REQ_LOAD_CFG) {
            val uri = data?.data ?: return
            val raw = try { contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } } catch (e: Exception) { null }
            if (raw.isNullOrBlank()) { toast("讀取失敗或檔案是空的"); return }
            if (Prefs.importJson(raw.trimStart('\uFEFF'))) { toast("匯入成功"); build() } else toast("這個檔案不是正確的設定檔")
            return
        }
        if (req != REQ_IMPORT || res != RESULT_OK) return
        val clip = data?.clipData
        val uris = if (clip != null) (0 until clip.itemCount).map { clip.getItemAt(it).uri } else listOfNotNull(data?.data)
        for (uri in uris) {
            val raw = try { contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } } catch (e: Exception) { null }
            if (raw.isNullOrBlank()) { toast("讀取失敗或檔案是空的"); continue }
            val fn = runCatching { contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull().orEmpty()
            val r = tw.local.lineai.core.LineChatParser.parse(raw, fn)
            if (r.count == 0) { toast("「$fn」看起來不是 LINE 聊天記錄"); continue }
            val et = EditText(this).apply { setText(r.name); setPadding(dp(12), dp(8), dp(12), dp(8)) }
            android.app.AlertDialog.Builder(this)
                .setTitle("匯入對話記錄（共 ${r.count} 則）")
                .setMessage("請確認對象名稱，需與 LINE 聊天室顯示的名稱一致，AI 才對得上。每人最多保留最近 1500 則。")
                .setView(et)
                .setPositiveButton("匯入") { _, _ ->
                    val nm = et.text.toString().trim()
                    if (nm.isEmpty()) { toast("請填對象名稱"); return@setPositiveButton }
                    tw.local.lineai.core.ChatLog.import(this, nm, r.lines)
                    toast("已匯入「$nm」的對話"); build()
                }
                .setNegativeButton("取消", null).show()
        }
    }

    // 用 AI 依描述產生人設
    private fun generatePersona() {
        val et = EditText(this).apply {
            setText(tw.local.lineai.core.IndustryTemplates.find(Prefs.industry)?.let { "${it.name}，親切口氣，會先問${it.ask}，並說本人看到會親自回" }
                ?: "親切口氣，先了解對方需要什麼、方便的時間，並說本人看到會親自回")
            setLines(4); gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("描述你要的身分／語氣")
            .setView(et)
            .setPositiveButton("產生") { _, _ ->
                toast("AI 產生中…")
                App.bg {
                    val r = Ai.makePersona(et.text.toString())
                    App.ui {
                        val txt = r.getOrElse { "失敗：${it.message}" }
                        android.app.AlertDialog.Builder(this)
                            .setTitle("產生結果（可直接套用）")
                            .setMessage(txt)
                            .setPositiveButton("套用") { _, _ ->
                                if (r.isSuccess && txt.isNotBlank()) { Prefs.persona = txt; toast("已套用"); build() }
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
    /** 決策模型分流（Gemini Decision 2）設定區。 */
    private fun LinearLayout.decisionUi() {
        val D = tw.local.lineai.core.Decision
        switch("🧭 決策模型分流（Gemini Decision 2：先分類，急件馬上提醒、閒聊廣告不送 AI）", D.enabled) { D.enabled = it; build() }
        if (!D.enabled) return
        val why = D.unavailableWhy()
        text(if (why == null) "狀態：運作中 ✓（分類失敗或逾時 2 秒會自動改用原本的關鍵字流程）" else "狀態：暫停 — $why", color = if (why == null) sub else bad)
        // 免費層／付費層說明：讓使用者自己決定，不默默用免費層處理客人訊息
        text("⚠️ 注意：Gemini API 免費層送出的內容，依 Google 條款「可能被用來改善 Google 產品」；付費層（有綁帳單）不會。分流會把客人訊息送到 Google 分類。" +
            when (D.tierAck) { "paid" -> "\n目前選擇：我的 Key 是付費層"; "free" -> "\n目前選擇：了解風險，用免費層"; else -> "\n請先選一個才會啟用：" }, color = if (D.tierAck.isEmpty()) bad else sub)
        rowButtons(listOf("我的 Key 是付費層" to "paid", "用免費層（了解風險）" to "free"), D.tierAck) { D.tierAck = it; build() }
        field("急件門檻 %（機率達到就推播提醒、優先處理）", D.urgentTh.toString(), number = true) { D.urgentTh = it.toIntOrNull() ?: 80 }
        field("略過門檻 %（閒聊／廣告機率達到就不送 AI）", D.skipTh.toString(), number = true) { D.skipTh = it.toIntOrNull() ?: 85 }
        field("分類清單（每行：名稱｜急件／回覆／略過｜說明）", D.catsText, lines = 6) { D.catsText = it }
        button("還原預設七類") { D.catsText = D.toText(D.DEFAULT_CATS); toast("已還原"); build() }
        text("本月分流呼叫：約 ${D.monthCount()} 次（失敗 ${D.failCount()} 次）・平均 ${D.avgMs()} 毫秒。分類結果會記在 ⑤ 訊息備份裡，方便檢查誤判。", color = sub)
        button("🧪 跑 35 則驗收測試（會呼叫 35 次，不會回覆任何人）") {
            if (tw.local.lineai.core.Prefs.apiKey.isBlank()) { toast("先填 Gemini API Key"); return@button }
            val dlg = android.app.ProgressDialog(this@MainActivity).apply { setMessage("測試中…"); setCancelable(false); show() }
            Thread {
                val rep = runCatching { D.runTests { n -> runOnUiThread { dlg.setMessage("測試中… $n / 35") } } }.getOrElse { "測試失敗：${it.message}" }
                runOnUiThread { dlg.dismiss(); showText("決策分流驗收結果", rep); build() }
            }.start()
        }
    }

}
