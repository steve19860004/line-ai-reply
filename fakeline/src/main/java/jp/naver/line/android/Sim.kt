package jp.naver.line.android

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Bundle
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * 模擬 LINE 的通知行為：
 * - 每則訊息發兩個通知：有「回覆」鈕的對話通知＋沒鈕的通知，先後順序與間隔各種組合
 * - 回覆鈕用過一次就失效（跟真的 LINE 一樣）
 * - 你回覆之後，LINE 會把你的回覆更新到通知裡（回聲）
 * - 多位客人交錯、同一人連發兩句
 * 最後統計每則訊息是否剛好被回一次。
 */
object Sim {
    const val TAG = "FAKELINE"
    private const val CH = "chat"
    const val KEY = "line_reply"

    class Chat(val sender: String, val idBtn: Int, val idNoBtn: Int) {
        val history = mutableListOf<Triple<String, Boolean, Long>>()  // 文字, 是不是我發的, 訊息時間（固定不變，跟真 LINE 一樣）
    }

    val chats = ConcurrentHashMap<String, Chat>()
    val expected = ConcurrentHashMap<String, Int>()
    val replies = ConcurrentHashMap<String, MutableList<String>>()
    private val usedTokens = ConcurrentHashMap.newKeySet<Int>()
    val dropSenders = setOf("掉訊息客")     // 通知回覆被系統吃掉：沒送出、也沒回聲
    val noEchoSenders = setOf("不回聲客")   // 通知回覆有送出，但 LINE 沒把回覆更新進通知
    @Volatile var stale = 0
    @Volatile private var token = 100
    @Volatile var started = false
    private val me = Person.Builder().setName("我").build()

    enum class Mode(val desc: String) {
        BTN_FIRST("有鈕先到"), NOBTN_FIRST("沒鈕先到 50ms"), NOBTN_SLOW("沒鈕先到 800ms"),
        BTN_ONLY("只有有鈕"), NOBTN_VERY_SLOW("沒鈕先到 1800ms"), NOBTN_ONLY("只有沒鈕")
    }

    private val phrases = listOf(
        "我想洗冷氣", "我冷氣壞了", "能幫我看冷氣嗎", "我冷氣有問題", "冷氣不冷可以來看嗎",
        "請問安裝一台多少錢", "明天下午有空嗎", "冷氣漏水怎麼辦", "室外機很吵", "遙控器沒反應"
    )

