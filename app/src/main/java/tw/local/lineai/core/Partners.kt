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
data class Partner(val pkg: String, val name: String, val enabled: Boolean, val keywords: String, val preset: Boolean)

object Partners {
    const val AIRCON = "tw.local.aircon"
    const val AIRCON_KW = "冷氣,空調,冷媒,室外機,室內機,壓縮機,不冷,不涼,滴水,漏水,清洗,保養,安裝,移機,拆機,故障,維修,跳電,異音,怪聲,閃燈,錯誤碼,代碼,分離式,窗型,吊隱"

    /** 內建、知道怎麼串的 App（之後有新的就加在這裡）。 */
    val PRESETS = listOf(Partner(AIRCON, "冷氣師傅助手", false, AIRCON_KW, true))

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
                saved[pkg] = Partner(pkg, o.optString("name", pkg), o.optBoolean("enabled"), o.optString("keywords"), PRESETS.any { it.pkg == pkg })
            }
        }
        val out = ArrayList<Partner>()
        for (p in PRESETS) {
            val x = saved.remove(p.pkg)
            // 舊版的「讓冷氣師傅助手讀取報修訊息」開關 → 搬到這裡
            val legacyOn = p.pkg == AIRCON && s.getBoolean("forward_aircon", false)
            out += x?.copy(preset = true) ?: p.copy(enabled = legacyOn)
        }
        out += saved.values
        return out
    }

    fun save(ctx: Context, list: List<Partner>) {
        val a = JSONArray()
        for (p in list) a.put(JSONObject().put("pkg", p.pkg).put("name", p.name).put("enabled", p.enabled).put("keywords", p.keywords))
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
