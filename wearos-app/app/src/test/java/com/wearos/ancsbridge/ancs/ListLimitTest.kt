package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.notification.AppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val HOUR = 3_600_000L

/** 手錶最多列出 [LIMIT] 則。放滿之後，哪些留下、哪些被擠掉。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class])
class ListLimitTest : BurstHarness() {

    private val listed get() = app.messages.map { it.message }.toSet()

    /** 都是連線穩定之後才到的，所以每一則都是即時收到的新訊息。 */
    @Before
    fun settle() {
        connect()
        pass(61)
    }

    private fun fill(time: (Int) -> Long) {
        repeat(LIMIT) { send(1 + it, "滿 $it", time(it)) }
        answerAll()
        assertEquals(LIMIT, listed.size)
    }

    /** 對方剛才沒有網路時，訊息標示的時間會比較早。手錶才剛震動，下一則一到就不見，使用者會找不到是哪一則。 */
    @Test
    fun `a message that just alerted stays although the iPhone dates it earlier`() {
        fill { now - it * 1000L }
        send(100, "早 3 小時", now - 3 * HOUR)
        answerAll()
        send(101, "下一則")
        answerAll()
        assertTrue(listed.containsAll(listOf("早 3 小時", "下一則")))
        assertEquals(LIMIT, listed.size)
    }

    /** 行事曆的時間可能在未來。看時間排的話它們永遠最新，之後每一則新訊息都會被下一則擠掉。 */
    @Test
    fun `notifications dated in the future do not push new messages out`() {
        fill { now + (it + 1) * HOUR }
        send(100, "新的甲")
        send(101, "新的乙")
        answerAll()
        assertTrue(listed.containsAll(listOf("新的甲", "新的乙")))
    }

    /** 靜音的 App 沒有提醒過，照 iPhone 的時間排，但未來的時間一樣不能佔住位置。 */
    @Test
    fun `quiet ones dated in the future do not push new messages out either`() {
        app.notificationSettings.update { it.copy(appRules = mapOf("app" to AppRule.QUIET)) }
        fill { now + (it + 1) * HOUR }
        app.notificationSettings.update { it.copy(appRules = emptyMap()) }
        send(100, "新的甲")
        send(101, "新的乙")
        answerAll()
        assertTrue(listed.containsAll(listOf("新的甲", "新的乙")))
    }

    /** 排序只決定擠掉誰。使用者看到的仍是 iPhone 標示的時間。 */
    @Test
    fun `the time on the card is still the one from the iPhone`() {
        send(1, "早 3 小時", now - 3 * HOUR)
        answerAll()
        assertEquals(now - 3 * HOUR, app.messages.single().`when`)
    }

    /** 手錶重新啟動後，記憶體裡的都沒了，誰先到誰後到仍要分得出來。 */
    @Test
    fun `the order survives a restart of the app`() {
        fill { now - it * 1000L }
        send(100, "早 3 小時", now - 3 * HOUR)
        answerAll()
        restart()
        pass(61)
        send(101, "下一則")
        answerAll()
        assertTrue(listed.containsAll(listOf("早 3 小時", "下一則")))
    }

    /** 補收的雖然標示得比較晚，也不能擠掉提醒過的。 */
    @Test
    fun `a missed message does not push out the ones that alerted`() {
        lastHandled(now - 2 * HOUR)
        restart()
        pass(61)
        fill { now - 3 * HOUR - it * 1000L }
        val alerted = listed
        reconnect()
        send(100, "斷線期間的", now - HOUR, OLD)
        answerAll()
        assertEquals(alerted, listed)
    }
}
