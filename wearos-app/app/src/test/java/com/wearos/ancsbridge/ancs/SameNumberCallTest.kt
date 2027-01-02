package com.wearos.ancsbridge.ancs

import android.app.KeyguardManager
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ui.IncomingCallActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val ADDED = AncsConstants.EVENT_ID_ADDED
private const val MODIFIED = AncsConstants.EVENT_ID_MODIFIED
private const val SOCIAL = AncsConstants.CATEGORY_SOCIAL
private const val INCOMING = AncsConstants.CATEGORY_INCOMING_CALL
private const val ANSWER = AncsConstants.ACTION_POSITIVE
private const val DECLINE = AncsConstants.ACTION_NEGATIVE
private const val BUTTONS = AncsConstants.EVENT_FLAG_POSITIVE_ACTION or AncsConstants.EVENT_FLAG_NEGATIVE_ACTION

/**
 * 有些 App 的來電不是以來電類別送來的，會把同一則通知更新成未接，下次打來再更新成來電，編號都一樣。
 * 處理過上一通，不能讓下一通不響。iPhone 是否真的沿用編號，沒有實機記錄。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, ServiceGatt::class])
class SameNumberCallTest : ServiceChangeHarness() {

    private val ringing = "Incoming voice call"
    private val missed = "Missed voice call"

    /** 模擬的時鐘不會前進，晚一點才算剛打來。每一通差一分鐘。 */
    private var time = System.currentTimeMillis() / 1000 * 1000

    init {
        // 沒鎖定時，模擬環境會呼叫來電畫面沒有提供的回呼而當掉
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
    }

    /** iPhone 上還在的編號，再送一次就是更新。 */
    private val onIPhone = HashSet<Int>()

    private fun send(uid: Int, text: String, name: String = "小明", at: Long = nextTime(), category: Int = SOCIAL) {
        iPhone.notify(uid, if (onIPhone.add(uid)) ADDED else MODIFIED, category, BUTTONS)
        answer(uid, text, name, at, category)
    }

    private fun answer(uid: Int, text: String, name: String, at: Long, category: Int) {
        val id = if (category == SOCIAL) "net.whatsapp.WhatsApp" else "com.apple.mobilephone"
        iPhone.answer(uid, id, name, text, actions = listOf("接聽", "拒絕"), time = at)
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName(id, "App")
        idle()
    }

    private fun nextTime() = (time + 60_000).also { time = it }

    /** 乙打一般電話來。 */
    private fun phone(uid: Int = 2) = send(uid, "來電", "小華", category = INCOMING)

    private fun end(uid: Int = 2, category: Int = INCOMING) {
        iPhone.remove(uid, category)
        onIPhone -= uid
        idle()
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
        .map { it.getLongExtra(IncomingCallActivity.EXTRA_NOTIFICATION_UID, -1).toInt() }.toList()

    /** 每一種都從頭來過。 */
    private fun <K, T> List<K>.eachFromStart(result: (K) -> T) = associateWith {
        end()
        end(1, SOCIAL)
        rung()
        result(it)
    }

    /** 甲的上一通怎麼結束的。最後都變成未接訊息，畫面上也沒有來電了。 */
    private enum class Last(val act: SameNumberCallTest.() -> Unit) {
        DECLINED({
            press(DECLINE)
            send(1, missed)
            phone()
            end()
        }),
        ACTED_ON_THE_MISSED_MESSAGE({
            phone()
            end()
            send(1, missed)
            press(ANSWER)
        }),
        DECLINED_WHILE_ANOTHER_RINGS({
            phone()
            press(DECLINE)
            send(1, missed)
            end()
        })
    }

    @Test
    fun `the next call under the same number rings`() {
        connect()
        val rung = Last.entries.eachFromStart { last ->
            send(1, ringing)
            last.act(this)
            rung()
            send(1, ringing)
            rung()
        }
        assertEquals(Last.entries.associateWith { listOf(1) }, rung)
    }

    /** 接聽或拒接之後，iPhone 更新同一通的內容。畫面上可能還是甲，也可能已經是插播的乙。 */
    private fun rungByUpdate(category: Int, text: String, name: String) =
        listOf(ANSWER, DECLINE).flatMap { listOf(it to false, it to true) }.eachFromStart { (action, isAnotherRinging) ->
            val at = nextTime()
            send(1, ringing, at = at, category = category)
            press(action)
            if (isAnotherRinging) phone()
            rung()
            send(1, text, name = name, at = at, category = category)
            rung()
        }

    @Test
    fun `another text is still the same call`() {
        connect()
        for (category in listOf(SOCIAL, INCOMING)) {
            val rung = rungByUpdate(category, "$ringing ☎", "小明")
            assertEquals("類別 $category", rung.mapValues { emptyList<Int>() }, rung)
        }
    }

    /**
     * 姓名變了、時間沒變。畫面上還是甲時不響；已經是乙時，App 的來電會再響一次：分不出是改了名字還是另一通，寧可多響。
     * 一般電話在接聽或拒接後不再讀內容，所以都不響。
     */
    @Test
    fun `another name rings only when another call is on screen`() {
        connect()
        val rung = rungByUpdate(SOCIAL, ringing, "明明")
        assertEquals(rung.mapValues { (case, _) -> if (case.second) listOf(1) else emptyList() }, rung)
        val phone = rungByUpdate(INCOMING, ringing, "明明")
        assertEquals("一般電話", phone.mapValues { emptyList<Int>() }, phone)
    }

    /** 接聽過的甲換了編號重列，不響。之後同一個編號變成新的一通，就要響。 */
    @Test
    fun `listed again and then a new call`() {
        connect()
        val at = nextTime()
        send(1, ringing, at = at)
        press(ANSWER)
        iPhone.changeServices()
        pass(4)
        rung()
        iPhone.notify(7, ADDED, SOCIAL, BUTTONS or AncsConstants.EVENT_FLAG_PRE_EXISTING)
        answer(7, ringing, "小明", at, SOCIAL)
        onIPhone += 7
        assertEquals("同一通", emptyList<Int>(), rung())
        send(7, missed)
        send(7, ringing)
        assertEquals("新的一通", listOf(7), rung())
    }
}
