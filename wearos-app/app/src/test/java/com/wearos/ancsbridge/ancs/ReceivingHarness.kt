package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import org.junit.After
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.Calendar

/**
 * 走完幾個小時到一整晚：iPhone 有自己的通知中心，每次重新訂閱都換新編號重列一次。
 *
 * App 的時鐘由測試推進。測試類別要設定 `instrumentedPackages = ["com.wearos.ancsbridge"]`，
 * 模擬環境才會攔截 App 讀取的時間。
 */
abstract class ReceivingHarness {

    /** 連線還在，卻收不到的幾種可能。實際原因未確認。 */
    enum class Fault {
        NONE,
        /** 手錶系統裡的登記被清掉：iPhone 照常送、照常回答，App 什麼都收不到。 */
        REGISTRATION_LOST,
        /** iPhone 不再送事件，但問它會回答。重新訂閱就好。 */
        NOT_PUSHED,
        /** iPhone 什麼都不回答，直到斷線重連。 */
        SILENT_LINK,
        /** 重連也沒有用。 */
        SILENT_FOREVER
    }

    private class Item(val app: String, val title: String, val text: String, val time: Long, val category: Int)

    protected val app = RuntimeEnvironment.getApplication() as AncsApplication
    protected val manager: NotificationManager = app.getSystemService(NotificationManager::class.java)
    protected val service = Robolectric.buildService(AncsService::class.java)
    protected val iPhone: FakeIPhone
    protected val link get() = iPhone.link as ServiceGatt
    private val center = mutableListOf<Item>()
    private val byUid = HashMap<Int, Item>()
    private var nextUid = 1
    private var faultyLink: ServiceGatt? = null
    private var faultySubscription = 0
    private var fault = Fault.NONE

    /** iPhone 每次回答前停多久。 */
    protected var answerDelayMs = 0L

    /** 收到讀取通知內容的要求也不回答。問 App 名稱照常回答。 */
    protected var neverReads: (String) -> Boolean = { false }

    /** iPhone 就在旁邊，手錶一連就接通。 */
    protected var isNear = true

    private var listedLink: ServiceGatt? = null
    private var listedSubscription = 0
    private var answered: ByteArray? = null

    protected val now get() = SystemClock.uptimeMillis() / 1000 * 1000 // ANCS 的時間只到秒

    init {
        val evening = Calendar.getInstance().apply { clear(); set(2027, Calendar.JANUARY, 2, 0, 2, 0) }.timeInMillis
        SystemClock.setCurrentTimeMillis(evening)
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        iPhone = FakeIPhone(app)
        PairedIPhone.remember(app, iPhone.device)
        app.getSharedPreferences("wearbridge", 0).edit().putLong(MissedMessages.KEY, now - 60_000).commit()
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    /** 連線，並等到連線穩定（超過 60 秒）。 */
    protected fun connect() {
        service.create()
        send(AncsService.ACTION_START)
        pass(70)
    }

    protected fun send(action: String) {
        service.get().onStartCommand(Intent(action), 0, 0)
        idle()
    }

    protected fun breakLink(kind: Fault) {
        fault = kind
        faultyLink = link
        faultySubscription = link.subscriptionsTo(AncsConstants.NOTIFICATION_SOURCE_UUID)
        if (kind == Fault.REGISTRATION_LOST) link.forgetRegistrations()
        link.readStatus = if (isSilent) null else 0
    }

    /** 重新訂閱或重新連線後，有的原因就好了。 */
    private val isSubscribedAgain
        get() = link !== faultyLink || link.subscriptionsTo(AncsConstants.NOTIFICATION_SOURCE_UUID) > faultySubscription

    private val isSilent get() = fault == Fault.SILENT_FOREVER || fault == Fault.SILENT_LINK && link === faultyLink
    private val isPushing get() = !isSilent && (fault != Fault.NOT_PUSHED || isSubscribedAgain)

    /** 已放在通知中心、還沒送到手錶的舊通知。 */
    protected fun fillCenter(count: Int) = repeat(count) {
        center += Item(LINE, "小明", "舊 $it", now - 3_600_000 - (count - it) * 60_000L, AncsConstants.CATEGORY_SOCIAL)
    }

    /** iPhone 收到一則新的。 */
    protected fun receive(
        text: String, from: String = LINE, category: Int = AncsConstants.CATEGORY_SOCIAL, title: String = "小明", time: Long = now
    ) {
        arrive(text, from, category, title, time)
        serve()
    }

    /** 同 [receive]，但手錶還沒讀到內容。 */
    protected fun arrive(
        text: String, from: String = LINE, category: Int = AncsConstants.CATEGORY_SOCIAL, title: String = "小明", time: Long = now
    ) {
        val item = Item(from, title, text, time, category)
        center += item
        val uid = add(item)
        if (isPushing) iPhone.notify(uid, AncsConstants.EVENT_ID_ADDED, category)
    }

    /** 手錶要讀的都讀完了。 */
    protected val isDoneReading: Boolean
        get() = (AncsService::class.java.getDeclaredField("unfinishedEvents").apply { isAccessible = true }.get(service.get()) as List<*>)
            .isEmpty()

    private fun add(item: Item) = nextUid++.also { byUid[it] = item }

    protected fun sleep(minutes: Long) {
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(minutes))
        idle()
    }

