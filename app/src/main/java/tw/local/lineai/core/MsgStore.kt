package tw.local.lineai.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * A：訊息備份／收回救回。
 * 把每一則「收到」的 LINE 文字訊息存進本機，對方之後按「收回」，這裡仍留有原文。
 * 只存通知讀得到的文字（貼圖／圖片無內文救不到）。常駐，不受總開關影響。
 */
object MsgStore {
    private const val MAX = 500
    private fun sp(ctx: Context) = ctx.getSharedPreferences("lineai_msgs", Context.MODE_PRIVATE)

    data class Item(val time: Long, val sender: String, val text: String, val tag: String = "")

    /** 回傳 true＝真的是新的一則（不是重複通知）。 */
    fun add(ctx: Context, sender: String, text: String): Boolean {
        val arr = try { JSONArray(sp(ctx).getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        // 去重：若最新一筆與這筆同人同內容（LINE 常對同一訊息發兩則通知），略過
        if (arr.length() > 0) {
            val f = arr.getJSONObject(0)
            if (f.optString("s") == sender && f.optString("m") == text &&
                System.currentTimeMillis() - f.optLong("t") < 60_000L) return false  // 60 秒內才算重複，之後再傳同一句照存
        }
        val out = JSONArray()
        out.put(JSONObject().put("t", System.currentTimeMillis()).put("s", sender).put("m", text))
        var i = 0
        while (i < arr.length() && out.length() < MAX) { out.put(arr.getJSONObject(i)); i++ }
        sp(ctx).edit().putString("list", out.toString()).apply()
        return true
    }

    /** 畫面補抓用：最近 200 則裡已經有同一人同一句就不存（通知備份過的也算）。 */
    fun addIfNew(ctx: Context, sender: String, text: String) {
        if (recent(ctx, 200).any { it.sender == sender && it.text == text }) return
        add(ctx, sender, text)
    }

    fun recent(ctx: Context, n: Int): List<Item> {
        val arr = try { JSONArray(sp(ctx).getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        val list = ArrayList<Item>()
        var i = 0
        while (i < arr.length() && list.size < n) {
            val o = arr.getJSONObject(i)
            list.add(Item(o.optLong("t"), o.optString("s"), o.optString("m"), o.optString("c")))
            i++
        }
        return list
    }

    fun count(ctx: Context): Int =
        try { JSONArray(sp(ctx).getString("list", "[]")).length() } catch (_: Exception) { 0 }

    /** 取某位對方最近 n 則（新到舊）。 */
    fun bySender(ctx: Context, sender: String, n: Int): List<Item> =
        recent(ctx, 500).filter { it.sender == sender }.take(n)

    /** 匯出全部備份成文字（舊到新）。 */
    fun exportText(ctx: Context): String {
        val tf = java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.US)
        return recent(ctx, 500).reversed().joinToString("\n") {
            "${tf.format(java.util.Date(it.time))}  ${it.sender}：${it.text}" + if (it.tag.isNotEmpty()) "　〔分流：${it.tag}〕" else ""
        }
    }

    /** 把分流結果記到最近一筆同人同內容的備份上（方便事後檢查誤判）。 */
    @Synchronized fun tag(ctx: Context, sender: String, text: String, tag: String) {
        val arr = try { JSONArray(sp(ctx).getString("list", "[]")) } catch (_: Exception) { return }
        for (i in 0 until minOf(arr.length(), 30)) {
            val o = arr.getJSONObject(i)
            if (o.optString("s") == sender && o.optString("m") == text) { o.put("c", tag); break }
        }
        sp(ctx).edit().putString("list", arr.toString()).apply()
    }

    fun clear(ctx: Context) { sp(ctx).edit().remove("list").apply() }
}
