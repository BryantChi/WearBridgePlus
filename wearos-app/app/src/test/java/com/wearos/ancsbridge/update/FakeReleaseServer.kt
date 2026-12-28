package com.wearos.ancsbridge.update

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.concurrent.thread

/** 真的會回應 HTTP 的小伺服器，用來測斷線續傳與檔案損壞，不連外部網路。 */
class FakeReleaseServer : AutoCloseable {

    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val root = "http://127.0.0.1:${socket.localPort}"
    val apk = ByteArray(300_000) { (it % 251).toByte() }

    /** 發布中的版本；null 代表還沒有發布過。 */
    var tag: String? = "v99.0.0"
    var sha256 = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }

    /** 有些 Wi-Fi 會先跳出登入頁，連線成功但收到的不是發布資訊。 */
    var loginPage = false

    /** 前幾次下載傳到一半就斷線。 */
    var brokenDownloads = 0
    /** 下載時只回應標頭，沒有內容。 */
    var emptyDownloads = false
    val requests = mutableListOf<String>()

    val client = ReleaseServer("$root/latest", "$root/download/")

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) runCatching { socket.accept().use(::answer) }
        }
    }

    private fun answer(client: Socket) {
        val lines = client.getInputStream().bufferedReader().let { reader ->
            generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        }
        val from = lines.firstOrNull { it.startsWith("Range:", ignoreCase = true) }
            ?.substringAfter("bytes=")?.substringBefore("-")?.toInt()
        val path = lines.first().split(" ")[1]
        synchronized(requests) { requests += if (from == null) path else "$path from $from" }
        val out = client.getOutputStream()
        fun head(status: String, size: Int) =
            out.write("HTTP/1.1 $status\r\nContent-Length: $size\r\nConnection: close\r\n\r\n".toByteArray())
        when {
            path == "/latest" && tag != null -> (if (loginPage) "<html>" else release()).toByteArray().let {
                head("200 OK", it.size)
                out.write(it)
            }
            path.startsWith("/download/") -> {
                val rest = if (emptyDownloads) ByteArray(0) else apk.copyOfRange(from ?: 0, apk.size)
                head(if (from == null) "200 OK" else "206 Partial Content", rest.size)
                if (brokenDownloads-- > 0) out.write(rest, 0, rest.size / 2) else out.write(rest)
            }
            else -> head("404 Not Found", 0)
        }
        out.flush()
    }

    private fun release() = """{"tag_name":"$tag","body":"修正配對問題","assets":[
        {"name":"WearBridgePlus-debug.apk","size":1,"browser_download_url":"$root/download/debug.apk"},
        {"name":"WearBridgePlus.apk","size":${apk.size},"digest":"sha256:$sha256","browser_download_url":"$root/download/app.apk"}]}"""

    override fun close() = socket.close()
}
