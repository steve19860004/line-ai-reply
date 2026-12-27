package tw.local.lineai.core

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 用 Google 帳號登入，把設定同步到 Google 雲端硬碟的「應用程式專用資料夾」。
 * - 不需要 Google Play 服務：開瀏覽器登入，登入完導回手機本機（127.0.0.1）。
 * - 權限只要 drive.appdata（只能讀寫本 App 自己的設定檔，看不到你雲端硬碟的其他檔案）。
 * - 電腦版用同一組用戶端，所以兩邊讀寫的是同一個檔案。
 */
object GDrive {
    // 桌面型 OAuth 用戶端：打包時由 GitHub Secrets 帶入（Google 說明：已安裝的應用程式用戶端密碼不視為機密）
    val CLIENT_ID: String = tw.local.lineai.BuildConfig.GOOGLE_CLIENT_ID
    private val CLIENT_SECRET: String = tw.local.lineai.BuildConfig.GOOGLE_CLIENT_SECRET
    val available get() = CLIENT_ID.isNotEmpty()
    private const val SCOPE = "https://www.googleapis.com/auth/drive.appdata https://www.googleapis.com/auth/userinfo.email"
    const val FILE_NAME = "LINE-AI-settings.json"

    private fun sp(ctx: Context) = ctx.getSharedPreferences("gdrive", Context.MODE_PRIVATE)

    fun email(ctx: Context): String = sp(ctx).getString("email", "") ?: ""
    fun signedIn(ctx: Context) = !sp(ctx).getString("refresh", "").isNullOrEmpty()
    var autoSync: Boolean
        get() = sp(tw.local.lineai.App.app).getBoolean("auto", true)
        set(v) { sp(tw.local.lineai.App.app).edit().putBoolean("auto", v).apply() }
    fun lastSync(ctx: Context): Long = sp(ctx).getLong("last_sync", 0)

    @Volatile private var server: ServerSocket? = null

