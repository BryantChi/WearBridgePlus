package com.wearos.ancsbridge.ancs

/**
 * 解碼 ANCS 的 UTF-8 文字，並捨去結尾不完整的字元。
 *
 * ANCS 的長度上限以 byte 計算，而中文字佔 3 bytes、Emoji 佔 4 bytes，
 * 截斷點可能落在一個字的中間，直接解碼會在結尾出現「�」。
 */
internal fun decodeUtf8Prefix(bytes: ByteArray): String {
    var lead = bytes.size - 1
    // 往回找最後一個字的起始 byte（後續 byte 的格式都是 10xxxxxx，一個字最多 4 bytes）
    while (lead >= 0 && bytes.size - lead < 4 && (bytes[lead].toInt() and 0xC0) == 0x80) lead--
    if (lead < 0) return String(bytes, Charsets.UTF_8)

    val first = bytes[lead].toInt() and 0xFF
    val expected = when {
        first >= 0xF0 -> 4
        first >= 0xE0 -> 3
        first >= 0xC0 -> 2
        else -> 1
    }
    val end = if (bytes.size - lead < expected) lead else bytes.size
    return String(bytes, 0, end, Charsets.UTF_8)
}
