package com.wearos.ancsbridge.notification

/**
 * 遮住簡訊驗證碼。只有在文字提到「驗證碼」之類的字眼時才處理，
 * 否則一般訊息中的時間、訂單編號也會被遮掉。
 *
 * 限制：含英文字母的驗證碼（例如 A1B2C3）辨識不出來。
 */
object VerificationCodes {

    // 不用 \b 判斷英文字的邊界：Android 把中文也算成文字，「您的OTP為」就會認不出來
    private const val START = "(?<![a-z])"
    private const val END = "(?![a-z])"
    private val keyword = Regex(
        """(驗證|验证|認證|认证)(碼|码|號碼|号码|代碼|代码)|確認碼|确认码|校驗碼|校验码|""" +
            """(登入|登录|安全|一次性)(碼|码|代碼|代码)|动态码|(動態|动态|簡訊|短信|一次性)密[碼码]|""" +
            """認証コード|確認コード|인증번호|""" +
            """$START(verification|security|login|sign-?in|confirmation|authentication|one-time|access)\s+(code|password|pin)$END|""" +
            """[0-9]\s+(is|as)\s+your\s.{0,30}${START}code$END|""" +
            """${START}passcode$END|${START}OTP$END|${START}code\s*(is$END|:|：)""",
        RegexOption.IGNORE_CASE
    )

    // 4 到 8 位數字，或中間有空格／連字號的 3+3 位。前後緊接數字、逗號、小數點或貨幣符號的是金額或電話。
    private const val DIGIT = "[0-9０-９]"
    private val code = Regex("""(?<![0-9０-９.,$])($DIGIT{3}[ -]$DIGIT{3}|$DIGIT{4,8})(?![0-9０-９]|[.,]$DIGIT)""")
    private val digit = Regex(DIGIT)

    /** [context] 是同一則通知的其他文字：關鍵字在標題、驗證碼在內文時也要能辨識。 */
    fun mask(text: String, context: String = ""): String {
        if (!keyword.containsMatchIn(text) && !keyword.containsMatchIn(context)) return text
        return code.replace(text) { digit.replace(it.value, "•") }
    }
}
