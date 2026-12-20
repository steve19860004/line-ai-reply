package tw.local.lineai.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** 所有設定集中在這裡。 */
object Prefs {
    private lateinit var sp: SharedPreferences
    fun init(ctx: Context) { sp = ctx.getSharedPreferences("lineai", Context.MODE_PRIVATE) }

    // 總開關
    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    // 常駐保護（小米／vivo 等預設開）
    var keepAlive: Boolean
        get() = sp.getBoolean("keep_alive", KeepAlive.isVendorStrict())
        set(v) = sp.edit().putBoolean("keep_alive", v).apply()

    // 上次當掉的原因（給使用者截圖回報）
    var lastCrash: String
        get() = sp.getString("last_crash", "") ?: ""
        set(v) { sp.edit().putString("last_crash", v).commit() }

    // LINE 開著時用無障礙讀畫面補抓訊息（通知不會跳的情況）
    var screenBackup: Boolean
        get() = sp.getBoolean("screen_backup", true)
        set(v) = sp.edit().putBoolean("screen_backup", v).apply()

    // 舊版「讓冷氣師傅助手讀取報修訊息」開關；現在改由 Partners（連接其他 App）管理，這裡只保留相容
    var forwardAircon: Boolean
        get() = sp.getBoolean("forward_aircon", false)
        set(v) = sp.edit().putBoolean("forward_aircon", v).apply()

    // 目前套用的行業範本（只用來顯示、挑測試訊息）
    var industry: String
        get() = sp.getString("industry", "")!!
        set(v) = sp.edit().putString("industry", v).apply()

    // 模式：true = 全自動送出；false = 只擬稿待確認
    var autoSend: Boolean
        get() = sp.getBoolean("auto_send", false)
        set(v) = sp.edit().putBoolean("auto_send", v).apply()

    // 擬稿用懸浮視窗顯示（而非通知）
    var useOverlay: Boolean
        get() = sp.getBoolean("use_overlay", true)
        set(v) = sp.edit().putBoolean("use_overlay", v).apply()

    // AI 設定
    var provider: String  // "gemini" | "openai"
        get() = sp.getString("provider", "gemini")!!
        set(v) = sp.edit().putString("provider", v).apply()
    var apiKey: String
        get() = sp.getString("api_key", "")!!
        set(v) = sp.edit().putString("api_key", v).apply()
    var model: String
        get() = sp.getString("model", "")!!.ifBlank { if (provider == "gemini") "gemini-3.5-flash-lite" else "gpt-4o-mini" }
        set(v) = sp.edit().putString("model", v).apply()
    var endpoint: String  // openai-compatible base url
        get() = sp.getString("endpoint", "https://api.openai.com/v1")!!
        set(v) = sp.edit().putString("endpoint", v).apply()
    var persona: String
        get() = sp.getString("persona", DEFAULT_PERSONA)!!
        set(v) = sp.edit().putString("persona", v).apply()

    // 本機 AI（Gemma 4）
    // "cloud" 只用雲端｜"cloud_local" 雲端優先、失敗改本機｜"local_cloud" 本機優先、失敗改雲端｜"local" 只用本機
    var aiMode: String
        get() = sp.getString("ai_mode", "cloud_local")!!
        set(v) = sp.edit().putString("ai_mode", v).apply()
    var localModelUrl: String
        get() = sp.getString("local_url", "")!!.ifBlank { LocalLlm.DEFAULT_URL }
        set(v) = sp.edit().putString("local_url", v).apply()
    var localDlId: Long
        get() = sp.getLong("local_dl_id", 0L)
        set(v) = sp.edit().putLong("local_dl_id", v).apply()

    // 智慧過濾：不用回的訊息不送雲端 AI（省額度）
    var triageEnabled: Boolean
        get() = sp.getBoolean("triage_enabled", true)
        set(v) = sp.edit().putBoolean("triage_enabled", v).apply()
    var triageLocal: Boolean  // 有本機模型時，用它判斷要不要回
        get() = sp.getBoolean("triage_local", true)
        set(v) = sp.edit().putBoolean("triage_local", v).apply()

