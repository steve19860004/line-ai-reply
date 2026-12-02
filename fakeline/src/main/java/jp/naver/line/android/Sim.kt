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
    @Volatile var stale = 0
    @Volatile private var token = 100
    @Volatile var started = false
    private val me = Person.Builder().setName("我").build()

    enum class Mode(val desc: String) {
        BTN_FIRST("有鈕先到"), NOBTN_FIRST("沒鈕先到 50ms"), NOBTN_SLOW("沒鈕先到 800ms"),
        BTN_ONLY("只有有鈕"), NOBTN_VERY_SLOW("沒鈕先到 1800ms")
    }

    private val phrases = listOf(
        "我想洗冷氣", "我冷氣壞了", "能幫我看冷氣嗎", "我冷氣有問題", "冷氣不冷可以來看嗎",
        "請問安裝一台多少錢", "明天下午有空嗎", "冷氣漏水怎麼辦", "室外機很吵", "遙控器沒反應"
    )

    fun run(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "聊天", NotificationManager.IMPORTANCE_HIGH))
        val senders = listOf("ivy", "阿明", "王小姐")
        val modes = Mode.values()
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
        post(ctx, c, true)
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

class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Sim.KEY)?.toString() ?: return
        Sim.onReply(ctx, intent.getIntExtra("token", -1), intent.getStringExtra("sender") ?: "?", text)
    }
}
