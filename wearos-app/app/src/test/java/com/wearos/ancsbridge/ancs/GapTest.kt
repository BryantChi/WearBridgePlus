package com.wearos.ancsbridge.ancs

import android.os.SystemClock
import com.wearos.ancsbridge.notification.AppRule
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 服務改變到重新訂閱好的幾秒裡，iPhone 照常收到訊息，手錶卻收不到，之後才從重列的通知裡補上。
 * 使用者一直帶著手錶，這些就是剛到的新訊息，要照常提醒；其他補收的與看過的不能跟著提醒。
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class, ServiceGatt::class],
    instrumentedPackages = ["com.wearos.ancsbridge"]
)
class GapTest : ReceivingHarness() {

    private fun connectWithFullCenter(count: Int = 400) {
        fillCenter(count)
        connect()
        receive("剛才的")
        pass(5)
        posts.clear()
    }

    @Test
    fun `only the new ones alert when 400 are listed again`() {
        connectWithFullCenter()
        iPhone.changeServices()
        receive("空檔一")
        receive("空檔二")
        assertEquals("前提：手錶還沒收到", emptyList<Post>(), posts)
        pass(10)
        assertEquals(listOf(Post("空檔一", alerts = true), Post("空檔二", alerts = true)), posts)
    }

    /** 每一則都是新的。「剛連上時只有第一則提醒」是給斷線期間累積的，不能用在這裡。 */
    @Test
    fun `all of them alert even when they waited for a while`() {
        connectWithFullCenter(3)
        iPhone.changeServices(hasAncs = false)
        receive("空檔一")
        pass(10)
        receive("空檔二")
        pass(30)
        iPhone.changeServices()
        pass(10)
        assertEquals(listOf(Post("空檔一", alerts = true), Post("空檔二", alerts = true)), posts)
    }

    /** 剛送到、還沒讀完內容，服務就改變了。 */
    @Test
    fun `a message that was being read alerts after all`() {
        connectWithFullCenter(3)
        arrive("讀到一半")
        iPhone.changeServices()
        pass(10)
        assertEquals(listOf(Post("讀到一半", alerts = true)), posts)
    }

    /** 一段時間沒有 ANCS 就和斷線一樣，回來時不能震個不停。 */
    @Test
    fun `after more than two minutes they are only listed`() {
        connectWithFullCenter(3)
        for ((seconds, alerts) in listOf(100L to true, 130L to false)) {
            iPhone.changeServices(hasAncs = false)
            receive("等了 $seconds")
            pass(seconds)
            iPhone.changeServices()
            pass(40)
            assertEquals(listOf(Post("等了 $seconds", alerts)), posts)
            pass(70)
            posts.clear()
        }
    }

    /** iPhone 標示的時間比空檔早很多：例如 iPhone 剛才沒有網路，現在才一次收到。 */
    @Test
    fun `one with an earlier time is only listed`() {
        connect()
        pass(300)
        iPhone.changeServices()
        receive("早就寄出的", time = now - 150_000)
        pass(10)
        assertEquals(listOf(Post("早就寄出的", alerts = false)), posts)
    }

    /** iPhone 晚了一兩分鐘才收到的，也是剛到的。已知的取捨：空檔前 2 分鐘內沒有處理過的都會提醒。 */
    @Test
    fun `one dated within two minutes before the gap alerts`() {
        connect()
        pass(300)
        iPhone.changeServices()
        receive("晚了一點", time = now - 110_000)
        pass(10)
        assertEquals(listOf(Post("晚了一點", alerts = true)), posts)
    }

    /** 空檔很短時，從空檔開始往前算，不是從現在：手錶一直醒著，是 App 自己沒在收。 */
    @Test
    fun `a gap of a minute and a half does not use up the two minutes`() {
        connect()
        pass(300)
        iPhone.changeServices(hasAncs = false)
        receive("晚了一點", time = now - 60_000)
        pass(90)
        iPhone.changeServices()
        pass(10)
        assertEquals(listOf(Post("晚了一點", alerts = true)), posts)
    }

    /**
     * 重新訂閱到一半手錶睡著，10 分鐘後新訊息把它叫醒。模擬環境的時刻不含睡眠，所以直接往後調。
     * 空檔很長，但剛到的還是剛到的；睡著時到的晚了太久，只列出來。
     */
    @Test
    fun `a message that arrives as the watch wakes up in the middle alerts`() {
        connectWithFullCenter()
        iPhone.changeServices()
        val start = now
        arrive("睡著時", time = start + 300_000)
        arrive("剛到的", time = start + 600_000)
        SystemClock.setCurrentTimeMillis(start + 600_000)
        pass(20)
        assertEquals(setOf(Post("睡著時", alerts = false), Post("剛到的", alerts = true)), posts.toSet())
        assertEquals("重列的 400 則都不算", 2, posts.size)
    }

    /** 睡了 10 分鐘，最後兩分鐘內到的有三則，醒來時一次收到。每一則都提醒，不合併：分不出使用者看過哪一則。 */
    @Test
    fun `three that arrive as the watch wakes up all alert`() {
        connectWithFullCenter()
        iPhone.changeServices()
        val start = now
        arrive("睡著時", time = start + 300_000)
        val latest = listOf(490_000, 540_000, 590_000).map { "第 $it" to start + it }
        latest.forEach { (text, time) -> arrive(text, time = time) }
        SystemClock.setCurrentTimeMillis(start + 600_000)
        pass(20)
        assertEquals(latest.map { Post(it.first, alerts = true) }, posts.filter { it.alerts })
        assertEquals(listOf(Post("睡著時", alerts = false)), posts.filterNot { it.alerts })
    }

    /** 「剛到」看的是收到重列的時候。iPhone 晚了十幾秒才回答內容，不能因此變成不提醒。 */
    @Test
    fun `how long the reading takes does not matter`() {
        connectWithFullCenter(3)
        iPhone.changeServices(hasAncs = false)
        pass(300)
        receive("剛到的", time = now - 115_000)
        neverReads = { it == "剛到的" }
        iPhone.changeServices()
        pass(9)
        neverReads = { false }
        pass(10)
        assertEquals(listOf(Post("剛到的", alerts = true)), posts)
    }

    @Test
    fun `quiet apps stay quiet`() {
        connectWithFullCenter(3)
        app.notificationSettings.update { it.copy(appRules = mapOf(LINE to AppRule.QUIET)) }
        iPhone.changeServices()
        receive("空檔")
        pass(10)
        assertEquals(listOf(Post("空檔", alerts = false)), posts)
    }

    /** 真的斷線過的照舊，不管多短。 */
    @Test
    fun `after a reconnection they are only listed`() {
        connectWithFullCenter(3)
        isNear = false
        iPhone.dropLink()
        receive("斷線時")
        isNear = true
        pass(30)
        assertEquals(listOf(Post("斷線時", alerts = false)), posts)
    }
}
