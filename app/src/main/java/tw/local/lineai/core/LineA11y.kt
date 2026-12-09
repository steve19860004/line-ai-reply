package tw.local.lineai.core

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 無障礙備援：通知回覆沒成功時，像人一樣「打開 LINE 對話 → 在輸入框填字 → 按傳送」。
 * 只讀取 LINE 的畫面；螢幕要亮著、沒鎖才做得到。
 * 安全：一定要在畫面上看到跟通知同名的對話名稱才送，避免送錯人。
 */
class LineA11y : AccessibilityService() {
    override fun onServiceConnected() { instance = this; LineListener.log("無障礙備援已連線") }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        // 補抓：LINE 開著時讀畫面上的訊息補進訊息備份（通知不會跳的情況）
        if (e == null || e.packageName?.toString() != LINE || !Prefs.screenBackup) return
        if (synchronizedSending) return
        readScreen(false)
        // 畫面停下來 0.8 秒後再讀一次，避免最後一則剛好落在 1.5 秒限制內被漏掉
        ui.removeCallbacks(settle)
        ui.postDelayed(settle, 800)
    }
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val settle = Runnable { if (!synchronizedSending && Prefs.screenBackup) readScreen(true) }
    private fun readScreen(force: Boolean) {
        val r = rootInActiveWindow ?: return
        if (r.packageName?.toString() != LINE) return
        runCatching { ScreenBackup.scan(this, r, force) }
    }
    override fun onInterrupt() {}
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; super.onDestroy() }

    enum class Result { SENT, ALREADY, FAIL }
    class Outcome(val result: Result, val reason: String = "")

    companion object {
        @Volatile var instance: LineA11y? = null
        @Volatile var synchronizedSending = false  // 正在幫忙送訊息時不讀畫面
        fun isOn() = instance != null
        private const val LINE = "jp.naver.line.android"
        private val SEND_WORDS = setOf("傳送", "送出", "發送", "send", "送信", "发送")
        private val lock = Any()

        private fun fail(r: String) = Outcome(Result.FAIL, r)
        private fun now() = System.currentTimeMillis()
        private fun nap(ms: Long) = try { Thread.sleep(ms) } catch (_: Exception) {}

        /** 在背景執行緒呼叫（會等畫面，最多十幾秒）。 */
        fun send(title: String, text: String, open: PendingIntent?): Outcome = synchronized(lock) {
            synchronizedSending = true
            try { sendInner(title, text, open) } finally { synchronizedSending = false }
        }

        private fun sendInner(title: String, text: String, open: PendingIntent?): Outcome {
            val s = instance ?: return fail("無障礙服務沒開")
            if (!s.getSystemService(PowerManager::class.java).isInteractive) return fail("螢幕關著")
            if (s.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return fail("螢幕鎖著")
            if (open == null) return fail("沒有開啟這個對話的連結")

            // 1. 打開這個 LINE 對話（等同點通知）
            runCatching {
                if (Build.VERSION.SDK_INT >= 34) {
                    val opts = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle()
                    open.send(s, 0, null, null, null, null, opts)
                } else open.send()
            }.onFailure { return fail("開不了 LINE 對話：${it.message}") }

            // 2. 等對話畫面出現，而且確認是同一個人
            var edit: AccessibilityNodeInfo? = null
            var root: AccessibilityNodeInfo? = null
            var sawLine = false
            var tappedRow = false
            val start = now()
            var until = start + 8000
            while (now() < until) {
                nap(300)
                val r = s.rootInActiveWindow ?: continue
                if (r.packageName?.toString() != LINE) continue
                sawLine = true
                val e = findEdit(r)
                if (e == null) {
                    // 沒有回覆鈕的通知，點下去常常只開到「聊天列表」而不是對話：
                    // 等 2 秒還不是對話畫面，就在列表裡找名字完全一樣的那一列點進去（只點一次）
                    if (!tappedRow && now() - start > 2000) {
                        val row = findRow(s, r, title)
                        if (row != null && click(row)) { tappedRow = true; until = now() + 6000 }
                    }
                    continue
                }
                if (!hasTitle(s, r, title)) continue
                root = r; edit = e; break
            }
            if (edit == null || root == null)
                return fail(when {
                    !sawLine -> "等不到 LINE 對話畫面"
                    tappedRow -> "從聊天列表點進「$title」後，還是確認不了是同一個對話（為安全不送）"
                    else -> "LINE 畫面上找不到「$title」的對話（為安全不送）"
                })

            // 3. 這句其實已經在對話裡了（通知回覆有送到，只是 LINE 沒回報）→ 不重送
            if (visibleOutside(root, text)) { s.performGlobalAction(GLOBAL_ACTION_BACK); return Outcome(Result.ALREADY) }

            // 4. 輸入框有你打到一半的字 → 不蓋掉
            val cur = edit.text?.toString().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= 26) edit.hintText?.toString().orEmpty() else ""
            if (cur.isNotEmpty() && cur != hint && cur != text) return fail("輸入框裡有你打到一半的字（為安全不送）")

            // 5. 填字
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            if (!edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return fail("填不進輸入框")

            // 6. 找傳送鈕並按下（填字後才會出現）
            var clicked = false
            val btnUntil = now() + 3000
            while (now() < btnUntil && !clicked) {
                nap(300)
                val r = s.rootInActiveWindow ?: continue
                val e = findEdit(r) ?: continue
                val b = findSend(r, e) ?: continue
                clicked = click(b)
            }
            if (!clicked) return fail("找不到或按不到傳送鈕")

            // 7. 確認輸入框被清空（＝已送出）
            val okUntil = now() + 4000
            while (now() < okUntil) {
                nap(300)
                val r = s.rootInActiveWindow ?: continue
                val e = findEdit(r)
                val t = e?.text?.toString().orEmpty()
                val h = if (Build.VERSION.SDK_INT >= 26) e?.hintText?.toString().orEmpty() else ""
                if (e == null || t.isEmpty() || t == h) {
                    nap(300)
                    s.performGlobalAction(GLOBAL_ACTION_BACK)  // 離開 LINE，回到原本的畫面
                    return Outcome(Result.SENT)
                }
            }
            return fail("按了傳送，但輸入框的字還在")
        }

        private fun walk(n: AccessibilityNodeInfo?, f: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
            if (n == null) return null
            if (f(n)) return n
            for (i in 0 until n.childCount) walk(n.getChild(i), f)?.let { return it }
            return null
        }

        private fun findEdit(r: AccessibilityNodeInfo) =
            walk(r) { it.isEditable && it.isVisibleToUser }

        /** 去掉群組人數「(12)」這類尾巴。 */
        private fun clean(t: CharSequence?) = t?.toString()?.trim()?.replace(Regex("""\s*[（(]\d+[)）]$"""), "")?.trim().orEmpty()

        /**
         * 確認這個對話是同一個人：畫面上有完全同名的文字；
         * 或畫面最上方（標題列）的文字去掉人數後跟名字一樣，或以名字開頭（LINE 有時在標題後面加東西）。
         */
        private fun hasTitle(s: LineA11y, r: AccessibilityNodeInfo, title: String): Boolean {
            val h = s.resources.displayMetrics.heightPixels
            return walk(r) {
                if (it.isEditable) return@walk false
                val t = clean(it.text); val d = clean(it.contentDescription)
                if (t == title || d == title) return@walk true
                val b = Rect().also { x -> it.getBoundsInScreen(x) }
                b.top < h * 0.15 && it.isVisibleToUser && title.length >= 2 && (t.startsWith(title) || d.startsWith(title))
            } != null
        }

        /** 聊天列表裡名字完全一樣的那一列（不含最上面的標題列、搜尋列）。 */
        private fun findRow(s: LineA11y, r: AccessibilityNodeInfo, title: String): AccessibilityNodeInfo? {
            val h = s.resources.displayMetrics.heightPixels
            return walk(r) {
                if (it.isEditable || !it.isVisibleToUser) return@walk false
                if (clean(it.text) != title && clean(it.contentDescription) != title) return@walk false
                val b = Rect().also { x -> it.getBoundsInScreen(x) }
                b.top > h * 0.12
            }
        }

        private fun visibleOutside(r: AccessibilityNodeInfo, text: String) = walk(r) {
            !it.isEditable && it.isVisibleToUser && it.text?.toString()?.trim() == text.trim()
        } != null

        /** 傳送鈕：先看元件 ID，再看說明文字，最後找輸入框右邊的按鈕。 */
        private fun findSend(r: AccessibilityNodeInfo, edit: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            walk(r) { n ->
                n.isVisibleToUser && n.viewIdResourceName?.lowercase()?.let { "send" in it } == true
            }?.let { return it }
            walk(r) { n ->
                val d = (n.contentDescription ?: n.text)?.toString()?.trim()?.lowercase()
                n.isVisibleToUser && !n.isEditable && d != null && d in SEND_WORDS
            }?.let { return it }
            val er = Rect().also { edit.getBoundsInScreen(it) }
            var best: AccessibilityNodeInfo? = null
            var bestX = -1
            walk(edit.parent?.parent ?: edit.parent) { n ->
                if (n.isClickable && n.isVisibleToUser && !n.isEditable) {
                    val b = Rect().also { n.getBoundsInScreen(it) }
                    val sameRow = b.centerY() in (er.top - 40)..(er.bottom + 40)
                    if (sameRow && b.left >= er.right - 10 && b.left > bestX) { best = n; bestX = b.left }
                }
                false
            }
            return best
        }

        private fun click(n: AccessibilityNodeInfo): Boolean {
            var c: AccessibilityNodeInfo? = n
            while (c != null && !c.isClickable) c = c.parent
            return (c ?: n).performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
    }
}
