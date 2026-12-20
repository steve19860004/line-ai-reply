package tw.local.lineai.core

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * 連接其他 App：讓你允許的 App 讀取訊息備份裡「符合它關鍵字」的 LINE 訊息。
 * 例：冷氣師傅助手讀報修訊息、美甲預約 App 讀預約訊息。
 *
 * 三道限制：
 *  1. 你在「🔗 連接其他 App」裡打開那個 App 的開關
 *  2. 呼叫的 App 必須是名單上、而且開著的那一個（看系統給的呼叫者套件名稱，假冒不了）
 *  3. 只給含那個 App 關鍵字的訊息（關鍵字填 * 才是全部訊息）
 * 唯讀，不能新增、修改或刪除。
 *
 * 網址：content://tw.local.lineai.repairmsgs/messages?since=毫秒時間
 * 欄位：time（毫秒）、sender（LINE 顯示名稱）、text（訊息文字）
 * （網址名稱沿用舊版，已經串好的冷氣師傅助手不用改）
 */
/**
 * ctxAuthority：對方 App 開放「客人資料」的網址名稱（空＝不提供）；useCtx：擬稿時要不要參考。
 */
data class Partner(val pkg: String, val name: String, val enabled: Boolean, val keywords: String, val preset: Boolean,
                   val ctxAuthority: String = "", val useCtx: Boolean = true)

object Partners {
    const val AIRCON = "tw.local.aircon"
    const val AIRCON_KW = "冷氣,空調,冷媒,室外機,室內機,壓縮機,不冷,不涼,滴水,漏水,清洗,保養,安裝,移機,拆機,故障,維修,跳電,異音,怪聲,閃燈,錯誤碼,代碼,分離式,窗型,吊隱"

    /** 內建、知道怎麼串的 App（之後有新的就加在這裡）。 */
    val PRESETS = listOf(Partner(AIRCON, "冷氣師傅助手", false, AIRCON_KW, true, ctxAuthority = "tw.local.aircon.lineai"))

    // Provider 可能比 Application.onCreate 先跑，所以直接讀 SharedPreferences，不經過 Prefs.init
    private fun sp(ctx: Context) = ctx.getSharedPreferences("lineai", Context.MODE_PRIVATE)

    fun load(ctx: Context): List<Partner> {
        val s = sp(ctx)
        val saved = LinkedHashMap<String, Partner>()
        runCatching {
            val a = JSONArray(s.getString("partners", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val pkg = o.getString("pkg")
                saved[pkg] = Partner(pkg, o.optString("name", pkg), o.optBoolean("enabled"), o.optString("keywords"), PRESETS.any { it.pkg == pkg },
                    o.optString("ctx", ""), o.optBoolean("useCtx", true))
            }
        }
        val out = ArrayList<Partner>()
        for (p in PRESETS) {
            val x = saved.remove(p.pkg)
            // 舊版的「讓冷氣師傅助手讀取報修訊息」開關 → 搬到這裡
            val legacyOn = p.pkg == AIRCON && s.getBoolean("forward_aircon", false)
            out += x?.copy(preset = true, ctxAuthority = p.ctxAuthority) ?: p.copy(enabled = legacyOn)
        }
        out += saved.values
        return out
    }

    fun save(ctx: Context, list: List<Partner>) {
        val a = JSONArray()
        for (p in list) a.put(JSONObject().put("pkg", p.pkg).put("name", p.name).put("enabled", p.enabled).put("keywords", p.keywords)
            .put("ctx", p.ctxAuthority).put("useCtx", p.useCtx))
        sp(ctx).edit().putString("partners", a.toString()).putBoolean("forward_aircon", list.any { it.pkg == AIRCON && it.enabled }).apply()
    }

    fun update(ctx: Context, pkg: String, f: (Partner) -> Partner) = save(ctx, load(ctx).map { if (it.pkg == pkg) f(it) else it })

    fun add(ctx: Context, pkg: String, name: String) {
        val l = load(ctx); if (l.any { it.pkg == pkg }) return
        save(ctx, l + Partner(pkg, name.ifBlank { pkg }, false, "", false))
    }

    fun remove(ctx: Context, pkg: String) = save(ctx, load(ctx).filter { it.pkg != pkg || it.preset })

    fun installed(ctx: Context, pkg: String) = try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }

    private fun kwList(p: Partner) = p.keywords.split(',', '，', '、', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    fun matches(p: Partner, text: String): Boolean {
        val k = kwList(p)
        if (k.isEmpty()) return false
        if (k.contains("*")) return true
        return k.any { text.contains(it, ignoreCase = true) }
    }

    /**
     * 反方向：向開著、而且有提供客人資料的 App 查這位 LINE 好友的紀錄（例：冷氣師傅助手的機器與保養日期）。
     * 對方 App 要開放 content://<ctxAuthority>/customer?name=<LINE 名稱>，回傳一欄 context（文字）。
     * 查不到、對方沒裝或出錯都回空字串，不影響回覆。
     */
    fun customerContext(ctx: Context, sender: String): String {
        if (sender.isBlank()) return ""
        val out = StringBuilder()
        for (p in load(ctx)) {
            if (!p.enabled || !p.useCtx || p.ctxAuthority.isBlank()) continue
            val t = runCatching {
                val uri = Uri.parse("content://${p.ctxAuthority}/customer").buildUpon().appendQueryParameter("name", sender).build()
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) ?: "" else ""
                } ?: ""
            }.getOrDefault("")
            if (t.isNotBlank()) out.append("【${p.name}】").append(t.take(800)).append('\n')
        }
        return out.toString().trim()
    }

    /** 所有連接的 App 提供的全部客人摘要（同步給電腦版用）：name → 「【App】摘要」 */
    fun allContexts(ctx: Context): JSONObject {
        val out = JSONObject()
        for (p in load(ctx)) {
            if (!p.enabled || !p.useCtx || p.ctxAuthority.isBlank()) continue
            runCatching {
                ctx.contentResolver.query(Uri.parse("content://${p.ctxAuthority}/all"), null, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val n = c.getString(0) ?: continue; val t = c.getString(1) ?: continue
                        if (n.isBlank() || t.isBlank()) continue
                        val prev = out.optString(n)
                        out.put(n, (if (prev.isNotEmpty()) prev + "\n" else "") + "【${p.name}】" + t.take(800))
                    }
                }
            }
        }
        return out
    }

    /** 有任何一個開著的 App 需要這則訊息（讀畫面備份聊天列表時用，避免把整個列表都存起來）。 */
    fun anyWants(ctx: Context, text: String) = load(ctx).any { it.enabled && matches(it, text) }
}

class RepairMsgProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val ctx = context ?: return null
        val caller = callingPackage ?: throw SecurityException("不明的呼叫者")
        val c = MatrixCursor(arrayOf("time", "sender", "text"))
        val p = if (caller == ctx.packageName) null else
            Partners.load(ctx).firstOrNull { it.pkg == caller } ?: throw SecurityException("這個 App 沒有在「LINE AI 回覆 → 連接其他 App」名單裡")
        if (p != null && !p.enabled) return c
        val since = uri.getQueryParameter("since")?.toLongOrNull() ?: 0L
        for (m in MsgStore.recent(ctx, 500)) {
            if (m.time <= since) continue
            if (p != null && !Partners.matches(p, m.text)) continue
            c.addRow(arrayOf<Any>(m.time, m.sender, m.text))
        }
        return c
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
