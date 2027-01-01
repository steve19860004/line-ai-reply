package tw.local.lineai.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import tw.local.lineai.App
import tw.local.lineai.ui.MainActivity

/**
 * 常駐保護：小米／vivo 等會在背景把 App 停掉，通知監聽和無障礙服務就跟著失效
 * （無障礙設定裡會顯示「這項服務發生異常／無法運作」）。
 * 開一個低調的常駐通知讓系統不要殺掉，並且每分鐘檢查一次：
 * 通知監聽斷了就要求重新連線；有 Shizuku 時，無障礙被關掉就自動打開。
 */
class KeepAlive : Service() {
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            App.bg { check(this@KeepAlive) }
            h.postDelayed(this, 60_000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, "常駐保護", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("LINE AI 回覆 運作中")
            .setContentText("避免系統在背景把自動回覆停掉，可在 App ① 關閉")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, n)
        }.onFailure { LineListener.log("常駐保護開不起來：${it.message?.take(60)}"); stopSelf(); return }
        h.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() { h.removeCallbacks(tick); super.onDestroy() }

    companion object {
        private const val CH = "lineai_keepalive"
        private const val ID = 4401

        fun isVendorStrict() = Build.MANUFACTURER.lowercase().let { m ->
            listOf("xiaomi", "redmi", "poco", "vivo", "iqoo", "oppo", "realme", "oneplus", "huawei", "honor").any { it in m }
        }

        fun sync(ctx: Context) {
            val i = Intent(ctx, KeepAlive::class.java)
            runCatching {
                if (Prefs.keepAlive && Prefs.enabled) ctx.startForegroundService(i) else ctx.stopService(i)
            }
        }

        private fun listenerAllowed(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.split(':').any { it.contains(ctx.packageName) }
        }

        private var missed = 0

        fun check(ctx: Context) {
            if (LineListener.connected) missed = 0
            val comp = ComponentName(ctx, LineListener::class.java)
            if (!LineListener.connected) {
                if (listenerAllowed(ctx)) {
                    runCatching { NotificationListenerService.requestRebind(comp) }
                    // requestRebind 對「系統以為還連著」的情況沒用；連續兩次檢查都沒連上，就把元件關掉再開
                    if (++missed >= 2) runCatching { tw.local.blackbox.Guard.rebindListener(ctx, LineListener::class.java) }
                }
                else if (Shz.ready()) Shz.exec("cmd notification allow_listener ${comp.flattenToString()}")
            }
            if (Prefs.a11yFallback && Prefs.shizukuBoost && Shz.ready() && !LineA11y.isOn()) Shz.ensureA11y(ctx)
            FollowUp.maybeSummary(ctx)
        }
    }
}
