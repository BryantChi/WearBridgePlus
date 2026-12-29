package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.Notification
import android.app.Person
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.notification.Avatar
import com.wearos.ancsbridge.notification.ContentPrivacy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild

private const val LINE = "jp.naver.line"

/** 從 iPhone 收到訊息到手錶顯示通知，檢查顏色、頭像與文字。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageAppearanceTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val iPhone: FakeIPhone
    private val service = Robolectric.buildService(AncsService::class.java)

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        iPhone = FakeIPhone(app)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun connect() {
        service.create()
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
    }

    /** 手錶上列出的第幾則訊息。 */
    private fun shown(nth: Int): Notification? = app.messages.getOrNull(nth - 1)
    private val Notification.text get() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private val Notification.style
        get() = checkNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(this))
    private val Notification.sender get() = style.messages.last().person
    private val Notification.avatar get() = sender?.icon

    @Test
    fun `a message is shown in the color of its app`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "小明：晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals("晚上吃什麼？", shown(1)?.text)
        assertEquals(AppIconMapper.getColor(LINE), shown(1)?.color)
    }

    private fun picture(icon: Icon) = (icon.loadDrawable(app) as BitmapDrawable).bitmap

    /**
     * 跳出來與通知清單用的是小圖示（App 圖示），點進去用的是頭像。
     * 頭像若畫成寄件人的名字，同一則訊息前後看起來就像不同的通知。
     */
    @Test
    fun `an opened message shows the same app icon as the list whoever sent it`() {
        connect()
        for ((uid, name) in listOf(1 to "小明", 2 to "陳美玲")) {
            iPhone.notify(uid)
            iPhone.answer(uid, LINE, name, "晚上吃什麼？")
            if (uid == 1) iPhone.answerAppName(LINE, "LINE")
        }
        val icon = AppIconMapper.getIcon(app, LINE, AncsConstants.CATEGORY_SOCIAL, "LINE")
        val expected = picture(Avatar.ofApp(app, icon, AppIconMapper.getColor(LINE), AppIconMapper.getLogo(LINE)).toIcon(app))
        for (uid in 1..2) {
            assertTrue("頭像", picture(shown(uid)!!.avatar!!.toIcon(app)).sameAs(expected))
            assertTrue("大圖示", picture(shown(uid)!!.getLargeIcon()).sameAs(expected))
        }
    }

    /**
     * 使用者選了隱藏內容，手錶被別人看到時也不能認出是誰傳來的。
     * 通知有很多欄位會帶到寄件人，漏掉任何一個都算洩漏，所以整則展開來找。
     */
    @Test
    fun `hidden content leaks the sender in no field`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "王小明", "晚上吃什麼？", subtitle = "大學同學")
        iPhone.answerAppName(LINE, "LINE")
        assertTrue("沒有隱藏時找得到，才證明找得對", dump(shown(1)!!).contains("王小明"))

        app.notificationSettings.update { it.copy(privacy = ContentPrivacy.HIDE_CONTENT) }
        val categories = listOf(
            AncsConstants.CATEGORY_SOCIAL, AncsConstants.CATEGORY_EMAIL,
            AncsConstants.CATEGORY_MISSED_CALL, AncsConstants.CATEGORY_ACTIVE_CALL
        )
        categories.forEachIndexed { index, category ->
            iPhone.notify(uid = index + 2, category = category)
            iPhone.answer(index + 2, LINE, "王小明", "晚上吃什麼？", subtitle = "大學同學")
        }
        val hidden = app.messages.drop(1).map(::dump)
        assertEquals(categories.size, hidden.size)
        for (secret in listOf("王小明", "晚上吃什麼", "大學同學")) {
            hidden.forEach { assertFalse(it, it.contains(secret)) }
        }
        assertEquals(app.getString(R.string.new_notification), shown(2)?.text)
        assertTrue("頭像", picture(shown(2)!!.avatar!!.toIcon(app)).sameAs(picture(shown(1)!!.avatar!!.toIcon(app))))
    }

    private fun dump(notification: Notification): String = with(notification) {
        listOf(tickerText, group, sortKey, category, shortcutId, dump(extras)).joinToString() +
            actions.orEmpty().joinToString { "${it.title} ${dump(it.extras)}" }
    }

    @Suppress("DEPRECATION")
    private fun dump(value: Any?): String = when (value) {
        is Bundle -> value.keySet().joinToString { "$it=${dump(value.get(it))}" }
        is Array<*> -> value.joinToString { dump(it) }
        is List<*> -> value.joinToString { dump(it) }
        is Person -> "${value.name} ${value.key} ${value.uri}"
        else -> value.toString()
    }

    /** 手錶用「我」是誰來決定泡泡的方向：和寄件人相同時，收到的訊息會排在右邊，像是自己傳的，也看不到是誰傳來。 */
    @Test
    fun `a received message is not shown as if the user had sent it`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals("小明", shown(1)?.sender?.name)
        assertNotEquals("小明", shown(1)?.style?.user?.name)
    }

    /** 系統會把對話標題接在寄件人前面。放 App 名稱的話，手錶上只看得到「LINE · 大學同學：小…」。 */
    @Test
    fun `the title has room for the sender`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertNull(shown(1)?.style?.conversationTitle)
        assertEquals(false, shown(1)?.style?.isGroupConversation)

        iPhone.notify(uid = 2)
        iPhone.answer(2, LINE, "小明", "週六去爬山？", subtitle = "大學同學")
        assertEquals("大學同學", shown(2)?.style?.conversationTitle)
        assertEquals(true, shown(2)?.style?.isGroupConversation)
        assertEquals("LINE", shown(2)?.extras?.getCharSequence(Notification.EXTRA_SUB_TEXT))
    }

    /** OnePlus 的手錶沒有對話標題時會顯示「null」。 */
    @Test
    fun `a OnePlus watch always gets a conversation title`() {
        ShadowBuild.setManufacturer("OnePlus")
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals("LINE", shown(1)?.style?.conversationTitle)
        assertEquals(false, shown(1)?.style?.isGroupConversation)
    }

    @Test
    fun `a notification without text still shows the icon of its app in color`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "")
        iPhone.answerAppName(LINE, "LINE")
        assertNotNull(shown(1)?.getLargeIcon())
    }

    /**
     * 小米 Watch 5 實測（2026-12-29）：手錶休眠時，系統把通知轉交給低功耗晶片，由它震動並列出。
     * 通知裡只要有點陣圖，轉交就會失敗，使用者既感覺不到，也看不到這則通知。
     */
    @Test
    fun `a message can be handed over to the low-power chip while the watch sleeps`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        iPhone.notify(uid = 2, category = AncsConstants.CATEGORY_OTHER)
        iPhone.answer(2, "com.example.unknown", "提醒", "沒有圖示的 App，小圖示是名稱的第一個字")
        iPhone.answerAppName("com.example.unknown", "貓咪日記")
        val icons = listOf(1, 2).flatMap { listOf(shown(it)!!.smallIcon, shown(it)!!.getLargeIcon(), shown(it)!!.avatar!!.toIcon(app)) }
        assertEquals(6, icons.size)
        assertTrue(icons.none { it.type == Icon.TYPE_BITMAP || it.type == Icon.TYPE_ADAPTIVE_BITMAP })
    }
}
