package tw.local.lineai.core

import android.content.Context

/**
 * 智慧過濾：在手機上先把訊息分成三類，不用回的就不送雲端 AI，省額度。
 *  ・要回：照常交給 AI 回覆
 *  ・交給你：抱怨、議價、退款、取消這類要本人處理的，不自動回，改通知你
 *  ・不回：客套話、純表情、廣告
 * 第一層：規則（不需要模型）。第二層：有下載本機模型時，用本機 Gemma 分類（不吃額度）。
 * 拿不準一律「要回」，寧可多回也不要漏掉客人。
 */
object Triage {
    data class Verdict(val skip: Boolean, val label: String = "", val by: String = "", val handoff: Boolean = false)

    /** 「交給你」關鍵字：命中就回那個關鍵字，沒命中回 null。不受智慧過濾開關影響。 */
    fun handoffKeyword(text: String): String? {
        if (!Prefs.handoffEnabled) return null
        val kws = Prefs.handoffKeywords.split('，', ',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        return kws.firstOrNull { text.contains(it, true) }
    }

    private val PASS = Verdict(false)

    /** 一聽就是結尾、客套，不需要再回的話（整句完全相同才算）。 */
    private val TRIVIAL = setOf(
        "好", "好的", "好喔", "好唷", "好哦", "好滴", "ok", "okay", "k", "嗯", "嗯嗯", "恩", "恩恩",
        "喔", "哦", "喔喔", "收到", "了解", "瞭解", "知道了", "謝謝", "謝謝你", "謝謝您", "感謝", "感恩",
        "3q", "thx", "thanks", "讚", "哈", "哈哈", "哈哈哈", "呵呵", "掰", "掰掰", "bye", "晚安", "辛苦了"
    )

    private const val SYS =
        "你是 LINE 訊息分類器。判斷這則訊息需不需要回覆，並分類。" +
        "只輸出一行，格式：「回|類別」、「交我|類別」或「不回|類別」，不要輸出其他文字。" +
        "類別只能是：詢價、預約、報修、詢問、閒聊、客套、廣告、抱怨、議價、付款、其他。" +
        "客套結尾（好、謝謝、收到、晚安）、廣告、詐騙、群發宣傳 → 不回。" +
        "抱怨客訴、議價殺價、要求退款或賠償、取消預約、談付款匯款 → 交我（要本人親自處理）。" +
        "有提問、需求、預約、報修 → 回。拿不定就輸出「回|其他」。"

    /** urgent＝有命中急件關鍵字，這種一律不過濾。 */
    fun judge(ctx: Context, text: String, urgent: Boolean): Verdict {
        if (!Prefs.triageEnabled || urgent) return PASS
        val t = text.trim()
        if (t.isEmpty()) return PASS

        // 規則：客套話
        val norm = t.lowercase().trimEnd('!', '！', '~', '～', '.', '。', ' ', '…', '♥', '❤')
        if (norm in TRIVIAL) return Verdict(true, "客套／結尾", "規則")

        // 規則：整句只有表情符號或標點（問號除外，可能是在催）
        if ('?' !in t && '？' !in t &&
            t.codePoints().noneMatch { Character.isLetterOrDigit(it) })
            return Verdict(true, "純表情／符號", "規則")

        // 本機模型分類
        if (Prefs.triageLocal && LocalLlm.isReady(ctx)) {
            val out = runCatching { LocalLlm.generate(ctx, SYS, "訊息：$t", 16) }
                .getOrElse { LineListener.log("本機分類失敗：${it.message}"); return PASS }
            val line = out.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            val label = line.substringAfter('|', "").trim().take(6)
            if (line.startsWith("交我") && Prefs.handoffEnabled)
                return Verdict(true, label.ifEmpty { "要本人處理" }, "本機模型", handoff = true)
            return if (line.startsWith("不回")) Verdict(true, label.ifEmpty { "不需回覆" }, "本機模型")
            else Verdict(false, label, "本機模型")
        }
        return PASS
    }
}