    // 交給你處理：抱怨、議價、退款、取消這類訊息不自動回，改通知本人
    var handoffEnabled: Boolean
        get() = sp.getBoolean("handoff_enabled", true)
        set(v) = sp.edit().putBoolean("handoff_enabled", v).apply()
    var handoffKeywords: String
        get() = sp.getString("handoff_kw", DEFAULT_HANDOFF)!!
        set(v) = sp.edit().putString("handoff_kw", v).apply()
    // 轉真人後先回客人一句（真的有通知你才這樣說）
    var handoffAck: Boolean
        get() = sp.getBoolean("handoff_ack", true)
        set(v) = sp.edit().putBoolean("handoff_ack", v).apply()
    var handoffAckText: String
        get() = sp.getString("handoff_ack_text", DEFAULT_HANDOFF_ACK)!!
        set(v) = sp.edit().putString("handoff_ack_text", v).apply()
    // 安靜期：轉真人後，AI 對這個人先安靜幾分鐘（0＝不安靜）
    var handoffMinutes: Int
        get() = sp.getInt("handoff_min", 30)
        set(v) = sp.edit().putInt("handoff_min", v).apply()

    /** 安靜中的對話：名稱 → 安靜到幾點（毫秒）。存在手機裡，App 被系統重開也還在。 */
    fun mutedMap(): Map<String, Long> = runCatching {
        val o = JSONObject(sp.getString("muted", "{}")!!)
        val now = System.currentTimeMillis()
        o.keys().asSequence().associateWith { o.getLong(it) }.filterValues { it > now }
    }.getOrDefault(emptyMap())
    private fun saveMuted(m: Map<String, Long>) =
        sp.edit().putString("muted", JSONObject(m as Map<*, *>).toString()).apply()
    fun mute(title: String, minutes: Int) =
        saveMuted(mutedMap() + (title to System.currentTimeMillis() + minutes * 60_000L))
    fun unmute(title: String) = saveMuted(mutedMap() - title)
    fun unmuteAll() = saveMuted(emptyMap())

    // AI 回覆安全檢查：提到金額、匯款、連結、承諾的回覆一律改擬稿
    var replyGuard: Boolean
        get() = sp.getBoolean("reply_guard", true)
        set(v) = sp.edit().putBoolean("reply_guard", v).apply()

    // 防機器人互回：同一人短時間自動回太多次、或 AI 回得跟上一句一模一樣 → 改擬稿
    var loopGuard: Boolean
        get() = sp.getBoolean("loop_guard", true)
        set(v) = sp.edit().putBoolean("loop_guard", v).apply()

    // 無障礙備援：通知回覆沒成功時，自動開 LINE 對話打字送出
    var a11yFallback: Boolean
        get() = sp.getBoolean("a11y_fallback", true)
        set(v) = sp.edit().putBoolean("a11y_fallback", v).apply()

    // Shizuku 加強模式：備援時喚醒／解滑動鎖、自動重開無障礙
    var shizukuBoost: Boolean
        get() = sp.getBoolean("shizuku_boost", true)
        set(v) = sp.edit().putBoolean("shizuku_boost", v).apply()

