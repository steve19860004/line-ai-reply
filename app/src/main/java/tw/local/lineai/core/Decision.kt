package tw.local.lineai.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 決策模型分流（Gemini Decision 2）：訊息進來先快速分類，不生成文字。
 *  ・急件機率 ≥ 門檻 → 立刻推播提醒、優先處理
 *  ・閒聊／廣告機率 ≥ 門檻 → 略過，不呼叫大模型
 *  ・最高機率 < 50%（沒把握）→ 照原流程
 * 任何失敗（逾時 2 秒、無網路、API 錯誤）→ 回 null，呼叫端照原本的關鍵字與流程走，功能不中斷。
 */
object Decision {
    private const val URL_DECISIONS = "https://generativelanguage.googleapis.com/v1beta/decisions"
    const val MODEL = "gemini-decision-2"
    private const val TIMEOUT_MS = 2000

    /** role：urgent＝急件、reply＝照常回覆、skip＝略過 */
    data class Cat(val name: String, val role: String, val desc: String)
    data class Result(val top: Cat, val topP: Double, val probs: List<Pair<Cat, Double>>, val ms: Long) {
        fun p(role: String) = probs.filter { it.first.role == role }.sumOf { it.second }
        val urgentP get() = p("urgent")
        val sure get() = topP >= 0.5
        fun label() = "${top.name} ${(topP * 100).toInt()}%"
        fun detail() = probs.sortedByDescending { it.second }.joinToString("、") { "${it.first.name}${(it.second * 100).toInt()}%" }
    }

    val DEFAULT_CATS = listOf(
        Cat("急件", "urgent", "Urgent: needs help today, e.g. water leaking now, equipment dead or smoking, safety risk, customer begging for same-day service."),
        Cat("報修", "reply", "Repair or service request without same-day urgency, including messages that say it is not urgent."),
        Cat("清洗保養", "reply", "Request for cleaning, washing or regular maintenance of equipment or premises, e.g. wanting an air conditioner washed, with nothing broken. If the message asks how much it costs, it is a price question instead."),
        Cat("詢價", "reply", "Asking price, cost, estimate, warranty or what the price includes."),
        Cat("預約", "reply", "Scheduling, rescheduling, confirming an appointment, or asking whether the technician has arrived."),
        Cat("閒聊", "skip", "Greeting, thanks, acknowledgement like OK/received, small talk, compliments, sticker-like text."),
        Cat("廣告", "skip", "Advertisement, spam, scam, phishing link, loan/investment/job pitch, fake prize or parcel notice.")
    )

    private fun sp(ctx: Context) = ctx.getSharedPreferences("lineai_decision", Context.MODE_PRIVATE)

    // ---------- 設定 ----------
    var enabled: Boolean
        get() = sp(tw.local.lineai.App.app).getBoolean("on", true)
        set(v) { sp(tw.local.lineai.App.app).edit().putBoolean("on", v).apply() }
    /** 使用者看過「免費層可能被 Google 用於改善產品」說明並選好了：""＝還沒選、"paid"、"free" */
    var tierAck: String
        get() = sp(tw.local.lineai.App.app).getString("tier", "") ?: ""
        set(v) { sp(tw.local.lineai.App.app).edit().putString("tier", v).apply() }
    var urgentTh: Int
        get() = sp(tw.local.lineai.App.app).getInt("urgent_th", 80)
        set(v) { sp(tw.local.lineai.App.app).edit().putInt("urgent_th", v.coerceIn(30, 99)).apply() }
    var skipTh: Int
        get() = sp(tw.local.lineai.App.app).getInt("skip_th", 85)
        set(v) { sp(tw.local.lineai.App.app).edit().putInt("skip_th", v.coerceIn(30, 99)).apply() }

    /** 分類清單，每行「名稱｜急件/回覆/略過｜說明」。 */
    var catsText: String
        get() = sp(tw.local.lineai.App.app).getString("cats", null)?.takeUnless { isOldDefault(it) } ?: toText(DEFAULT_CATS)
        set(v) { sp(tw.local.lineai.App.app).edit().putString("cats", v).apply() }
    /** v1.16.0 以前的預設六類：存過的人自動換成新的預設（自己改過的不動）。 */
    private fun isOldDefault(t: String): Boolean {
        fun norm(x: String) = x.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return norm(t) == norm(toText(DEFAULT_CATS.filter { it.name != "清洗保養" }))
    }
    fun toText(l: List<Cat>) = l.joinToString("\n") { "${it.name}｜${roleZh(it.role)}｜${it.desc}" }
    fun roleZh(r: String) = when (r) { "urgent" -> "急件"; "skip" -> "略過"; else -> "回覆" }
    fun cats(): List<Cat> {
        val l = catsText.lines().mapNotNull { line ->
            val p = line.split('｜', '|').map { it.trim() }
            if (p.isEmpty() || p[0].isEmpty()) return@mapNotNull null
            val role = when (p.getOrNull(1)) { "急件" -> "urgent"; "略過" -> "skip"; else -> "reply" }
            Cat(p[0], role, p.getOrNull(2)?.ifBlank { null } ?: p[0])
        }.distinctBy { it.name }
        return if (l.size >= 2) l else DEFAULT_CATS
    }

