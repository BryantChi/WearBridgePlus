package com.wearos.ancsbridge.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 通知內容、來電者、裝置名稱與藍牙位址都不得寫進 Logcat：
 * 接上 adb 或產生 bug report 的人都讀得到。
 * 這裡直接掃描原始碼，新增的 Log 只要帶入這些變數，測試就會失敗。
 */
class LogPrivacyTest {

    private val sensitive = Regex(
        """\$\{?[A-Za-z0-9_.?!: ()]*(title|message|subtitle|callerName|payload|replyText|""" +
            """\bvalue\b(?!\.size)|\bname\b|displayName|advertisedName|address)""",
        RegexOption.IGNORE_CASE
    )
    // e.message 是例外訊息，不是通知內容
    private val allowed = Regex("""\$\{e\.message}""")

    private fun logCalls(source: String): List<String> =
        Regex("""Log\.[vdiwe]\(""").findAll(source).map { start ->
            var depth = 0
            var end = start.range.last
            while (end < source.length) {
                if (source[end] == '(') depth++
                if (source[end] == ')' && --depth == 0) break
                end++
            }
            source.substring(start.range.first, end + 1)
        }.toList()

    @Test
    fun `no log call contains notification content or device identity`() {
        val root = File("src/main/java")
        val files = root.walk().filter { it.extension == "kt" }.toList()
        assertTrue("source not found from ${File("").absolutePath}", files.isNotEmpty())

        val offenders = files.flatMap { file ->
            logCalls(file.readText())
                .filter { sensitive.containsMatchIn(allowed.replace(it, "")) }
                .map { "${file.name}: ${it.replace(Regex("\\s+"), " ")}" }
        }
        assertEquals("", offenders.joinToString("\n"))
    }

    @Test
    fun `the scanner recognises a leaking log call`() {
        val leak = "Log.i(TAG, \"Notification complete: \${notification.title} - \${notification.message}\")"
        assertEquals(listOf(leak), logCalls("fun f() { $leak }").filter { sensitive.containsMatchIn(it) })
    }
}
