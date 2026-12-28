package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.graphics.drawable.BitmapDrawable
import androidx.core.app.NotificationCompat
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.notification.ContentPrivacy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
    private val Notification.avatar
        get() = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(this)?.messages?.last()?.person?.icon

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

    @Test
    fun `a notification without text still shows the icon of its app in color`() {
        connect()
        iPhone.notify(uid = 1)
        iPhone.answer(1, LINE, "小明", "")
        iPhone.answerAppName(LINE, "LINE")
        assertNotNull(shown(1)?.getLargeIcon())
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
