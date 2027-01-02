package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ble.AncsConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Duration

/** ANCS 不保證一直存在：使用者關掉「分享系統通知」，或 iPhone 重新開機後還沒解鎖。要在同一條連線上等它回來。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, ServiceGatt::class])
class AncsGoneTest : ServiceChangeHarness() {

    /** 第一次訂閱的時限不能繼續算，否則等 ANCS 出現時會被斷線。 */
    @Test
    fun `ANCS that goes away during the first subscription is waited for too`() {
        start()
        link.answersSubscriptions = false
        iPhone.accept()
        iPhone.changeServices(hasAncs = false)
        link.answersSubscriptions = true
        pass(300)
        assertTrue(link.isConnected)
        iPhone.changeServices()
        pass(5)
        assertTrue("$state", isConnected)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 使用者關掉再打開「分享系統通知」，或 iPhone 重新開機後還沒解鎖。 */
    @Test
    fun `ANCS that goes away is waited for on the same link`() {
        connect()
        iPhone.changeServices(hasAncs = false)
        pass(600)
        assertFalse("收不到通知，不能說已連線", isConnected)
        assertTrue(link.isConnected)
        iPhone.changeServices()
        pass(5)
        receive(1, "訊息")
        assertEquals(listOf("訊息"), listed)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 它回來時沒有通知手錶的話，自己隔一陣子再看。 */
    @Test
    fun `ANCS that comes back unannounced is found`() {
        connect()
        iPhone.changeServices(hasAncs = false)
        pass(60)
        assertFalse("前提", isConnected)
        iPhone.returnsAncsSilently()
        pass(15 * 60)
        assertTrue("$state", isConnected)
        assertEquals(1, iPhone.connectionAttempts)
    }

    @Test
    fun `waiting for ANCS searches rarely`() {
        connect()
        iPhone.changeServices(hasAncs = false)
        pass(3600)
        assertTrue("${link.searches}", link.searches in 2..8)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** iPhone 都有回答「現在沒有 ANCS」，不是沒有回應，連線不能放掉。 */
    @Test
    fun `the link is kept however often the iPhone says there is no ANCS`() {
        connect()
        repeat(10) {
            iPhone.changeServices(hasAncs = false)
            pass(40)
        }
        assertTrue(link.isConnected)
        iPhone.changeServices()
        pass(70)
        assertTrue("$state", isConnected)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 使用者反覆關開「分享系統通知」，每次都恢復成功。 */
    @Test
    fun `switching ANCS off and on several times keeps the link`() {
        connect()
        repeat(5) {
            iPhone.changeServices(hasAncs = false)
            pass(15)
            iPhone.changeServices()
            pass(15)
        }
        pass(60)
        assertTrue("$state", isConnected)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 剛連上時沒有 ANCS，等幾秒還沒有就會斷線重連。它出現後，這個計時不能再把連線切斷。 */
    private fun appearsLate(hasAncsAfterwards: Boolean) {
        iPhone.offersAncs = false
        start()
        iPhone.accept()
        pass(1)
        iPhone.startOfferingAncs()
        idleFor(Duration.ofMillis(1_200))
        assertTrue("前提", isConnected)
        iPhone.changeServices(hasAncsAfterwards)
        pass(10)
        assertTrue("重新訂閱途中被切斷", link.isConnected)
        assertEquals(hasAncsAfterwards, isConnected)
    }

    @Test
    fun `the time limit for ANCS to appear ends once it did`() = appearsLate(hasAncsAfterwards = true)

    @Test
    fun `ANCS that appeared late may go away again`() = appearsLate(hasAncsAfterwards = false)

    /** 少了 Control Point 就讀不到任何內容，不能顯示已連線。剛連上與重新訂閱都一樣。 */
    @Test
    fun `ANCS without a control point is not taken for connected`() {
        iPhone.lacksControlPoint = true
        start()
        iPhone.accept()
        pass(5)
        assertFalse("$state", isConnected)
        assertFalse("訂閱了也沒有用", AncsConstants.NOTIFICATION_SOURCE_UUID to true in link.writes)
    }

    @Test
    fun `ANCS that loses its control point is not taken for connected`() {
        connect()
        iPhone.lacksControlPoint = true
        iPhone.changeServices()
        pass(5)
        assertFalse("$state", isConnected)
        iPhone.lacksControlPoint = false
        iPhone.changeServices()
        pass(10)
        assertTrue("$state", isConnected)
    }
}
