package com.wearos.ancsbridge.ancs

import android.app.KeyguardManager
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.notification.QuietHours
import com.wearos.ancsbridge.ui.IncomingCallActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val INCOMING = AncsConstants.CATEGORY_INCOMING_CALL
private const val OLD = AncsConstants.EVENT_FLAG_PRE_EXISTING
private const val BUTTONS = AncsConstants.EVENT_FLAG_POSITIVE_ACTION or AncsConstants.EVENT_FLAG_NEGATIVE_ACTION

/**
 * 重新訂閱後 iPhone 重列的來電，可能是已經接聽的那一通，也可能是空檔中才打來的另一通。
 * 漏接比多響一次嚴重：確定是已經處理過的那一通才安靜，分不清就響。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, ServiceGatt::class])
class RelistedCallTest : ServiceChangeHarness() {

    /** 上一通（甲）在服務改變之前怎麼了。 */
    private enum class Before(val act: RelistedCallTest.() -> Unit, val isHandled: Boolean = true) {
        RINGING({}, isHandled = false),
        ANSWERED_ON_WATCH({ press(AncsConstants.ACTION_POSITIVE) }),
        ANSWERED_ON_IPHONE({ iPhone.notify(1, AncsConstants.EVENT_ID_MODIFIED, INCOMING) }),
        DECLINED({ press(AncsConstants.ACTION_NEGATIVE) })
    }

    private inner class Call(val name: String) {
        val time = nextTime.also { nextTime += 1_000 }
        fun isListed(uid: Int, flags: Int = OLD, isReadable: Boolean = true) {
            iPhone.notify(uid, category = INCOMING, flags = flags or BUTTONS)
            if (isReadable) answers(uid)
            idle()
        }

        fun answers(uid: Int) {
            iPhone.answer(uid, "com.apple.mobilephone", name, "來電", actions = listOf("接聽", "拒絕"), time = time)
            idle()
        }
    }

    private var nextTime = System.currentTimeMillis() / 1000 * 1000 - 60_000
    private var first = Call("小明")
    private var second = Call("小華")

    init {
        // 沒鎖定時，模擬環境會呼叫來電畫面沒有提供的回呼而當掉
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
    }

    private fun press(action: Int) {
        val button = NotificationActionReceiver.intent(app, "", 1, field<AncsSession>("session").id)
        service.get().onStartCommand(
            button.setAction(AncsService.ACTION_PERFORM_NOTIFICATION_ACTION).putExtra(AncsService.EXTRA_ACTION_ID, action), 0, 0
        )
        idle()
    }

    /** 上次問過之後，來電畫面為了哪幾個編號啟動。 */
    private fun rung() = generateSequence { shadowOf(app).nextStartedActivity }
        .filter { it.component?.className == IncomingCallActivity::class.java.name }
        .map { it.getLongExtra(IncomingCallActivity.EXTRA_NOTIFICATION_UID, -1).toInt() }.toSet()

    private fun subscribeAgain() {
        iPhone.changeServices()
        pass(4)
    }

    /** 每一種都從頭來過。 */
    private fun forEachBefore(check: (Before) -> Unit) {
        connect()
        for (before in Before.entries) {
            first = Call("小明")
            second = Call("小華")
            first.isListed(1, flags = 0)
            before.act(this)
            pass(20)
            rung()
            subscribeAgain()
            check(before)
            (1..30).forEach { iPhone.remove(it, INCOMING) }
            pass(70)
            rung()
        }
    }

    @Test
    fun `the same call is listed again`() = forEachBefore { before ->
        first.isListed(7)
        pass(20)
        assertEquals("$before", if (before.isHandled) emptySet() else setOf(7), rung())
    }

    /** 甲在空檔中掛斷了，乙才打來。 */
    @Test
    fun `another call is listed`() = forEachBefore { before ->
        second.isListed(7)
        assertEquals("$before", setOf(7), rung())
    }

    /** 乙插播後，畫面上是乙，卻用甲自己的卡片接聽或拒接甲。處理過的是甲。 */
    @Test
    fun `the first call is handled while a second one rings`() {
        connect()
        val rung = listOf(AncsConstants.ACTION_POSITIVE, AncsConstants.ACTION_NEGATIVE)
            .flatMap { action -> listOf(true, false).map { action to it } }
            .associateWith { (action, isReadBefore) ->
                first = Call("小明")
                second = Call("小華")
                first.isListed(1, flags = 0, isReadable = isReadBefore)
                second.isListed(2, flags = 0, isReadable = isReadBefore)
                rung()
                press(action)
                if (!isReadBefore) { // 按了之後才讀到內容
                    first.answers(1)
                    second.answers(2)
                    assertEquals("按過的不能因為讀到姓名又響", emptySet<Int>(), rung())
                }
                subscribeAgain()
                second.isListed(8)
                first.isListed(7)
                pass(20)
                rung().also {
                    listOf(7, 8).forEach { iPhone.remove(it, INCOMING) }
                    pass(70)
                }
            }
        assertEquals("只有還沒處理的乙會響", rung.mapValues { setOf(8) }, rung)
    }

    /** 沒有送出去，iPhone 就還在響。 */
    @Test
    fun `an action that was not sent leaves both calls unhandled`() {
        connect()
        first.isListed(1, flags = 0)
        second.isListed(2, flags = 0)
        link.isBusy = true
        press(AncsConstants.ACTION_NEGATIVE)
        pass(20)
        link.isBusy = false
        rung()
        subscribeAgain()
        first.isListed(7)
        second.isListed(8)
        pass(20)
        assertEquals(setOf(7, 8), rung())
    }

    /** 對訊息按了按鈕，不算處理了來電，即使是同一個人、同一個時間。 */
    @Test
    fun `an action on a message handles no call`() {
        connect()
        iPhone.notify(1, flags = BUTTONS)
        iPhone.answer(1, "app", first.name, "訊息", actions = listOf("好", "不好"), time = first.time)
        iPhone.answerAppName("app", "App")
        idle()
        assertEquals("前提", listOf("訊息"), listed)
        second.isListed(2, flags = 0)
        press(AncsConstants.ACTION_NEGATIVE)
        rung()
        subscribeAgain()
        first.isListed(7)
        second.isListed(8)
        pass(20)
        assertEquals(setOf(7, 8), rung())
    }

    /** 按過按鈕的訊息，之後以同一個編號變成來電，要響。編號在換掉之前是響過的來電也一樣。 */
    @Test
    fun `a message that was acted on becomes a call`() {
        connect()
        fun update(text: String, event: Int) {
            iPhone.notify(1, event, AncsConstants.CATEGORY_SOCIAL, BUTTONS)
            iPhone.answer(1, "net.whatsapp.WhatsApp", "小明", text, actions = listOf("好", "不好"), time = System.currentTimeMillis() + 60_000)
            iPhone.answerAppName("net.whatsapp.WhatsApp", "WhatsApp")
            idle()
        }
        for (round in listOf("沒有響過", "之前是來電")) {
            update("訊息", AncsConstants.EVENT_ID_ADDED)
            press(AncsConstants.ACTION_NEGATIVE)
            assertEquals(round, emptySet<Int>(), rung())
            update("Incoming voice call", AncsConstants.EVENT_ID_MODIFIED)
            assertEquals(round, setOf(1), rung())
            subscribeAgain()
        }
    }

    /** 正在和甲講電話，乙在空檔中插播。 */
    @Test
    fun `both calls are listed`() = forEachBefore { before ->
        for (isFirstListedFirst in listOf(true, false)) {
            if (isFirstListedFirst) first.isListed(7)
            second.isListed(8)
            if (!isFirstListedFirst) first.isListed(7)
            pass(20)
            assertEquals("$before，甲先列出：$isFirstListedFirst", if (before.isHandled) setOf(8) else setOf(7, 8), rung())
            subscribeAgain()
            rung()
        }
    }

    @Test
    fun `a call that cannot be read rings`() = forEachBefore { before ->
        first.isListed(7, isReadable = false)
        pass(6)
        assertEquals("$before", setOf(7), rung())
    }

    /** 還沒讀到姓名就接聽了，之後沒有東西可以比對。 */
    @Test
    fun `nothing is known about the answered call`() {
        connect()
        first.isListed(1, flags = 0, isReadable = false)
        iPhone.notify(1, AncsConstants.EVENT_ID_MODIFIED, INCOMING)
        pass(20)
        rung()
        subscribeAgain()
        second.isListed(7, isReadable = false)
        assertEquals(setOf(7), rung())
    }

    /** 同一個人隔一陣子再打來，是另一通。 */
    @Test
    fun `the same person calls again`() = forEachBefore { before ->
        Call("小明").isListed(7)
        assertEquals("$before", setOf(7), rung())
    }

    /** 甲在空檔中掛斷，沒有重列。一小時後服務又改變，空檔中打來的是乙；讀不到內容也要響。 */
    @Test
    fun `the answered call is forgotten once it is no longer listed`() = forEachBefore { before ->
        pass(3600)
        subscribeAgain()
        second.isListed(7, isReadable = false)
        assertEquals("$before", setOf(7), rung())
    }

    /** 重列到一半又換了一次編號。甲還在講，不能又響。 */
    @Test
    fun `numbers change again before the answered call is listed`() = forEachBefore { before ->
        pass(5)
        subscribeAgain()
        first.isListed(7)
        pass(20)
        assertEquals("$before", if (before.isHandled) emptySet() else setOf(7), rung())
    }

    /** 講電話時服務改變很多次。乙掛斷之後，甲也還是同一通。 */
    @Test
    fun `an answered call stays quiet however often the numbers change`() {
        connect()
        first.isListed(1, flags = 0)
        press(AncsConstants.ACTION_POSITIVE)
        rung()
        for (uid in 11..14) {
            subscribeAgain()
            first.isListed(uid)
            for (flags in listOf(OLD, 0)) { // 空檔中打來的，以及之後才打來的
                second.isListed(uid + 10, flags)
                assertEquals(setOf(uid + 10), rung())
                iPhone.remove(uid + 10, INCOMING)
            }
            pass(70)
            assertEquals(emptySet<Int>(), rung())
        }
        iPhone.remove(14, INCOMING)
        second.isListed(30, flags = 0)
        assertEquals("下一通照常響", setOf(30), rung())
    }

    @Test
    fun `one that ends before it is read does not ring`() {
        connect()
        first.isListed(1, flags = 0)
        press(AncsConstants.ACTION_POSITIVE)
        rung()
        subscribeAgain()
        second.isListed(7, isReadable = false)
        iPhone.remove(7, INCOMING)
        pass(20)
        assertEquals(emptySet<Int>(), rung())
    }

    /** 讀到之前就在 iPhone 接聽了。 */
    @Test
    fun `one that is answered before it is read does not ring`() {
        connect()
        first.isListed(1, flags = 0)
        press(AncsConstants.ACTION_POSITIVE)
        rung()
        subscribeAgain()
        second.isListed(7, isReadable = false)
        iPhone.notify(7, AncsConstants.EVENT_ID_MODIFIED, INCOMING)
        pass(20)
        assertEquals(emptySet<Int>(), rung())
    }

    /** 重新連線時就在的那一通不響，空檔中再打來的要響。 */
    @Test
    fun `after reconnecting`() {
        connect()
        iPhone.dropLink()
        pass(5)
        iPhone.accept()
        pass(3)
        first.isListed(5)
        pass(70)
        assertEquals(emptySet<Int>(), rung())
        subscribeAgain()
        first.isListed(7)
        second.isListed(8)
        assertEquals(setOf(8), rung())
    }

    /** 靜音時段不讓來電響。讀完內容才決定的也一樣，而且不能變成一般訊息。 */
    @Test
    fun `quiet hours`() = forEachBefore { before ->
        app.notificationSettings.update { it.copy(quietHours = QuietHours(0, 24 * 60), callsDuringQuietHours = false) }
        second.isListed(7)
        pass(20)
        assertEquals("$before", emptySet<Int>() to emptyList<String>(), rung() to listed)
        app.notificationSettings.update { it.copy(quietHours = null) }
    }

    /** 別的 App 的來電，讀到內容才知道是來電。 */
    @Test
    fun `a call from another app`() {
        connect()
        val time = System.currentTimeMillis() / 1000 * 1000 + 60_000 // 模擬的時鐘不會前進，晚一點才算剛打來
        fun listed(uid: Int, name: String, flags: Int = OLD) {
            iPhone.notify(uid, category = AncsConstants.CATEGORY_SOCIAL, flags = flags or BUTTONS)
            iPhone.answer(uid, "net.whatsapp.WhatsApp", name, "Incoming voice call", actions = listOf("接聽", "拒絕"), time = time)
            idle()
        }
        listed(1, "小明", flags = 0)
        assertEquals("前提", setOf(1), rung())
        press(AncsConstants.ACTION_POSITIVE)
        subscribeAgain()
        listed(7, "小明")
        listed(8, "小華")
        assertEquals(setOf(8), rung())
    }
}
