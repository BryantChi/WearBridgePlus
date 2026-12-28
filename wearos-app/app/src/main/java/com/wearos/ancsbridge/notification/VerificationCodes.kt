package com.wearos.ancsbridge.notification

/**
 * 遮住簡訊驗證碼。只有在文字提到「驗證碼」之類的字眼時才處理，
 * 否則一般訊息中的時間、訂單編號也會被遮掉。
 *
 * 限制：含英文字母的驗證碼（例如 A1B2C3）辨識不出來。
 */
object VerificationCodes {

    private val keyword = Regex(
        """驗證碼|验证码|認證碼|认证码|確認碼|确认码|校驗碼|校验码|動態密碼|动态密码|动态码|一次性密[碼码]|""" +
            """認証コード|確認コード|인증번호|""" +
            """\b(verification|security|login|sign-?in|confirmation|authentication|one-time|access)\s+(code|password|pin)\b|""" +
            """\bpasscode\b|\bOTP\b|\bcode\s*(is\b|:|：)""",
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
