package tw.local.lineai.core

/** 分清楚「提議」和「已確認」：時間、價格要對方明確答應才算數（電腦版 agree.ps1 用同一套規則）。 */
object Agreement {
    private const val DAY = "(?:下下|這|本|下)?個?(?:週|周|星期|禮拜)[一二三四五六日天末]|大後天|後天|明天|今天|今晚|明早|明晚|\\d{1,2}[/月]\\d{1,2}[日號]?|\\d{1,2}[日號]"
    private const val CLOCK = "(?:(?:早上|上午|中午|下午|晚上|傍晚)\\s*一|十[一二]|[二兩三四五六七八九十]|\\d{1,2})\\s*點(?:半|\\d{1,2}分?)?|\\d{1,2}[:：]\\d{2}"
    private const val PRICE = "\\d[\\d,]*\\s*(?:元|塊|萬|千)|NT\\s*\\$?\\s*\\d[\\d,]*|\\$\\s*\\d[\\d,]*|[一二兩三四五六七八九]\\s*(?:千|百|萬)"
    private val rDay = Regex(DAY); private val rClock = Regex(CLOCK); private val rPrice = Regex(PRICE)
    private val rAny = Regex("$DAY|$CLOCK|$PRICE"); private val rTime = Regex("$DAY|$CLOCK")
    private val rPeriod = Regex("早上|上午|中午|下午|晚上|傍晚")
    private val rHint = Regex("約|可以|方便|過去|過來|到府|安排|有空|見|到|來|施工|安裝|清洗|保養|維修|時間|嗎|好不好|[?？]")
    private val rYes = Regex("^[\\s,，.。!！~～]*(?:嗯+|恩+|對)?[\\s,，]*(?:好(?![像奇熱冷久貴煩多慢吵])|可以|[oO][kK]|沒問題|行(?=$|[\\s,，。!！喔啊的])|確定|確認|就這樣|就約|就(?=[這週周星禮明後今下])|約好)")
    private val rNot = Regex("[?？]|嗎|呢|不|沒辦法|沒空|改|再看|再問|再想|再說|考慮|等等|等一下|晚點|但|可是|如果|取消|多少")
    private val rCancel = Regex("取消|改(?:天|期|時間|約|成|到)|延期|延後|不用來|先不用")
    private val rRefuse = Regex("不行|不方便|沒辦法|沒空|不用了")
    private val rAsk = Regex("[?？]|嗎")
    private val rTag = Regex("〔[^〕]*〕")

    enum class Status(val tag: String) { NONE(""), PROPOSED("〔提議中，還沒確認〕"), CONFIRMED("〔已確認〕"), CANCELLED("〔後來取消或改期〕") }

    const val RULE = "\n（時間和價格的規則，一定要遵守：對話裡標〔提議中，還沒確認〕的，只是有人問過，不可以說成已經約好或說定；只有標〔已確認〕的才能說約好了；" +
        "標〔後來取消或改期〕的不算數。也不要自己答應新的時間或價格，請說會請本人確認。〔〕標記是給你看的，不要寫進回覆）"

    fun strip(t: String) = t.replace(rTag, "").trim()

    fun tokens(t: String): Set<String> {
        val s = LinkedHashSet<String>()
        for (m in rDay.findAll(t)) s.add("D" + m.value.replace(Regex("周|星期|禮拜"), "週").replace(Regex("^(這|本)?個?週"), "週")
            .replace("個", "").replace("週天", "週日").replace("月", "/").replace(Regex("號$"), "日").replace(Regex("(/\\d+)日$"), "$1"))
        for (m in rClock.findAll(t)) {
            var v = m.value.replace(rPeriod, "").replace(Regex("\\s|分"), "").replace("：", ":").replace("十一", "11").replace("十二", "12").replace("十", "10")
            for ((a, b) in listOf("一" to "1", "二" to "2", "兩" to "2", "三" to "3", "四" to "4", "五" to "5", "六" to "6", "七" to "7", "八" to "8", "九" to "9")) v = v.replace(a, b)
            s.add("C" + v.replace("點半", ":30").replace(Regex("點(?=\\d)"), ":").replace(Regex("點$"), ":00"))
        }
        for (m in rPrice.findAll(t)) s.add("P" + m.value.replace(Regex("[^\\d一二兩三四五六七八九千百萬]"), ""))
        if (s.isNotEmpty()) for (m in rPeriod.findAll(t)) s.add("T" + m.value.replace("早上", "上午").replace("傍晚", "晚上"))
        return s
    }

    private fun proposal(t: String) = (rTime.containsMatchIn(t) && rHint.containsMatchIn(t)) || rPrice.containsMatchIn(t)
    private fun yes(t: String) = t.length <= 40 && rYes.containsMatchIn(t) && !rNot.containsMatchIn(t)

    fun status(all: List<ChatLog.Line>, i: Int): Status {
        val m = all[i]
        if (!proposal(m.text)) return Status.NONE
        var j = i + 1
        while (j < all.size && all[j].me == m.me) {   // 同一個人接著又問別的 → 對方的「好」不知道在答哪一句
            if (proposal(all[j].text) || rAsk.containsMatchIn(all[j].text)) return Status.PROPOSED
            j++
        }
        val mine = tokens(m.text)
        var yesAt = -1
        var k = j
        while (k < all.size && all[k].me != m.me) {
            val r = all[k].text
            if (rCancel.containsMatchIn(r) || rRefuse.containsMatchIn(r)) return Status.PROPOSED
            if (yes(r)) {
                if (tokens(r).any { x -> x[0] in "DCTP" && x !in mine && mine.any { it[0] == x[0] } }) return Status.PROPOSED   // 答應的是別的時間
                if (yesAt < 0) yesAt = k
            }
            k++
        }
        if (yesAt < 0) return Status.PROPOSED
        for (n in yesAt + 1 until all.size) if (rCancel.containsMatchIn(all[n].text)) return Status.CANCELLED
        return Status.CONFIRMED
    }

    private fun daysAgo(d: String): Long? = runCatching {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        Math.round((f.parse(f.format(java.util.Date()))!!.time - f.parse(d)!!.time) / 86_400_000.0)
    }.getOrNull()

    /** 要送出的回覆有沒有提到沒確認過的時間或價格；有就回傳原因（改成擬稿）。 */
    fun check(reply: String, all: List<ChatLog.Line>, persona: String): String? {
        val need = tokens(reply)
        if (need.isEmpty()) return null
        if (need.all { it == "D今天" || it[0] == 'T' } && !rHint.containsMatchIn(reply)) return null   // 「今天真熱」這種
        if (tokens(persona).containsAll(need)) return null                                            // 人設裡本來就寫好的營業時間
        for (i in all.indices.reversed().take(80)) {
            val ago = daysAgo(all[i].date) ?: continue
            val tok = tokens(all[i].text)
            val limit = if (tok.any { Regex("^D(今|明|後|大後)").containsMatchIn(it) }) 0 else 7   // 「明天」只有當天說的才算；其他七天內
            if (ago > limit) continue
            if (tok.containsAll(need) && status(all, i) == Status.CONFIRMED) return null
        }
        return "提到還沒確認的時間或價格「${rAny.findAll(reply).map { it.value.trim() }.distinct().joinToString("、")}」"
    }
}
