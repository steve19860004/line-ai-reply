package tw.local.lineai

import android.app.Application
import android.os.Handler
import android.os.Looper
import tw.local.lineai.core.Prefs
import java.util.concurrent.Executors

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        Prefs.init(this)
        // 記下當掉的原因：下次打開 App 在 ① 顯示，方便回報（當掉會讓無障礙顯示「無法運作」）
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val time = java.text.SimpleDateFormat("MM/dd HH:mm:ss", java.util.Locale.TAIWAN).format(java.util.Date())
                Prefs.lastCrash = "$time（${t.name}）\n" + android.util.Log.getStackTraceString(e).take(1500)
            }
            prev?.uncaughtException(t, e)
        }
        // 不管是開機、鬧鐘還是別的 App 把這裡叫起來，都順便把常駐保護開回來
        tw.local.lineai.core.KeepAlive.sync(this)
    }
    companion object {
        lateinit var app: App; private set
        private val main = Handler(Looper.getMainLooper())
        private val pool = Executors.newFixedThreadPool(4)
        fun bg(block: () -> Unit) { pool.execute { runCatching(block) } }
        // 等電腦版處理時會卡住幾十秒，用另一組執行緒，免得很多人同時傳訊息時拖住其他工作
        private val waitPool = Executors.newFixedThreadPool(16)
        fun bgWait(block: () -> Unit) { waitPool.execute { runCatching(block) } }
        fun ui(block: () -> Unit) {
            main.post { runCatching(block).onFailure { tw.local.lineai.core.LineListener.log("畫面處理出錯：${it.message?.take(60)}") } }
        }
    }
}
