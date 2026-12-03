package tw.local.lineai.core

/**
 * AI 回覆安全檢查（寫死在程式裡，不靠 AI 自己判斷）。
 * AI 產生的回覆如果提到金額、匯款／帳號、連結，或做出承諾（保證、打折、退款），
 * 就算開著「全自動送出」也改成擬稿，讓你看過再送。
 * 只檢查 AI 寫的回覆；你自己設定的關鍵字回覆、歡迎語、外出訊息不檢查。
 */
object ReplyGuard {

    private val MONEY = Regex("""(\d[\d,，.]*\s*(元|塊|圓|萬|千|百|k|K))|(NT\s*\$?\s*\d)|(\$\s*\d)|(新台幣|台幣)""")
    private val BANK = listOf("匯款", "轉帳", "帳號", "帳戶", "銀行", "刷卡", "付款", "訂金", "街口", "LINE Pay", "line pay")
    private val LINK = Regex("""(https?://|www\.|\.com|\.tw/|lin\.ee|bit\.ly)""", RegexOption.IGNORE_CASE)
    private val PROMISE = listOf("保證", "打折", "折扣", "優惠價", "退款", "退錢", "賠償", "免費")

    /** 有問題回原因（中文），沒問題回 null。 */
    fun check(reply: String): String? {
        if (MONEY.containsMatchIn(reply)) return "提到金額"
        BANK.firstOrNull { reply.contains(it, true) }?.let { return "提到「$it」" }
        if (LINK.containsMatchIn(reply)) return "含有連結"
        PROMISE.firstOrNull { reply.contains(it) }?.let { return "做出承諾「$it」" }
        return null
    }
}
