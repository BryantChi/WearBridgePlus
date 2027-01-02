package com.wearos.ancsbridge.ancs

import android.app.Notification
import android.app.NotificationManager
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.diagnostics.Moment
import com.wearos.ancsbridge.model.AncsNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Locale

/** 手錶上系統處理貼出與取消，最久過了這麼多毫秒。 */
private const val LONGEST_LAG = 1_510L

/**
 * 系統每個 App 最多 50 則，超過的新通知直接丟掉，App 不會知道，使用者也看不到任何痕跡。
 * App 查詢清單時，剛貼出的還不在、剛取消的還在，所以不能只看查到幾則。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [LimitedNotificationManager::class])
class QuotaTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val system get() = shadowOf(manager) as LimitedNotificationManager
    private val start = System.currentTimeMillis() - 10_000_000

    /** 訊息以外的固定通知：服務、說明卡、更新、運動、音樂、來電。訊息的摘要由 [MessageGroup] 貼。 */
    private val others = listOf(1, 994, 996, 997, 998, 999)

    private fun notification(time: Long) = NotificationCompat.Builder(app, AncsApplication.CHANNEL_QUIET)
        .setSmallIcon(android.R.drawable.ic_dialog_info).setWhen(time)

    private fun ShownNotifications.receive(uid: Long) = show(idFor(uid), notification(start + uid), alerts = true)

    private fun fullList(capacity: Int): ShownNotifications {
        val shown = ShownNotifications(app, capacity, MessageGroup(app))
        (1L..capacity).forEach {
            shown.receive(it)
            idleFor(Duration.ofSeconds(3))
        }
        others.forEach { manager.notify(it, notification(1).build()) }
        // 系統替沒有群組的自動多貼的摘要，也算在 App 名下
        manager.notify("Aggregate_SilentSection", Int.MAX_VALUE, notification(1).build())
        idleFor(Duration.ofSeconds(3))
        return shown
    }

    /**
     * 清單已滿又連續來 30 則。[updates] 是每半秒同時有幾則固定通知在更新，處理途中系統會把它們算兩次。
     * 系統一秒約只收 5 次更新，所以 3 則已經比實際可能的多。
     */
    private fun burst(capacity: Int, lag: Long, gap: Long, updates: Int): Int {
        manager.cancelAll()
        system.start(lag = 0)
        val shown = fullList(capacity)
        system.start(lag)
        (1L..30L).forEach { new ->
            if (new * gap % 500 == 0L) others.take(updates).forEach { manager.notify(it, notification(1).build()) }
            shown.receive(1_000 + new)
            idleFor(Duration.ofMillis(gap))
        }
        idleFor(Duration.ofSeconds(5))
        val name = "延遲 $lag 毫秒、每 $gap 毫秒一則、$updates 則更新"
        assertEquals("$name：被丟掉的", 0, system.dropped)
        assertEquals("$name：最後剩下", capacity, app.messages.size)
        return system.most
    }

    @Test
    fun `a new message is never dropped while the system lags behind`() {
        fun most(updates: Int) = listOf(10L, 1_060L, LONGEST_LAG).flatMap { lag ->
            listOf(100L, 250L, 500L).map { gap -> burst(capacity = LIMIT, lag, gap, updates) }
        }.max()
        assertEquals("38 則訊息、8 則固定的", 46, most(updates = 0))
        assertEquals("再加上 3 則正在更新", 49, most(updates = 3))
    }

    /** 通話中的不會被移除，但佔一個位置，所以其他的要少一則，不能讓總數變多。 */
    @Test
    fun `a call in progress does not add to the total`() {
        val shown = fullList(LIMIT)
        shown.show(shown.idFor(500), notification(start).setOngoing(true), alerts = false)
        idleFor(Duration.ofSeconds(3))
        system.start(LONGEST_LAG)
        (1L..60L).forEach { new ->
            if (new % 5 == 0L) others.take(3).forEach { manager.notify(it, notification(1).build()) }
            shown.receive(1_000 + new)
            idleFor(Duration.ofMillis(100))
        }
        idleFor(Duration.ofSeconds(5))
        assertEquals(0, system.dropped)
        assertEquals(49, system.most)
        assertEquals(LIMIT, app.messages.size)
        assertTrue("還在", app.messages.any { it.`when` == start })
    }

    /** 補收時整張清單可能一次換掉，接著又來新訊息。 */
    @Test
    fun `a whole new list posted at once is not dropped either`() {
        val shown = fullList(LIMIT)
        system.start(LONGEST_LAG)
        val missed = (1L..60L).map { i ->
            val uid = 1_000 + i
            val time = start + 1_000_000 + i * 1000
            MissedBatch.Message(read(uid, time), Moment.now()) {
                shown.show(shown.idFor(uid), notification(time), alerts = false, isMissed = true)
            }
        }
        shown.choose(missed).forEach { it.show() }
        (1L..10L).forEach {
            shown.receive(9_000_000 + it)
            idleFor(Duration.ofMillis(100))
        }
        idleFor(Duration.ofSeconds(5))
        assertEquals(0, system.dropped)
        assertEquals(LIMIT, app.messages.size)
    }

    private fun read(uid: Long, time: Long) = AncsNotification(
        uid, categoryId = 4, eventFlags = 0, appIdentifier = "app", title = "", subtitle = null, message = "$uid",
        date = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).format(time),
        appDisplayName = null, positiveActionLabel = null, negativeActionLabel = null
    )

    /** 被系統丟掉，或使用者馬上滑掉的，App 永遠查不到。不能一直替它留位置，否則看得到的會越來越少。 */
    @Test
    fun `one that never shows up gives its place back`() {
        val shown = ShownNotifications(app, 3, MessageGroup(app))
        (1L..3L).forEach { shown.receive(it) }
        idleFor(Duration.ofSeconds(3))
        system.refuses = true
        shown.receive(4)
        system.refuses = false
        idleFor(Duration.ofSeconds(1))
        shown.receive(5)
        idleFor(Duration.ofSeconds(1))
        assertEquals("還分不出是丟掉還是慢，先當作在", 2, app.messages.size)
        idleFor(Duration.ofSeconds(10))
        shown.receive(6)
        idleFor(Duration.ofSeconds(1))
        assertEquals(3, app.messages.size)
        shown.receive(7)
        idleFor(Duration.ofSeconds(1))
        assertEquals(3, app.messages.size)
    }

    /** 查到過一次就不必再記，之後滑掉的馬上空出位置。 */
    @Test
    fun `one swiped after it showed up gives its place back at once`() {
        val shown = ShownNotifications(app, 2, MessageGroup(app))
        shown.receive(1)
        idle()
        shown.receive(2)
        idle()
        shown.updateUnlisted(isDone = true)
        shown.receive(2) // 更新同一則，讓 App 查詢一次清單
        idle()
        manager.cancel(1000)
        idle()
        shown.receive(3)
        idle()
        assertEquals(listOf(start + 2, start + 3), app.messages.map { it.`when` }.sorted())
    }

    @Test
    fun `one removed on the iPhone before it showed up gives its place back`() {
        val shown = ShownNotifications(app, 2, MessageGroup(app))
        shown.receive(1)
        shown.receive(2)
        idle()
        system.start(LONGEST_LAG)
        shown.receive(3)
        shown.cancel(3)
        shown.receive(4)
        idleFor(Duration.ofSeconds(5))
        assertEquals(listOf(start + 2, start + 4), app.messages.map { it.`when` }.sorted())
    }

    /** 剛列出、系統還沒處理完就被擠掉的，不能在之後每來一則時又算一次。 */
    @Test
    fun `one pushed out before it showed up is counted only once`() {
        val shown = ShownNotifications(app, 3, MessageGroup(app))
        shown.receive(1)
        shown.receive(2)
        idle()
        system.start(LONGEST_LAG)
        shown.show(shown.idFor(3), notification(start), alerts = false, isMissed = true)
        shown.receive(4)
        shown.receive(5)
        shown.updateUnlisted(isDone = true)
        idleFor(Duration.ofSeconds(5))
        val card = manager.activeNotifications.single { it.id == UnlistedNotice.NOTIFICATION_ID }.notification
        assertEquals(app.getString(R.string.unlisted_title, 1), card.extras.getString(Notification.EXTRA_TITLE))
    }

    /** 剛提醒過的訊息內容有改，系統還沒處理完。查到的仍是舊的那一份，不能拿它的時間來比較。 */
    @Test
    fun `an update that is still on its way counts as new`() {
        val shown = ShownNotifications(app, 2, MessageGroup(app))
        fun quiet(uid: Long) = shown.show(shown.idFor(uid), notification(start + uid), alerts = false)
        quiet(1)
        quiet(2)
        idle()
        system.start(LONGEST_LAG)
        shown.receive(1)
        shown.receive(3)
        idleFor(Duration.ofSeconds(5))
        assertEquals(listOf(start + 1, start + 3), app.messages.map { it.`when` }.sorted())
        assertTrue(system.dropped == 0)
    }
}

