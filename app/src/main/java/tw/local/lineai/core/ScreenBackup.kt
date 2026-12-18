package tw.local.lineai.core

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 補抓：你正在看 LINE 時，對方傳來的訊息系統不會跳通知，通知備份就收不到。
 * 這裡用無障礙服務讀 LINE 畫面上的文字補進訊息備份：
 * 1. 在聊天室裡：讀畫面上「對方」的對話泡泡（靠左的），存成「聊天室名稱：訊息」。
 * 2. 在聊天列表：只存「連接其他 App」需要的預覽文字（避免把整個列表都存進來）。
 * 已經備份過的同一句不會重複存。只讀 LINE 的畫面，不會點任何東西。
 */
object ScreenBackup {
    private val TIME = Regex("""^(上午|下午|凌晨|中午|晚上)?\s*\d{1,2}:\d{2}$""")
    private val DATE = Regex("""^(\d{4}[./年])?\d{1,2}[./月]\d{1,2}日?(\s*[（(]?[週星期日一二三四五六天]+[)）]?)?$|^(今天|昨天)$""")
    private val NOISE = Regex("""^(已讀(\s*\d+)?|未讀|Read|\d{1,3}|\+\d+|輸入訊息|Aa)$""")

    @Volatile private var last = 0L

    private class T(val text: String, val r: Rect)

    /** force=true：畫面停下來後的最後一次補讀，不受 1.5 秒限制。 */
    fun scan(ctx: Context, root: AccessibilityNodeInfo, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - last < 1500) return  // 畫面一直在變，1.5 秒最多讀一次
        last = now
        val w = ctx.resources.displayMetrics.widthPixels
        val h = ctx.resources.displayMetrics.heightPixels
        val texts = ArrayList<T>()
        var edit: Rect? = null
        collect(root, texts) { edit = it }
        if (texts.isEmpty()) return
        val e = edit
        if (e != null) chatRoom(ctx, texts, e, w, h) else chatList(ctx, root, w)
    }

    private fun collect(n: AccessibilityNodeInfo?, out: ArrayList<T>, depth: Int = 0, onEdit: (Rect) -> Unit) {
        if (n == null || depth > 40) return
        if (n.isVisibleToUser) {
            val r = Rect().also { n.getBoundsInScreen(it) }
            if (n.isEditable) onEdit(r)
            else {
                val t = n.text?.toString()?.trim()
                if (!t.isNullOrEmpty()) out.add(T(t, r))
            }
        }
        for (i in 0 until n.childCount) collect(n.getChild(i), out, depth + 1, onEdit)
    }

    private fun junk(t: String) = TIME.matches(t) || DATE.matches(t) || NOISE.matches(t)

    private fun chatRoom(ctx: Context, texts: List<T>, edit: Rect, w: Int, h: Int) {
        // 聊天室名稱：畫面最上方（上面 15% 內）、最靠上的文字；去掉群組人數「(12)」
        val head = texts.filter { it.r.top < h * 0.15 && !junk(it.text) }.minByOrNull { it.r.top } ?: return
        val title = head.text.replace(Regex("""\s*[（(]\d+[)）]$"""), "").trim()
        if (title.isEmpty()) return
        // 對方的泡泡：在標題列下面、輸入框上面，而且靠左（左邊空白比右邊少）
        for (t in texts) {
            if (t === head || t.r.top <= head.r.bottom || t.r.bottom > edit.top) continue
            if (junk(t.text) || t.text == title) continue
            val leftGap = t.r.left
            val rightGap = w - t.r.right
            if (leftGap >= rightGap) continue  // 靠右＝自己傳的
            MsgStore.addIfNew(ctx, title, t.text)
        }
    }

    private fun chatList(ctx: Context, root: AccessibilityNodeInfo, w: Int) {
        // 每一列（可點的那一層）：第一個文字當名稱，其他非時間、非數字的文字當預覽
        rows(root) { row ->
            val ts = ArrayList<T>()
            collect(row, ts) {}
            val parts = ts.filter { !junk(it.text) }.sortedWith(compareBy({ it.r.top }, { it.r.left }))
            if (parts.size >= 2) {
                val name = parts[0].text
                for (p in parts.drop(1)) if (Partners.anyWants(ctx, p.text)) MsgStore.addIfNew(ctx, name, p.text)
            }
        }
    }

    private fun rows(n: AccessibilityNodeInfo?, depth: Int = 0, f: (AccessibilityNodeInfo) -> Unit) {
        if (n == null || depth > 30) return
        if (n.isClickable && n.isVisibleToUser && n.childCount >= 2) { f(n); return }
        for (i in 0 until n.childCount) rows(n.getChild(i), depth + 1, f)
    }
}
