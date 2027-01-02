package com.wearos.ancsbridge.ancs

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
