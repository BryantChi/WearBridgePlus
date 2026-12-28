package com.wearos.ancsbridge.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val DOWNLOADS = "https://github.com/someone/app/releases/download/"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReleaseTest {

    private fun release(tag: String, asset: String = "app.apk", url: String = "$DOWNLOADS$tag/$asset") = parseRelease(
        """{"tag_name":"$tag","body":" 更新說明 ","assets":[{"name":"$asset","size":7,"browser_download_url":"$url"}]}""",
        DOWNLOADS
    )

    @Test
    fun `versions compare by number, not by text`() {
        assertTrue(AppVersion.parse("v1.10.0")!! > AppVersion.parse("1.9.9")!!)
        assertTrue(AppVersion.parse("1.0.1")!! > AppVersion.parse("1.0")!!)
        assertEquals(0, AppVersion.parse("v1.0")!!.compareTo(AppVersion.parse("1.0.0")!!))
        assertNull(AppVersion.parse("nightly"))
    }

    @Test
    fun `a release is read from its tag and apk`() {
        val release = release("v1.2.3")!!
        assertEquals("1.2.3", release.version.toString())
        assertEquals("更新說明", release.notes)
        assertEquals(7L, release.size)
    }

    /** 除錯版沒有最佳化，也會留下完整記錄，不能當成更新發給使用者。 */
    @Test
    fun `a debug build is never offered`() = assertNull(release("v1.2.3", asset = "app-debug.apk"))

    /** 就算發布資訊被竄改，也不從別的網站下載安裝檔。 */
    @Test
    fun `a file from another site is never offered`() {
        assertNull(release("v1.2.3", url = "https://example.com/app.apk"))
    }
}