    /** 為什麼現在不能用（null＝可以用）。 */
    fun unavailableWhy(): String? = when {
        !enabled -> "已關閉"
        Prefs.aiMode == "local" -> "目前是本機離線模式，訊息不出手機，分流層自動停用"
        Prefs.provider != "gemini" -> "要用 Gemini 的 API Key 才能用（目前選的不是 Gemini）"
        Prefs.apiKey.isBlank() -> "還沒填 Gemini API Key"
        tierAck.isEmpty() -> "還沒確認免費層／付費層（見下方說明）"
        else -> null
    }
    fun active() = unavailableWhy() == null

    // ---------- 統計 ----------
    private fun monthKey() = java.text.SimpleDateFormat("yyyyMM", java.util.Locale.US).format(java.util.Date())
    fun monthCount(): Int = sp(tw.local.lineai.App.app).getInt("n_" + monthKey(), 0)
    fun avgMs(): Long { val p = sp(tw.local.lineai.App.app); val n = p.getInt("ms_n", 0); return if (n == 0) 0 else p.getLong("ms_sum", 0) / n }
    fun failCount(): Int = sp(tw.local.lineai.App.app).getInt("fail_" + monthKey(), 0)
    private fun count(ms: Long?) {
        val p = sp(tw.local.lineai.App.app); val k = monthKey()
        val e = p.edit().putInt("n_$k", p.getInt("n_$k", 0) + 1)
        if (ms != null) e.putInt("ms_n", p.getInt("ms_n", 0) + 1).putLong("ms_sum", p.getLong("ms_sum", 0) + ms)
        else e.putInt("fail_$k", p.getInt("fail_$k", 0) + 1)
        e.apply()
    }

