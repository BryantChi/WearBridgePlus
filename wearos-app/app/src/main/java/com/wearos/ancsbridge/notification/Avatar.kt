package com.wearos.ancsbridge.notification

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.IconCompat
import java.io.ByteArrayOutputStream

// 品牌本來就用白字配這些顏色：LINE 的綠底對比約 2.4，「訊息」的綠底約 1.8；Snapchat 的黃底只有 1.1
private const val LEAST_CONTRAST = 1.6

/**
 * 訊息旁的圓形頭像。iPhone 不會傳送照片，所以用名字的第一個字加上顏色代替。
 *
 * 顏色直接畫在圖片裡：各廠牌的手錶不一定會套用通知設定的顏色。
 */
object Avatar {

    private const val SIZE = 96
    private const val LETTER_IN_CIRCLE = 0.5f
    private const val LETTER_ALONE = 0.75f
    private const val ICON_MARGIN = SIZE / 10
    private const val LOGO_MARGIN = SIZE / 6
    private const val BADGE = 40
    private const val BADGE_GAP = 3f

    // 都深到足以襯托白字
    private val palette = intArrayOf(
        0xFFD32F2F.toInt(), 0xFFC2185B.toInt(), 0xFF8E24AA.toInt(), 0xFF5E35B1.toInt(), 0xFF3949AB.toInt(),
        0xFF1976D2.toInt(), 0xFF00796B.toInt(), 0xFF388E3C.toInt(), 0xFFBF5600.toInt(), 0xFF6D4C41.toInt()
    )

    /** 同樣的文字永遠得到同一個顏色，不需要另外記錄。 */
    @ColorInt
    fun colorFor(text: String): Int = palette[Math.floorMod(text.hashCode(), palette.size)]

    /**
     * 有寄件人時用他的名字，右下角加上 App 的圖示 [app]；否則就是 App 的圖示。
     * 通知本身的小圖示由系統上色，不一定是彩色，所以頭像要自己帶著。
     */
    fun of(sender: String?, context: Context, app: IconCompat): IconCompat {
        val person = sender?.let(::ofPerson) ?: return app
        return image {
            drawIcon(person, context, inset(0))
            // 挖掉一圈，兩個圓的顏色相近時才分得開
            val center = SIZE - BADGE / 2f
            drawCircle(center, center, BADGE / 2f + BADGE_GAP, Paint(Paint.ANTI_ALIAS_FLAG).apply { blendMode = BlendMode.CLEAR })
            drawIcon(app, context, Rect(SIZE - BADGE, SIZE - BADGE, SIZE, SIZE))
        }
    }

    /** 名字裡沒有文字（例如只有 emoji）時為 null。 */
    fun ofPerson(name: String): IconCompat? {
        val letter = firstLetter(name) ?: return null
        val color = colorFor(name)
        return circle(color) { drawLetter(letter, inkOn(color), SIZE * LETTER_IN_CIRCLE) }
    }

    /** 有多色標誌 [logo] 時放在白底上，和 iPhone 的圖示相近；否則用 App 的顏色襯底、圖示畫成白色。 */
    fun ofApp(context: Context, icon: IconCompat, @ColorInt color: Int, @DrawableRes logo: Int?): IconCompat =
        if (logo != null) {
            circle(Color.WHITE) { drawIcon(IconCompat.createWithResource(context, logo), context, inset(LOGO_MARGIN)) }
        } else {
            circle(color) { drawIcon(icon, context, inset(ICON_MARGIN), tint = inkOn(color)) }
        }

    /** 沒有圖示的 App 用的小圖示。系統只看小圖示的透明度，再自行上色，所以畫白字、透明底。 */
    fun letterIcon(name: String): IconCompat? =
        firstLetter(name)?.let { letter -> image { drawLetter(letter, Color.WHITE, SIZE * LETTER_ALONE) } }

    /**
     * 存成 PNG，不能直接給點陣圖。手錶休眠時，系統會把通知轉交給低功耗晶片，由它震動並列出；
     * 點陣圖不論大小都用檔案描述元（file descriptor）傳送，而小米 Watch 5 的這條通道不支援，整則通知就轉交失敗。
     * PNG 是一般資料，16 KB 以內會直接跟著通知送出。
     */
    private fun image(draw: Canvas.() -> Unit): IconCompat {
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).draw()
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        return IconCompat.createWithData(png, 0, png.size)
    }

    private fun circle(@ColorInt color: Int, content: Canvas.() -> Unit): IconCompat = image {
        drawCircle(SIZE / 2f, SIZE / 2f, SIZE / 2f, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        content()
    }

    private fun inset(margin: Int) = Rect(margin, margin, SIZE - margin, SIZE - margin)

    private fun Canvas.drawIcon(icon: IconCompat, context: Context, bounds: Rect, @ColorInt tint: Int? = null) {
        val drawable = icon.loadDrawable(context)?.mutate() ?: return
        tint?.let(drawable::setTint)
        drawable.bounds = bounds
        drawable.isFilterBitmap = true
        drawable.draw(this)
    }

    private fun Canvas.drawLetter(letter: String, @ColorInt ink: Int, size: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            textAlign = Paint.Align.CENTER
            textSize = size
            typeface = Typeface.DEFAULT_BOLD
        }
        val bounds = Rect().also { paint.getTextBounds(letter, 0, letter.length, it) }
        drawText(letter, SIZE / 2f, SIZE / 2f - bounds.exactCenterY(), paint)
    }
}

/** 名稱開頭可能是 emoji、引號或看不見的方向字元，取第一個真正的文字或數字。 */
private fun firstLetter(name: String): String? {
    val letter = name.codePoints().filter(Character::isLetterOrDigit).findFirst()
    return if (letter.isPresent) String(Character.toChars(Character.toUpperCase(letter.asInt))) else null
}

/** 黃色這類淺色配白字看不清楚，改用黑色。 */
private fun inkOn(@ColorInt color: Int): Int =
    if (ColorUtils.calculateContrast(Color.WHITE, color) >= LEAST_CONTRAST) Color.WHITE else Color.BLACK
