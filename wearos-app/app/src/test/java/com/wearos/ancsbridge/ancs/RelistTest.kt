package com.wearos.ancsbridge.ancs

import android.app.Notification
import android.app.NotificationManager
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.notification.AppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import java.time.Duration

private const val MINUTE = 60_000L
private const val UNLISTED_CARD = 994
private const val SUMMARY = 995
private const val MODIFIED = AncsConstants.EVENT_ID_MODIFIED

/**
 * 重新訂閱或重新連線後，iPhone 換了編號，把同樣的通知重列一次。手錶上的卡片要認得新編號，
 * 之後在 iPhone 清掉時才會跟著消失。認錯比認不出來嚴重，所以分不清時一律不動。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class, ServiceGatt::class])
class RelistTest : BurstHarness() {

    private val manager = app.getSystemService(NotificationManager::class.java)
    private val log get() = Shadow.extract<PostLog>(manager)
    private val listed get() = app.messages.map { it.message }.toSet()
    private val unlisted: Int
        get() = manager.activeNotifications.find { it.id == UNLISTED_CARD }?.notification?.extras
            ?.getCharSequence(Notification.EXTRA_TITLE)?.let { Regex("\\d+").find(it)!!.value.toInt() } ?: 0

    /** 收到幾則，之後 iPhone 換編號。訊息 [texts] 的時間各差一分鐘。 */
    private fun receive(vararg texts: String) {
        connect()
        pass(61)
        texts.forEachIndexed { i, text -> send(1 + i, text, timeOf(text)) }
        answerAll()
    }

    /** 內容相同的時間也相同。 */
    private fun timeOf(text: String) = now - (text.hashCode() and 15) * MINUTE

    private fun relist(from: Int, vararg texts: String) {
        texts.forEachIndexed { i, text -> send(from + i, text, timeOf(text), OLD) }
        answerAll()
    }

    private fun settle() {
        pass(61)
        answerAll()
    }

    private fun clear(uid: Int) {
        remove(uid)
        idleFor(Duration.ofSeconds(2))
    }

    /** 同一條連線與重新連線，走的是同一段程式。 */
    private fun eachWay(check: () -> Unit) {
        receive("甲", "乙", "丙")
        subscribeAgain()
        check()
        service.destroy()
        manager.cancelAll()
        startOver()
        lastHandled(now - MINUTE)
        receive("甲", "乙", "丙")
        reconnect()
        check()
    }

    @Test
    fun `one cleared on the iPhone leaves the watch too`() = eachWay {
        val posts = log.all.size
        relist(11, "甲", "乙", "丙")
        settle()
        assertEquals("重列時什麼都不貼", posts, log.all.size)
        clear(12)
        assertEquals(setOf("甲", "丙"), listed)
        clear(11)
        clear(13)
        assertEquals(emptySet<String>(), listed)
        idleFor(Duration.ofSeconds(5))
        assertTrue("摘要也要收掉", manager.activeNotifications.none { it.id == SUMMARY })
        assertEquals("自始至終沒有貼出", posts, log.all.size)
    }

    /** 早上一看到就清掉，這時可能還沒重列完。讀完才知道有沒有另一則一樣的。 */
    @Test
    fun `one cleared while they are listed again leaves a little later`() = eachWay {
        relist(11, "甲", "乙", "丙")
        clear(12)
        assertEquals(setOf("甲", "乙", "丙"), listed)
        settle()
        idleFor(Duration.ofSeconds(2))
        assertEquals(setOf("甲", "丙"), listed)
    }

    /** 第一則到、清掉，第二則一樣的才到。清掉的是哪一則已經分不清了。 */
    @Test
    fun `a second one that looks the same arrives after the first was cleared`() {
        receive("甲", "乙")
        subscribeAgain()
        relist(11, "甲")
        clear(11)
        relist(12, "甲", "乙")
        settle()
        assertEquals(setOf("甲", "乙"), listed)
        clear(12)
        assertEquals("這一則也分不清", setOf("甲", "乙"), listed)
        clear(13)
        assertEquals(setOf("甲"), listed)
    }

    @Test
    fun `two on the iPhone that look the same are told apart by nobody`() {
        receive("照片", "照片")
        assertEquals("前提", 2, app.messages.size)
        subscribeAgain()
        relist(11, "照片", "照片")
        settle()
        clear(11)
        clear(12)
        assertEquals(2, app.messages.size)
    }

    @Test
    fun `one on the watch and two on the iPhone`() {
        receive("照片", "照片")
        manager.cancel(manager.activeNotifications.first { it.id >= 1000 }.id) // 滑掉一則
        idleFor(Duration.ofSeconds(5))
        subscribeAgain()
        relist(11, "照片", "照片")
        settle()
        clear(11)
        assertEquals(setOf("照片"), listed)
    }

    @Test
    fun `two on the watch and one on the iPhone`() {
        receive("照片", "照片")
        subscribeAgain()
        relist(11, "照片")
        settle()
        send(11, "照片改", timeOf("照片"), event = MODIFIED)
        answerAll()
        assertEquals("更新時也分不清是哪一張", listOf("照片", "照片", "照片改"), app.messages.map { it.message }.sortedBy { it })
        clear(11)
        assertEquals(listOf("照片", "照片"), app.messages.map { it.message })
    }

    /** 手錶上兩張一樣的，少掉一張的方式。 */
    private enum class Gone(val act: RelistTest.() -> Unit) {
        SWIPED({ manager.cancel(app.messageIds("照片").first()) }),
        PUSHED_OUT({
            (100 until 100 + LIMIT - 1).forEach { send(it, "新 $it") }
            answerAll()
            remove(100) // 留一個位置，之後貼新的才不會又擠掉一張
        })
    }

    /** 每一種都從頭來過。 */
    private fun <K, T> List<K>.eachFromStart(result: (K) -> T) = associateWith {
        if (it != first()) {
            service.destroy()
            manager.cancelAll()
            startOver()
            lastHandled(now - MINUTE)
        }
        result(it)
    }

    /** iPhone 只剩一則，手錶有兩張，分不清是哪一張。少了一張之後，剩下的也可能是另一則，不能因此當成分得清。 */
    private fun <T> eachWayToLoseOne(result: () -> T) = Gone.entries.eachFromStart { gone ->
        receive("照片", "照片")
        subscribeAgain()
        relist(11, "照片")
        settle()
        gone.act(this)
        idleFor(Duration.ofSeconds(5))
        assertEquals("前提：$gone", 1, app.messageIds("照片").size)
        result()
    }

    @Test
    fun `losing one of two does not tell which one is cleared`() {
        val left = eachWayToLoseOne {
            clear(11)
            app.messageIds("照片").size
        }
        assertEquals(Gone.entries.associateWith { 1 }, left)
    }

    @Test
    fun `losing one of two does not tell which one is updated`() {
        val left = eachWayToLoseOne {
            send(11, "照片改", timeOf("照片"), event = MODIFIED)
            answerAll()
            app.messageIds("照片").size to app.messageIds("照片改").size
        }
        assertEquals(Gone.entries.associateWith { 1 to 1 }, left)
    }

    /** 手錶上有兩張一樣的與同一秒的丙，iPhone 只剩一張照片，重列時標示的時間是 [time]。之後它更新成和丙一模一樣。 */
    private fun updateToLookLikeAnother(time: Long? = now) {
        connect()
        pass(61)
        listOf("照片", "照片", "丙").forEachIndexed { i, text -> send(1 + i, text, now) }
        answerAll()
        subscribeAgain()
        send(11, "照片", time, OLD)
        answerAll()
        settle()
        send(11, "丙", now, event = MODIFIED)
        answerAll()
        assertEquals("前提", listOf("丙", "照片", "照片"), app.messages.map { it.message }.sortedBy { it })
    }

    /** 對應只看重列時的內容。更新後看起來像丙，也不是丙那一張。 */
    @Test
    fun `clearing one that was updated to look like another card`() {
        updateToLookLikeAnother()
        clear(11)
        assertEquals(setOf("照片", "丙"), listed)
    }

    @Test
    fun `updating one that was updated to look like another card`() {
        updateToLookLikeAnother()
        send(11, "丙改", now, event = MODIFIED)
        answerAll()
        assertEquals("不能寫到丙那一張", setOf("照片", "丙", "丙改"), listed)
    }

    /** 重列時沒有時間就不能配對，更新後有了時間也一樣。 */
    @Test
    fun `one relisted without a time is not matched after an update either`() {
        updateToLookLikeAnother(time = null)
        clear(11)
        assertEquals(setOf("照片", "丙"), listed)
    }

    /** 重列完之後才到的有自己的卡片，更新後看起來像丙，清掉的也只是它自己。 */
    @Test
    fun `a new one updated to look like an old card`() {
        connect()
        pass(61)
        send(1, "丙", now)
        answerAll()
        subscribeAgain()
        settle()
        send(20, "新", now)
        answerAll()
        send(20, "丙", now, event = MODIFIED)
        answerAll()
        clear(20)
        assertEquals(setOf("丙"), listed)
    }

    /** 滑掉整疊時，系統連同摘要把兩張一起清掉。 */
    @Test
    fun `losing both with the summary`() {
        receive("照片", "照片")
        subscribeAgain()
        relist(11, "照片")
        settle()
        manager.cancelAll()
        idleFor(Duration.ofSeconds(5))
        send(12, "別則")
        send(11, "照片改", timeOf("照片"), event = MODIFIED)
        answerAll()
        assertEquals(setOf("別則", "照片改"), listed)
        clear(11)
        assertEquals(setOf("別則"), listed)
    }

    /** 下一次換編號時重新計算。那時兩邊都只剩一則，就當成同一則，照常跟著 iPhone。 */
    @Test
    fun `the next change of numbers counts again`() {
        receive("照片", "照片")
        subscribeAgain()
        relist(11, "照片")
        settle()
        manager.cancel(app.messageIds("照片").first())
        idleFor(Duration.ofSeconds(5))
        subscribeAgain()
        relist(21, "照片")
        settle()
        assertEquals("前提", 1, app.messageIds("照片").size)
        clear(21)
        assertEquals(emptySet<String>(), listed)
    }

    /** 讀不到的那一則可能和它一樣。 */
    @Test
    fun `one that cannot be read may look the same`() {
        receive("甲", "乙")
        subscribeAgain()
        send(13, "甲", timeOf("甲"), OLD)
        idleFor(Duration.ofSeconds(25)) // 試了三次都沒有回答
        relist(11, "甲", "乙")
        settle()
        clear(11)
        assertEquals(setOf("甲", "乙"), listed)
        remove(13)
        clear(12)
        assertEquals("讀不到的也清掉了，就不會認錯", setOf("甲"), listed)
    }

    @Test
    fun `one without a time is never matched`() {
        connect()
        pass(61)
        send(1, "沒有時間", time = null)
        answerAll()
        subscribeAgain()
        send(11, "沒有時間", time = null, OLD)
        answerAll()
        settle()
        clear(11)
        assertEquals(setOf("沒有時間"), listed)
    }

    @Test
    fun `same text at another time is another message`() {
        receive("甲")
        subscribeAgain()
        send(11, "甲", timeOf("甲") - MINUTE, OLD)
        answerAll()
        settle()
        clear(11)
        assertEquals(setOf("甲"), listed)
    }

    /** 又換了一次編號：只認最新的，舊編號現在是別則的。 */
    @Test
    fun `only the latest numbers count`() {
        receive("甲", "乙")
        subscribeAgain()
        relist(11, "甲", "乙")
        settle()
        subscribeAgain()
        relist(21, "甲", "乙")
        settle()
        clear(11)
        clear(1)
        assertEquals(setOf("甲", "乙"), listed)
        clear(21)
        assertEquals(setOf("乙"), listed)
    }

    /** 前後兩次的編號剛好對調。 */
    @Test
    fun `numbers that changed places`() {
        receive("甲", "乙")
        subscribeAgain()
        relist(11, "甲", "乙")
        settle()
        subscribeAgain()
        relist(11, "乙", "甲")
        settle()
        clear(11)
        assertEquals(setOf("甲"), listed)
    }

    @Test
    fun `an update goes to the same card`() {
        receive("甲", "乙")
        subscribeAgain()
        relist(11, "甲", "乙")
        settle()
        shown()
        send(11, "甲改", timeOf("甲"), event = MODIFIED)
        assertEquals("照平常一樣提醒", listOf(Post("甲改", true)), shown())
        assertEquals(setOf("甲改", "乙"), listed)
        clear(11)
        assertEquals(setOf("乙"), listed)
    }

    /** 重列完之前就更新，還不知道是哪一張，先貼成新的。清掉時兩張都是它的。 */
    @Test
    fun `an update before all are listed`() {
        receive("甲", "乙")
        subscribeAgain()
        relist(11, "甲")
        send(11, "甲改", event = MODIFIED)
        relist(12, "乙")
        assertEquals(setOf("甲", "甲改", "乙"), listed)
        settle()
        clear(11)
        assertEquals(setOf("乙"), listed)
    }

    @Test
    fun `a card swiped away is not looked for elsewhere`() {
        receive("甲", "乙")
        subscribeAgain()
        relist(11, "甲", "乙")
        manager.cancel(app.cardOf("甲"))
        settle()
        clear(11)
        assertEquals(setOf("乙"), listed)
        send(12, "乙改", timeOf("乙"), event = MODIFIED)
        manager.cancel(app.cardOf("乙"))
        answerAll()
        clear(12)
        assertEquals(emptySet<String>(), listed)
    }

    private fun com.wearos.ancsbridge.AncsApplication.messageIds(text: String) =
        getSystemService(NotificationManager::class.java).activeNotifications
            .filter { it.id >= 1000 && it.notification.message == text }.map { it.id }

    private fun com.wearos.ancsbridge.AncsApplication.cardOf(text: String) = messageIds(text).single()

    /** 擠掉的那一張已經不在，不能清到別張。 */
    @Test
    fun `a card pushed out by newer ones`() {
        receive("甲", "乙")
        subscribeAgain()
        relist(11, "甲", "乙")
        settle()
        (100 until 100 + LIMIT - 1).forEach { send(it, "新 $it") }
        answerAll()
        assertEquals("前提：擠掉一張", LIMIT to 1, listed.size to (listed intersect setOf("甲", "乙")).size)
        val others = listed - setOf("甲", "乙")
        clear(11)
        clear(12)
        assertEquals(others, listed)
    }

    /** 之後把 App 設成不顯示，已經在手錶上的還是跟著 iPhone。 */
    @Test
    fun `an app that is filtered now`() {
        receive("甲", "乙")
        app.notificationSettings.update { it.copy(appRules = mapOf("app" to AppRule.BLOCKED)) }
        subscribeAgain()
        relist(11, "甲", "乙", "沒收過")
        settle()
        assertEquals(setOf("甲", "乙"), listed)
        clear(13)
        assertEquals(setOf("甲", "乙"), listed)
        clear(11)
        assertEquals(setOf("乙"), listed)
    }

    @Test
    fun `a call in progress is listed again as before`() {
        receive("甲")
        val active = AncsConstants.CATEGORY_ACTIVE_CALL
        send(2, "通話中", timeOf("通話中"), category = active)
        answerAll()
        subscribeAgain()
        assertEquals(setOf("甲"), listed)
        send(12, "通話中", timeOf("通話中"), OLD, category = active)
        relist(11, "甲")
        assertEquals(setOf("甲", "通話中"), listed)
        settle()
        clear(11)
        assertEquals(setOf("通話中"), listed)
        remove(12, active)
        assertEquals(emptySet<String>(), listed)
    }

    // region 沒有列出的

    private val many = (1..400).map { "補 $it" }
    private fun timeOfMany(i: Int) = now - (i + 1) * 2 * MINUTE

    private fun sendMany(from: Int) {
        many.forEachIndexed { i, text -> send(from + i, text, timeOfMany(i), OLD) }
        answerAll()
    }

    /** 補收 400 則，列出最新的 38 則（前面的），其餘寫在卡片上。 */
    private fun catchUp() {
        lastHandled(now - 20 * 60 * MINUTE)
        connect()
        sendMany(1)
        settle()
        assertEquals("前提", LIMIT to 400 - LIMIT, listed.size to unlisted)
    }

    @Test
    fun `four hundred are listed again and some are cleared`() {
        catchUp()
        val posts = log.all.size
        subscribeAgain()
        sendMany(1001)
        settle()
        assertEquals("重列時什麼都不貼", posts, log.all.size)
        clear(1003)
        assertEquals("清掉的就是那一則", many.take(LIMIT).toSet() - many[2], listed)
        assertEquals("還沒列出的不變", 400 - LIMIT, unlisted)
        (1101..1110).forEach(::remove)
        idleFor(Duration.ofSeconds(2))
        assertEquals(400 - LIMIT - 10, unlisted)
        assertEquals("卡片只更新一次", posts + 1, log.all.size)
        assertEquals(LIMIT - 1, listed.size)
    }

    @Test
    fun `an unlisted one cleared while they are listed again`() {
        catchUp()
        subscribeAgain()
        sendMany(1001)
        clear(1400)
        assertEquals(400 - LIMIT, unlisted)
        settle()
        idleFor(Duration.ofSeconds(2))
        assertEquals(400 - LIMIT - 1, unlisted)
    }

    /** 全部在 iPhone 看過、清掉了。 */
    @Test
    fun `clearing everything leaves nothing on the watch`() {
        catchUp()
        subscribeAgain()
        sendMany(1001)
        (1001..1400).forEach(::remove)
        settle()
        idleFor(Duration.ofSeconds(5))
        assertEquals(emptySet<String>(), listed)
        assertTrue(manager.activeNotifications.none { it.id == UNLISTED_CARD || it.id == SUMMARY })
    }

    /** 列出的和沒有列出的一模一樣，分不清清掉的是哪一則。 */
    @Test
    fun `one listed and one unlisted that look the same`() {
        lastHandled(now - 20 * 60 * MINUTE)
        connect()
        // 最舊的兩則一樣，而且只放得下一則
        val times = (0 until LIMIT - 1).map { now - (it + 1) * MINUTE } + List(2) { now - 60 * MINUTE }
        fun sendAll(from: Int) = times.forEachIndexed { i, time -> send(from + i, if (i < LIMIT - 1) "補 $i" else "照片", time, OLD) }
        sendAll(1)
        answerAll()
        settle()
        assertEquals("前提", LIMIT to 1, listed.size to unlisted)
        assertTrue("前提", "照片" in listed)
        subscribeAgain()
        sendAll(101)
        settle()
        clear(100 + LIMIT)
        assertEquals(LIMIT to 1, listed.size to unlisted)
        subscribeAgain() // 這次 iPhone 只剩一則
        times.dropLast(1).forEachIndexed { i, time -> send(201 + i, if (i < LIMIT - 1) "補 $i" else "照片", time, OLD) }
        settle()
        clear(200 + LIMIT)
        assertEquals("手錶這邊有兩則", LIMIT to 1, listed.size to unlisted)
    }

    /** 一張列出、一則沒有列出，iPhone 只剩一則。之後少了一邊，剩下的也還是分不清。 */
    @Test
    fun `losing the listed or the unlisted one of two`() {
        val left = listOf(true, false).eachFromStart { isCardSwiped ->
            lastHandled(now - 20 * 60 * MINUTE)
            connect()
            val texts = many.take(LIMIT - 1) + "照片"
            fun sendAll(from: Int) = texts.forEachIndexed { i, text -> send(from + i, text, now - (i + 1) * MINUTE, OLD) }
            sendAll(1)
            send(LIMIT + 1, "照片", now - LIMIT * MINUTE, OLD)
            answerAll()
            settle()
            assertEquals("前提", listOf(LIMIT, 1, 1), listOf(listed.size, app.messageIds("照片").size, unlisted))
            subscribeAgain()
            sendAll(101)
            answerAll()
            settle()
            if (isCardSwiped) {
                manager.cancel(app.cardOf("照片"))
            } else {
                manager.cancel(UNLISTED_CARD)
                idleFor(Duration.ofSeconds(3))
                send(900, "新") // 擠掉列出的那一張，數字從零開始算
                answerAll()
            }
            idleFor(Duration.ofSeconds(5))
            assertEquals("前提", 0 to 1, app.messageIds("照片").size to unlisted)
            clear(100 + LIMIT)
            unlisted
        }
        assertEquals("滑掉的是列出的那一張，或「還有幾則」", mapOf(true to 1, false to 1), left)
    }

    /** 更新後看起來像沒有列出的那一則，清掉時「還有幾則」不能少。 */
    @Test
    fun `clearing one that was updated to look like an unlisted one`() {
        lastHandled(now - 20 * 60 * MINUTE)
        connect()
        // 最舊的三則同一秒，只放得下兩張照片
        val times = (0 until LIMIT - 2).map { now - (it + 1) * MINUTE } + List(3) { now - 60 * MINUTE }
        val texts = many.take(LIMIT - 2) + listOf("照片", "照片", "丙")
        texts.forEachIndexed { i, text -> send(1 + i, text, times[i], OLD) }
        answerAll()
        settle()
        assertEquals("前提", listOf(2, 0, 1), listOf(app.messageIds("照片").size, app.messageIds("丙").size, unlisted))
        subscribeAgain()
        send(101, "照片", times.last(), OLD)
        answerAll()
        settle()
        send(101, "丙", times.last(), event = MODIFIED)
        answerAll()
        clear(101)
        assertEquals(listOf(2, 1), listOf(app.messageIds("照片").size, unlisted))
    }

    /** 換了編號之後才被新訊息擠掉的，也還認得。 */
    @Test
    fun `one pushed out after the numbers changed`() {
        lastHandled(now - 20 * 60 * MINUTE)
        connect()
        val texts = many.take(LIMIT)
        fun sendAll(from: Int) = texts.forEachIndexed { i, text -> send(from + i, text, timeOfMany(i), OLD) }
        sendAll(1)
        settle()
        subscribeAgain()
        sendAll(101)
        settle()
        send(900, "新")
        answerAll()
        idleFor(Duration.ofSeconds(3))
        assertEquals("前提", 1, unlisted)
        clear(100 + LIMIT)
        assertEquals(0, unlisted)
        assertEquals(LIMIT, listed.size)
    }

    /** 使用者滑掉「還有幾則」之後數字從零開始，之前的不能再扣。 */
    @Test
    fun `clearing an unlisted one after its card was dismissed`() {
        catchUp()
        manager.cancel(UNLISTED_CARD)
        idleFor(Duration.ofSeconds(3))
        subscribeAgain()
        sendMany(1001)
        settle()
        clear(1400)
        assertNull(manager.activeNotifications.find { it.id == UNLISTED_CARD })
        assertEquals(LIMIT, listed.size)
    }

    // endregion

    /** 服務重新啟動後，記憶體裡的內容沒有了，就認不出來。寧可留著。 */
    @Test
    fun `cards from before a restart are left alone`() {
        receive("甲", "乙")
        restart()
        relist(11, "甲", "乙")
        settle()
        val before = listed
        clear(11)
        assertEquals(before, listed)
    }
}
