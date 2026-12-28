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
        assertUntouched("")
    }

    @Test
    fun `amounts and phone numbers in a code message stay readable`() {
        assertMasked("驗證碼 ••••••，消費 $12,000 元", "驗證碼 482913，消費 $12,000 元")
        assertMasked("驗證碼 ••••••，客服 0800123456", "驗證碼 482913，客服 0800123456")
    }
}
