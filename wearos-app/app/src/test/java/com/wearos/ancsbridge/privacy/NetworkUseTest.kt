package com.wearos.ancsbridge.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 網路權限只為了檢查與下載新版本。通知、來電與健康資料的程式不得碰到網路，
 * 否則「資料只留在手錶和 iPhone」就不再成立。
 */
class NetworkUseTest {

    private val network = Regex("""java\.net\.|javax\.net\.|HttpURLConnection|android\.webkit|openConnection|okhttp|DownloadManager""")
    private val sources = File("src/main/java").walk().filter { it.extension == "kt" }.toList()

    @Test
    fun `only the updater uses the network`() {
        assertTrue(sources.isNotEmpty())
        val users = sources.filter { network.containsMatchIn(it.readText()) }.map { it.name }
        assertEquals(listOf("ReleaseServer.kt"), users)
    }

    @Test
    fun `the updater only talks to GitHub`() {
        val hosts = sources.flatMap { file -> Regex(""""https?://([^/"$]+)""").findAll(file.readText()).map { it.groupValues[1] } }
        assertEquals(setOf("api.github.com", "github.com"), hosts.toSet())
    }
}
