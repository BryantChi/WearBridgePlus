package com.wearos.ancsbridge.ams

import android.app.Notification
import android.app.NotificationManager
import android.media.session.MediaSession
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.media3.common.Player
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ams.AmsConstants.ENTITY_PLAYER
import com.wearos.ancsbridge.ams.AmsConstants.ENTITY_TRACK
import com.wearos.ancsbridge.ams.AmsConstants.PLAYER_ATTR_NAME
import com.wearos.ancsbridge.ams.AmsConstants.PLAYER_ATTR_PLAYBACK_INFO
import com.wearos.ancsbridge.ams.AmsConstants.PLAYER_ATTR_VOLUME
import com.wearos.ancsbridge.ams.AmsConstants.TRACK_ATTR_ARTIST
import com.wearos.ancsbridge.ams.AmsConstants.TRACK_ATTR_TITLE
import com.wearos.ancsbridge.ancs.idle
import com.wearos.ancsbridge.ancs.idleFor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNotificationManager
import java.time.Duration

/**
 * 系統每秒只收約 5 次同編號的更新，超過就丟掉，而且整個 App 合併計算。
 * 進度與音量不顯示在通知上，為它們重貼會用光次數，連真正的更新也會被丟。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [RecordingManager::class])
class MusicNotificationTest {

    private val app = RuntimeEnvironment.getApplication()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val system = Shadow.extract<RecordingManager>(manager)
    private val music = AmsMediaSession(app) {}
    private var state = AmsState()

    /** 模擬環境從剛開機開始計時。開機 2 秒內，播放器會以為使用者剛調過音量，先不採用 iPhone 的回報。 */
    @Before
    fun waitAfterBoot() = idleFor(Duration.ofSeconds(3))

    @After
    fun stop() = music.release()

    private fun receive(entity: Int, attribute: Int, value: String) {
        state = state.withEntityUpdate(entity, attribute, value, SystemClock.elapsedRealtime())
        music.update(state)
        idle()
    }

    private fun play(seconds: Int = 0) = receive(ENTITY_PLAYER, PLAYER_ATTR_PLAYBACK_INFO, "1,1.0,$seconds.0")
    private fun pause() = receive(ENTITY_PLAYER, PLAYER_ATTR_PLAYBACK_INFO, "0,0.0,5.0")
    private fun volume(value: String) = receive(ENTITY_PLAYER, PLAYER_ATTR_VOLUME, value)

    private fun playSong() {
        receive(ENTITY_TRACK, TRACK_ATTR_ARTIST, "歌手")
        receive(ENTITY_TRACK, TRACK_ATTR_TITLE, "歌曲")
        play()
    }

    private val shown get() = manager.activeNotifications.singleOrNull { it.id == AmsMediaSession.NOTIFICATION_ID }?.notification
    private val title get() = shown?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private val text get() = shown?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private val isOngoing get() = shown!!.flags and Notification.FLAG_ONGOING_EVENT != 0
    private val token get() = shown?.extras?.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)

    /** 手錶的播放控制從這裡讀取，不看通知。模擬環境沒有系統端的播放控制，所以直接看交給系統的播放器。 */
    private val player
        get() = AmsMediaSession::class.java.getDeclaredField("player").apply { isAccessible = true }.get(music) as Player

    @Test
    fun `progress and volume reach the media controls without posting again`() {
        playSong()
        system.posts = 0
        repeat(137) { play(it) }
        repeat(10) { volume("0.$it") }
        assertEquals("通知上看不到進度與音量", 0, system.posts)

        assertEquals("最後一次的進度", 136_000f, player.currentPosition.toFloat(), 1_000f)
        assertEquals("最後一次的音量", Math.round(0.9f * player.deviceInfo.maxVolume), player.deviceVolume)
        assertTrue(player.isPlaying)
        pause()
        assertFalse(player.isPlaying)
    }

    @Test
    fun `every change that can be seen on the notification is posted`() {
        playSong()
        assertEquals("歌曲" to "歌手", title to text)
        receive(ENTITY_TRACK, TRACK_ATTR_TITLE, "下一首")
        assertEquals("下一首", title)
        receive(ENTITY_TRACK, TRACK_ATTR_ARTIST, "另一位")
        assertEquals("另一位", text)
        pause()
        assertEquals("暫停後才能滑掉", false, isOngoing)
        play()
        assertEquals("播放中不能滑掉", true, isOngoing)
    }

    /** 沒有歌手或曲名時（例如瀏覽器播放的影片），通知改用播放器的名稱，所以只有名稱改變也要更新。 */
    @Test
    fun `the player name is posted where it stands in for the artist or title`() {
        play()
        assertEquals("iPhone", title)
        receive(ENTITY_PLAYER, PLAYER_ATTR_NAME, "Safari")
        assertEquals("Safari" to "Safari", title to text)
        receive(ENTITY_TRACK, TRACK_ATTR_TITLE, "影片")
        receive(ENTITY_PLAYER, PLAYER_ATTR_NAME, "YouTube")
        assertEquals("影片" to "YouTube", title to text)
    }

    /** 使用者滑掉，或系統移除（例如關閉通知），App 都不會收到通知。iPhone 還在播放，音樂卡片不能就此消失。 */
    @Test
    fun `a notification that was removed returns with the next update`() {
        playSong()
        pause()
        system.remove()
        assertEquals(null, shown)
        volume("0.5")
        assertEquals("歌曲", title)
    }

    /**
     * 連續切歌太快時，系統會丟掉最後一次更新，而且不告訴 App。之後曲名沒有再變，
     * 只看「還在不在清單上」的話，通知會一直停在前一首。
     */
    @Test
    fun `a change the system dropped is made up by the next update`() {
        playSong()
        val changes = listOf(
            { receive(ENTITY_TRACK, TRACK_ATTR_TITLE, "下一首") } to { title == "下一首" },
            { receive(ENTITY_TRACK, TRACK_ATTR_ARTIST, "另一位") } to { text == "另一位" },
            { pause() } to { !isOngoing },
            { play() } to { isOngoing }
        )
        changes.forEachIndexed { index, (change, isShown) ->
            system.isDropping = true
            change()
            assertFalse("第 $index 種改變沒有被丟掉", isShown())
            system.isDropping = false
            idleFor(Duration.ofSeconds(5))
            volume("0.${index + 1}")
            assertTrue("第 $index 種改變沒有補上", isShown())
            system.posts = 0
            volume("0.${index + 5}")
            assertEquals("補上之後不能一直重貼", 0, system.posts)
        }
    }

    /** 手指還在拖動音量時就要補上，不必等 1 秒。這時補貼不會更慢恢復：被丟掉的不計入系統的次數。 */
    @Test
    fun `a dropped change is made up at once while updates keep coming`() {
        playSong()
        system.isDropping = true
        receive(ENTITY_TRACK, TRACK_ATTR_TITLE, "下一首")
        idleFor(Duration.ofMillis(300))
        volume("0.1")
        system.isDropping = false
        idleFor(Duration.ofMillis(300))
        volume("0.2")
        assertEquals("下一首", title)
    }

    /** 系統會截短很長的文字。拿原文和清單比對就永遠不會相同，每一筆進度都會重貼。 */
    @Test
    fun `very long names are not posted again for progress`() {
        receive(ENTITY_TRACK, TRACK_ATTR_ARTIST, "歌手".repeat(1_000))
        receive(ENTITY_TRACK, TRACK_ATTR_TITLE, "歌曲".repeat(1_000))
        play()
        assertTrue("系統沒有截短的話，這個測試就沒有意義", title!!.length < 2_000 && text!!.length < 2_000)
        system.posts = 0
        repeat(100) {
            idleFor(Duration.ofMillis(100))
            play(it)
        }
        assertEquals(0, system.posts)
    }

    /**
     * 清單上永遠比對不到時（例如廠商的系統會改動內容），不能退回每筆進度都重貼。
     * 系統每秒約收 5 次，整個 App 合併計算，用光的話連訊息的更新也會被丟。
     */
    @Test
    fun `a notification that never shows up is not posted for every progress`() {
        playSong()
        system.isHidden = true
        idleFor(Duration.ofSeconds(1))
        system.posts = 0
        repeat(100) {
            idleFor(Duration.ofMillis(100))
            play(it)
        }
        assertTrue("10 秒內貼了 ${system.posts} 次", system.posts in 5..11)
    }

    /** 清單要向系統查詢，每次都會搬回所有的通知。 */
    @Test
    fun `the list is read once per update at most`() {
        playSong()
        system.lookups = 0
        repeat(10) { play(it) }
        assertTrue("10 筆進度查了 ${system.lookups} 次", system.lookups <= 10)
        system.isDropping = true
        system.lookups = 0
        receive(ENTITY_TRACK, TRACK_ATTR_TITLE, "下一首")
        repeat(9) { play(it) }
        assertTrue("被丟掉時，10 筆查了 ${system.lookups} 次", system.lookups <= 10)
    }

    /** 重新開始時的第一次也可能被丟掉，這時舊的那一則正在移除，內容又完全相同。 */
    @Test
    fun `music that starts again returns even when its first post was dropped`() {
        playSong()
        val old = token
        system.isSlow = true
        system.isDropping = true
        music.update(null)
        music.update(state)
        volume("0.5")
        system.isDropping = false
        system.isSlow = false
        volume("0.6")
        assertNotNull(shown)
        assertNotEquals(old, token)
    }

    /** 手錶上平常都還有訊息和連線狀態的通知。要看的是音樂那一則還在不在，不是清單空了沒有。 */
    @Test
    fun `other notifications do not stand in for the one that was removed`() {
        playSong()
        pause()
        val other = Notification.Builder(app, AncsApplication.CHANNEL_MEDIA)
            .setSmallIcon(R.drawable.ic_music).setContentTitle("歌曲").setContentText("歌手").build()
        manager.notify(1000, other)
        system.remove()
        volume("0.5")
        assertEquals("歌曲", title)
    }

    /** 系統晚一點才處理移除時，清單上還看得到舊的那一則，但它的播放控制已經失效。 */
    @Test
    fun `music that starts again is posted even before the system removed the old one`() {
        playSong()
        val old = token
        system.isSlow = true
        music.update(null)
        music.update(state)
        system.isSlow = false
        assertNotNull(shown)
        assertNotEquals(old, token)
    }
}

/** 計算貼出的次數，並模擬系統的處理。 */
@Implements(NotificationManager::class)
class RecordingManager : ShadowNotificationManager() {
    var posts = 0
    var lookups = 0

    /** 更新太快，全部丟掉。App 不會知道。 */
    var isDropping = false

    /** 清單上怎麼樣都看不到。 */
    var isHidden = false

    /** 移除還沒處理完：清單上仍列著移除前的內容。 */
    var isSlow = false
        set(value) {
            before = if (value) super.getActiveNotifications() else null
            field = value
        }
    private var before: Array<StatusBarNotification>? = null

    fun remove() = super.cancel(null, AmsMediaSession.NOTIFICATION_ID)

    @Implementation
    override fun notify(tag: String?, id: Int, notification: Notification) {
        posts++
        if (isDropping) return
        super.notify(tag, id, notification)
    }

    @Implementation
    override fun getActiveNotifications(): Array<StatusBarNotification> {
        lookups++
        return if (isHidden) emptyArray() else before ?: super.getActiveNotifications()
    }
}
