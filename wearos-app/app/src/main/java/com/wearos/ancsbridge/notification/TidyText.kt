package com.wearos.ancsbridge.notification

private const val LONGEST_LINK = 30

private val lineBreak = Regex("\r\n?|[\u2028\u2029]")
private val spaces = Regex("[\\p{Zs}\t]+")
private val blankLines = Regex("\n{3,}")

// 只取 ASCII：中文常直接接在網址後面，中間沒有空格。• 與 … 是遮住的驗證碼與被截斷的結尾
private val link = Regex("https?://[!-~•…]+", RegexOption.IGNORE_CASE)
private val siteName = Regex("[a-z0-9-]+(\\.[a-z0-9-]+)+")
private const val AFTER_LINK = ".,;:!?)]}'\">"

private val repeatedTitleEnd = Regex("^ ?(：|:(?!\\d))\\s*|^\n+")

/** 去掉多餘的空白、空行與看不見的字元，並把長網址縮短成網站名稱。段落之間保留一個空行。 */
internal fun tidyText(text: String): String =
    // U+FFFC 是 iPhone 用來代表圖片的字元，手錶會畫成方框
    link.replace(text.replace("\uFFFC", "")) { shortened(it.value) }
        .replace(lineBreak, "\n")
        .replace(spaces, " ")
        .lineSequence().joinToString("\n") { line -> line.trim { it.isWhitespace() || it in "\u200B\u200E\u200F\uFEFF" } }
        .replace(blankLines, "\n\n")
        .trim('\n')

/** 標題只有一行，換行會讓它只顯示前半段。 */
internal fun tidyTitle(title: String): String = tidyText(title).replace(Regex("\n+"), " ")

/** 有些 App 在內文開頭又寫一次寄件人，例如標題「小明」、內文「小明：到了」。 */
internal fun withoutRepeatedTitle(text: String, title: String): String {
    if (title.isEmpty() || !text.startsWith(title)) return text
    val rest = text.substring(title.length)
    val end = repeatedTitleEnd.find(rest) ?: return text
    return rest.substring(end.range.last + 1).ifEmpty { text }
}

/**
 * 留下的必須是真正會連到的網站：`https://google.com@evil.example` 連到的是 evil.example，
 * 而瀏覽器把反斜線當成斜線。看不出網站時保留原文。
 */
private fun shortened(url: String): String {
    val address = url.trimEnd { it in AFTER_LINK }
    if (address.length <= LONGEST_LINK) return url
    val site = address.substringAfter("://").takeWhile { it !in "/\\?#" }
        .substringAfterLast('@').substringBefore(':').lowercase()
    if (!siteName.matches(site)) return url
    return site.removePrefix("www.") + "/…" + url.substring(address.length)
}