/**
 * 照 AOSP 16 的 NotificationManagerService：貼出當下就檢查數量（checkDisqualifyingFeatures），已列出的和等著列出的都算，
 * 已經要求取消、還沒處理的也算。同編號的更新只扣掉已列出的那一份。
 * 收下之後排隊處理，再等 200 毫秒讓系統的通知助理看過才列出（DELAY_FOR_ASSISTANT_TIME）。
 */
@Implements(NotificationManager::class)
class LimitedNotificationManager : ShadowNotificationManager() {
    private class Waiting(val tag: String?, val id: Int)

    private val handler = Handler(Looper.getMainLooper())
    private val waiting = mutableListOf<Waiting>()
    private var lag = 0L

    /** 不明原因收不下。 */
    var refuses = false
    var most = 0
        private set
    var dropped = 0
        private set

    fun start(lag: Long) {
        this.lag = lag
        most = 0
        dropped = 0
    }

    @Implementation
    override fun notify(tag: String?, id: Int, notification: Notification) {
        if (refuses) return
        val count = super.getActiveNotifications().count { it.id != id || it.tag != tag } + waiting.size
        most = maxOf(most, count)
        if (count >= 50) {
            dropped++
            return
        }
        val entry = Waiting(tag, id)
        later(lag) {
            waiting += entry
            later(if (lag == 0L) 0 else 200) { if (waiting.remove(entry)) super.notify(tag, id, notification) }
        }
    }

    @Implementation
    override fun cancel(tag: String?, id: Int) = later(lag) {
        waiting.removeAll { it.tag == tag && it.id == id }
        super.cancel(tag, id)
    }

    private fun later(delay: Long, work: () -> Unit) {
        if (delay == 0L) handler.post(work) else handler.postDelayed(work, delay)
    }
}