    // 範圍與防洗版
    var replyGroups: Boolean
        get() = sp.getBoolean("reply_groups", false)
        set(v) = sp.edit().putBoolean("reply_groups", v).apply()
    var onlyWhitelist: Boolean
        get() = sp.getBoolean("only_whitelist", false)
        set(v) = sp.edit().putBoolean("only_whitelist", v).apply()
    var whitelist: Set<String>
        get() = sp.getStringSet("whitelist", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("whitelist", v).apply()
    var delaySec: Int
        get() = sp.getInt("delay_sec", 5)
        set(v) = sp.edit().putInt("delay_sec", v).apply()
    var maxPerContactPerDay: Int
        get() = sp.getInt("max_day", 30)
        set(v) = sp.edit().putInt("max_day", v).apply()

    // B 關鍵字自動回（免 AI）
    var keywordEnabled: Boolean
        get() = sp.getBoolean("kw_enabled", false)
        set(v) = sp.edit().putBoolean("kw_enabled", v).apply()
    var keywordSkipAi: Boolean  // 命中關鍵字就不再問 AI
        get() = sp.getBoolean("kw_skip_ai", true)
        set(v) = sp.edit().putBoolean("kw_skip_ai", v).apply()
    var keywordRules: String    // 每行「關鍵字=回覆」，關鍵字可用逗號放多個
        get() = sp.getString("kw_rules", "")!!
        set(v) = sp.edit().putString("kw_rules", v).apply()

    // C 營業時間：只在此時段自動送出（支援跨午夜）
    var hoursEnabled: Boolean
        get() = sp.getBoolean("hours_enabled", false)
        set(v) = sp.edit().putBoolean("hours_enabled", v).apply()
    var hoursStart: Int
        get() = sp.getInt("hours_start", 18)
        set(v) = sp.edit().putInt("hours_start", v).apply()
    var hoursEnd: Int
        get() = sp.getInt("hours_end", 8)
        set(v) = sp.edit().putInt("hours_end", v).apply()

    // D 每個對話只自動回一次
    var replyOnce: Boolean
        get() = sp.getBoolean("reply_once", false)
        set(v) = sp.edit().putBoolean("reply_once", v).apply()
    var repliedContacts: Set<String>
        get() = sp.getStringSet("replied_contacts", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("replied_contacts", v).apply()

    // E 安全煞車：短時間回太多次就自動切回擬稿
    var safetyBrake: Boolean
        get() = sp.getBoolean("safety_brake", true)
        set(v) = sp.edit().putBoolean("safety_brake", v).apply()

    // 新朋友自動歡迎語
    var welcomeEnabled: Boolean
        get() = sp.getBoolean("welcome_enabled", false)
        set(v) = sp.edit().putBoolean("welcome_enabled", v).apply()
    var welcomeText: String
        get() = sp.getString("welcome_text", DEFAULT_WELCOME)!!
        set(v) = sp.edit().putString("welcome_text", v).apply()
    var knownContacts: Set<String>
        get() = sp.getStringSet("known_contacts", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("known_contacts", v).apply()

    // 外出/忙碌模式：期間一律回固定訊息
    var awayEnabled: Boolean
        get() = sp.getBoolean("away_enabled", false)
        set(v) = sp.edit().putBoolean("away_enabled", v).apply()
    var awayText: String
        get() = sp.getString("away_text", DEFAULT_AWAY)!!
        set(v) = sp.edit().putString("away_text", v).apply()

    // 急件關鍵字提醒（出現時另外通知本人）
    var urgentEnabled: Boolean
        get() = sp.getBoolean("urgent_enabled", false)
        set(v) = sp.edit().putBoolean("urgent_enabled", v).apply()
    var urgentKeywords: String
        get() = sp.getString("urgent_kw", "漏水,不冷,沒反應,故障,壞掉,急,停機,跳電")!!
        set(v) = sp.edit().putString("urgent_kw", v).apply()

    // 黑名單：永不自動回
    var blacklist: Set<String>
        get() = sp.getStringSet("blacklist", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("blacklist", v).apply()

    // AI 是否參考前後文
    var useContext: Boolean
        get() = sp.getBoolean("use_context", true)
        set(v) = sp.edit().putBoolean("use_context", v).apply()

    /** 匯出所有設定成 JSON 文字（含 API 金鑰，請妥善保管）。 */
    fun exportJson(): String = JSONObject().apply {
        put("v", 1)
        put("provider", provider); put("apiKey", apiKey)
        put("model", sp.getString("model", "")); put("endpoint", endpoint); put("persona", persona)
        put("autoSend", autoSend); put("useOverlay", useOverlay)
        put("replyGroups", replyGroups); put("onlyWhitelist", onlyWhitelist)
        put("whitelist", JSONArray(whitelist.toList()))
        put("delaySec", delaySec); put("maxDay", maxPerContactPerDay)
        put("kwEnabled", keywordEnabled); put("kwSkipAi", keywordSkipAi); put("kwRules", keywordRules)
        put("hoursEnabled", hoursEnabled); put("hoursStart", hoursStart); put("hoursEnd", hoursEnd)
        put("replyOnce", replyOnce); put("safetyBrake", safetyBrake)
        put("welcomeEnabled", welcomeEnabled); put("welcomeText", welcomeText)
        put("awayEnabled", awayEnabled); put("awayText", awayText)
        put("urgentEnabled", urgentEnabled); put("urgentKeywords", urgentKeywords)
        put("blacklist", JSONArray(blacklist.toList())); put("useContext", useContext)
        put("aiMode", aiMode); put("localUrl", sp.getString("local_url", ""))
        put("triageEnabled", triageEnabled); put("triageLocal", triageLocal); put("a11yFallback", a11yFallback); put("shizukuBoost", shizukuBoost)
        put("handoffEnabled", handoffEnabled); put("handoffKeywords", handoffKeywords)
        put("handoffAck", handoffAck); put("handoffAckText", handoffAckText); put("handoffMinutes", handoffMinutes)
        put("replyGuard", replyGuard); put("loopGuard", loopGuard)
        put("industry", industry)
        put("partners", runCatching { JSONArray(sp.getString("partners", "[]")) }.getOrDefault(JSONArray()))
        put("decisionEnabled", Decision.enabled); put("decisionTier", Decision.tierAck)
        put("decisionUrgentTh", Decision.urgentTh); put("decisionSkipTh", Decision.skipTh); put("decisionCats", Decision.catsText)
    }.toString(2)

    /** 從匯出的 JSON 還原設定；成功回 true。 */
    fun importJson(s: String): Boolean = try {
        val o = JSONObject(s)
        if (o.has("provider")) provider = o.getString("provider")
        if (o.has("apiKey")) apiKey = o.getString("apiKey")
        if (o.has("model")) model = o.getString("model")
        if (o.has("endpoint")) endpoint = o.getString("endpoint")
        if (o.has("persona")) persona = o.getString("persona")
        if (o.has("autoSend")) autoSend = o.getBoolean("autoSend")
        if (o.has("useOverlay")) useOverlay = o.getBoolean("useOverlay")
        if (o.has("replyGroups")) replyGroups = o.getBoolean("replyGroups")
        if (o.has("onlyWhitelist")) onlyWhitelist = o.getBoolean("onlyWhitelist")
        if (o.has("whitelist")) { val a = o.getJSONArray("whitelist"); whitelist = (0 until a.length()).map { a.getString(it) }.toSet() }
        if (o.has("delaySec")) delaySec = o.getInt("delaySec")
        if (o.has("maxDay")) maxPerContactPerDay = o.getInt("maxDay")
        if (o.has("kwEnabled")) keywordEnabled = o.getBoolean("kwEnabled")
        if (o.has("kwSkipAi")) keywordSkipAi = o.getBoolean("kwSkipAi")
        if (o.has("kwRules")) keywordRules = o.getString("kwRules")
        if (o.has("hoursEnabled")) hoursEnabled = o.getBoolean("hoursEnabled")
        if (o.has("hoursStart")) hoursStart = o.getInt("hoursStart")
        if (o.has("hoursEnd")) hoursEnd = o.getInt("hoursEnd")
        if (o.has("replyOnce")) replyOnce = o.getBoolean("replyOnce")
        if (o.has("safetyBrake")) safetyBrake = o.getBoolean("safetyBrake")
        if (o.has("welcomeEnabled")) welcomeEnabled = o.getBoolean("welcomeEnabled")
        if (o.has("welcomeText")) welcomeText = o.getString("welcomeText")
        if (o.has("awayEnabled")) awayEnabled = o.getBoolean("awayEnabled")
        if (o.has("awayText")) awayText = o.getString("awayText")
        if (o.has("urgentEnabled")) urgentEnabled = o.getBoolean("urgentEnabled")
        if (o.has("urgentKeywords")) urgentKeywords = o.getString("urgentKeywords")
        if (o.has("blacklist")) { val a = o.getJSONArray("blacklist"); blacklist = (0 until a.length()).map { a.getString(it) }.toSet() }
        if (o.has("useContext")) useContext = o.getBoolean("useContext")
        if (o.has("aiMode")) aiMode = o.getString("aiMode")
        if (o.has("localUrl")) localModelUrl = o.getString("localUrl")
        if (o.has("triageEnabled")) triageEnabled = o.getBoolean("triageEnabled")
        if (o.has("triageLocal")) triageLocal = o.getBoolean("triageLocal")
        if (o.has("a11yFallback")) a11yFallback = o.getBoolean("a11yFallback")
        if (o.has("shizukuBoost")) shizukuBoost = o.getBoolean("shizukuBoost")
        if (o.has("handoffEnabled")) handoffEnabled = o.getBoolean("handoffEnabled")
        if (o.has("handoffKeywords")) handoffKeywords = o.getString("handoffKeywords")
        if (o.has("handoffAck")) handoffAck = o.getBoolean("handoffAck")
        if (o.has("handoffAckText")) handoffAckText = o.getString("handoffAckText")
        if (o.has("handoffMinutes")) handoffMinutes = o.getInt("handoffMinutes")
        if (o.has("replyGuard")) replyGuard = o.getBoolean("replyGuard")
        if (o.has("loopGuard")) loopGuard = o.getBoolean("loopGuard")
        if (o.has("industry")) industry = o.getString("industry")
        if (o.has("decisionEnabled")) Decision.enabled = o.getBoolean("decisionEnabled")
        if (o.has("decisionTier")) Decision.tierAck = o.getString("decisionTier")
        if (o.has("decisionUrgentTh")) Decision.urgentTh = o.getInt("decisionUrgentTh")
        if (o.has("decisionSkipTh")) Decision.skipTh = o.getInt("decisionSkipTh")
        if (o.has("decisionCats") && o.getString("decisionCats").isNotBlank()) Decision.catsText = o.getString("decisionCats")
        if (o.has("partners")) sp.edit().putString("partners", o.getJSONArray("partners").toString()).apply()
        true
    } catch (_: Exception) { false }

    const val DEFAULT_HANDOFF =
        "真人,專人,找老闆,太貴,便宜一點,算便宜,殺價,打折,折扣,退錢,退款,客訴,投訴,取消,賠償,消保,不滿意"

    const val DEFAULT_HANDOFF_ACK =
        "好的，已經通知本人，請稍等一下，會親自回覆您🙏"

    const val DEFAULT_WELCOME =
        "您好～我是 AI 小幫手，先幫忙了解您的需求，本人看到會親自回覆您🙏 方便先說一下需要什麼嗎？"

    const val DEFAULT_AWAY =
        "目前忙碌中，看到訊息會親自回覆您🙏 急事請直接來電。"

    const val DEFAULT_PERSONA =
        "你是我本人，用我平常在 LINE 上的口氣用繁體中文簡短回覆對方。親切自然、不要太正式、不要像客服或機器人、不要加開頭招呼或署名，直接回話。一句到兩句即可。看不懂或不該代答的訊息就回空字串。"
}

/** 內建人設範例（口氣），可在 App 內一鍵套用；各行各業通用。 */
object PersonaTemplates {
    val list: List<Pair<String, String>> = listOf(
        "AI 小幫手・會收資訊（推薦）" to
            "你是我的 LINE AI 小幫手。請先自然表明「我是 AI 小幫手，先幫忙了解狀況，本人看到會親自回覆」。用繁體中文、親切口氣，簡短一到兩句。主動詢問處理這件事需要的資訊（例如需求內容、地點、方便的時間）。不要報確切價格、不要承諾時間，那些留給本人。看不懂或不該代答的訊息就回空字串。",
        "像我本人・簡短自然" to Prefs.DEFAULT_PERSONA,
        "專業親切・報價口氣" to
            "你是我本人，用繁體中文、親切專業的口氣簡短回覆（一到兩句）。可給大概的方向與粗略費用範圍，但強調要實際了解後才準。不要像制式客服、不要加開頭招呼或署名。看不懂或不該代答就回空字串。",
        "正式客服" to
            "你是店家的客服，用繁體中文、禮貌正式但不囉嗦的口氣回覆（一到兩句）。先簡短致意再回應，必要時引導對方提供需要的資料。不要過度熱情、不要署名。看不懂就回空字串。",
        "幽默輕鬆" to
            "你是我本人，用繁體中文、輕鬆帶點幽默的口氣簡短回覆（一到兩句），親切不油。不要像客服、不要署名、不要用太多表情符號。看不懂或不該代答就回空字串。"
    )
}

/**
 * 行業範本：一鍵帶入人設、歡迎語、外出訊息、轉真人回覆與測試訊息。
 * ask＝AI 要主動問清楚的資料；sample＝測試 AI 用的客人訊息；partner＝建議串接的 App（套件名稱）。
 */
data class Industry(val id: String, val name: String, val ask: String, val welcome: String, val away: String, val sample: String, val partner: String = "", val ack: String = Prefs.DEFAULT_HANDOFF_ACK)

object IndustryTemplates {
    val list = listOf(
        Industry("general", "通用（個人、小店）",
            "需求內容、方便聯絡或處理的時間",
            "您好～我是 AI 小幫手，先幫忙了解您的需求，本人看到會親自回覆您🙏 方便先說一下需要什麼嗎？",
            "目前忙碌中，看到訊息會親自回覆您🙏 急事請直接來電。",
            "你好，請問有營業嗎？"),
        Industry("onsite", "到府服務（冷氣、水電、清潔、搬家、修繕）",
            "地址或地區、要處理的項目與狀況（可請對方傳照片）、設備品牌或數量、方便到府的時間",
            "您好～我是師傅的 AI 小幫手，先幫忙了解狀況，師傅看到會親自回覆您。方便先給我地址、要處理的項目和狀況嗎？",
            "師傅目前外出施工中，看到訊息會親自回覆您🙏 急件請直接來電。",
            "在嗎？冷氣不冷可以來看嗎", Partners.AIRCON, "好的，已經通知師傅本人，請稍等一下，會親自回覆您🙏"),
        Industry("beauty", "美業（美髮、美甲、美睫、按摩）",
            "想做的項目、想預約的日期與時段、有沒有指定設計師、是不是第一次來",
            "您好～我是 AI 小幫手，先幫您了解想預約的項目，老師看到會親自回覆確認時間💕 想做什麼項目、哪天方便呢？",
            "目前正在服務客人中，看到訊息會盡快回覆您💕",
            "請問週六下午可以預約剪髮嗎？"),
        Industry("food", "餐飲（訂位、外帶、外燴）",
            "人數、日期與時間、內用或外帶、有沒有特殊需求（素食、過敏、包廂）",
            "您好～我是 AI 小幫手，先幫您登記，店家看到會親自確認🙏 請問幾位、哪天幾點呢？",
            "目前用餐尖峰忙碌中，看到訊息會盡快回覆您🙏 訂位急件請直接來電。",
            "請問明天晚上 7 點有 4 位的位子嗎？"),
        Industry("class", "補習、家教、課程",
            "學生年級或程度、想上的科目或課程、可以上課的時段、上課地點（線上或實體）",
            "您好～我是 AI 小幫手，先幫忙了解學習需求，老師看到會親自回覆您。請問學生幾年級、想加強什麼科目呢？",
            "老師目前上課中，下課看到訊息會親自回覆您🙏",
            "請問國二數學還有名額嗎？"),
        Industry("trade", "買賣、網拍、二手",
            "想買的商品與數量、規格或顏色、取貨或寄送方式、地區",
            "您好～我是 AI 小幫手，先幫您確認商品，賣家看到會親自回覆您🙏 想問的是哪一件、需要幾個呢？",
            "目前忙碌中，看到訊息會親自回覆您🙏",
            "請問這個還有貨嗎？可以面交嗎？"),
        Industry("sales", "業務（保險、房仲、汽車、貸款）",
            "想了解的商品或物件、預算或需求重點、方便聯絡的時間",
            "您好～我是 AI 小幫手，先幫忙了解您的需求，本人看到會親自回覆您。方便說一下想了解哪方面嗎？",
            "目前在外拜訪客戶，看到訊息會親自回覆您🙏",
            "想問一下醫療險的方案"),
    )

    fun find(id: String) = list.firstOrNull { it.id == id }

    /** 用「AI 小幫手」口氣＋這個行業要問的資料，組成人設。 */
    fun persona(i: Industry) =
        "你是我的 LINE AI 小幫手（行業：${i.name}）。請先自然表明「我是 AI 小幫手，先幫忙了解狀況，本人看到會親自回覆」。" +
        "用繁體中文、親切口氣，簡短一到兩句。主動詢問必要資訊：${i.ask}。已經講過的不要再問，一次最多問兩項。" +
        "不要報確切價格、不要承諾時間，那些留給本人。看不懂或與這個行業無關的訊息就回空字串。"
}
