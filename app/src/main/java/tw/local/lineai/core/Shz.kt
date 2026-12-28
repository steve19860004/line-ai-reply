package tw.local.lineai.core

import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit

/**
 * Shizuku 加強模式（選用）：
 * - 無障礙備援要用時：自動喚醒螢幕、解開「滑動解鎖」，送完再關螢幕
 * - vivo／小米把無障礙關掉時，自動幫你打開
 * 沒裝或沒啟動 Shizuku 時，一切照舊。
 * 注意：有設密碼／圖形／指紋鎖的手機無法自動解鎖（Android 安全設計）。
 */
object Shz {
    const val REQ = 7301
    private const val A11Y = "tw.local.lineai/tw.local.lineai.core.LineA11y"

    fun installed(ctx: Context) = runCatching {
        ctx.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0); true
    }.getOrDefault(false)

    fun running() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun granted() = running() && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun ready() = granted()

    fun status(ctx: Context): String = when {
        granted() -> "已就緒 ✓"
        running() -> "Shizuku 已啟動，但還沒授權給本 App"
        installed(ctx) -> "Shizuku 已安裝，但還沒啟動（用 Shizuku-Next 可開機自動啟動）"
        else -> "沒有安裝 Shizuku（建議裝 Shizuku-Next）"
    }

    fun requestPermission() = runCatching { Shizuku.requestPermission(REQ) }

    /** 用 Shizuku（等同 adb）執行指令。 */
    fun exec(cmd: String, timeoutSec: Long = 5): String? = runCatching {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(timeoutSec, TimeUnit.SECONDS)
        out
    }.getOrNull()

    /** 無障礙被系統關掉時，自動重新打開（保留其他已開啟的無障礙服務）。 */
    fun ensureA11y(ctx: Context): Boolean {
        if (LineA11y.isOn() || !ready()) return LineA11y.isOn()
        val cur = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val list = cur.split(':').filter { it.isNotBlank() && !it.equals(A11Y, true) } + A11Y
        exec("settings put secure enabled_accessibility_services '${list.joinToString(":")}'")
        exec("settings put secure accessibility_enabled 1")
        for (i in 0 until 15) { if (LineA11y.isOn()) break; try { Thread.sleep(200) } catch (_: Exception) {} }
        if (LineA11y.isOn()) LineListener.log("無障礙被關掉了，已用 Shizuku 自動打開")
        return LineA11y.isOn()
    }

    /** 叫醒螢幕並解開滑動鎖。回傳 true＝螢幕原本是關的（送完要關回去）。 */
    fun wakeAndUnlock(ctx: Context): Boolean {
        if (!ready()) return false
        val pm = ctx.getSystemService(PowerManager::class.java)
        val km = ctx.getSystemService(KeyguardManager::class.java)
        val wasOff = !pm.isInteractive
        if (wasOff) { exec("input keyevent KEYCODE_WAKEUP"); nap(600) }
        if (km.isKeyguardLocked) {
            exec("wm dismiss-keyguard"); nap(800)
            if (km.isKeyguardLocked && !km.isKeyguardSecure) {
                val dm = ctx.resources.displayMetrics
                val x = dm.widthPixels / 2
                exec("input swipe $x ${dm.heightPixels * 4 / 5} $x ${dm.heightPixels / 5} 250"); nap(800)
            }
            if (km.isKeyguardLocked)
                LineListener.log(if (km.isKeyguardSecure) "手機有設密碼／圖形／指紋鎖，Shizuku 無法自動解鎖" else "滑動解鎖沒解開")
            else LineListener.log("已用 Shizuku 喚醒並解鎖螢幕")
        }
        return wasOff
    }

    fun sleepScreen() { if (ready()) exec("input keyevent KEYCODE_SLEEP") }

    private fun nap(ms: Long) = try { Thread.sleep(ms) } catch (_: Exception) {}
}
