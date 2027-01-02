package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.notification.VibrationStyle
import com.wearos.ancsbridge.ui.MainActivity
import com.wearos.ancsbridge.viewmodel.MainViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNotificationManager
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

private const val LINE = "jp.naver.line"

/**
 * Android 16 的訊息群組與摘要。
 *
 * 模擬的系統和真的一樣，貼出與取消都要排隊，App 馬上查詢看不到結果；由 [settle] 讓它處理完。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, QueueingNotificationManager::class])
class MessageGroupTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val system get() = shadowOf(manager) as QueueingNotificationManager
    private val iPhone: FakeIPhone
    private val service = Robolectric.buildService(AncsService::class.java)

    init {
        // 測試環境沒有 Android 16，只讓 App 判斷要不要用摘要時看到這個版本
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 36)
        app.messageGroup
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", 35)
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        iPhone = FakeIPhone(app)
        service.create()
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
        settle()
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private var clock = System.currentTimeMillis() / 1000 * 1000 - 100_000

    private fun receive(uid: Int, category: Int = AncsConstants.CATEGORY_SOCIAL) {
        clock += 1000
        iPhone.notify(uid, category = category)
        iPhone.answer(uid, LINE, "小明", "第 $uid 則", time = clock)
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName(LINE, "LINE")
    }

    /** 系統處理完，App 的檢查也過了。 */
    private fun settle() {
        system.drain()
        idleFor(Duration.ofMillis(2_900))
        system.drain()
        system.regroupLoneSummary()
    }

    private fun swipe(text: String) {
        val swiped = system.swipe { it.message == text }
        // 模擬環境不會把廣播送到 manifest 宣告的接收器，所以自己送到 Intent 指名的那一個
        val intent = shadowOf(swiped.deleteIntent).savedIntent
        (Class.forName(intent.component!!.className).getDeclaredConstructor().newInstance() as BroadcastReceiver)
            .onReceive(app, intent)
    }

    /** 主畫面的「清除通知」：先自己取消，再請服務處理。 */
    private fun clearAll() {
        MainViewModel(app).clearAllNotifications()
        service.get().onStartCommand(Intent(AncsService.ACTION_CLEAR_ALL), 0, 0)
        idle()
    }

    private val texts get() = app.messages.map { it.message }
    private val summary: Notification?
        get() = manager.activeNotifications.map { it.notification }
            .singleOrNull { it.flags and Notification.FLAG_GROUP_SUMMARY != 0 }

    /** 摘要真的離開了。只看摘要旗標不夠：落單而被系統改成一般通知的也沒有旗標，卻還留在清單上。 */
    private fun assertNoCard() {
        assertEquals(emptyList<Int>(), system.regrouped)
        assertFalse(manager.activeNotifications.any { it.id == MessageGroup.NOTIFICATION_ID })
    }

    /**
     * 沒有摘要的群組，Android 16 會在 3 秒後強制併組並重貼一次，小米 Watch 5 就對同一則再提醒一次。
     * 條件見 GroupHelper.isGroupChildWithoutSummary。
     */
    @Test
    fun `every message belongs to a group with a summary so the system does not regroup it`() {
        (1..3).forEach(::receive)
        settle()
        assertEquals(3, texts.size)
        assertEquals(setOf(summary!!.group), app.messages.map { it.group }.toSet())
    }

    /** 重貼摘要就可能多提醒一次；貼在訊息之後，跳出來的可能是摘要。 */
    @Test
    fun `the summary is posted only once and before the message`() {
        receive(1)
        settle()
        receive(2)
        settle()
        assertEquals(listOf(MessageGroup.NOTIFICATION_ID, 1000, 1001), system.posted.filter { it != 1 })
    }

    /** 系統還沒列出剛貼的摘要時，下一則就到了。 */
    @Test
    fun `the summary is posted only once for messages arriving together`() {
        (1..3).forEach(::receive)
        settle()
        assertEquals(1, system.posted.count { it == MessageGroup.NOTIFICATION_ID })
    }

    /** 群組的提醒方式若交給摘要，系統會把訊息靜音。 */
    @Test
    fun `messages alert by themselves and the summary never does`() {
        receive(1)
        settle()
        assertEquals(Notification.GROUP_ALERT_CHILDREN, summary!!.groupAlertBehavior)
        assertEquals(Notification.GROUP_ALERT_CHILDREN, app.messages.single().groupAlertBehavior)
        assertEquals(AncsApplication.CHANNEL_QUIET, summary!!.channelId)
        val flags = Notification.FLAG_ONLY_ALERT_ONCE or Notification.FLAG_LOCAL_ONLY
        assertEquals(flags, summary!!.flags and flags)
    }

    // region 摘要要跟著最後一則離開

    @Test
    fun `the summary stays until the last message is cleared on the iPhone`() {
        receive(1)
        receive(2)
        settle()
        iPhone.remove(1)
        settle()
        assertNotNull(summary)
        iPhone.remove(2)
        settle()
        assertNoCard()
    }

    /** 在 iPhone 打開聊天室，iOS 會一次清除好幾則；處理後面幾則時，前面的還在系統清單上。 */
    @Test
    fun `opening a chat on the iPhone leaves no empty card`() {
        (1..3).forEach(::receive)
        settle()
        (1..3).forEach { iPhone.remove(it) }
        settle()
        assertEquals(emptyList<String>(), texts)
        assertNoCard()
    }

    @Test
    fun `swiping the last message away takes the summary along`() {
        receive(1)
        receive(2)
        settle()
        swipe("第 1 則")
        settle()
        assertNotNull(summary)
        swipe("第 2 則")
        settle()
        assertNoCard()
    }

    @Test
    fun `clearing everything takes the summary along`() {
        receive(1)
        settle()
        clearAll()
        settle()
        assertEquals(emptyList<String>(), texts)
        assertNoCard()
    }

    /** 停在 App 裡一段時間之後，訊息才從通知清單消失，開啟時的那次檢查已經過了。 */
    @Test
    fun `leaving the app removes the summary of messages that are gone`() {
        receive(1)
        settle()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            settle()
            system.swipe { it.message == "第 1 則" }
            scenario.moveToState(Lifecycle.State.CREATED)
            settle()
            assertNoCard()
        }
    }

    /**
     * 點開後停在 App 裡也要檢查：落單的摘要 3 秒後會被系統併組，並改成一般通知，
     * 之後的訊息就沒有摘要了，每則又會提醒兩次。
     */
    @Test
    fun `opening the last message and staying in the app removes the summary in time`() {
        receive(1)
        settle()
        system.swipe { it.message == "第 1 則" }
        idleFor(Duration.ofMillis(1_500)) // 畫面不會馬上出現
        ActivityScenario.launch(MainActivity::class.java).use {
            idleFor(Duration.ofMillis(1_400))
            system.drain()
            system.regroupLoneSummary()
            assertNoCard()
        }
    }

    /** 更換震動方式會刪除原本的頻道，系統會一併清掉那個頻道的訊息，也不告訴 App。 */
    @Test
    fun `changing the vibration leaves no lone summary`() {
        receive(1)
        settle()
        app.setVibration(VibrationStyle.LONG)
        system.swipe { it.message == "第 1 則" }
        settle()
        assertNoCard()
    }

    /** 清除所有資料時，震動方式回到預設，同樣會刪除頻道。 */
    @Test
    fun `clearing all data leaves no lone summary`() {
        app.setVibration(VibrationStyle.LONG)
        receive(1)
        settle()
        app.clearAllData()
        system.swipe { it.message == "第 1 則" }
        settle()
        assertNoCard()
    }

    /** 萬一摘要還是被改成一般通知（例如服務停止期間），重貼會被系統再拿掉摘要身分，要先取消。 */
    @Test
    fun `a summary the system turned into a plain notification is replaced without losing messages`() {
        receive(1)
        settle()
        system.swipe { it.message == "第 1 則" }
        system.regroupLoneSummary()
        assertEquals(listOf(MessageGroup.NOTIFICATION_ID), system.regrouped)
        assertNull(summary)
        receive(2)
        receive(3)
        settle()
        assertEquals(listOf("第 2 則", "第 3 則"), texts)
        assertEquals(setOf(summary!!.group), app.messages.map { it.group }.toSet())
        assertEquals("原本一次、替換一次", 2, system.posted.count { it == MessageGroup.NOTIFICATION_ID })
    }

    /** 服務停止期間，最後一則可能已經不在了。 */
    @Test
    fun `a summary left behind is removed at the next start`() {
        receive(1)
        settle()
        system.swipe { it.message == "第 1 則" }
        ShownNotifications(manager, capacity = 5, app.messageGroup)
        settle()
        assertNoCard()
    }

    /** 1.0.10 貼的訊息不屬於這個群組，滑掉時也不會通知 App，不能讓摘要一直等它。 */
    @Test
    fun `a message left by an older version does not keep the summary`() {
        manager.notify(5000, builder().setGroup("ancs_5000").build())
        receive(1)
        settle()
        iPhone.remove(1)
        settle()
        assertNoCard()
    }

    // endregion

    // region 取消摘要時，系統會連同群組裡的訊息一起取消，還在排隊的也算

    @Test
    fun `a new message is not lost when the last old one is cleared right after it`() {
        receive(1)
        settle()
        receive(2)
        iPhone.remove(1)
        settle()
        assertEquals(listOf("第 2 則"), texts)
        assertNotNull(summary)
    }

    @Test
    fun `a new message is not lost when the last old one is swiped away`() {
        receive(1)
        settle()
        receive(2)
        swipe("第 1 則")
        settle()
        assertEquals(listOf("第 2 則"), texts)
    }

    @Test
    fun `a first message is not lost when the user leaves the app`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            receive(1)
            scenario.moveToState(Lifecycle.State.CREATED)
            settle()
            assertEquals(listOf("第 1 則"), texts)
        }
    }

    /** 檢查的時間剛好到了，新訊息又正在排隊。 */
    @Test
    fun `a message arriving just before the check is not lost`() {
        receive(1)
        settle()
        iPhone.remove(1)
        system.drain()
        idleFor(Duration.ofMillis(900))
        receive(2)
        idleFor(Duration.ofMillis(200))
        settle()
        assertEquals(listOf("第 2 則"), texts)
        assertNotNull(summary)
    }

    /** 摘要的取消還在排隊，看起來仍在清單上；沒有重貼的話，新訊息會被強制併組。 */
    @Test
    fun `a message right after the summary left gets a new one`() {
        receive(1)
        settle()
        iPhone.remove(1)
        system.drain()
        idleFor(Duration.ofMillis(1_100))
        receive(2)
        settle()
        assertEquals(listOf("第 2 則"), texts)
        assertNotNull(summary)
    }

    @Test
    fun `a message arriving while everything is cleared is not lost`() {
        receive(1)
        settle()
        receive(2)
        clearAll()
        settle()
        assertEquals(listOf("第 2 則"), texts)
        assertNotNull(summary)
    }

    // endregion

    // region 系統主執行緒卡住時，貼出與取消都要等它恢復。手錶記錄裡最長 1.51 秒

    private val stalls = listOf(1_000L, 1_500L, 1_900L)

    /** 每種延遲都從空的清單開始；[scenario] 回傳最後要留下的那一則。 */
    private fun afterEachStall(stalls: List<Long> = this.stalls, scenario: (stall: Long) -> Int) {
        for (stall in stalls) {
            val kept = scenario(stall)
            idleFor(Duration.ofSeconds(5))
            system.stall = null
            settle()
            assertEquals("延遲 $stall 毫秒", listOf("第 $kept 則"), texts)
            assertNotNull("延遲 $stall 毫秒", summary)
            iPhone.remove(kept)
            settle()
            assertNoCard()
        }
    }

    private var nextUid = 1

    /** 系統還沒處理到，清單上什麼都看不到，不能當成沒有訊息。不管卡多久都一樣。 */
    @Test
    fun `the first message is not lost when the system is slow`() = afterEachStall(stalls + listOf(2_500L, 4_500L)) { stall ->
        system.stall = stall
        receive(++nextUid)
        nextUid
    }

    @Test
    fun `a message right after the last one was cleared is not lost when the system is slow`() = afterEachStall { stall ->
        receive(++nextUid)
        settle()
        iPhone.remove(nextUid)
        system.drain()
        system.stall = stall
        idleFor(Duration.ofMillis(100))
        receive(++nextUid)
        nextUid
    }

    /** 摘要的取消已經送出、還沒處理時，來了新的一則。 */
    @Test
    fun `a message while the summary is leaving is not lost when the system is slow`() {
        for (gap in listOf(1_010L, 1_200L, 2_100L)) {
            afterEachStall { stall ->
                receive(++nextUid)
                settle()
                iPhone.remove(nextUid)
                system.drain()
                system.stall = stall
                idleFor(Duration.ofMillis(gap))
                receive(++nextUid)
                nextUid
            }
        }
    }

    /** 換摘要時舊的還在清單上，下一則又到了；再取消一次會取消到新的摘要。 */
    @Test
    fun `messages are not lost when the system is slow to replace the summary`() {
        for (stall in stalls) {
            receive(++nextUid)
            settle()
            system.swipe { it.message == "第 $nextUid 則" }
            system.regroupLoneSummary()
            system.regrouped.clear()
            system.stall = stall
            receive(++nextUid)
            idleFor(Duration.ofMillis(stall - 100))
            receive(++nextUid)
            idleFor(Duration.ofSeconds(5))
            system.stall = null
            settle()
            assertEquals("延遲 $stall 毫秒", listOf("第 ${nextUid - 1} 則", "第 $nextUid 則"), texts)
            assertNotNull("延遲 $stall 毫秒", summary)
            iPhone.remove(nextUid - 1)
            iPhone.remove(nextUid)
            settle()
            assertNoCard()
        }
    }

    /** 檢查時訊息的移除還在排隊，看起來還有訊息，之後也沒有別的變動。 */
    @Test
    fun `the summary leaves with the last message even when the system is slow`() {
        for (stall in stalls) {
            receive(++nextUid)
            settle()
            system.stall = stall
            iPhone.remove(nextUid)
            idleFor(Duration.ofMillis(stall))
            system.stall = null
            settle()
            assertNoCard()
        }
    }

    /** 檢查時摘要還沒列出，之後也沒有別的變動。只檢查一次的話，系統恢復後會留下空的卡片。 */
    @Test
    fun `a message cleared while the system is stuck leaves no empty card`() {
        for (stall in stalls + listOf(2_500L, 6_000L)) {
            system.stall = stall
            receive(++nextUid)
            idleFor(Duration.ofMillis(100))
            iPhone.remove(nextUid)
            idleFor(Duration.ofMillis(stall)) // 全部處理完，系統恢復正常
            system.stall = null
            settle()
            assertEquals("延遲 $stall 毫秒", emptyList<String>(), texts)
            assertNoCard()
        }
    }

    /** 摘要一直沒有列出也不能永遠查下去，會耗電。 */
    @Test
    fun `the app stops looking for a summary that never appears`() {
        system.stall = 600_000
        receive(1)
        idleFor(Duration.ofSeconds(15))
        val queries = system.queries
        idleFor(Duration.ofSeconds(60))
        assertEquals(queries, system.queries)
    }

    /** 訊息可能留在清單上一整天，不能每秒都去查一次。 */
    @Test
    fun `the app stops looking while a message stays listed`() {
        receive(1)
        system.drain()
        idleFor(Duration.ofSeconds(10))
        val queries = system.queries
        idleFor(Duration.ofSeconds(60))
        assertEquals(queries, system.queries)
        assertEquals(listOf("第 1 則"), texts)
    }

    // endregion

    /** 通話中的通知滑不掉，斷線後要由 App 移除；它也不能提醒。 */
    @Test
    fun `a call in progress does not alert and takes the summary along`() {
        receive(1, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        settle()
        assertEquals(Notification.GROUP_ALERT_SUMMARY, app.messages.single().groupAlertBehavior)
        iPhone.dropLink()
        settle()
        assertEquals(0, app.messages.size)
        assertNoCard()
    }

    /** 較舊的 Android 不會強制併組，用摘要只會多出風險，維持每則各自一組。 */
    @Test
    fun `before Android 16 every message stays on its own`() {
        val shown = ShownNotifications(manager, capacity = 5, MessageGroup(app))
        (1L..2L).forEach { shown.show(shown.idFor(it), builder(), alerts = false) }
        settle()
        assertNoCard()
        assertEquals(2, app.messages.map { it.group }.toSet().size)
        assertEquals(listOf(Notification.GROUP_ALERT_ALL), app.messages.map { it.groupAlertBehavior }.distinct())
    }

    private fun builder() = NotificationCompat.Builder(app, "test").setSmallIcon(android.R.drawable.ic_dialog_info)
}

