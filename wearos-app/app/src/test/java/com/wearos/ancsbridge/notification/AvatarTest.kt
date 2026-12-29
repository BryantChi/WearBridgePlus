package com.wearos.ancsbridge.notification

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Parcel
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.IconCompat
import com.wearos.ancsbridge.ancs.APP_ICONS
import com.wearos.ancsbridge.ancs.AppIconMapper
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ui.WATCH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AvatarTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    private fun draw(icon: IconCompat): Bitmap {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        icon.loadDrawable(context)!!.apply { setBounds(0, 0, 96, 96) }.draw(Canvas(bitmap))
        return bitmap
    }

    private fun app(id: String, name: String? = null): Bitmap {
        val icon = AppIconMapper.getIcon(context, id, AncsConstants.CATEGORY_OTHER, name)
        return draw(Avatar.ofApp(context, icon, AppIconMapper.getColor(id), AppIconMapper.getLogo(id)))
    }

    /** 紅、黃、綠、青、藍、紫分成六段；灰白黑為 -1。 */
    private fun hue(color: Int): Int {
        val (hue, saturation, value) = FloatArray(3).also { Color.colorToHSV(color, it) }
        return if (saturation > 0.4f && value > 0.4f) (hue / 60).toInt() else -1
    }

    /** 圓形左緣一定是底色，不會被文字或圖示蓋住。 */
    private val Bitmap.background get() = getPixel(4, 48)
    private fun Bitmap.colors() = (0 until 96 * 96).map { getPixel(it % 96, it / 96) }.filter { Color.alpha(it) == 255 }.toSet()

    @Test
    fun `an avatar is a filled circle with something readable in it`() {
        for (bitmap in listOf(app("com.example.unknown", "貓咪日記"), app("jp.naver.line"), app("com.toyopagroup.picaboo"))) {
            assertEquals("四角透明", 0, Color.alpha(bitmap.getPixel(0, 0)))
            assertEquals(255, Color.alpha(bitmap.background))
            // 品牌自己就用白字配這些顏色（LINE 綠底白字的對比約 2.4），所以只要求 2；黃底配白字只有 1.1
            assertTrue("看得清楚", bitmap.colors().any { ColorUtils.calculateContrast(it, bitmap.background) >= 2.0 })
        }
    }

    @Test
    fun `an app avatar uses the color of the app`() {
        assertEquals(AppIconMapper.getColor("jp.naver.line"), app("jp.naver.line").background)
        assertNotEquals(app("jp.naver.line").background, app("com.facebook.Messenger").background)
    }

    /** Gmail、Chrome、Slack 的標誌本來就有好幾種顏色，只用一種顏色就不像了。 */
    @Test
    fun `a logo with several colors keeps them`() {
        for (id in listOf("com.google.Gmail", "com.google.chrome.ios", "com.tinyspeck.chatlyio", "com.burbn.instagram")) {
            val hues = app(id).colors().map(::hue).filter { it >= 0 }.toSet()
            assertTrue("$id 只有 ${hues.size} 種色相", hues.size >= 2)
        }
    }

    /** 畫不出字時要回報沒有，才會改用鈴鐺，而不是一張空白的圖。 */
    @Test
    fun `a name without any letter has no letter icon`() {
        assertNull(Avatar.letterIcon("🐱🐱"))
        assertNull(Avatar.letterIcon(""))
    }

    /**
     * 圖片資料超過 16 KB，系統就會改用檔案描述元傳送，手錶休眠時的轉交又會失敗
     * （AOSP 16 Parcel.cpp 的 BLOB_INPLACE_LIMIT）。
     */
    @Test
    fun `every avatar is small enough to be sent along with the notification`() {
        fun size(icon: IconCompat) = Parcel.obtain().run {
            icon.toIcon(context).writeToParcel(this, 0)
            dataSize().also { recycle() }
        }
        val largest = APP_ICONS.maxOf { app ->
            val id = app.ids.trim().split(Regex("\\s+")).first()
            val avatar = Avatar.ofApp(
                context, AppIconMapper.getIcon(context, id, AncsConstants.CATEGORY_OTHER, null), AppIconMapper.getColor(id),
                AppIconMapper.getLogo(id)
            )
            size(avatar)
        }
        assertTrue("最大的有 $largest 位元組", largest in 500..16 * 1024)
    }

    /** 存到 build/reports/screens 供人工檢查。 */
    @Test
    fun `avatars are saved for review`() {
        val apps = listOf(
            "jp.naver.line", "com.facebook.Messenger", "com.burbn.instagram", "com.atebits.Tweetie2", "com.toyopagroup.picaboo",
            "com.google.Gmail", "com.tinyspeck.chatlyio", "tw.com.tcbbank.mobilebank", "com.apple.weather", "us.zoom.videomeetings"
        ).map { app(it) } + app("com.example.unknown", "貓咪日記")
        val logos = APP_ICONS.filter { it.logo != null }.map { app(it.ids.trim().split(Regex("\\s+")).first()) }
        val all = apps + logos
        val sheet = Bitmap.createBitmap(12 * 112, (all.size + 11) / 12 * 112, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet).apply { drawColor(Color.BLACK) }
        all.forEachIndexed { i, bitmap -> canvas.drawBitmap(bitmap, i % 12 * 112f + 8, i / 12 * 112f + 8, null) }
        val file = File("build/reports/screens/avatars.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
