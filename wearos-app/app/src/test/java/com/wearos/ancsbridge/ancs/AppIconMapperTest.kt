package com.wearos.ancsbridge.ancs

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ui.WATCH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Bundle ID 均以 App Store 查詢 API（itunes.apple.com/lookup）查證，2026-12-28。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppIconMapperTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val allIds = APP_ICONS.flatMap { it.ids.trim().split(Regex("\\s+")) }

    private fun iconOf(bundleId: String, category: Int = AncsConstants.CATEGORY_OTHER) =
        AppIconMapper.getIconResId(bundleId, category)

    private fun draw(drawable: Drawable, size: Int = 64): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    /** 有顏色的範圍；全透明時為 null。 */
    private fun Bitmap.ink(): Rect? {
        val pixels = pixels()
        val inked = pixels.indices.filter { Color.alpha(pixels[it]) > 40 }.ifEmpty { return null }
        return Rect(inked.minOf { it % width }, inked.min() / width, inked.maxOf { it % width }, inked.max() / width)
    }

    @Test
    fun `each app gets its own icon`() {
        val expected = mapOf(
            "jp.naver.line" to R.drawable.ic_line,
            "com.tencent.xin" to R.drawable.ic_wechat,
            "ph.telegra.Telegraph" to R.drawable.ic_telegram,
            "com.tinyspeck.chatlyio" to R.drawable.ic_slack,
            "net.whatsapp.WhatsApp" to R.drawable.ic_whatsapp,
            "com.facebook.Messenger" to R.drawable.ic_messenger,
            "com.hammerandchisel.discord" to R.drawable.ic_discord,
            "com.facebook.Facebook" to R.drawable.ic_facebook,
            "com.atebits.Tweetie2" to R.drawable.ic_x,
            "com.zhiliaoapp.musically" to R.drawable.ic_tiktok,
            "com.spotify.client" to R.drawable.ic_spotify,
            "com.apple.MobileSMS" to R.drawable.ic_imessage,
            "com.apple.mobileslideshow" to R.drawable.ic_camera,
            "com.apple.weather" to R.drawable.ic_weather,
            "tw.com.tcbbank.mobilebank" to R.drawable.ic_bank
        )
        for ((bundleId, icon) in expected) {
            assertEquals(bundleId, context.resources.getResourceEntryName(icon), context.resources.getResourceEntryName(iconOf(bundleId)))
        }
    }

    @Test
    fun `an app belongs to one icon only`() {
        assertEquals(emptyList<String>(), allIds.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.toList())
        val malformed = allIds.filterNot { it.matches(Regex("[A-Za-z0-9._-]+")) }
        assertEquals(emptyList<String>(), malformed)
    }

    @Test
    fun `every listed app is found`() {
        for (entry in APP_ICONS) {
            for (id in entry.ids.trim().split(Regex("\\s+"))) assertEquals(id, entry.icon, iconOf(id))
        }
    }

    @Test
    fun `an unknown app uses the icon of its category`() {
        assertEquals(R.drawable.ic_email, iconOf("com.example.unknown", AncsConstants.CATEGORY_EMAIL))
        assertEquals(R.drawable.ic_phone, iconOf("com.example.unknown", AncsConstants.CATEGORY_MISSED_CALL))
        val icon = AppIconMapper.getIcon(context, "com.example.unknown", AncsConstants.CATEGORY_NEWS, "每日新聞")
        assertEquals(R.drawable.ic_news, icon.resId)
    }

    @Test
    fun `an unknown app without a category shows the first character of its name`() {
        fun letter(name: String?) =
            AppIconMapper.getIcon(context, "com.example.unknown", AncsConstants.CATEGORY_OTHER, name).toIcon(context)

        fun pixels(name: String?) = draw(letter(name).loadDrawable(context)!!).pixels().toList()

        assertEquals("畫出來的字，用能轉交給低功耗晶片的格式", Icon.TYPE_DATA, letter("貓咪日記").type)
        assertNotNull(draw(letter("貓咪日記").loadDrawable(context)!!).ink())
        assertFalse("不同的字要看得出不同", pixels("貓咪日記") == pixels("狗狗日記"))
        // 名稱開頭常有 emoji、引號或看不見的方向字元，略過後才是使用者認得的字
        assertEquals(pixels("貓"), pixels("\u200E🐱「貓咪日記」"))
        assertEquals("英文一律大寫", pixels("Bear"), pixels("bear"))
    }

    @Test
    fun `the bell is shown when the name has nothing to show`() {
        for (name in listOf(null, "", "🎉✨")) {
            val icon = AppIconMapper.getIcon(context, "com.example.unknown", AncsConstants.CATEGORY_OTHER, name)
            assertEquals("$name", Icon.TYPE_RESOURCE, icon.type)
            assertEquals("$name", R.drawable.ic_notification_default, icon.resId)
        }
    }

    @Test
    fun `an app is shown in the color of its brand`() {
        val line = AppIconMapper.getColor("jp.naver.line")
        assertTrue("LINE 是綠色", Color.green(line) > Color.red(line) + 80 && Color.green(line) > Color.blue(line) + 80)
        val messenger = AppIconMapper.getColor("com.facebook.Messenger")
        assertTrue("Messenger 是藍色", Color.blue(messenger) > Color.red(messenger) + 80)
        assertEquals("認不得的 App 每次都要同一個顏色", AppIconMapper.getColor("com.example.a"), AppIconMapper.getColor("com.example.a"))
    }

    /** X、TikTok、Uber 的品牌色是黑色，直接用在黑底的手錶上會看不見。 */
    @Test
    fun `every color can be seen on a black watch face`() {
        val tooDark = APP_ICONS.map { it.color }.filter { ColorUtils.calculateContrast(it, Color.BLACK) < 3.0 }
        assertEquals(emptyList<Int>(), tooDark)
        assertTrue(APP_ICONS.all { Color.alpha(it.color) == 255 })
    }

    /** 路徑寫錯時 Android 不會讓編譯失敗，只會在手錶上顯示空白或破圖。總覽圖存到 build/reports/screens 供人工檢查。 */
    @Test
    fun `every icon is drawn inside its frame`() {
        val icons = APP_ICONS.map { it.icon }.sortedBy { context.resources.getResourceEntryName(it) }
        val columns = 16
        val cell = 96
        val sheet = Bitmap.createBitmap(columns * cell, (icons.size / columns + 1) * cell, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet).apply { drawColor(Color.BLACK) }
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.LTGRAY; textSize = 11f; textAlign = Paint.Align.CENTER }

        for ((index, id) in icons.withIndex()) {
            val name = context.resources.getResourceEntryName(id)
            val bitmap = draw(ContextCompat.getDrawable(context, id)!!)
            val ink = bitmap.ink()
            assertNotNull("$name 是空白的", ink)
            // 24×24 的圖放在 32×32 的框裡，四周各留 4；放大兩倍後就是 8 到 56，另外容許 1 像素的反鋸齒
            assertTrue("$name 超出範圍：$ink", Rect(7, 7, 57, 57).contains(ink!!))
            assertTrue("$name 太小：$ink", maxOf(ink.width(), ink.height()) >= 30)

            val x = (index % columns) * cell
            val y = (index / columns) * cell
            canvas.drawBitmap(bitmap, x + 16f, y + 8f, null)
            canvas.drawText(name.removePrefix("ic_").take(15), x + cell / 2f, y + 86f, label)
        }
        for ((index, name) in listOf("貓咪日記", "Bear", "7-ELEVEn", "gym").withIndex()) {
            val letter = AppIconMapper.getIcon(context, "com.example.unknown", AncsConstants.CATEGORY_OTHER, name)
            val x = (columns - 1 - index) * cell + 28f
            canvas.drawBitmap(draw(letter.toIcon(context).loadDrawable(context)!!, 36), x, sheet.height - cell + 20f, null)
        }
        val file = File("build/reports/screens/app-icons.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