    protected fun pass(seconds: Long, step: Long = 1) {
        repeat((seconds / step).toInt()) {
            idleFor(Duration.ofSeconds(step))
            serve()
        }
    }

    /** iPhone 這一端：接通、重列、回答。 */
    protected fun serve(most: Int = Int.MAX_VALUE) {
        idle()
        if (isNear && iPhone.connectionAttempts > 0 && link.isWaiting) iPhone.accept()
        relistIfSubscribed()
        repeat(most) {
            if (!link.isConnected || isSilent) return
            val asked = iPhone.link.latestWrittenBytes ?: return
            if (asked === answered) return
            if (answerDelayMs > 0) idleFor(Duration.ofMillis(answerDelayMs))
            answered = asked
            answer(asked)
            idle()
            relistIfSubscribed()
        }
    }

    private fun answer(asked: ByteArray) {
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) {
            val name = String(asked, 1, (1 until asked.size).first { asked[it] == 0.toByte() } - 1)
            iPhone.answerAppName(name, "App")
            return
        }
        val uid = iPhone.lastReadUid ?: return
        val item = byUid[uid] ?: return
        if (!neverReads(item.text)) iPhone.answer(uid, item.app, item.title, item.text, time = item.time)
    }

    /** 訂閱 Notification Source 就是新的工作階段：編號從頭算，整個通知中心重列一次並標成舊通知。 */
    private fun relistIfSubscribed() {
        val count = link.subscriptionsTo(AncsConstants.NOTIFICATION_SOURCE_UUID)
        if (link === listedLink && count == listedSubscription || count == 0) return
        listedLink = link
        listedSubscription = count
        if (!isPushing) return
        nextUid = 1
        byUid.clear()
        val uids = center.map { add(it) to it.category }
        uids.forEach { (uid, category) -> iPhone.push(uid, category, AncsConstants.EVENT_FLAG_PRE_EXISTING) }
        idle()
    }

    private val log: PostLog get() = Shadow.extract(manager)
    internal val posts get() = log.posts
    protected val cancelled get() = log.cancelled
    protected val statusTexts
        get() = log.all.filter { it.first == AncsService.SERVICE_NOTIFICATION_ID }
            .map { it.second.extras.getCharSequence("android.text").toString() }
    protected val listed get() = app.messages.map { it.message }
    protected fun count(event: DiagnosticEvent) = app.diagnostics.state.value.count(event)
    protected val state get() = AncsService.sharedConnectionState.value

    /** 目前為止重新訂閱幾次（第一次訂閱不算），所有連線加起來。 */
    protected val resubscriptions get() = iPhone.links.sumOf {
        (it as ServiceGatt).subscriptionsTo(AncsConstants.NOTIFICATION_SOURCE_UUID)
    } - 1

    protected companion object {
        const val LINE = "jp.naver.line"
        const val MAIL = "com.apple.mobilemail"
    }
}
