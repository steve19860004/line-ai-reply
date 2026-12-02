package tw.local.lineai.core

import android.app.ActivityManager
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import tw.local.lineai.App
import java.io.File

/**
 * 本機 AI：用 LiteRT-LM 在手機上離線跑 Gemma 4 E2B。
 * 不用 API 金鑰、不吃額度；模型約 2.6 GB，第一次用要先下載。
 * 引擎載入後占記憶體，閒置一段時間自動卸載。
 */
object LocalLlm {
    const val DEFAULT_URL =
        "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
    private const val DIR = "models"
    private const val FILE_NAME = "gemma-4-E2B-it.litertlm"
    private const val MIN_BYTES = 1_000_000_000L  // 小於 1 GB 視為沒下載完整
    private const val IDLE_MS = 5 * 60_000L       // 閒置 5 分鐘卸載引擎，釋放記憶體

    private val lock = Any()
    @Volatile private var engine: Engine? = null
    @Volatile var backendName = ""; private set
    @Volatile private var lastUse = 0L
    private val main = Handler(Looper.getMainLooper())
    private val unloadTask = Runnable {
        App.bg { if (System.currentTimeMillis() - lastUse >= IDLE_MS) unload() }
    }

    fun modelFile(ctx: Context): File =
        File(ctx.getExternalFilesDir(DIR) ?: File(ctx.filesDir, DIR), FILE_NAME)

    /** 下載管理員目前的狀態：null＝沒有在追蹤的下載。 */
    private fun dlStatus(ctx: Context): Triple<Int, Long, Long>? {
        val id = Prefs.localDlId
        if (id <= 0) return null
        val dm = ctx.getSystemService(DownloadManager::class.java)
        dm.query(DownloadManager.Query().setFilterById(id))?.use { c ->
            if (!c.moveToFirst()) return null
            val st = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return Triple(st, done, total)
        }
        return null
    }

    fun isDownloading(ctx: Context): Boolean {
        val st = dlStatus(ctx)?.first ?: return false
        return st == DownloadManager.STATUS_RUNNING || st == DownloadManager.STATUS_PENDING ||
            st == DownloadManager.STATUS_PAUSED
    }

    /** 模型檔已完整下載、可以用。 */
    fun isReady(ctx: Context): Boolean {
        val f = modelFile(ctx)
        return f.exists() && f.length() > MIN_BYTES && !isDownloading(ctx)
    }

    fun statusText(ctx: Context): String {
        val s = dlStatus(ctx)
        if (s != null) {
            val (st, done, total) = s
            when (st) {
                DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING -> {
                    val pct = if (total > 0) (done * 100 / total) else 0
                    return "下載中 $pct%（${gb(done)} / ${if (total > 0) gb(total) else "?"}）"
                }
                DownloadManager.STATUS_PAUSED -> return "下載暫停中（等 Wi-Fi 或網路恢復），已下載 ${gb(done)}"
                DownloadManager.STATUS_FAILED -> return "下載失敗，請重新下載（可檢查網路或改下載網址）"
            }
        }
        val f = modelFile(ctx)
        return when {
            f.exists() && f.length() > MIN_BYTES ->
                "已就緒 ✓（${gb(f.length())}）" + if (backendName.isNotEmpty()) "・目前用 $backendName 執行" else ""
            else -> "尚未下載"
        }
    }

    /** 開始下載模型（交給系統下載管理員，通知列看得到進度，斷線會自動續傳）。 */
    fun startDownload(ctx: Context, wifiOnly: Boolean): Result<Unit> = runCatching {
        cancelDownload(ctx)
        unload()
        modelFile(ctx).delete()
        val req = DownloadManager.Request(Uri.parse(Prefs.localModelUrl))
            .setTitle("LINE AI 回覆：下載本機模型")
            .setDescription("Gemma 4 E2B，約 2.6 GB")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(ctx, DIR, FILE_NAME)
            .setAllowedOverMetered(!wifiOnly)
            .setAllowedOverRoaming(false)
        Prefs.localDlId = ctx.getSystemService(DownloadManager::class.java).enqueue(req)
    }

    fun cancelDownload(ctx: Context) {
        val id = Prefs.localDlId
        if (id > 0) runCatching { ctx.getSystemService(DownloadManager::class.java).remove(id) }
        Prefs.localDlId = 0
    }

    fun delete(ctx: Context) {
        cancelDownload(ctx)
        unload()
        modelFile(ctx).delete()
    }

    /** 手機總記憶體（GB），用來提醒 6 GB 以下的手機可能跑不動。 */
    fun totalRamGb(ctx: Context): Double {
        val mi = ActivityManager.MemoryInfo()
        ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        return mi.totalMem / 1_073_741_824.0
    }

    /** 用本機模型產生一段文字（同步，會卡住呼叫的執行緒，請在背景呼叫）。 */
    fun generate(ctx: Context, system: String, user: String, maxTokens: Int): String {
        require(isReady(ctx)) { "本機模型尚未下載完成" }
        synchronized(lock) {
            val e = ensureEngine(ctx)
            lastUse = System.currentTimeMillis()
            val conv = e.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
                    maxOutputToken = maxTokens,
                )
            )
            try {
                return conv.sendMessage(user).toString().trim()
            } finally {
                runCatching { conv.close() }
                lastUse = System.currentTimeMillis()
                main.removeCallbacks(unloadTask)
                main.postDelayed(unloadTask, IDLE_MS)
            }
        }
    }

    /** 載入引擎：先試 GPU（快），不行就改 CPU。 */
    private fun ensureEngine(ctx: Context): Engine {
        engine?.let { return it }
        val path = modelFile(ctx).absolutePath
        var lastErr: Throwable? = null
        for ((name, backend) in listOf("GPU" to Backend.GPU(), "CPU" to Backend.CPU())) {
            var e: Engine? = null
            try {
                e = Engine(EngineConfig(modelPath = path, backend = backend, cacheDir = ctx.cacheDir.path))
                e.initialize()
                engine = e
                backendName = name
                LineListener.log("本機模型已載入（$name）")
                return e
            } catch (t: Throwable) {
                lastErr = t
                runCatching { e?.close() }
            }
        }
        error("本機模型載入失敗：${lastErr?.message ?: "未知錯誤"}（可能記憶體不足或手機不支援）")
    }

    fun unload() {
        synchronized(lock) {
            engine?.let { runCatching { it.close() } }
            engine = null
        }
    }

    private fun gb(b: Long) = String.format("%.2f GB", b / 1_073_741_824.0)
}