    fun run(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "聊天", NotificationManager.IMPORTANCE_HIGH))
        val senders = listOf("ivy", "阿明", "王小姐")
        val modes = Mode.values().filter { it != Mode.NOBTN_ONLY }
        var k = 0
        Log.i(TAG, "START")
        for (round in 0 until 4) {
            for ((j, s) in senders.withIndex()) {
                val msg = "${phrases[(round * 3 + j) % phrases.size]}（第${round + 1}則）"
                val mode = modes[k++ % modes.size]
                send(ctx, s, j, msg, mode)
                Thread.sleep(3500)
            }
        }
        // 客人再傳一次「一模一樣」的話（實際很常見：在嗎？／重複問）
        send(ctx, "ivy", 0, "${phrases[0]}（第1則）", Mode.NOBTN_FIRST)
        Thread.sleep(3500)
        send(ctx, "阿明", 1, "在嗎", Mode.BTN_FIRST)
        Thread.sleep(12_000)
        send(ctx, "阿明", 1, "在嗎", Mode.NOBTN_SLOW)
        Thread.sleep(3500)

        // 通知回覆失敗 → 要靠無障礙備援開對話送出
        send(ctx, "掉訊息客", 5, "冷氣不冷請幫忙", Mode.BTN_FIRST)
        Thread.sleep(25_000)
        // 有送出但沒回聲 → 備援要看到已經在對話裡、不能重送
        send(ctx, "不回聲客", 6, "可以約週六嗎", Mode.NOBTN_FIRST)
        Thread.sleep(25_000)
        // 完全沒有回覆鈕 → 直接用無障礙
        send(ctx, "沒鈕客", 7, "請問清洗價格", Mode.NOBTN_ONLY)
        Thread.sleep(18_000)

        // 同一人連發兩句（隔 2 秒）
        send(ctx, "急件客", 9, "冷氣漏水了", Mode.NOBTN_FIRST)
        Thread.sleep(2000)
        send(ctx, "急件客", 9, "很急可以今天來嗎", Mode.BTN_FIRST)

        Thread.sleep(40_000)  // 等最後幾則處理完
        report()
    }

    private fun send(ctx: Context, sender: String, idx: Int, text: String, mode: Mode) {
        val c = chats.getOrPut(sender) { Chat(sender, 1000 + idx * 10, 1000 + idx * 10 + 1) }
        synchronized(c) { c.history.add(Triple(text, false, System.currentTimeMillis())) }
        expected.merge(sender, 1, Int::plus)
        Log.i(TAG, "SEND $sender「$text」[${mode.desc}]")
        when (mode) {
            Mode.BTN_FIRST -> { post(ctx, c, true); Thread.sleep(50); post(ctx, c, false) }
            Mode.NOBTN_FIRST -> { post(ctx, c, false); Thread.sleep(50); post(ctx, c, true) }
            Mode.NOBTN_SLOW -> { post(ctx, c, false); Thread.sleep(800); post(ctx, c, true) }
            Mode.NOBTN_VERY_SLOW -> { post(ctx, c, false); Thread.sleep(1800); post(ctx, c, true) }
            Mode.BTN_ONLY -> post(ctx, c, true)
            Mode.NOBTN_ONLY -> post(ctx, c, false)
        }
    }

    @Synchronized private fun nextToken() = ++token

    fun post(ctx: Context, c: Chat, withButton: Boolean) {
        val hist = synchronized(c) { c.history.takeLast(6) }
        val style = Notification.MessagingStyle(me)
        val who = Person.Builder().setName(c.sender).build()
        for ((txt, mine, t) in hist) style.addMessage(Notification.MessagingStyle.Message(txt, t, if (mine) null else who))
        val b = Notification.Builder(ctx, CH)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(c.sender)
            .setContentText(hist.last().first)
            .setStyle(style)
            .setContentIntent(PendingIntent.getActivity(
                ctx, c.idBtn + 5000,
                Intent(ctx, ChatActivity::class.java).putExtra("sender", c.sender)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        if (withButton) {
            val tk = nextToken()
            val pi = PendingIntent.getBroadcast(
                ctx, tk,
                Intent(ctx, ReplyReceiver::class.java).putExtra("token", tk).putExtra("sender", c.sender),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            val ri = RemoteInput.Builder(KEY).setLabel("回覆").build()
            b.addAction(
                Notification.Action.Builder(Icon.createWithResource(ctx, android.R.drawable.ic_menu_send), "回覆", pi)
                    .addRemoteInput(ri).build()
            )
        }
        ctx.getSystemService(NotificationManager::class.java)
            .notify(if (withButton) c.idBtn else c.idNoBtn, b.build())
    }

    fun onReply(ctx: Context, tk: Int, sender: String, text: String) {
        if (sender in dropSenders) { Log.w(TAG, "DROP $sender 通知回覆被吃掉（模擬）：$text"); return }
        if (!usedTokens.add(tk)) {
            stale++
            Log.w(TAG, "STALE $sender 用了已失效的回覆鈕，這則在真 LINE 會送不出去：$text")
            return
        }
        replies.getOrPut(sender) { java.util.Collections.synchronizedList(mutableListOf()) }.add(text)
        Log.i(TAG, "REPLY $sender ← $text")
        // 跟真 LINE 一樣：把我的回覆更新進對話通知（回聲）
        val c = chats[sender] ?: return
        synchronized(c) { c.history.add(Triple(text, true, System.currentTimeMillis())) }
        if (sender in noEchoSenders) { Log.i(TAG, "NOECHO $sender 有送出但不回聲"); return }
        post(ctx, c, true)
    }

    /** 從聊天畫面按「傳送」送出的（無障礙備援）。 */
    fun onUiSend(sender: String, text: String) {
        replies.getOrPut(sender) { java.util.Collections.synchronizedList(mutableListOf()) }.add(text)
        chats[sender]?.let { c -> synchronized(c) { c.history.add(Triple(text, true, System.currentTimeMillis())) } }
        Log.i(TAG, "REPLY(UI) $sender ← $text")
    }

    private fun report() {
        var total = 0; var ok = 0; var dup = 0
        for ((s, n) in expected) {
            val got = replies[s]?.size ?: 0
            total += n; ok += minOf(n, got); dup += maxOf(0, got - n)
            Log.i(TAG, "SENDER $s 訊息=$n 回覆=$got")
        }
        val rate = if (total == 0) 0 else ok * 100 / total
        Log.i(TAG, "RESULT total=$total replied=$ok dup=$dup stale=$stale rate=$rate%")
        Log.i(TAG, if (ok == total && dup == 0 && stale == 0) "PASS" else "FAIL")
        Log.i(TAG, "DONE")
    }
}

class SimActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        if (Sim.started) return
        Sim.started = true
        Thread { runCatching { Sim.run(applicationContext) }.onFailure { Log.e(Sim.TAG, "CRASH", it); Log.i(Sim.TAG, "DONE") } }.start()
    }
}

/** 模擬 LINE 聊天室：上方對話名稱、訊息列表、下方輸入框＋傳送鈕（有字才出現）。 */
class ChatActivity : Activity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val sender = intent.getStringExtra("sender") ?: "?"
        val root = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(24, 48, 24, 24) }
        root.addView(android.widget.TextView(this).apply { text = sender; textSize = 20f })
        val hist = Sim.chats[sender]?.let { c -> synchronized(c) { c.history.toList() } } ?: emptyList()
        for ((t, mine, _) in hist.takeLast(8))
            root.addView(android.widget.TextView(this).apply { text = t; gravity = if (mine) android.view.Gravity.END else android.view.Gravity.START })
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        val edit = android.widget.EditText(this).apply { id = R.id.chat_input; hint = "輸入訊息" }
        val btn = android.widget.Button(this).apply {
            id = R.id.chat_send_button; text = "→"; contentDescription = "傳送"; visibility = android.view.View.GONE
        }
        edit.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                btn.visibility = if (e.isNullOrEmpty()) android.view.View.GONE else android.view.View.VISIBLE
            }
        })
        btn.setOnClickListener {
            val t = edit.text.toString()
            if (t.isNotEmpty()) { Sim.onUiSend(sender, t); edit.setText("") }
        }
        row.addView(edit, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(btn)
        root.addView(row)
        setContentView(root)
        Log.i(Sim.TAG, "CHAT_OPEN $sender")
    }
}

class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Sim.KEY)?.toString() ?: return
        Sim.onReply(ctx, intent.getIntExtra("token", -1), intent.getStringExtra("sender") ?: "?", text)
    }
}
