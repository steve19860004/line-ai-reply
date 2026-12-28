package tw.local.lineai.core

import android.content.Context
import java.io.File

/**
 * 每位聯絡人的對話記錄（只存手機本機）：匯入的 LINE 聊天記錄＋之後收到、送出的訊息。
 * 擬稿時挑「最近幾則」和「跟這次問題有關的更早片段」給 AI 參考，不會整份送出去。
 */
object ChatLog {
    private const val MAX = 1500
    data class Line(val date: String, val me: Boolean, val text: String)

    private fun dir(ctx: Context) = File(ctx.filesDir, "chatlog").apply { mkdirs() }
    private fun file(ctx: Context, name: String): File {
        val h = java.security.MessageDigest.getInstance("MD5").digest(name.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir(ctx), "$h.txt")
    }
    private fun today() = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
    private fun flat(t: String) = t.replace(Regex("[\\t\\r\\n]+"), " ").trim()

    @Synchronized fun load(ctx: Context, name: String): List<Line> = runCatching {
        file(ctx, name).takeIf { it.exists() }?.readLines()?.drop(1)?.mapNotNull {
            val p = it.split("\t", limit = 3); if (p.size == 3) Line(p[0], p[1] == "me", p[2]) else null
        }
    }.getOrNull() ?: emptyList()

    @Synchronized private fun save(ctx: Context, name: String, l: List<Line>) {
        file(ctx, name).writeText((listOf(flat(name)) + l.takeLast(MAX).map { "${it.date}\t${if (it.me) "me" else "them"}\t${flat(it.text)}" }).joinToString("\n"))
    }

    @Synchronized fun add(ctx: Context, name: String, me: Boolean, text: String) {
        if (!Prefs.useContext || name.isBlank() || text.isBlank()) return
        runCatching {
            val old = load(ctx, name)
            if (!me && old.takeLast(3).any { it.me && it.text == flat(text) }) return   // LINE 把我剛送出的那句又更新到通知，不是對方說的
            save(ctx, name, old + Line(today(), me, text))
        }
    }

    /** 匯入的是比較完整的舊紀錄：放前面，已經記下、但匯入檔裡沒有的接在後面。 */
    @Synchronized fun import(ctx: Context, name: String, items: List<Line>) {
        val have = items.map { it.me to flat(it.text) }.toHashSet()
        save(ctx, name, items + load(ctx, name).filter { (it.me to it.text) !in have })
    }

    fun stats(ctx: Context): Pair<Int, Int> {
        val f = dir(ctx).listFiles() ?: return 0 to 0
        return f.size to f.sumOf { x -> runCatching { (x.readLines().size - 1).coerceAtLeast(0) }.getOrDefault(0) }
    }
    @Synchronized fun clearAll(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }

    private fun grams(t: String): Set<String> {
        val s = HashSet<String>()
        for (m in Regex("[\\u4e00-\\u9fff]+|[a-z0-9]{2,}").findAll(t.lowercase())) {
            val w = m.value
            if (w[0] < '\u4e00') s.add(w) else for (i in 0 until w.length - 1) s.add(w.substring(i, i + 2))
        }
        return s
    }

    /** 挑給 AI 看的部分。current＝對方現在說的話（已經記進紀錄，要排除）。 */
    fun pick(ctx: Context, name: String, current: String, budget: Int): String {
        val all = load(ctx, name).let { l -> if (l.isNotEmpty() && !l.last().me && l.last().text == flat(current)) l.dropLast(1) else l }
        return pick(all, name, current, budget)
    }

    fun pick(all: List<Line>, name: String, current: String, budget: Int): String {
        if (all.isEmpty()) return ""
        val n = all.size
        val q = grams(current)
        val hit = all.map { l -> grams(l.text).filter { it in q } }
        val df = HashMap<String, Int>(); hit.forEach { h -> h.forEach { df[it] = (df[it] ?: 0) + 1 } }
        val top = hit.mapIndexed { i, h -> i to h.sumOf { Math.log(1 + n / (df[it] ?: 1).toDouble()) } }
            .filter { it.second > 0 }.sortedByDescending { it.second }.take(8)
        val pick = java.util.TreeSet<Int>(); var used = 0
        fun take(i: Int, cap: Int) {
            if (i !in 0 until n || i in pick) return
            val len = minOf(120, all[i].text.length) + 14
            if (used + len <= cap) { pick.add(i); used += len }
        }
        for ((i, _) in top) for (k in i - 1..i + 2) take(k, budget * 6 / 10)
        for (i in n - 1 downTo maxOf(0, n - 15)) take(i, budget)
        val sb = StringBuilder(); var prev = -1
        for (i in pick) {
            if (prev >= 0 && i != prev + 1) sb.append("…\n")
            val l = all[i]
            if (l.date.isNotEmpty()) sb.append("[${l.date}] ")
            sb.append(if (l.me) "我" else name).append("：").append(if (l.text.length > 120) l.text.take(120) + "…" else l.text).append(Agreement.status(all, i).tag).append('\n')
            prev = i
        }
        return sb.toString().trimEnd()
    }
}
