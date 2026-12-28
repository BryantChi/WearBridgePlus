package com.wearos.ancsbridge.update

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest

private const val MAX_FAILURES = 3
private const val RETRY_DELAY_MS = 3_000L

/** 把安裝檔下載到 [folder]，中斷後可以接著下載。 */
internal class ApkDownload(private val server: ReleaseServer, private val folder: File, private val io: CoroutineDispatcher) {

    /**
     * 手錶的 Wi-Fi 容易斷。只要還有進展就一直接著下載，連續幾次都收不到資料才放棄並拋出 [IOException]。
     *
     * @return 完整的安裝檔；內容和發布時不同就刪掉並傳回 null
     */
    suspend fun fetch(release: Release, onProgress: (percent: Int) -> Unit): File? = withContext(io) {
        val apk = File(folder, "${release.version}.apk")
        folder.mkdirs()
        folder.listFiles()?.filter { it != apk }?.forEach { it.delete() }
        var failures = 0
        while (apk.length() < release.size) {
            val before = apk.length()
            val error = try {
                server.download(release, apk) { received ->
                    ensureActive() // 讀取網路時不會自己發現工作已經被中止
                    onProgress((received * 100 / release.size).toInt())
                }
                null
            } catch (e: IOException) {
                e
            }
            if (apk.length() > before) {
                failures = 0
            } else {
                if (++failures == MAX_FAILURES) throw error ?: IOException("no data")
                delay(RETRY_DELAY_MS)
            }
        }
        if (apk.matches(release)) return@withContext apk
        apk.delete()
        null
    }

    suspend fun clear() = withContext(io) { deleteAll() }

    fun deleteAll() {
        folder.deleteRecursively()
    }

    private fun File.matches(release: Release): Boolean {
        if (length() != release.size) return false
        val expected = release.sha256 ?: return true
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { input -> input.forEachBlock { buffer, count -> digest.update(buffer, 0, count) } }
        return digest.digest().joinToString("") { "%02x".format(it) } == expected
    }
}
