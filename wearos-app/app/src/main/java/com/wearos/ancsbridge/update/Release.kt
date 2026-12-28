package com.wearos.ancsbridge.update

import org.json.JSONObject

/** 用數字逐段比較：照文字排的話 1.10 會排在 1.9 前面。 */
class AppVersion(private val numbers: List<Int>) : Comparable<AppVersion> {

    override fun compareTo(other: AppVersion): Int {
        for (i in 0 until maxOf(numbers.size, other.numbers.size)) {
            val difference = numbers.getOrElse(i) { 0 }.compareTo(other.numbers.getOrElse(i) { 0 })
            if (difference != 0) return difference
        }
        return 0
    }

    override fun toString() = numbers.joinToString(".")

    companion object {
        /** 接受 `v1.2.3` 與 `1.2.3`；看不懂的 Tag 一律當成沒有版本，不猜。 */
        fun parse(tag: String): AppVersion? =
            tag.removePrefix("v").split(".").map { it.toIntOrNull() ?: return null }.let(::AppVersion)
    }
}

/** 一個可以安裝的新版本。 */
data class Release(
    val version: AppVersion,
    val notes: String,
    val url: String,
    val size: Long,
    /** GitHub 計算的檔案雜湊值（檔案的指紋）；較舊的發布可能沒有。 */
    val sha256: String?
)

/** 更新說明太長時，在手錶上要捲很久。 */
private const val MAX_NOTES = 400

/**
 * 讀取 GitHub 的發布資訊。沒有可以安裝的檔案時傳回 null。
 *
 * @param downloads 只接受這個網址底下的檔案，發布資訊被竄改時才不會改去別的網站下載
 */
fun parseRelease(json: String, downloads: String): Release? {
    val release = JSONObject(json)
    val version = AppVersion.parse(release.getString("tag_name")) ?: return null
    val assets = release.getJSONArray("assets")
    val apk = (0 until assets.length()).map(assets::getJSONObject).firstOrNull {
        val name = it.getString("name")
        name.endsWith(".apk") && !name.endsWith("-debug.apk") && it.getString("browser_download_url").startsWith(downloads)
    } ?: return null
    return Release(
        version = version,
        notes = release.optString("body").trim().take(MAX_NOTES),
        url = apk.getString("browser_download_url"),
        size = apk.getLong("size"),
        sha256 = apk.optString("digest").substringAfter("sha256:", "").ifEmpty { null }
    )
}
