package com.wearos.ancsbridge.ancs

import android.app.KeyguardManager
import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.model.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 「已連線，卻收不到通知」時，真正的服務會不會自己恢復；沒有問題時，使用者不能看到任何變化。 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class, ServiceGatt::class],
    instrumentedPackages = ["com.wearos.ancsbridge"]
)
class KeepReceivingTest : ReceivingHarness() {

    private val isNotReceiving get() = AncsService.isNotReceiving.value

    /** 連上，而且兩個 App 都回答過名稱，之後才有得問。 */
    private fun connectAndReceive() {
        connect()
        receive("一")
        receive("二", from = MAIL)
        pass(5)
        posts.clear()
    }

    private fun minutes(count: Int) = pass(count * 60L, step = 5)

    // region 正常時什麼都看不到

    /** 一覺到天亮，iPhone 沒有任何通知。 */
    @Test
    fun `a quiet night changes nothing the user can see`() {
        connectAndReceive()
        val status = statusTexts
        val before = listed
        minutes(8 * 60)
        println("RESULT|真正的服務，整晚醒著沒有通知 8 小時|讀訂閱狀態 ${link.reads} 次")
        assertEquals("沒有貼出任何訊息", emptyList<Post>(), posts)
        assertEquals(emptyList<Int>(), cancelled)
        assertEquals(before, listed)
        assertEquals("常駐通知不更新", status, statusTexts)
        assertTrue("$state", state is ConnectionState.Connected)
        assertFalse(isNotReceiving)
        assertEquals("同一條連線", 1, iPhone.connectionAttempts)
        assertTrue("${link.reads}", link.reads in 10..16)
        assertEquals(0, resubscriptions)
    }

    /** 空的通知中心，而且從來沒有 App 可以問：什麼都查不出來，但不能說收不到。 */
    @Test
    fun `an empty notification center is no problem`() {
        connect()
        minutes(8 * 60)
        assertEquals(emptyList<Post>(), posts)
        assertFalse(isNotReceiving)
        assertEquals(1, iPhone.connectionAttempts)
        assertEquals(0, resubscriptions)
    }

    /** 睡著時什麼都不做，醒來也不會把錯過的補上。 */
    @Test
    fun `nothing is done while the watch sleeps`() {
        connectAndReceive()
        sleep(170)
        assertEquals(0, link.reads)
        pass(120)
        assertEquals(1, link.reads)
    }

    /** 一直切歌時，音樂占著藍牙。問不成只是不知道，連續幾次也不能當成收不到。 */
    @Test
    fun `music taking up the link is not mistaken for a failure`() {
        iPhone.offersMusic = true
        connectAndReceive()
        link.isBusy = true
        minutes(170)
        assertEquals("一次都沒問成", 0, link.reads)
        link.isBusy = false
        minutes(5)
        assertFalse(isNotReceiving)
        assertEquals(1, iPhone.connectionAttempts)
        assertEquals(0, resubscriptions)
    }

    /** 查證途中來了新訊息：照常提醒，不必等查證問完。 */
    @Test
    fun `a message during a check is not held up`() {
        connectAndReceive()
        link.readStatus = null
        pass(1_860)
        assertEquals("前提：還在等讀取的結果", 1, link.reads)
        receive("新的")
        assertEquals(listOf(Post("新的", alerts = true)), posts)
    }

    @Test
    fun `nothing is asked while a call rings or is in progress`() {
        connectAndReceive()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        receive("", from = "com.apple.mobilephone", category = AncsConstants.CATEGORY_ACTIVE_CALL)
        minutes(115)
        assertEquals(0, link.reads)
        assertEquals(0, resubscriptions)
    }

    /** 掛斷的事件也可能收不到，不能因為「還在通話」就永遠不查。 */
    @Test
    fun `a call whose end was missed does not stop the checks forever`() {
        connectAndReceive()
        receive("", from = "com.apple.mobilephone", category = AncsConstants.CATEGORY_ACTIVE_CALL)
        posts.clear()
        breakLink(Fault.REGISTRATION_LOST)
        receive("收不到的")
        minutes(130)
        assertTrue("$posts", Post("收不到的", alerts = false) in posts)
    }

    // endregion

    // region 恢復

    private fun assertReceives(text: String) {
        pass(70)
        posts.clear()
        receive(text)
        assertEquals(listOf(Post(text, alerts = true)), posts)
    }

    @Test
    fun `a lost registration is restored on the same link and the missed message is listed`() {
        connectAndReceive()
        breakLink(Fault.REGISTRATION_LOST)
        receive("收不到的")
        assertEquals("前提", emptyList<Post>(), posts)
        minutes(40)
        assertEquals(listOf(Post("收不到的", alerts = false)), posts)
        assertEquals(1, iPhone.connectionAttempts)
        assertReceives("之後的")
        assertFalse(isNotReceiving)
    }

    @Test
    fun `a silent iPhone is reached again by reconnecting`() {
        connectAndReceive()
        breakLink(Fault.SILENT_LINK)
        receive("收不到的")
        minutes(50)
        assertEquals(2, iPhone.connectionAttempts)
        assertEquals(listOf("一", "二", "收不到的"), listed)
        assertReceives("之後的")
    }

    /** 「不使用 App 配對」的手錶：斷線後由等待 iPhone 的流程接手。 */
    @Test
    fun `a watch that waits for the iPhone recovers too`() {
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        connectAndReceive()
        breakLink(Fault.SILENT_LINK)
        receive("收不到的")
        minutes(50)
        assertEquals(listOf("一", "二", "收不到的"), listed)
        assertEquals(1, iPhone.openLinks)
    }

    /** 每次訂閱都成功，查證都失敗：次數有上限，最後明白告訴使用者，常駐通知也改。 */
    @Test
    fun `it stops trying and says so`() {
        connectAndReceive()
        breakLink(Fault.SILENT_FOREVER)
        minutes(60)
        assertFalse("還在試", isNotReceiving)
        minutes(24 * 60)
        println("RESULT|真正的服務，一直救不回來 25 小時|連線 ${iPhone.connectionAttempts} 次，重新訂閱 $resubscriptions 次（含重新連線）")
        assertEquals("第一次加上斷線重連兩次", 3, iPhone.connectionAttempts)
        assertTrue(isNotReceiving)
        assertEquals(app.getString(R.string.not_receiving), statusTexts.last())
        assertEquals("只說一次", 1, statusTexts.count { it == app.getString(R.string.not_receiving) })
        breakLink(Fault.NONE)
        receive("好了")
        assertFalse(isNotReceiving)
        assertNotEquals(app.getString(R.string.not_receiving), statusTexts.last())
    }

    /** 使用者自己中斷的，查證與恢復都不能把它連回來。 */
    @Test
    fun `disconnecting by hand stays disconnected`() {
        connectAndReceive()
        breakLink(Fault.SILENT_FOREVER)
        minutes(33)
        send(AncsService.ACTION_DISCONNECT)
        val attempts = iPhone.connectionAttempts
        minutes(300)
        assertEquals(ConnectionState.Idle, state)
        assertEquals(attempts, iPhone.connectionAttempts)
    }

    // endregion

    /** 打開 App 時馬上查，不必等半小時；但不能每開一次就查一次。 */
    @Test
    fun `opening the app checks at once`() {
        connectAndReceive()
        minutes(6)
        repeat(3) {
            AncsService.onAppOpened()
            pass(2)
        }
        assertEquals(1, link.reads)
    }
}
