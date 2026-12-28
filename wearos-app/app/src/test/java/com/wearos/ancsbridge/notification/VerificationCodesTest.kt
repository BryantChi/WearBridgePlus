package com.wearos.ancsbridge.notification

import org.junit.Assert.assertEquals
import org.junit.Test

class VerificationCodesTest {

    private fun assertMasked(expected: String, text: String) = assertEquals(expected, VerificationCodes.mask(text))
    private fun assertUntouched(text: String) = assertEquals(text, VerificationCodes.mask(text))

    @Test
    fun `codes next to a verification keyword are masked`() {
        assertMasked("您的驗證碼為 ••••••，10 分鐘內有效", "您的驗證碼為 482913，10 分鐘內有效")
        assertMasked("【LINE】認證碼：••••", "【LINE】認證碼：8842")
        assertMasked("您的一次性密碼是••••••", "您的一次性密碼是482913")
        assertMasked("验证码•••••••", "验证码１２３４５６７")
        assertMasked("G-•••••• is your Google verification code.", "G-482913 is your Google verification code.")
        assertMasked("Your code is ••• •••", "Your code is 482 913")
        assertMasked("OTP: •••-•••", "OTP: 482-913")
        assertMasked("認証コード：••••••", "認証コード：482913")
    }

    /** 銀行簡訊常把 OTP 直接接在中文裡，中間沒有空格。 */
    @Test
    fun `codes in the wording banks and apps use are masked`() {
        assertMasked("您的OTP為••••••", "您的OTP為482913")
        assertMasked("網銀OTP密碼••••••，請勿告訴他人", "網銀OTP密碼482913，請勿告訴他人")
        assertMasked("簡訊密碼••••••", "簡訊密碼482913")
        assertMasked("認證號碼：••••••", "認證號碼：482913")
        assertMasked("您的登入代碼：••••••", "您的登入代碼：482913")
        assertMasked("安全碼 ••••••", "安全碼 482913")
        assertMasked("••• ••• is your Instagram code. Don't share it.", "482 913 is your Instagram code. Don't share it.")
        assertMasked("Use •••••• as your login code", "Use 482913 as your login code")
    }

    @Test
    fun `every code in the text is masked`() {
        assertMasked("驗證碼 •••• 或 ••••", "驗證碼 1234 或 5678")
    }

    @Test
    fun `ordinary messages with numbers are left alone`() {
        assertUntouched("明天 1830 在台北車站見")
        assertUntouched("訂單 20261228 已出貨")
        assertUntouched("消費 NT$12,000 元")
        assertUntouched("Meet at 1600 Amphitheatre")
        assertUntouched("驗證碼已過期，請重新申請")
        assertUntouched("股票代碼 2330 收盤 1105")
        assertUntouched("您的取貨代碼：482913")
        assertUntouched("刷卡 1,200 元，授權碼 482913")
        assertUntouched("Photoptic 2026 is open")
        assertUntouched("What is your postcode? We deliver to 10001")
        assertUntouched("SAVE is your promo code, valid until 2027")
        assertUntouched("")
    }

    @Test
    fun `amounts and phone numbers in a code message stay readable`() {
        assertMasked("驗證碼 ••••••，消費 $12,000 元", "驗證碼 482913，消費 $12,000 元")
        assertMasked("驗證碼 ••••••，客服 0800123456", "驗證碼 482913，客服 0800123456")
    }
}
