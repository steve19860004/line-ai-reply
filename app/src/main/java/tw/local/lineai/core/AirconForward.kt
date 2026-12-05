package tw.local.lineai.core

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * 讓「冷氣師傅助手」（tw.local.aircon）讀訊息備份裡看起來像冷氣報修的 LINE 訊息。
 * 三道限制：使用者在 ⑦ 打開開關、呼叫的 App 必須是 tw.local.aircon、只回傳含報修關鍵字的訊息。
 * 唯讀，不能新增、修改或刪除。
 * 網址：content://tw.local.lineai.repairmsgs/messages
 */
object AirconForward {
    const val PKG = "tw.local.aircon"
    private val REPAIR = Regex("冷氣|空調|冷媒|室外機|室內機|壓縮機|不冷|不涼|滴水|漏水|清洗|保養|安裝|移機|拆機|故障|維修|跳電|異音|怪聲|閃燈|錯誤碼|代碼|分離式|窗型|吊隱")

    fun looksRepair(text: String) = REPAIR.containsMatchIn(text)

    fun installed(ctx: Context) = try { ctx.packageManager.getPackageInfo(PKG, 0); true } catch (_: Exception) { false }

    // Provider 可能比 Application.onCreate 先跑，所以直接讀 SharedPreferences，不經過 Prefs.init
    fun enabled(ctx: Context) = ctx.getSharedPreferences("lineai", Context.MODE_PRIVATE).getBoolean("forward_aircon", false)
}

class RepairMsgProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val ctx = context ?: return null
        if (callingPackage != AirconForward.PKG && callingPackage != ctx.packageName) throw SecurityException("只開放給冷氣師傅助手")
        val c = MatrixCursor(arrayOf("time", "sender", "text"))
        if (!AirconForward.enabled(ctx)) return c
        val since = uri.getQueryParameter("since")?.toLongOrNull() ?: 0L
        for (m in MsgStore.recent(ctx, 500)) {
            if (m.time <= since || !AirconForward.looksRepair(m.text)) continue
            c.addRow(arrayOf<Any>(m.time, m.sender, m.text))
        }
        return c
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
