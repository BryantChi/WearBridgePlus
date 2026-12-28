package com.wearos.ancsbridge.update

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

private const val LATEST = "https://api.github.com/repos/BryantChi/WearBridgePlus/releases/latest"
private const val DOWNLOADS = "https://github.com/BryantChi/WearBridgePlus/releases/download/"
private const val TIMEOUT_MS = 30_000

/** 整個 App 只有這裡會用到網路，而且只連 GitHub（`NetworkUseTest` 會檢查）。 */
class ReleaseServer(private val latestUrl: String = LATEST, private val downloads: String = DOWNLOADS) {

    /** 最新的正式版本；還沒有發布過，或裡面沒有安裝檔時傳回 null。 */
    fun latest(): Release? = open(latestUrl).use { connection ->
        when (connection.responseCode) {
            HttpURLConnection.HTTP_OK -> parseRelease(connection.inputStream.reader().readText(), downloads)
            HttpURLConnection.HTTP_NOT_FOUND -> null
            else -> throw IOException("HTTP ${connection.responseCode}")
        }
    }

    /** 接著 [file] 已經有的部分繼續下載。中途斷線會拋出 [IOException]，收到的部分留在檔案裡。 */
    fun download(release: Release, file: File, onProgress: (received: Long) -> Unit) = open(release.url).use { connection ->
        if (file.length() > 0) connection.setRequestProperty("Range", "bytes=${file.length()}-")
        val resumed = when (connection.responseCode) {
            HttpURLConnection.HTTP_PARTIAL -> true
            HttpURLConnection.HTTP_OK -> false // 伺服器不支援續傳，從頭送來
            else -> throw IOException("HTTP ${connection.responseCode}")
        }
        var received = if (resumed) file.length() else 0
        FileOutputStream(file, resumed).use { out ->
            connection.inputStream.forEachBlock { buffer, count ->
                received += count
                // 比公布的還大就不是同一個檔案，不要讓它塞滿手錶
                if (received > release.size) throw IOException("larger than announced")
                out.write(buffer, 0, count)
                onProgress(received)
            }
        }
    }

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = TIMEOUT_MS
        readTimeout = TIMEOUT_MS
        // 預設值會帶上手錶型號與系統版本，沒有必要讓對方知道
        setRequestProperty("User-Agent", "WearBridgePlus")
    }

    private inline fun <T> HttpURLConnection.use(block: (HttpURLConnection) -> T): T = try {
        block(this)
    } finally {
        disconnect()
    }
}

/** 分段讀取，不必把整個安裝檔放進記憶體。 */
internal fun InputStream.forEachBlock(action: (buffer: ByteArray, count: Int) -> Unit) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = read(buffer)
        if (count < 0) return
        action(buffer, count)
    }
}
