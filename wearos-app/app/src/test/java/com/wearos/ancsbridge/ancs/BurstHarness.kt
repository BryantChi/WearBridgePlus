package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.PairedIPhone
import org.junit.After
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNotificationManager
import java.time.Duration

/** 一則貼出的訊息。[alerts] 是走會提醒的頻道。 */
internal data class Post(val text: String?, val alerts: Boolean)

/** 記下每一次貼出與取消。清單上最多只有 [LIMIT] 則，看清單會少算。 */
@Implements(NotificationManager::class)
class PostLog : ShadowNotificationManager() {
    internal val posts = mutableListOf<Post>()

    /** 每貼出一則訊息就呼叫一次。 */
    internal var onMessage: () -> Unit = {}

    /** 所有貼出的編號與內容，依先後順序。 */
    internal val all = mutableListOf<Pair<Int, Notification>>()

    @Implementation
    override fun notify(tag: String?, id: Int, notification: Notification) {
        if (id >= 1000) posts += Post(notification.message, notification.channelId != AncsApplication.CHANNEL_QUIET)
        all += id to notification
        super.notify(tag, id, notification)
        if (id >= 1000) onMessage()
    }

    /** App 取消的訊息。 */
    internal val cancelled = mutableListOf<Int>()

    @Implementation
    override fun cancel(tag: String?, id: Int) {
        if (id >= 1000) cancelled += id
        super.cancel(tag, id)
    }
}

/** 手錶上最多列出幾則訊息。 */
internal const val LIMIT = 38

/** iPhone 一次送來很多通知時共用的動作。舊通知有 146 則，和 2026-12-29 發生時差不多。 */
abstract class BurstHarness {
    private class Content(val title: String, val text: String, val time: Long?)

    protected val app = RuntimeEnvironment.getApplication() as AncsApplication
    protected var service = Robolectric.buildService(AncsService::class.java)
        private set
    protected val now = System.currentTimeMillis() / 1000 * 1000 // ANCS 的時間只到秒
    private val iPhone: FakeIPhone
    private val contents = HashMap<Int, Content>()

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        iPhone = FakeIPhone(app)
        PairedIPhone.remember(app, iPhone.device)
        lastHandled(now - 60_000)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    /** 上次連線時，處理到哪個時間的訊息。null 是第一次連線。 */
    protected fun lastHandled(time: Long?) {
        app.getSharedPreferences("wearbridge", 0).edit()
            .apply { if (time == null) remove(MissedMessages.KEY) else putLong(MissedMessages.KEY, time) }.commit()
    }

    protected fun connect() {
        service.create()
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
    }

    /** 手錶重新開機或 App 更新：程序裡的記憶全部消失。 */
    protected fun restart() {
        service.destroy()
        startAgain()
    }

    /** 服務已經結束，再次啟動並連線。 */
    protected fun startAgain() {
        startOver()
        connect()
    }

    /** 服務已經結束，準備好再次啟動，還沒連線。 */
    protected fun startOver() {
        idle()
        service = Robolectric.buildService(AncsService::class.java)
    }

    protected fun dropLink() {
        iPhone.dropLink()
        idle()
    }

    protected fun reconnect() {
        iPhone.dropLink()
        idleFor(Duration.ofSeconds(4))
        iPhone.accept()
    }

    /** iPhone 的服務改變了，手錶在同一條連線上重新訂閱。測試類別的 shadows 要有 [ServiceGatt]。 */
    protected fun subscribeAgain() {
        iPhone.changeServices()
        idleFor(Duration.ofSeconds(4))
    }

    /**
     * 過了 [seconds] 秒。模擬環境的 currentTimeMillis 不會前進，所以改把連線開始與已收到事件的時間往回調，
     * 對程式來說是一樣的。
     */
    protected fun pass(seconds: Long) {
        idle()
        moveSessionBack(seconds)
        field<List<Any>>(service.get(), "unfinishedEvents").forEach { moveBack(field(it, "receivedAt"), "time", seconds) }
        idleFor(Duration.ofSeconds(seconds))
    }

    /** 連線已經 [seconds] 秒了，但剛才收到的仍算剛剛收到。 */
    protected fun moveSessionBack(seconds: Long) = moveBack(field(service.get(), "session"), "startedAt", seconds)

    /** 這次連線到現在多久，毫秒。 */
    protected fun connectedFor(): Long = System.currentTimeMillis() - field<Long>(field(service.get(), "session"), "startedAt")

    private fun <T> field(of: Any, name: String): T {
        @Suppress("UNCHECKED_CAST")
        return of.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(of) as T
    }

    private fun moveBack(of: Any, name: String, seconds: Long) =
        of.javaClass.getDeclaredField(name).apply { isAccessible = true }.let { it.setLong(of, it.getLong(of) - seconds * 1000) }

    @Suppress("LongParameterList") // 對應 ANCS 的各個欄位
    protected fun send(
        uid: Int, text: String, time: Long? = now, flags: Int = 0, event: Int = AncsConstants.EVENT_ID_ADDED,
        category: Int = AncsConstants.CATEGORY_SOCIAL, title: String = "小明"
    ) {
        contents[uid] = Content(title, text, time)
        iPhone.notify(uid, event, category, flags)
    }

    protected fun remove(uid: Int, category: Int = AncsConstants.CATEGORY_SOCIAL) = iPhone.remove(uid, category)

    /** 通知中心裡的舊通知，每則相隔一分鐘，最新的是一小時前。[from] 是第一則的編號，每次重送都不同。 */
    protected fun sendOldOnes(from: Int, flags: Int = 0, count: Int = 146) =
        repeat(count) { send(from + it, "舊 $it", now - 3_600_000 - it * 60_000L, flags) }

    /** 依手錶要求的先後回答，直到沒有新的要求。沒有呼叫時，iPhone 就是停住不回答。 */
    protected fun answerAll() {
        repeat(2) {
            idle()
            var last: ByteArray? = null
            while (iPhone.link.latestWrittenBytes !== last) {
                last = iPhone.link.latestWrittenBytes
                answerOne()
            }
            idleFor(Duration.ofMillis(1_100)) // 沒有回答的，手錶隔 1 秒再讀一次
        }
    }

    /** 除了 [uid] 都回答。手錶一次只讀一則，所以輪到它時就停住。 */
    protected fun answerAllBut(uid: Int) {
        var last: ByteArray? = null
        while (iPhone.link.latestWrittenBytes !== last && iPhone.lastReadUid != uid) {
            last = iPhone.link.latestWrittenBytes
            answerOne()
            idle()
        }
    }

    /** 回答下一則的內容。手錶先問 App 名稱的話，也一起回答。 */
    protected fun answerNextMessage() {
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) {
            answerOne()
            idle()
        }
        answerOne()
        idle()
    }

    /** 只回答手錶目前的要求：某一則的內容，或 App 的名稱。 */
    protected fun answerOne() {
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) {
            iPhone.answerAppName("app", "LINE")
            return
        }
        val uid = iPhone.lastReadUid ?: return
        val content = contents.getValue(uid)
        iPhone.answer(uid, "app", content.title, content.text, time = content.time)
    }

    /** 回答完之後，上次呼叫到現在貼出的訊息，包括同編號的更新。 */
    internal fun shown(): List<Post> {
        answerAll()
        val log = Shadow.extract<PostLog>(app.getSystemService(NotificationManager::class.java))
        return log.posts.toList().also { log.posts.clear() }
    }

    protected companion object {
        const val OLD = AncsConstants.EVENT_FLAG_PRE_EXISTING
    }
}
