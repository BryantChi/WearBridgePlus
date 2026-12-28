package com.wearos.ancsbridge.notification

import org.junit.Assert.assertEquals
import org.junit.Test

/** 手錶一行大約 15 個中文字，多餘的空行和長網址會把真正的內容擠出畫面。 */
class TidyTextTest {

    @Test
    fun `extra blank lines and spaces are removed but paragraphs stay`() {
        assertEquals("第一段\n\n第二段 結尾", tidyText("\n  第一段  \r\n\n \n\n第二段   結尾\n\n"))
        assertEquals("一行\n下一行", tidyText("一行\n下一行"))
    }

    @Test
    fun `invisible marks around the text are removed`() {
        assertEquals("小明", tidyText("\u200E小明\u200B"))
        // 圖片在文字通知裡只剩一個替代字元，手錶會顯示成方框
        assertEquals("看這張", tidyText("\uFFFC看這張\uFFFC"))
    }

    @Test
    fun `an emoji made of several parts stays in one piece`() {
        assertEquals("👨‍👩‍👧 回家了", tidyText("👨‍👩‍👧 回家了"))
    }

    @Test
    fun `a long link is shortened to its site`() {
        assertEquals(
            "看這個 shopee.tw/… 很便宜",
            tidyText("看這個 https://www.shopee.tw/product/12345/67890?utm_source=line&x=1 很便宜")
        )
        assertEquals("（news.example.com/…）。", tidyText("（https://news.example.com/2026/12/28/a-very-long-title）。"))
        assertEquals("example.com/…這是中文", tidyText("https://example.com/aaaaaaaaaaaaaaaaaaaa這是中文"))
        assertEquals("example.com/….", tidyText("https://example.com/aaaaaaaaaaaaaaaaaaaaaaaaa."))
    }

    @Test
    fun `a short link is kept as it is`() {
        assertEquals("https://reurl.cc/abc123", tidyText("https://reurl.cc/abc123"))
    }

    /** 釣魚網址常把知名網站寫在前面。縮短後必須是真正會連到的網站，否則就是在幫忙騙人。 */
    @Test
    fun `a shortened link names the site it really opens`() {
        assertEquals("evil.example/…", tidyText("https://www.google.com@evil.example/login/aaaaaaaaaaaa"))
        assertEquals("evil.example/…", tidyText("https://a@b@evil.example/login/aaaaaaaaaaaaaaaaaa"))
        assertEquals("evil.example/…", tidyText("https://evil.example\\@www.google.com/aaaaaaaaaaaa"))
        assertEquals("google.com.evil.example/…", tidyText("https://google.com.evil.example/aaaaaaaaaaaa"))
    }

    @Test
    fun `a sender repeated at the start of the text is shown once`() {
        assertEquals("晚上吃什麼？", withoutRepeatedTitle("小明：晚上吃什麼？", "小明"))
        assertEquals("晚上吃什麼？", withoutRepeatedTitle("小明: 晚上吃什麼？", "小明"))
        assertEquals("今天放颱風假", withoutRepeatedTitle("中央社\n今天放颱風假", "中央社"))
    }

    @Test
    fun `text that only starts like the sender is left alone`() {
        assertEquals("小明天來", withoutRepeatedTitle("小明天來", "小明"))
        assertEquals("小明：", withoutRepeatedTitle("小明：", "小明"))
        assertEquals("小美：小明在嗎", withoutRepeatedTitle("小美：小明在嗎", "小明"))
        assertEquals("：）", withoutRepeatedTitle("：）", ""))
        assertEquals("時間不是寄件人", "12:30 開會", withoutRepeatedTitle("12:30 開會", "12"))
    }
}
