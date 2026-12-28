package tw.local.lineai.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.app.RemoteInput
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import tw.local.lineai.App
import java.util.concurrent.ConcurrentHashMap

class LineListener : NotificationListenerService() {

    override fun onListenerConnected() {
        connected = true
        ensureChannel(this)
        if (Prefs.a11yFallback && Prefs.shizukuBoost) App.bg { Shz.ensureA11y(this) }
        log("通知監聽已連線")
        FollowUp.schedule(this); App.bg { FollowUp.maybeSummary(this) }
        KeepAlive.sync(this)
    }
    override fun onListenerDisconnected() { connected = false }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return  // 忽略本 App 自己發的通知
        if (pkg != LINE_PKG) {
            // 其他 App 的通知：同一個 App 10 分鐘只記一次，免得把紀錄洗掉（例如通話錄音一直跳通知）
            if (Prefs.enabled) {
                val t = System.currentTimeMillis()
                if (t - (otherPkgAt[pkg] ?: 0L) > 600_000L) { otherPkgAt[pkg] = t; log("· 其他 App 的通知（不處理）：$pkg") }
            }
            return
        }

        val n = sbn.notification ?: return
        val ex = n.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        val latest = latestMessage(ex)
        val text = latest?.first ?: ex.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val msgTime = latest?.second ?: 0L  // LINE 訊息本身的時間（同一則訊息不會變）

        // A：訊息備份／收回救回（常駐，不受總開關影響）
        if (!title.isNullOrBlank() && text.isNotBlank() && MsgStore.add(this, title, text) &&
            lastSentByTitle[title] != text && !ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) ChatLog.add(this, title, false, text)

        // 以下為「自動回覆」邏輯，需要總開關
        if (!Prefs.enabled) return
        if (title.isNullOrBlank()) return
        val hasAction = n.actions?.any { !it.remoteInputs.isNullOrEmpty() } == true
        if (text.isBlank()) { log("「$title」無文字(貼圖/圖片)，略過"); return }
        log("偵測到「$title」：$text（回覆鈕：${if (hasAction) "有" else "無"}）")

        val isGroup = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        if (isGroup && !Prefs.replyGroups) { log("「$title」是群組，略過"); return }

        // 急件關鍵字提醒：不受白名單限制，出現即通知本人（避免急單被埋沒）
        val urgentHit = Prefs.urgentEnabled && matchUrgent(text)
        if (urgentHit) postUrgent(this, title, text, n.contentIntent)

        // 白名單：模糊比對（名稱有包含即可，不分大小寫）
        if (Prefs.onlyWhitelist && Prefs.whitelist.none { title.contains(it, true) }) {
            log("「$title」不在白名單，略過"); return
        }

        // 黑名單：永不自動回
        if (Prefs.blacklist.any { title.contains(it, true) }) { log("「$title」在黑名單，略過不回"); return }

