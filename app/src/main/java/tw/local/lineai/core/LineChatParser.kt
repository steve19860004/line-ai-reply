package tw.local.lineai.core

/** 解析 LINE 匯出的聊天記錄 .txt（繁中格式）：手機版用 Tab 分隔、電腦版用空格分隔，兩種都吃。 */
object LineChatParser {

    data class Result(val name: String, val lines: List<ChatLog.Line>, val count: Int)

    private val TIME = Regex("""^(?:上午|下午|凌晨|早上|中午|晚上)?\s*\d{1,2}:\d{2}[\t ](.+)$""")
    private val DATE = Regex("""^(\d{4})[./](\d{1,2})[./](\d{1,2})(\s*[（(]?\s*(星期|週|周)?.{0,3}[)）]?)?\s*$""")
    private val MEDIA = Regex("""^\[?(貼圖|照片|圖片|影片|語音訊息|檔案)]?$""")

    fun parse(raw: String, fileName: String = ""): Result {
        val lines = raw.trimStart('\uFEFF').replace("\r", "").split('\n')
        var name = ""
        for (l in lines.take(4)) {
            val m = Regex("""^(?:\[LINE])?\s*(?:與)?(.+?)(?:的)?聊天記錄""").find(l)
            if (m != null) { name = m.groupValues[1].trim(); break }
        }
        if (name.isEmpty()) name = fileName.substringBeforeLast('.').removePrefix("[LINE]").trim().removePrefix("與").removeSuffix("聊天記錄").removeSuffix("的").trim()

        val rows = ArrayList<Pair<String, String>>()   // 日期, 時間後面的內容
        var d = ""
        for (l in lines) {
            val dm = DATE.find(l)
            if (dm != null) { d = "%s-%02d-%02d".format(dm.groupValues[1], dm.groupValues[2].toInt(), dm.groupValues[3].toInt()); continue }
            val tm = TIME.find(l)
            if (tm != null) rows.add(d to tm.groupValues[1])
            else if (rows.isNotEmpty() && l.isNotBlank() && !l.contains("聊天記錄") && !l.startsWith("儲存日期")) {
                val last = rows.removeAt(rows.size - 1); rows.add(last.first to (last.second + " " + l.trim()))   // 多行訊息
            }
        }
        // 電腦版格式沒有分隔符號：不是對方開頭的行裡，最常見的第一段就是我自己的名字
        val mine = rows.filter { '\t' !in it.second && !it.second.startsWith("$name ") }
            .groupingBy { it.second.substringBefore(' ') }.eachCount().maxByOrNull { it.value }?.key
        val out = ArrayList<ChatLog.Line>()
        for ((date, rest) in rows) {
            val (who, t) = when {
                '\t' in rest -> rest.substringBefore('\t').trim() to rest.substringAfter('\t')
                rest.startsWith("$name ") -> name to rest.substring(name.length + 1)
                mine != null && rest.startsWith("$mine ") -> mine to rest.substring(mine.length + 1)
                else -> continue
            }
            val x = t.trim()
            if (who.isEmpty() || x.isEmpty() || MEDIA.matches(x)) continue
            out.add(ChatLog.Line(date, who != name, x))
        }
        return Result(name, out, out.size)
    }
}