/**
 * 照 Android 16 的規則：貼出與取消都排進同一個佇列，取消摘要會連帶取消同群組的訊息，
 * 落單的摘要 3 秒後會被改成一般通知（NotificationManagerService.convertSummaryToNotificationLocked）。
 */
@Implements(NotificationManager::class)
class QueueingNotificationManager : ShadowNotificationManager() {
    private val queue = ArrayDeque<() -> Unit>()
    private val handler = Handler(Looper.getMainLooper())

    /** 系統主執行緒卡住多少毫秒：貼出與取消過了這段時間才依序處理。null 是由 [drain] 決定何時處理。 */
    var stall: Long? = null
    var queries = 0
        private set
    val posted = mutableListOf<Int>()
    val regrouped = mutableListOf<Int>()

    /** 3 秒到了，系統檢查落單的摘要。 */
    fun regroupLoneSummary() {
        val all = listed()
        all.filter { it.notification.isSummary && all.count { other -> other.notification.group == it.notification.group } == 1 }
            .forEach {
                regrouped += it.id
                it.notification.flags = it.notification.flags and Notification.FLAG_GROUP_SUMMARY.inv()
            }
    }

    private val Notification.isSummary get() = flags and Notification.FLAG_GROUP_SUMMARY != 0

    fun drain() {
        while (queue.isNotEmpty()) queue.removeFirst()()
    }

