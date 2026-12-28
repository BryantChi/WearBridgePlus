package com.wearos.ancsbridge

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** 新增英文字串卻忘了翻譯，或翻譯漏掉 %1$s 之類的參數（執行時會閃退），都要在這裡擋下來。 */
class LocalizationTest {

    private fun strings(folder: String): Map<String, String> =
        Regex("""<string name="(\w+)"( translatable="false")?>(.*?)</string>""")
            .findAll(File("src/main/res/$folder/strings.xml").readText())
            .filter { it.groupValues[2].isEmpty() }
            .associate { it.groupValues[1] to it.groupValues[3] }

    private val english = strings("values")
    private val chinese = strings("values-zh-rTW")

    @Test
    fun `every string is translated`() = assertEquals(english.keys, chinese.keys)

    @Test
    fun `translations keep their parameters`() {
        fun parameters(text: String) = Regex("""%\d\$,?[sd]""").findAll(text).map { it.value }.sorted().toList()
        english.forEach { (name, text) ->
            assertEquals(name, parameters(text), parameters(chinese.getValue(name)))
        }
    }
}