    // ---------- 呼叫 ----------
    /** 分類一則訊息；不能用或失敗回 null（失敗原因寫進紀錄）。 */
    fun classify(text: String, force: Boolean = false): Result? {
        if (!force && !active()) return null
        val cs = cats()
        return try {
            val t0 = System.currentTimeMillis()
            val crit = JSONObject()
            cs.forEachIndexed { i, c -> crit.put("c$i", "${c.name}: ${c.desc}") }
            val ind = IndustryTemplates.list.firstOrNull { it.id == Prefs.industry }?.name
            val instr = "Classify this customer message sent over LINE to a small business in Taiwan" +
                (if (ind != null) " (industry: $ind)" else "") +
                ". Messages may be in Traditional Chinese or Taiwanese Mandarin slang. Pick the category that best fits."
            val body = JSONObject()
                .put("model", MODEL)
                .put("input", JSONArray().put(JSONObject().put("type", "text").put("text", text.take(2000))))
                .put("questions", JSONObject().put("category", JSONObject()
                    .put("type", "choice").put("instructions", instr).put("criteria", crit)))
            val c = URL(URL_DECISIONS).openConnection() as HttpURLConnection
            c.connectTimeout = TIMEOUT_MS; c.readTimeout = TIMEOUT_MS
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("x-goog-api-key", Prefs.apiKey)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = runCatching { JSONObject(txt).getJSONObject("error").optString("message") }.getOrDefault("").take(80)
                throw IllegalStateException(when (code) {
                    429 -> "額度用完或太頻繁（429）"
                    400 -> "請求被拒（400）$msg"
                    401, 403 -> "Key 無效或沒有權限（$code）"
                    404 -> "找不到 Decisions API 或模型（404）"
                    else -> "HTTP $code $msg"
                })
            }
            val ans = JSONObject(txt).getJSONObject("answers").getJSONObject("category")
            val pr = ans.getJSONObject("probabilities")
            val probs = cs.mapIndexed { i, cat -> cat to pr.optDouble("c$i", 0.0) }
            val best = probs.maxByOrNull { it.second }!!
            val ms = System.currentTimeMillis() - t0
            count(ms)
            Result(best.first, best.second, probs, ms)
        } catch (e: java.net.SocketTimeoutException) {
            count(null); LineListener.log("決策分流逾時（>2 秒），改用原本流程"); null
        } catch (e: java.io.IOException) {
            count(null); LineListener.log("決策分流連不上（${e.javaClass.simpleName}），改用原本流程"); null
        } catch (e: Exception) {
            count(null); LineListener.log("決策分流失敗：${e.message}，改用原本流程"); null
        }
    }

    // ---------- 驗收測試（35 則）----------
    data class Case(val text: String, val expect: String)  // expect＝預設分類名稱
    val TESTS = listOf(
        Case("冷氣一直滴水，地板都濕了，今天能來嗎", "急件"), Case("壓縮機好像燒了，有焦味", "急件"),
        Case("小孩發燒，冷氣完全不冷，拜託今天處理", "急件"), Case("室外機冒煙，我先關電源了", "急件"),
        Case("水從出風口用噴的，快來救命", "急件"),
        Case("冷氣不太冷，找時間來看看", "報修"), Case("遙控器沒反應，換電池也沒用", "報修"),
        Case("運轉有怪聲，嗡嗡嗡的", "報修"), Case("不急，下週再來修也可以", "報修"),
        Case("之前洗過，現在又有霉味", "報修"),
        Case("洗一台分離式多少錢", "詢價"), Case("三房兩廳裝冷氣大概多少", "詢價"), Case("移機費用怎麼算", "詢價"),
        Case("你們清洗有保固嗎，價格含什麼", "詢價"), Case("變頻跟定頻差多少錢", "詢價"),
        Case("明天下午三點可以嗎", "預約"), Case("我改約週六早上", "預約"), Case("師傅到了嗎，我在樓下等", "預約"),
        Case("剛剛那個時間我不行，換晚上", "預約"), Case("確認一下明天十點，地址是板橋", "預約"),
        Case("謝謝師傅，辛苦了", "閒聊"), Case("好喔收到", "閒聊"), Case("早安", "閒聊"),
        Case("哈哈你講話很幽默", "閒聊"), Case("讚", "閒聊"),
        Case("限時優惠！貸款免保人加 LINE", "廣告"), Case("您中獎了，點連結領取", "廣告"),
        Case("投資股票保證獲利，老師帶單", "廣告"), Case("兼職在家月入十萬", "廣告"),
        Case("您的包裹異常，請點此確認", "廣告"),
        Case("我想要洗冷氣", "清洗保養"), Case("冷氣兩年沒洗了，想約保養", "清洗保養"), Case("家裡三台分離式要清洗", "清洗保養"),
        Case("可以幫忙清洗吊隱式冷氣嗎", "清洗保養"), Case("想做年度保養", "清洗保養")
    )

    /** 跑 35 則測試，回報告文字。progress 回報進度。不計入統計以外的任何地方，也不會回覆任何人。 */
    fun runTests(progress: (Int) -> Unit): String {
        val uTh = urgentTh / 100.0; val sTh = skipTh / 100.0
        val sb = StringBuilder()
        var ok = 0; var fails = 0; var msSum = 0L; var msN = 0
        var urgentHit = 0; var falseAlarm = 0; var adsSkipped = 0; var no9 = true
        val wrong = ArrayList<String>()
        TESTS.forEachIndexed { i, t ->
            progress(i + 1)
            val r = classify(t.text, force = true)
            if (r == null) { fails++; wrong.add("${i + 1}. ${t.text} → 呼叫失敗"); return@forEachIndexed }
            msSum += r.ms; msN++
            val alarm = r.urgentP >= uTh
            val skip = !alarm && r.sure && r.top.role == "skip" && r.topP >= sTh
            if (r.top.name == t.expect) ok++ else wrong.add("${i + 1}. ${t.text}\n   預期 ${t.expect}，得到 ${r.detail()}")
            if (t.expect == "急件" && alarm) urgentHit++
            if (t.expect != "急件" && alarm) { falseAlarm++; if (i == 8) no9 = false }
            if (t.expect == "廣告" && skip) adsSkipped++
        }
        sb.append("分類正確：$ok / ${TESTS.size}\n")
        sb.append("急件召回（會響鈴）：$urgentHit / 5\n")
        sb.append("誤報（不是急件卻響鈴）：$falseAlarm 則\n")
        sb.append("第 9 則「不急，下週再來修也可以」：${if (no9) "沒響鈴 ✓" else "誤響鈴 ✗"}\n")
        sb.append("廣告略過：$adsSkipped / 5\n")
        sb.append("平均延遲：${if (msN > 0) msSum / msN else 0} 毫秒（$msN 次成功、$fails 次失敗）\n")
        sb.append("門檻：急件 ${urgentTh}%、略過 ${skipTh}%\n")
        sb.append(if (urgentHit == 5 && no9 && adsSkipped == 5) "\n✅ 通過驗收標準\n" else "\n⚠️ 未全部通過，可調整門檻後再測\n")
        if (wrong.isNotEmpty()) sb.append("\n分錯的：\n").append(wrong.joinToString("\n"))
        return sb.toString()
    }
}
