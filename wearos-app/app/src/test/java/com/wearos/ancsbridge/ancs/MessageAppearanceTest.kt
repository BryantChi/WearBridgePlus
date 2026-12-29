package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Icon
import androidx.core.app.NotificationCompat
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.notification.ContentPrivacy
import org.junit.After
import org.junit.Assert.assertEquals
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

    private fun shown(uid: Int): Notification? =
        shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(1000 + uid)
    private val Notification.text get() = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private val Notification.style
        get() = checkNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(this))
    private val Notification.sender get() = style.messages.last().person
    private val Notification.avatar get() = sender?.icon

    @Test
    fun `a message is shown in the color of its app with an avatar of its sender`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "小明：晚上吃什麼？")
        iPhone.answerAppName(LINE, "LINE")
        assertEquals("晚上吃什麼？", shown(1)?.text)
        assertEquals(AppIconMapper.getColor(LINE), shown(1)?.color)
        assertNotNull("頭像", shown(1)?.avatar)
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

    /** 頭像上的字也是內容：選擇只顯示 App 名稱時，不能從頭像看出是誰傳來的。 */
    @Test
    fun `the avatar does not reveal the sender when the content is hidden`() {
        app.notificationSettings.update { it.copy(privacy = ContentPrivacy.HIDE_CONTENT) }
        connect()
        for ((uid, name) in listOf(1 to "小明", 2 to "陳美玲")) {
            iPhone.notify(uid)
            iPhone.answer(uid, LINE, name, "晚上吃什麼？")
            if (uid == 1) iPhone.answerAppName(LINE, "LINE")
        }
        val (first, second) = listOf(1, 2).map { (shown(it)!!.avatar!!.toIcon(app).loadDrawable(app) as BitmapDrawable).bitmap }
        assertTrue("兩個人的頭像要一樣", first.sameAs(second))
    }
}