    /** 開瀏覽器登入。done 在背景執行緒呼叫：null = 成功，否則是中文錯誤原因。 */
    fun signIn(act: Activity, done: (String?) -> Unit) {
        if (!available) { done("這個版本沒有帶 Google 登入設定（自行編譯版）"); return }
        Thread {
            try {
                runCatching { server?.close() }
                val ss = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).also { server = it }
                ss.soTimeout = 5 * 60 * 1000
                val redirect = "http://127.0.0.1:${ss.localPort}"
                val verifier = rand(48)
                val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
                val state = rand(16)
                val url = "https://accounts.google.com/o/oauth2/v2/auth?client_id=${enc(CLIENT_ID)}" +
                    "&redirect_uri=${enc(redirect)}&response_type=code&scope=${enc(SCOPE)}" +
                    "&code_challenge=$challenge&code_challenge_method=S256&state=$state" +
                    "&access_type=offline&prompt=consent"
                act.runOnUiThread {
                    try { act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    catch (e: Exception) { runCatching { ss.close() } }
                }
                var code: String? = null; var err: String? = null
                while (code == null && err == null) {
                    val sock = ss.accept()  // 逾時會丟例外
                    sock.use { s ->
                        val line = s.getInputStream().bufferedReader().readLine() ?: ""
                        val path = line.split(" ").getOrNull(1) ?: ""
                        val q = Uri.parse("http://x$path")
                        val ok = q.getQueryParameter("state") == state
                        if (ok) { code = q.getQueryParameter("code"); err = q.getQueryParameter("error") ?: if (code == null) "沒有拿到授權" else null }
                        val msg = if (ok && code != null) "✅ 登入完成，請回到「LINE AI 回覆」。這個分頁可以關掉了。"
                                  else if (ok) "❌ 登入沒有完成（${err}），請回到 App 再試一次。" else ""
                        val body = "<html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width'></head>" +
                            "<body style='font-family:sans-serif;font-size:20px;padding:24px'>$msg</body></html>"
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        s.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(bytes); flush()
                        }
                    }
                }
                runCatching { ss.close() }; server = null
                if (code == null) { done(if (err == "access_denied") "你取消了登入" else "登入失敗：$err"); return@Thread }
                val tok = post("https://oauth2.googleapis.com/token", mapOf(
                    "code" to code!!, "client_id" to CLIENT_ID, "client_secret" to CLIENT_SECRET,
                    "redirect_uri" to redirect, "grant_type" to "authorization_code", "code_verifier" to verifier))
                if (!tok.optString("scope").contains("drive.appdata")) { done("登入時沒有勾選「Google 雲端硬碟中的設定資料」那一格，請再登入一次並勾選"); return@Thread }
                val refresh = tok.optString("refresh_token")
                if (refresh.isEmpty()) { done("Google 沒有給長期授權，請再登入一次"); return@Thread }
                val access = tok.optString("access_token")
                val mail = runCatching { get("https://www.googleapis.com/oauth2/v2/userinfo", access).let { JSONObject(it).optString("email") } }.getOrDefault("")
                sp(act).edit().putString("refresh", refresh).putString("access", access)
                    .putLong("exp", System.currentTimeMillis() + tok.optLong("expires_in", 3000) * 1000 - 60_000)
                    .putString("email", mail).apply()
                done(null)
            } catch (e: java.net.SocketTimeoutException) {
                runCatching { server?.close() }; done("等太久沒有完成登入，請再試一次")
            } catch (e: Exception) {
                runCatching { server?.close() }; done("登入失敗：${e.message}")
            }
        }.start()
    }

    fun signOut(ctx: Context) {
        val r = sp(ctx).getString("refresh", "") ?: ""
        sp(ctx).edit().clear().apply()
        if (r.isNotEmpty()) Thread { runCatching { post("https://oauth2.googleapis.com/revoke", mapOf("token" to r)) } }.start()
    }

    private fun token(ctx: Context): String {
        val p = sp(ctx)
        val a = p.getString("access", "") ?: ""
        if (a.isNotEmpty() && System.currentTimeMillis() < p.getLong("exp", 0)) return a
        val r = p.getString("refresh", "") ?: ""
        if (r.isEmpty()) throw IllegalStateException("還沒登入 Google")
        val tok = try {
            post("https://oauth2.googleapis.com/token", mapOf("client_id" to CLIENT_ID, "client_secret" to CLIENT_SECRET,
                "refresh_token" to r, "grant_type" to "refresh_token"))
        } catch (e: HttpErr) {
            if (e.code == 400 || e.code == 401) { p.edit().remove("refresh").remove("access").apply(); throw IllegalStateException("Google 授權已失效，請重新登入") }
            throw e
        }
        val acc = tok.getString("access_token")
        p.edit().putString("access", acc).putLong("exp", System.currentTimeMillis() + tok.optLong("expires_in", 3000) * 1000 - 60_000).apply()
        return acc
    }

    data class Remote(val id: String, val modified: Long)

    private fun find(ctx: Context): Remote? {
        val q = enc("name='$FILE_NAME' and trashed=false")
        val js = JSONObject(get("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q=$q&fields=files(id,modifiedTime)&orderBy=modifiedTime%20desc", token(ctx)))
        val f = js.optJSONArray("files")?.optJSONObject(0) ?: return null
        return Remote(f.getString("id"), parseTime(f.optString("modifiedTime")))
    }

    /** 下載雲端設定（沒有就回 null）。 */
    fun download(ctx: Context): Pair<String, Long>? {
        val r = find(ctx) ?: return null
        return get("https://www.googleapis.com/drive/v3/files/${r.id}?alt=media", token(ctx)) to r.modified
    }

    /** 上傳：先讀雲端舊檔，把本機欄位蓋上去（電腦版專用的欄位會保留）。 */
    fun upload(ctx: Context, local: JSONObject): Long {
        val tk = token(ctx)
        val r = find(ctx)
        val merged = if (r != null) runCatching { JSONObject(get("https://www.googleapis.com/drive/v3/files/${r.id}?alt=media", tk)) }.getOrDefault(JSONObject()) else JSONObject()
        local.keys().forEach { k -> merged.put(k, local.get(k)) }
        merged.remove("apiKey"); merged.remove("autoSend")
        merged.put("updatedBy", "phone"); merged.put("updatedAt", System.currentTimeMillis())
        val body = merged.toString(2).toByteArray(Charsets.UTF_8)
        val res = if (r != null) {
            send("PATCH", "https://www.googleapis.com/upload/drive/v3/files/${r.id}?uploadType=media&fields=modifiedTime", tk, "application/json; charset=utf-8", body)
        } else {
            val b = "lineai${rand(8)}"
            val meta = JSONObject().put("name", FILE_NAME).put("parents", org.json.JSONArray().put("appDataFolder")).toString()
            val mp = ("--$b\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$b\r\nContent-Type: application/json\r\n\r\n").toByteArray() +
                body + "\r\n--$b--\r\n".toByteArray()
            send("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=modifiedTime", tk, "multipart/related; boundary=$b", mp)
        }
        return parseTime(JSONObject(res).optString("modifiedTime"))
    }

    // ---------- 其他檔案：客人資料、電腦版在線狀態 ----------
    const val CUSTOMERS_FILE = "LINE-AI-customers.json"
    const val PC_ALIVE_FILE = "LINE-AI-pc-alive.json"

    private fun findName(ctx: Context, name: String): Remote? {
        val q = enc("name='$name' and trashed=false")
        val js = JSONObject(get("https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&q=$q&fields=files(id,modifiedTime)&orderBy=modifiedTime%20desc", token(ctx)))
        val f = js.optJSONArray("files")?.optJSONObject(0) ?: return null
        return Remote(f.getString("id"), parseTime(f.optString("modifiedTime")))
    }

    /** 整個覆蓋寫入一個 appData 檔案。 */
    fun putFile(ctx: Context, name: String, content: String) {
        val tk = token(ctx); val r = findName(ctx, name)
        val body = content.toByteArray(Charsets.UTF_8)
        if (r != null) send("PATCH", "https://www.googleapis.com/upload/drive/v3/files/${r.id}?uploadType=media", tk, "application/json; charset=utf-8", body)
        else {
            val b = "lineai${rand(8)}"
            val meta = JSONObject().put("name", name).put("parents", org.json.JSONArray().put("appDataFolder")).toString()
            val mp = ("--$b\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$b\r\nContent-Type: application/json\r\n\r\n").toByteArray() +
                body + "\r\n--$b--\r\n".toByteArray()
            send("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart", tk, "multipart/related; boundary=$b", mp)
        }
    }
    fun getFile(ctx: Context, name: String): String? {
        val r = findName(ctx, name) ?: return null
        return get("https://www.googleapis.com/drive/v3/files/${r.id}?alt=media", token(ctx))
    }

    /** 把連接 App 的客人摘要同步給電腦版（有變才上傳）。 */
    var shareCustomers: Boolean
        get() = sp(tw.local.lineai.App.app).getBoolean("share_customers", true)
        set(v) { sp(tw.local.lineai.App.app).edit().putBoolean("share_customers", v).apply() }
    fun pushCustomersIfChanged(ctx: Context): Int {
        if (!signedIn(ctx) || !shareCustomers) return -1
        val all = Partners.allContexts(ctx)
        if (all.length() == 0) return 0
        val txt = JSONObject().put("updatedAt", System.currentTimeMillis()).put("customers", all).toString()
        val h = md5(all.toString())
        if (h == sp(ctx).getString("cust_hash", "")) return all.length()
        putFile(ctx, CUSTOMERS_FILE, txt)
        sp(ctx).edit().putString("cust_hash", h).apply()
        return all.length()
    }

    // ---------- 和電腦版分工：電腦先回，手機補位 ----------
    // 電腦版把「在不在監看」和「最近處理過哪些對話」寫在同一個檔案；手機收到訊息先等它，沒處理才由手機回。
    // 檔案裡只有名稱和訊息的雜湊值，沒有客人姓名和對話內容。
    var yieldToPc: Boolean
        get() = sp(tw.local.lineai.App.app).getBoolean("yield_pc", true)
        set(v) { sp(tw.local.lineai.App.app).edit().putBoolean("yield_pc", v).apply() }
    /** 最多等電腦版幾秒，超過就由手機補位。 */
    var pcWaitSec: Int
        get() = sp(tw.local.lineai.App.app).getInt("pc_wait", 45)
        set(v) { sp(tw.local.lineai.App.app).edit().putInt("pc_wait", v.coerceIn(20, 180)).apply() }
    val pcLastSeen: Long get() = sp(tw.local.lineai.App.app).getLong("pc_seen", 0)
    private val pcLastAuto: Boolean get() = sp(tw.local.lineai.App.app).getBoolean("pc_auto", false)
    fun pcLooksActive() = pcLastAuto && System.currentTimeMillis() - pcLastSeen < PC_FRESH_MS
    private const val PC_FRESH_MS = 8 * 60_000L
    @Volatile private var pcFileId = ""

    enum class Pc { NONE, DONE, HANDOFF, DRAFT, UNKNOWN, TAKEOVER, SUPERSEDED }

    /** 讀電腦版的狀態檔；連不上會丟例外，沒有檔案回空的。 */
    fun fetchPc(ctx: Context): JSONObject {
        var raw: String? = null
        if (pcFileId.isNotEmpty()) raw = try {
            get("https://www.googleapis.com/drive/v3/files/$pcFileId?alt=media", token(ctx))
        } catch (e: HttpErr) { if (e.code != 404) throw e; pcFileId = ""; null }
        if (raw == null) {
            val r = findName(ctx, PC_ALIVE_FILE)
            if (r != null) { pcFileId = r.id; raw = get("https://www.googleapis.com/drive/v3/files/${r.id}?alt=media", token(ctx)) }
        }
        val o = JSONObject((raw ?: "{}").trimStart('\uFEFF'))
        sp(ctx).edit().putLong("pc_seen", o.optLong("at", 0))
            .putBoolean("pc_auto", o.optBoolean("auto", false) && o.optBoolean("alive", false)).apply()
        return o
    }

    /** 兩邊算法要一樣：只留文字和數字、轉小寫，再取 MD5（全是表情符號就用原文）。 */
    fun claimKey(s: String): String = md5(s.filter { it.isLetterOrDigit() }.lowercase(java.util.Locale.ROOT).ifEmpty { s.trim() })

    /**
     * 等電腦版處理這則訊息，回報手機該怎麼做。會卡住執行緒最多 pcWaitSec 秒，只能在背景呼叫。
     * newer：同一個人是不是又傳了更新的訊息（是的話交給新的那則處理，免得補位時一次回好幾句）。
     */
    fun waitForPc(ctx: Context, title: String, text: String, arrivedAt: Long, newer: () -> Boolean): Pc {
        if (!yieldToPc || !signedIn(ctx)) return Pc.NONE
        val key = claimKey(title); val msg = claimKey(text)
        var o = try { fetchPc(ctx) } catch (e: Exception) {
            // 查不到：電腦版最近半天有在自動回 → 不冒險，只擬稿；否則當作沒有電腦版
            return if (pcLastAuto && System.currentTimeMillis() - pcLastSeen < 12 * 3600_000L) Pc.UNKNOWN else Pc.NONE
        }
        var failed = false
        while (true) {
            if (!failed) {
                val c = o.optJSONObject("items")?.optJSONObject(key)
                if (c != null) {
                    val at = c.optLong("at")
                    val mine = at >= arrivedAt - 2000 || (c.optString("m") == msg && at > arrivedAt - 180_000L)
                    if (mine) when (c.optString("r")) {
                        "done" -> return Pc.DONE
                        "handoff" -> return Pc.HANDOFF
                        "draft", "busy" -> return Pc.DRAFT
                        "fail" -> return if (newer()) Pc.SUPERSEDED else Pc.TAKEOVER
                    }
                }
                if (!pcLooksActive()) return Pc.NONE
                if (!o.has("items")) return Pc.DRAFT   // 舊版電腦版不會回報處理結果，維持只擬稿
            }
            val left = arrivedAt + pcWaitSec * 1000L - System.currentTimeMillis()
            if (left <= 0) return when { newer() -> Pc.SUPERSEDED; failed -> Pc.UNKNOWN; else -> Pc.TAKEOVER }
            try { Thread.sleep(left.coerceIn(500L, 8000L)) } catch (_: Exception) {}
            failed = try { o = fetchPc(ctx); false } catch (e: Exception) { true }
        }
    }

    // ---------- 同步邏輯（手機版與電腦版一樣）----------
    private fun localJson(): JSONObject = JSONObject(Prefs.exportJson()).apply { remove("apiKey"); remove("autoSend") }
    /** 「全自動／擬稿」和金鑰是每台裝置自己的，不從雲端套用。 */
    private fun importCloud(raw: String): Boolean = runCatching {
        Prefs.importJson(JSONObject(raw.trimStart('\uFEFF')).apply { remove("apiKey"); remove("autoSend") }.toString())
    }.getOrDefault(false)
    private fun localHash(): String = md5(localJson().toString())

    /** 打開 App 時：雲端比上次同步新 → 套用雲端設定。回傳要顯示的訊息（沒事回 null）。 */
    fun pullIfNewer(ctx: Context): String? {
        if (!signedIn(ctx)) return null
        val p = sp(ctx)
        val r = find(ctx) ?: return null
        if (r.modified <= p.getLong("seen_remote", 0)) return null
        val raw = get("https://www.googleapis.com/drive/v3/files/${r.id}?alt=media", token(ctx))
        val ok = importCloud(raw)
        if (!ok) return null
        p.edit().putLong("seen_remote", r.modified).putString("hash", localHash()).putLong("last_sync", System.currentTimeMillis()).apply()
        val by = runCatching { JSONObject(raw).optString("updatedBy") }.getOrDefault("")
        return if (by == "pc") "已套用電腦版在雲端更新的設定" else "已從 Google 雲端同步設定"
    }

    /** 離開 App 時：本機設定有改 → 上傳。 */
    fun pushIfChanged(ctx: Context): Boolean {
        if (!signedIn(ctx)) return false
        val p = sp(ctx)
        val h = localHash()
        if (h == p.getString("hash", "")) return false
        val m = upload(ctx, localJson())
        p.edit().putString("hash", h).putLong("seen_remote", m).putLong("last_sync", System.currentTimeMillis()).apply()
        return true
    }

    /** 手動上傳／下載（按鈕用）。 */
    fun pushNow(ctx: Context) {
        val m = upload(ctx, localJson())
        sp(ctx).edit().putString("hash", localHash()).putLong("seen_remote", m).putLong("last_sync", System.currentTimeMillis()).apply()
    }
    fun pullNow(ctx: Context): Boolean {
        val (raw, mod) = download(ctx) ?: return false
        if (!importCloud(raw)) throw IllegalStateException("雲端上的設定檔格式不對")
        sp(ctx).edit().putLong("seen_remote", mod).putString("hash", localHash()).putLong("last_sync", System.currentTimeMillis()).apply()
        return true
    }

    // ---------- HTTP 小工具 ----------
    class HttpErr(val code: Int, msg: String) : Exception(msg)

    private fun get(u: String, tk: String): String = send("GET", u, tk, null, null)

    private fun send(method: String, u: String, tk: String?, type: String?, body: ByteArray?): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 30000
        try { c.requestMethod = method } catch (e: java.net.ProtocolException) {
            c.requestMethod = "POST"; c.setRequestProperty("X-HTTP-Method-Override", method)   // 舊系統不支援 PATCH 時的備案
        }
        if (tk != null) c.setRequestProperty("Authorization", "Bearer $tk")
        if (body != null) { c.doOutput = true; c.setRequestProperty("Content-Type", type); c.outputStream.use { it.write(body) } }
        val code = c.responseCode
        val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
        if (code !in 200..299) throw HttpErr(code, when (code) {
            401 -> "Google 授權過期，請重新登入"
            403 -> "Google 拒絕存取（$code）"
            else -> "Google 雲端錯誤 $code"
        })
        return txt
    }

    private fun post(u: String, form: Map<String, String>): JSONObject {
        val body = form.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }.toByteArray()
        return JSONObject(send("POST", u, null, "application/x-www-form-urlencoded", body).ifBlank { "{}" })
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun rand(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }.let { b64(it) }
    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun parseTime(s: String): Long = runCatching {
        java.time.Instant.parse(s).toEpochMilli()
    }.getOrDefault(System.currentTimeMillis())
}