        val action = n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() }
        val openIntent = n.contentIntent  // 開啟該 LINE 對話用（沒有回覆鈕時的備援）

        // 同一則訊息，LINE 常同時發「有回覆鈕」「無回覆鈕」兩個通知。
        // 有鈕那個會自動送出，就先標記，讓無鈕那個不要又跳多餘的懸浮視窗草稿。
        val msgKey = "$title\u0001$text"
        val intendAuto = Prefs.autoSend && action != null && inAutoWindow() &&
            !(Prefs.replyOnce && Prefs.repliedContacts.any { title.equals(it, true) }) && dayCountOk(title)
        if (intendAuto) autoPending[msgKey] = System.currentTimeMillis()

        val key = sbn.key ?: title
        if (text == lastSentReply[key] || text == lastSentByTitle[title] || wasSentRecently(title, text)) {
            pendingConfirm[title]?.let { if (it.text == text) it.latch.countDown() }  // LINE 已把回覆更新進通知＝真的送出了
            log("「$title」是剛送出的回覆（回聲），略過"); return
        }
        // 同一則訊息的重複通知才略過；客人「再傳一次同一句話」是新訊息，要照回
        val now0 = System.currentTimeMillis()
        val prevH = lastHandled[key]
        if (prevH != null && prevH.text == text) {
            val same = if (msgTime > 0 && prevH.msgTime > 0) msgTime == prevH.msgTime
                       else now0 - prevH.at < SAME_MSG_WINDOW_MS
            if (same) { log("「$title」同一則訊息的重複通知，略過"); return }
        }
        lastHandled[key] = Handled(text, msgTime, now0)
        val now = System.currentTimeMillis()
        // 客人連續傳好幾句：不要丟掉後面那句，等間隔到了再處理
        val waitMore = (Prefs.delaySec * 1000L - (now - (lastReplyAt[key] ?: 0))).coerceAtLeast(0L)

        // 同一則訊息 LINE 常發兩個通知（有鈕／沒鈕）：合併成一次處理，只問一次 AI，
        // 回覆鈕記下來給處理中的那一個用（不管哪個先到都能自動送出）
        // 判斷是不是「同一則」：兩邊都有 LINE 訊息時間就比時間；沒有就看是不是幾秒內一起到
        val prev = inFlight[msgKey]
        val twin = prev != null && (
            if (msgTime > 0 && prev.msgTime > 0) msgTime == prev.msgTime
            else now - prev.at < TWIN_WINDOW_MS)
        if (twin) {
            if (action != null) actionByMsg[msgKey] = action
            if (openIntent != null) openByMsg.putIfAbsent(msgKey, openIntent)
            log("「$title」同一則的第二個通知，合併處理" + if (action != null) "（已取得回覆鈕）" else ""); return
        }
        prune(now)
        // 新的一則（就算文字跟上一則一樣）：清掉上一則留下的回覆鈕，避免用到已失效的
        actionByMsg.remove(msgKey); openByMsg.remove(msgKey)
        if (action != null) actionByMsg[msgKey] = action
        if (openIntent != null) openByMsg[msgKey] = openIntent
        inFlight[msgKey] = InFlight(now, msgTime)
        latestAt[title] = now

        log("收到「$title」：$text → 處理中…")
        val job: (() -> Unit) -> Unit = if (GDrive.yieldToPc && GDrive.signedIn(this)) App::bgWait else App::bg
        job {
            // 決策模型分流（Gemini Decision 2）：先快速分類；失敗回 null → 照原本關鍵字與流程
            val dec = Decision.classify(text)
            val decUrgent = dec != null && dec.urgentP >= Decision.urgentTh / 100.0
            val decSkip = dec != null && (dec.top.name == "廣告" || !Ai.isAsking(text)) && !decUrgent && !urgentHit && dec.sure &&
                dec.top.role == "skip" && dec.topP >= Decision.skipTh / 100.0
            if (dec != null) {
                MsgStore.tag(this, title, text, dec.label())
                log("「$title」分流：${dec.label()}（${dec.ms} 毫秒）" +
                    when { decUrgent -> " → 急件"; decSkip -> " → 略過"; !dec.sure -> " → 沒把握，照原流程"; else -> "" })
            }
            if (decUrgent && !urgentHit) postUrgent(this, title, text, open0(msgKey, openIntent))
            // 急件不等，馬上處理
            if (!decUrgent) try { Thread.sleep(Prefs.delaySec * 1000L + waitMore) } catch (_: Exception) {}
            if (!Prefs.enabled) return@job

            // 安靜期：已經轉真人的對話，AI 先不插話（你在接手）
            Prefs.mutedMap()[title]?.let { until ->
                val left = ((until - System.currentTimeMillis()) / 60_000L + 1).coerceAtLeast(1)
                log("「$title」真人接手中（還有約 $left 分鐘），AI 不插話"); return@job
            }

            // 和電腦版分工：電腦先回，等不到才由手機補位
            var pcDraftOnly = false
            when (waitPc(title, text, now)) {
                GDrive.Pc.NONE -> {}
                GDrive.Pc.DONE -> { log("🖥️「$title」電腦版已經處理，手機不回"); FollowUp.done(title); return@job }
                GDrive.Pc.HANDOFF -> { postHandoff(this, title, text, "電腦版判斷要你親自回", open0(msgKey, openIntent)); return@job }
                GDrive.Pc.SUPERSEDED -> { log("「$title」又傳了新訊息，併到新的那則一起處理"); return@job }
                GDrive.Pc.DRAFT -> { pcDraftOnly = true; log("🖥️「$title」電腦版留給你決定，手機只擬稿") }
                GDrive.Pc.UNKNOWN -> { pcDraftOnly = true; log("☁️ 查不到電腦版狀態，「$title」先只擬稿，避免重複回") }
                GDrive.Pc.TAKEOVER -> log("📱 電腦版沒有回「$title」，由手機補位")
            }

            // 交給你處理：找真人、抱怨、議價、退款、取消這類，不自動回，改通知本人（最優先，外出模式也一樣）
            var ackText: String? = null
            Triage.handoffKeyword(text)?.let { kw ->
                postHandoff(this, title, text, "關鍵字「$kw」", open0(msgKey, openIntent))
                ackText = handoffAckOrNull() ?: return@job
            }

            // 新朋友歡迎語：第一次遇到這個對話 → 先回歡迎語（之後正常流程）
            val isNew = title !in Prefs.knownContacts
            if (isNew) Prefs.knownContacts = Prefs.knownContacts + title
            var fromAi = false  // 這次回覆是不是 AI 寫的（只有 AI 寫的才做安全檢查）
            val base: String = when {
                // 轉真人：先回客人一句「已通知師傅」
                ackText != null -> { log("「$title」轉真人 → 先回「$ackText」"); ackText!! }
                // 外出/忙碌模式最優先：一律回固定訊息
                Prefs.awayEnabled && Prefs.awayText.isNotBlank() -> {
                    log("外出模式 →「${Prefs.awayText}」"); Prefs.awayText
                }
                decSkip && matchKeyword(text) == null -> {
                    log("「$title」分流判斷為「${dec!!.top.name}」，略過不回（未送 AI）"); return@job
                }
                Prefs.welcomeEnabled && isNew && Prefs.welcomeText.isNotBlank() -> {
                    log("新朋友「$title」→ 歡迎語"); Prefs.welcomeText
                }
                else -> {
                    // B：關鍵字優先（命中可免 AI）
                    val kw = matchKeyword(text)
                    if (kw != null && Prefs.keywordSkipAi) {
                        log("關鍵字命中 →「$kw」"); kw
                    } else run h@{
                        // 智慧過濾：先在手機上判斷要不要回，不用回的就不送 AI（省額度）
                        val v = Triage.judge(this, text, urgentHit || decUrgent)
                        if (v.by.isNotEmpty() && v.label.isNotEmpty())
                            log("「$title」「${text.take(20)}」分類：${v.label}（${v.by}）→ ${if (v.handoff) "交給你" else if (v.skip) "不回" else "要回"}")
                        if (v.handoff) {
                            postHandoff(this, title, text, "${v.by}判斷：${v.label}", open0(msgKey, openIntent))
                            val ack = handoffAckOrNull() ?: return@job
                            log("「$title」轉真人 → 先回「$ack」")
                            return@h ack
                        }
                        if (v.skip) {
                            if (kw != null) { log("過濾判斷不用回，但有關鍵字 →「$kw」") }
                            else { log("「$title」判斷不需回覆，略過（未送 AI）"); return@job }
                        }
                        val ai = if (v.skip && kw != null) kw else Ai.reply(text, title, buildHistory(this, title, text)).getOrElse { log("AI 失敗：${it.message}"); return@job }
                        if (ai.isBlank()) {
                            if (kw != null) kw else {
                                if (Ai.isAsking(text)) postHandoff(this, title, text, "AI 不知道怎麼回", open0(msgKey, openIntent))
                                else log("「$title」AI 判斷不回(空回覆)")
                                return@job
                            }
                        } else { if (!(v.skip && kw != null)) fromAi = true; ai }
                    }
                }
            }
            val ans = applyVars(base, title)  // 變數替換 {名字}{時間}

            // 回覆鈕：自己的 → 同一則另一個通知的 → 同對話最近的通知裡的
            val act: Notification.Action? = action ?: actionByMsg[msgKey]
                ?: findActiveAction(title)?.also { log("「$title」這個通知沒回覆鈕，改用同對話較新的回覆鈕") }
            val open: PendingIntent? = openIntent ?: openByMsg[msgKey]

            // C/D：是否允許自動送出
            val windowOk = inAutoWindow()
            val alreadyOnce = Prefs.replyOnce && Prefs.repliedContacts.any { title.equals(it, true) }
            val dayOk = dayCountOk(title)  // 每日每人上限
            val a11yReady = Prefs.a11yFallback && (LineA11y.isOn() || (Prefs.shizukuBoost && Shz.ready()))
            // 安全檢查（寫死在程式裡）：有疑慮的 AI 回覆，就算全自動也改擬稿給你看
            val guardWhy: String? = when {
                !Prefs.autoSend -> null
                fromAi && Prefs.replyGuard -> ReplyGuard.check(ans) ?: Agreement.check(ans, ChatLog.load(this, title), Prefs.persona)
                else -> null
            } ?: if (Prefs.autoSend && Prefs.loopGuard) when {
                fromAi && ans == lastSentByTitle[title] -> "AI 回得跟上一句一模一樣，疑似卡住"
                contactRecent(title) >= LOOP_MAX -> "${LOOP_WINDOW_MS / 60000} 分鐘內已自動回對方 $LOOP_MAX 次，疑似跟機器人互回"
                else -> null
            } else null
            val autoAllowed = Prefs.autoSend && !pcDraftOnly && (act != null || a11yReady) && windowOk && !alreadyOnce && dayOk && guardWhy == null

            if (autoAllowed) {
                // E：安全煞車（短時間自動回太多次 → 疑似迴圈，切回擬稿保護 LINE）
                if (Prefs.safetyBrake && recentReplies() >= BRAKE_MAX) {
                    Prefs.autoSend = false
                    log("⚠️ 短時間自動回太多次，已自動切回擬稿保護 LINE")
                    deliverDraft(this, title, text, ans, act, open)
                    return@job
                }
                // 先記住要送的內容：LINE 送出後會把這句更新到通知（回聲），用來確認真的有送到
                lastSentReply[key] = ans
                lastSentByTitle[title] = ans
                rememberSent(title, ans)
                var confirmed = false
                var via = ""
                var why = ""
                if (act != null) {
                    val latch = java.util.concurrent.CountDownLatch(1)
                    pendingConfirm[title] = Confirm(ans, latch)
                    val ok = fireReply(this, act, ans)
                    // 不要馬上清 LINE 的通知：LINE 可能還在處理這次回覆，清掉會讓訊息送不出去
                    confirmed = ok && latch.await(CONFIRM_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                    pendingConfirm.remove(title)
                    if (confirmed) via = "LINE 已確認送出"
                    else why = if (!ok) "按回覆鈕失敗" else "${CONFIRM_MS / 1000} 秒內 LINE 沒確認"
                } else why = "沒有回覆鈕"
                // 備援：用無障礙打開對話、打字、按傳送
                if (!confirmed && a11yReady) {
                    log("「$title」$why，改用無障礙開對話送出…")
                    // Shizuku 加強：無障礙被關就自動打開；螢幕關著／滑動鎖就叫醒解開
                    var wokeByUs = false
                    if (Prefs.shizukuBoost && Shz.ready()) {
                        Shz.ensureA11y(this)
                        wokeByUs = Shz.wakeAndUnlock(this)
                    }
                    val o = LineA11y.send(title, ans, open)
                    if (wokeByUs) { try { Thread.sleep(500) } catch (_: Exception) {}; Shz.sleepScreen() }
                    when (o.result) {
                        LineA11y.Result.SENT -> { confirmed = true; via = "用無障礙送出" }
                        LineA11y.Result.ALREADY -> { confirmed = true; via = "這句已經在對話裡了，不重送" }
                        LineA11y.Result.FAIL -> why += "；無障礙備援失敗：${o.reason}"
                    }
                }
                lastReplyAt[key] = System.currentTimeMillis()
                if (confirmed) {
                    autoFired[msgKey] = System.currentTimeMillis()
                    replyTimes.addFirst(System.currentTimeMillis())
                    contactTimes.getOrPut(title) { java.util.concurrent.ConcurrentLinkedDeque() }.addFirst(System.currentTimeMillis())
                    incDayCount(title)
                    if (Prefs.replyOnce) Prefs.repliedContacts = Prefs.repliedContacts + title
                    log("✓ 已自動回覆「$title」（$via）：$ans")
                    ChatLog.add(this, title, true, ans)
                    FollowUp.done(title)
                    // LINE 確認後再清掉這個對話的通知，讓下一句拿到全新的回覆鈕
                    App.bg {
                        try { Thread.sleep(1500) } catch (_: Exception) {}
                        runCatching {
                            activeNotifications?.filter { it.packageName == LINE_PKG &&
                                it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() == title }
                                ?.forEach { cancelNotification(it.key) }
                        }
                    }
                } else {
                    log("⚠️「$title」自動回覆沒送成功（$why），改通知你手動送：$ans")
                    postDraft(this, "$title（自動回覆可能沒送到 LINE）", ans, null, open)
                }
            } else {
                when {
                    guardWhy != null -> log("🛡️「$title」$guardWhy → 改擬稿，請你確認再送")
                    Prefs.autoSend && !windowOk -> log("「$title」非自動時段，改擬稿")
                    Prefs.autoSend && alreadyOnce -> log("「$title」已自動回過一次，改擬稿交給你")
                    Prefs.autoSend && !dayOk -> log("「$title」今天已達自動回上限，改擬稿")
                    Prefs.autoSend && act == null -> log("「$title」找不到回覆鈕（無障礙備援沒開），改擬稿")
                }
                deliverDraft(this, title, text, ans, act, open)
            }
        }
    }

    /** 等電腦版處理；等待時請系統不要讓 CPU 睡著，不然螢幕關著會等很久。 */
    private fun waitPc(title: String, text: String, at: Long): GDrive.Pc {
        if (!GDrive.yieldToPc || !GDrive.signedIn(this)) return GDrive.Pc.NONE
        val wl = runCatching {
            getSystemService(android.os.PowerManager::class.java)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "lineai:waitpc").apply { acquire((GDrive.pcWaitSec + 60) * 1000L) }
        }.getOrNull()
        return try { GDrive.waitForPc(this, title, text, at) { (latestAt[title] ?: at) > at } }
        catch (e: Exception) { log("等電腦版時出錯：${e.message}"); GDrive.Pc.UNKNOWN }
        finally { runCatching { if (wl?.isHeld == true) wl.release() } }
    }

    /** 從通知列找同一個對話、2 分鐘內的 LINE 通知裡的回覆鈕（取最新的）。 */
    private fun findActiveAction(title: String): Notification.Action? = runCatching {
        val since = System.currentTimeMillis() - 120_000L
        activeNotifications?.asSequence()
            ?.filter { it.packageName == LINE_PKG && it.postTime >= since }
            ?.filter { it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() == title }
            ?.sortedByDescending { it.postTime }
            ?.mapNotNull { s -> s.notification.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() } }
            ?.firstOrNull()
    }.getOrNull()

    /** 清掉過期的合併紀錄，避免越存越多。 */
    private fun prune(now: Long) {
        if (inFlight.size < 100) return
        inFlight.entries.removeIf { now - it.value.at > 120_000L }
        actionByMsg.keys.retainAll(inFlight.keys); openByMsg.keys.retainAll(inFlight.keys)
    }

    /** 對話通知裡最新一則訊息：文字＋訊息時間。 */
    private fun latestMessage(ex: Bundle): Pair<String, Long>? {
        val arr = ex.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
        val last = arr.lastOrNull() as? Bundle ?: return null
        val t = last.getCharSequence("text")?.toString()?.trim() ?: return null
        return t to last.getLong("time", 0L)
    }

    /**
     * B：關鍵字比對。規則每行「關鍵字=回覆」，關鍵字可逗號多個。
     * 可在關鍵字前加模式標記：[完全] 完全相符、[開頭] 開頭符合、[任意] 任何訊息都回（放最後一行）；無標記＝包含。
     */
    private fun matchKeyword(text: String): String? {
        if (!Prefs.keywordEnabled) return null
        for (raw in Prefs.keywordRules.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val i = line.indexOf('=')
            if (i < 0) continue
            var left = line.substring(0, i).trim()
            val reply = line.substring(i + 1).trim()
            if (reply.isEmpty()) continue
            var mode = 0  // 0 包含 1 完全 2 開頭 3 任意
            when {
                left.startsWith("[任意]") -> { mode = 3 }
                left.startsWith("[完全]") -> { mode = 1; left = left.removePrefix("[完全]").trim() }
                left.startsWith("[開頭]") -> { mode = 2; left = left.removePrefix("[開頭]").trim() }
            }
            if (mode == 3) return reply
            val kws = left.split('，', ',').map { it.trim() }.filter { it.isNotEmpty() }
            if (kws.isEmpty()) continue
            val hit = when (mode) {
                1 -> kws.any { text.equals(it, true) }
                2 -> kws.any { text.startsWith(it, true) }
                else -> kws.any { text.contains(it, true) }
            }
            if (hit) return reply
        }
        return null
    }

    /** 回覆裡的變數替換：{名字}{name}=對方暱稱、{時間}{time}=現在時間、{日期}{date}=今天。 */
    private fun applyVars(s: String, sender: String): String {
        val c = java.util.Calendar.getInstance()
        val hm = String.format("%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE))
        val ymd = String.format("%d/%02d/%02d", c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH) + 1, c.get(java.util.Calendar.DAY_OF_MONTH))
        return s.replace("{名字}", sender).replace("{name}", sender)
            .replace("{時間}", hm).replace("{time}", hm)
            .replace("{日期}", ymd).replace("{date}", ymd)
    }

    /** 前後文：優先用匯入的 LINE 聊天記錄，再補上通知欄抓到的近期訊息。 */
    /** 這位聯絡人以前的對話：最近幾則＋跟這次問題有關的更早片段。 */
    private fun buildHistory(ctx: android.content.Context, sender: String, text: String): String {
        if (!Prefs.useContext) return ""
        val budget = if (Prefs.aiMode.startsWith("local")) 900 else 3000
        val old = CtxStore.get(ctx, sender)   // 舊版匯入的前後文
        val h = ChatLog.pick(ctx, sender, text, budget)
        return listOf(old.takeLast((budget - h.length).coerceAtLeast(0)), h).filter { it.isNotBlank() }.joinToString("\n")
    }

    /** 急件關鍵字比對。 */
    private fun matchUrgent(text: String): Boolean {
        val kws = Prefs.urgentKeywords.split('，', ',', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        return kws.any { text.contains(it, true) }
    }

    /** C：現在是否在「可自動送出」的時段（支援跨午夜）。 */
    private fun inAutoWindow(): Boolean {
        if (!Prefs.hoursEnabled) return true
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val s = Prefs.hoursStart; val e = Prefs.hoursEnd
        return if (s <= e) h in s until e else (h >= s || h < e)
    }

    /** 這則訊息(標題+內文)最近是否已被標記/送出（用於雙通知去重）。 */
    private fun recentMsg(m: java.util.concurrent.ConcurrentHashMap<String, Long>, k: String): Boolean {
        val t = m[k] ?: return false
        return System.currentTimeMillis() - t < MSG_DEDUP_MS
    }

    private fun handoffAckOrNull(): String? =
        if (Prefs.handoffAck && Prefs.handoffAckText.isNotBlank()) Prefs.handoffAckText else null

    private fun open0(msgKey: String, own: PendingIntent?): PendingIntent? = own ?: openByMsg[msgKey]

    /** 防互回：最近 LOOP_WINDOW_MS 內自動回這個人的次數。 */
    private fun contactRecent(title: String): Int {
        val q = contactTimes[title] ?: return 0
        val now = System.currentTimeMillis()
        while (q.isNotEmpty() && now - (q.peekLast() ?: now) > LOOP_WINDOW_MS) q.pollLast()
        return q.size
    }

    /** 交給你：不自動回，發一則高優先通知請本人處理。 */
    private fun postHandoff(ctx: android.content.Context, sender: String, text: String, why: String, open: PendingIntent?) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_HANDOFF) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_HANDOFF, "交給你處理", NotificationManager.IMPORTANCE_HIGH))
        val b = Notification.Builder(ctx, CHANNEL_HANDOFF)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("🙋 請親自回覆：$sender")
            .setContentText(text)
            .setAutoCancel(true)
        val mins = Prefs.handoffMinutes
        val quiet = if (mins > 0) { Prefs.mute(sender, mins); "，AI 對他先安靜 $mins 分鐘" } else ""
        b.setStyle(Notification.BigTextStyle().bigText("$text\n\n（$why，AI 沒有自動回$quiet）"))
        if (mins > 0) {
            val nid = 910000 + (sender.hashCode() and 0xffff)
            val resume = PendingIntent.getBroadcast(ctx, nid,
                Intent(ctx, ReplyReceiver::class.java).setAction("unmute").putExtra("title", sender).putExtra("nid", nid),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(null, "我回完了，恢復 AI", resume).build())
        }
        if (open != null) b.setContentIntent(open)
        nm.notify(910000 + (sender.hashCode() and 0xffff), b.build())
        log("🙋「$sender」要你親自處理（$why），不自動回$quiet")
        FollowUp.add(sender, "要你親自回", text)
    }

    /** E：最近 60 秒內自動送出的次數。 */
    private fun recentReplies(): Int {
        val now = System.currentTimeMillis()
        while (replyTimes.isNotEmpty() && now - (replyTimes.peekLast() ?: now) > 60_000L) replyTimes.pollLast()
        return replyTimes.size
    }

    private fun today(): String =
        java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
    private fun rollDay() { val t = today(); if (t != dayKey) { dayKey = t; dayCount.clear() } }
    private fun dayCountOk(sender: String): Boolean { rollDay(); return (dayCount[sender] ?: 0) < Prefs.maxPerContactPerDay }
    private fun incDayCount(sender: String) { rollDay(); dayCount[sender] = (dayCount[sender] ?: 0) + 1 }

    /** 急件提醒：另外發一則高優先通知給本人。 */
    private fun postUrgent(ctx: android.content.Context, sender: String, text: String, open: PendingIntent?) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_URGENT) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_URGENT, "急件提醒", NotificationManager.IMPORTANCE_HIGH))
        val b = Notification.Builder(ctx, CHANNEL_URGENT)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("⚠️ 急件：$sender")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
        if (open != null) b.setContentIntent(open)
        nm.notify(900000 + (sender.hashCode() and 0xffff), b.build())
        log("⚠️ 急件提醒：$sender")
        FollowUp.add(sender, "急件", text)
    }

    private fun toast(s: String) = App.ui {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val LINE_PKG = "jp.naver.line.android"
        const val CHANNEL = "lineai_draft"
        @Volatile var connected = false
        private class Handled(val text: String, val msgTime: Long, val at: Long)
        private val lastHandled = ConcurrentHashMap<String, Handled>()
        private const val SAME_MSG_WINDOW_MS = 60_000L  // 沒有訊息時間可比時，60 秒內同一句才當重複
        private val latestAt = ConcurrentHashMap<String, Long>()  // 每個人最新一則訊息到達的時間
        private val lastReplyAt = ConcurrentHashMap<String, Long>()
        private val lastSentReply = ConcurrentHashMap<String, String>()  // 每個通知最後一次自動送出的內容
        private val lastSentByTitle = ConcurrentHashMap<String, String>()  // 每個對話（名稱）最後一次自動送出的內容
        // 每個對話最近送出的幾句（10 分鐘內）：LINE 回聲晚到、中間又送了別句時，還是認得出是自己的回覆
        private val sentRecent = ConcurrentHashMap<String, java.util.concurrent.ConcurrentLinkedDeque<Pair<String, Long>>>()
        private fun rememberSent(title: String, text: String) {
            val q = sentRecent.getOrPut(title) { java.util.concurrent.ConcurrentLinkedDeque() }
            q.addFirst(text to System.currentTimeMillis())
            while (q.size > 10) q.pollLast()
        }
        private fun wasSentRecently(title: String, text: String): Boolean {
            val since = System.currentTimeMillis() - 600_000L
            return sentRecent[title]?.any { it.first == text && it.second >= since } == true
        }
        private val replyTimes = java.util.concurrent.ConcurrentLinkedDeque<Long>()  // E：自動送出時間戳
        private const val BRAKE_MAX = 6  // 60 秒內自動送出超過此數 → 觸發安全煞車
        const val CHANNEL_URGENT = "lineai_urgent"
        const val CHANNEL_HANDOFF = "lineai_handoff"
        private val contactTimes = ConcurrentHashMap<String, java.util.concurrent.ConcurrentLinkedDeque<Long>>()  // 每人自動送出時間
        private const val LOOP_MAX = 5                 // 防互回：時間窗內同一人最多自動回幾次
        private const val LOOP_WINDOW_MS = 180_000L    // 防互回：3 分鐘
        private var dayKey = ""  // 每日計數的日期
        private val dayCount = ConcurrentHashMap<String, Int>()  // 每人今日自動回次數
        private val autoPending = ConcurrentHashMap<String, Long>()  // (標題+內文) → 準備自動送出的時間
        private val autoFired = ConcurrentHashMap<String, Long>()    // (標題+內文) → 已自動送出的時間
        private const val MSG_DEDUP_MS = 20_000L  // 同訊息雙通知去重的時間窗
        private class Confirm(val text: String, val latch: java.util.concurrent.CountDownLatch)
        private val pendingConfirm = ConcurrentHashMap<String, Confirm>()  // 對話名稱 → 等 LINE 確認的回覆
        private const val CONFIRM_MS = 10_000L
        private class InFlight(val at: Long, val msgTime: Long)
        private val inFlight = ConcurrentHashMap<String, InFlight>()                // (標題+內文) → 開始處理時間、LINE 訊息時間
        private const val TWIN_WINDOW_MS = 5_000L  // 沒有訊息時間可比時，5 秒內同名同句才當同一則的雙通知
        private val actionByMsg = ConcurrentHashMap<String, Notification.Action>()  // (標題+內文) → 回覆鈕
        private val openByMsg = ConcurrentHashMap<String, PendingIntent>()          // (標題+內文) → 開啟對話

        // 最近事件（除錯用）
        val events = java.util.concurrent.ConcurrentLinkedDeque<String>()
        private val tf = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
        private val otherPkgAt = ConcurrentHashMap<String, Long>()

        fun log(s: String) {
            events.addFirst(tf.format(java.util.Date()) + "  " + s)
            android.util.Log.i("LINEAI", s)
            while (events.size > 100) events.pollLast()
        }

        // 擬稿模式：暫存通知自帶的回覆動作，等使用者按「送出」再觸發
        val heldActions = ConcurrentHashMap<Int, Notification.Action>()
        val heldTexts = ConcurrentHashMap<Int, String>()
        val heldOpen = ConcurrentHashMap<Int, PendingIntent>()
        private var seq = 1000

        fun copyTo(ctx: Context, text: String) {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("reply", text))
        }

        /** 依設定選擇用懸浮視窗或通知顯示草稿。 */
        fun deliverDraft(ctx: Context, sender: String, incoming: String, draft: String,
                         action: Notification.Action?, openIntent: PendingIntent?) {
            FollowUp.add(sender, "AI 擬稿還沒送", incoming)
            if (Prefs.useOverlay && Overlay.canShow(ctx)) {
                Overlay.show(ctx, sender, incoming, draft, action, openIntent)
                log("已擬稿給「$sender」：$draft（看懸浮視窗）")
            } else {
                postDraft(ctx, sender, draft, action, openIntent)
                log("已擬稿給「$sender」：$draft（看通知）")
            }
        }

        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "AI 擬稿", NotificationManager.IMPORTANCE_HIGH)
                )
            }
        }

        /** 用通知自帶的 RemoteInput 把文字送出（不開 LINE）。 */
        fun fireReply(ctx: Context, action: Notification.Action, text: String): Boolean {
            val ris = action.remoteInputs ?: return false
            val intent = Intent()
            val bundle = Bundle()
            for (ri in ris) bundle.putCharSequence(ri.resultKey, text)
            RemoteInput.addResultsToIntent(ris, intent, bundle)
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
            return runCatching { action.actionIntent.send(ctx, 0, intent) }.isSuccess
        }

        /** 擬稿：發一則自家通知，顯示草稿，附「送出／略過」。無回覆鈕時送出＝複製並開啟 LINE。 */
        fun postDraft(ctx: Context, sender: String, draft: String, action: Notification.Action?, openIntent: PendingIntent?) {
            ensureChannel(ctx)
            val id = seq++
            if (action != null) heldActions[id] = action
            if (openIntent != null) heldOpen[id] = openIntent
            heldTexts[id] = draft
            val send = PendingIntent.getBroadcast(
                ctx, id, Intent(ctx, ReplyReceiver::class.java).putExtra("id", id).putExtra("title", sender).setAction("send"),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val skip = PendingIntent.getBroadcast(
                ctx, id + 100000, Intent(ctx, ReplyReceiver::class.java).putExtra("id", id).putExtra("title", sender).setAction("skip"),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val sendLabel = if (action != null) "送出" else "複製並開啟 LINE"
            val n = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_send)
                .setContentTitle("AI 擬稿給 $sender")
                .setContentText(draft)
                .setStyle(Notification.BigTextStyle().bigText(draft))
                .addAction(Notification.Action.Builder(null, sendLabel, send).build())
                .addAction(Notification.Action.Builder(null, "略過", skip).build())
                .setAutoCancel(true)
                .build()
            ctx.getSystemService(NotificationManager::class.java).notify(id, n)
        }
    }
}
