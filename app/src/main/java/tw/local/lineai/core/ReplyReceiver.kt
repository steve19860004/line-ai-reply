package tw.local.lineai.core

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 擬稿通知上的「送出／略過」由此處理。 */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == "unmute") {
            val t = intent.getStringExtra("title") ?: return
            Prefs.unmute(t)
            LineListener.log("「$t」已恢復 AI 自動回覆")
            ctx.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra("nid", 0))
            android.widget.Toast.makeText(ctx, "「$t」已恢復 AI 自動回覆", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        when (intent.action) {
            "followup_alarm" -> { FollowUp.maybeSummary(ctx); FollowUp.schedule(ctx); return }
            "followup_done_all" -> {
                FollowUp.clearAll(); ctx.getSystemService(NotificationManager::class.java).cancel(930001)
                LineListener.log("📋 待回清單已全部標為已處理"); return
            }
        }
        val id = intent.getIntExtra("id", -1)
        if (id < 0) return
        intent.getStringExtra("title")?.let { FollowUp.done(it) }   // 按了送出或略過 → 不算待回
        val action = LineListener.heldActions.remove(id)
        val open = LineListener.heldOpen.remove(id)
        val text = LineListener.heldTexts.remove(id)
        if (intent.action == "send" && text != null) {
            if (action != null) {
                if (LineListener.fireReply(ctx, action, text)) intent.getStringExtra("title")?.let { ChatLog.add(ctx, it, true, text) }
            } else {
                // 沒有回覆鈕：複製草稿並開啟該 LINE 對話，讓使用者貼上送出
                LineListener.copyTo(ctx, text)
                runCatching { open?.send() }
                android.widget.Toast.makeText(ctx, "已複製回覆，請在 LINE 長按貼上送出", android.widget.Toast.LENGTH_LONG).show()
            }
        }
        ctx.getSystemService(NotificationManager::class.java).cancel(id)
    }
}
