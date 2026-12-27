package tw.local.lineai.core

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import tw.local.lineai.App
import tw.local.lineai.ui.MainActivity
import java.util.Calendar

/**
 * 待回追蹤＋每日早晨摘要：
 * AI 沒有自動送出、要你處理的對話（轉真人、急件、擬稿還沒送、安全檢查改擬稿）先記下來，
 * 每天固定時間發一則摘要「還有誰沒回」；沒標「已處理」的，隔天會繼續提醒。
 * 之後 AI 有自動回到那個人、你按了擬稿的「送出／略過」，或按「已處理」，就從清單拿掉。
 */
object FollowUp {
    private const val CH = "lineai_followup"
    private const val NID = 930001
    private const val KEEP_DAYS = 7

    data class Item(val title: String, val why: String, val text: String, val at: Long)

    private fun sp() = App.app.getSharedPreferences("lineai_followup", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp().getBoolean("on", true)
        set(v) { sp().edit().putBoolean("on", v).apply(); schedule(App.app) }
    var hour: Int
        get() = sp().getInt("hour", 8)
        set(v) { sp().edit().putInt("hour", v.coerceIn(0, 23)).apply(); schedule(App.app) }

    @Synchronized private fun load(): JSONObject = runCatching { JSONObject(sp().getString("items", "{}") ?: "{}") }.getOrDefault(JSONObject())
    @Synchronized private fun save(o: JSONObject) { sp().edit().putString("items", o.toString()).apply() }

    @Synchronized fun add(title: String, why: String, text: String) {
        if (title.isBlank()) return
        val o = load()
        val old = o.optJSONObject(title)
        // 急件、轉真人比「擬稿沒送」重要：已經記成急件的，不要被蓋成擬稿
        val keepWhy = old?.optString("why")?.takeIf { it == "急件" || it == "要你親自回" } ?: why
        o.put(title, JSONObject().put("why", if (why == "急件") why else keepWhy).put("text", text.take(120)).put("at", System.currentTimeMillis()))
        save(o)
    }
    @Synchronized fun done(title: String) {
        val o = load(); if (o.has(title)) { o.remove(title); save(o) }
    }
    @Synchronized fun clearAll() = save(JSONObject())

    @Synchronized fun items(): List<Item> {
        val o = load(); val cut = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        var changed = false
        val l = ArrayList<Item>()
        o.keys().asSequence().toList().forEach { k ->
            val j = o.optJSONObject(k) ?: return@forEach
            val at = j.optLong("at")
            if (at < cut) { o.remove(k); changed = true } else l.add(Item(k, j.optString("why"), j.optString("text"), at))
        }
        if (changed) save(o)
        val rank = mapOf("急件" to 0, "要你親自回" to 1)
        return l.sortedWith(compareBy<Item>({ rank[it.why] ?: 2 }, { -it.at }))
    }

    // ---------- 每日摘要 ----------
    private fun today() = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())

    /** 到了摘要時間、今天還沒發 → 發一則。KeepAlive、通知監聽、鬧鐘都會呼叫，重複呼叫沒關係。 */
    fun maybeSummary(ctx: Context) {
        if (!enabled) return
        val c = Calendar.getInstance()
        if (c.get(Calendar.HOUR_OF_DAY) < hour) return
        if (sp().getString("last_day", "") == today()) return
        sp().edit().putString("last_day", today()).apply()
        post(ctx, auto = true)
    }

    /** 發摘要通知；auto＝每日自動那次（清單是空的就不發）。 */
    fun post(ctx: Context, auto: Boolean = false): Int {
        val l = items()
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (l.isEmpty()) { if (!auto) nm.cancel(NID); return 0 }
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, "每日待回摘要", NotificationManager.IMPORTANCE_DEFAULT))
        val tf = java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.TAIWAN)
        val body = l.take(12).joinToString("\n") { "・${it.title}（${it.why}，${tf.format(java.util.Date(it.at))}）：${it.text}" } +
            (if (l.size > 12) "\n…還有 ${l.size - 12} 位" else "")
        val open = PendingIntent.getActivity(ctx, NID, Intent(ctx, MainActivity::class.java).putExtra("goto", "followup"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val doneAll = PendingIntent.getBroadcast(ctx, NID + 1, Intent(ctx, ReplyReceiver::class.java).setAction("followup_done_all"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, CH)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("📋 還有 ${l.size} 位沒回")
            .setContentText(l.take(3).joinToString("、") { it.title })
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "全部標為已處理", doneAll).build())
            .setAutoCancel(true)
            .build()
        nm.notify(NID, n)
        LineListener.log("📋 待回摘要：${l.size} 位（${l.take(5).joinToString("、") { it.title }}）")
        return l.size
    }

    /** 排下一次摘要鬧鐘（不需要精準鬧鐘權限；系統可能晚幾分鐘）。 */
    fun schedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(ctx, NID + 2, Intent(ctx, ReplyReceiver::class.java).setAction("followup_alarm"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        am.cancel(pi)
        if (!enabled) return
        val c = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 60_000L) add(Calendar.DAY_OF_YEAR, 1)
        }
        runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.timeInMillis, pi) }
    }
}