    private fun enqueue(work: () -> Unit) {
        queue += work
        // 先進先出，所以時間到了就處理最前面的那一件；已經被 drain 處理完就沒有事
        stall?.let { handler.postDelayed({ queue.removeFirstOrNull()?.invoke() }, it) }
    }

    @Implementation
    override fun getActiveNotifications(): Array<StatusBarNotification> {
        queries++
        return super.getActiveNotifications()
    }

    /** 使用者滑掉或點開：系統先移除，之後才通知 App，所以不必排隊。 */
    fun swipe(which: (Notification) -> Boolean): Notification {
        val target = listed().single { which(it.notification) }
        super.cancel(target.tag, target.id)
        return target.notification
    }

    private fun listed() = super.getActiveNotifications().toList()

    @Implementation
    override fun notify(tag: String?, id: Int, notification: Notification) {
        posted += id
        enqueue {
            // 系統記得這一則是被併組的摘要，更新它也拿不回摘要身分（wasSummaryAutogrouped）
            val old = listed().find { it.id == id && it.tag == tag }?.notification
            if (notification.isSummary && old != null && !old.isSummary) {
                notification.flags = notification.flags and Notification.FLAG_GROUP_SUMMARY.inv()
            }
            super.notify(tag, id, notification)
        }
    }

    @Implementation
    override fun cancel(tag: String?, id: Int) {
        enqueue {
            val target = listed().find { it.id == id && it.tag == tag }?.notification
            super.cancel(tag, id)
            if (target != null && target.isSummary) {
                listed().filter { it.notification.group == target.group }.forEach { super.cancel(it.tag, it.id) }
            }
        }
    }
}
