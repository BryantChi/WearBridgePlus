package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ble.AncsConstants.CATEGORY_ACTIVE_CALL
import com.wearos.ancsbridge.ble.AncsConstants.CATEGORY_MISSED_CALL
import com.wearos.ancsbridge.ble.AncsConstants.EVENT_ID_MODIFIED
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * iPhone 的時間只到秒。一次傳來五張照片時，五則的內容與時間完全相同，只有編號不同，
 * 看起來就和 iPhone 重送同一則一樣。少顯示會漏掉訊息，多顯示會重複提醒，兩邊都要擋住。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class])
class SameSecondTest : BurstHarness() {

    private fun sendFivePhotos(from: Int, flags: Int = 0) = repeat(5) { send(from + it, "照片", flags = flags) }

    private fun connectForAWhile() {
        connect()
        pass(170)
    }

    private val fiveAlerts = List(5) { Post("照片", alerts = true) }

    @Test
    fun `five equal messages of the same second are all shown`() {
        connectForAWhile()
        sendFivePhotos(from = 1)
        assertEquals(fiveAlerts, shown())
    }

    /** 同時收到，但 iPhone 回答第一則後停住，其餘很久之後才讀到。要看的是何時收到，不是何時讀到。 */
    @Test
    fun `they are all shown when the rest are read much later`() {
        connectForAWhile()
        sendFivePhotos(from = 1)
        answerOne() // 第一則的內容
        answerOne() // App 的名稱
        pass(14)
        assertEquals(fiveAlerts, shown())
    }

    /** 第一則也停住很久才讀到。記下的若是讀到的時間，後面幾則就像早了十幾秒，會被當成重送而不顯示。 */
    @Test
    fun `they are all shown when even the first is read much later`() {
        connectForAWhile()
        sendFivePhotos(from = 1)
        pass(14)
        assertEquals(fiveAlerts, shown())
    }

    /** 上傳照片需要時間，五則不一定同時到。每一則都和前一則相隔不久就好。 */
    @Test
    fun `they are all shown when they arrive one after another`() {
        connectForAWhile()
        val posts = (1..5).flatMap {
            send(it, "照片")
            shown() // 每次約過 2 秒
        }
        assertEquals(fiveAlerts, posts)
    }

    @Test
    fun `equal messages that came while disconnected are all listed`() {
        connect()
        pass(170)
        reconnect()
        sendFivePhotos(from = 1, flags = OLD)
        assertEquals(List(5) { Post("照片", alerts = false) }, shown())
    }

    /** iPhone 更新通知時，內容不一定有變。 */
    @Test
    fun `an update without any change is not announced`() {
        connectForAWhile()
        sendFivePhotos(from = 1)
        shown()
        repeat(5) { send(1 + it, "照片", event = EVENT_ID_MODIFIED) }
        assertEquals(emptyList<Post>(), shown())
        send(3, "已收回", event = EVENT_ID_MODIFIED)
        assertEquals(listOf(Post("已收回", alerts = true)), shown())
    }

    @Test
    fun `they are not shown again after reconnecting`() {
        connect()
        sendFivePhotos(from = 1)
        shown()
        reconnect()
        sendFivePhotos(from = 11)
        assertEquals(emptyList<Post>(), shown())
    }

    /** iPhone 每次連線都從頭編號。之前用過的編號，不能讓新的一則看起來像同一則的更新。 */
    @Test
    fun `numbers used in an earlier connection do not hide new messages`() {
        connect()
        repeat(5) { send(1 + it, "訊息 $it", now - 10_000) }
        shown()
        reconnect()
        pass(170)
        sendFivePhotos(from = 1)
        assertEquals(fiveAlerts, shown())
    }

    @Test
    fun `they are not shown again when resent later in the same connection`() {
        connectForAWhile()
        sendFivePhotos(from = 1)
        shown()
        pass(10)
        sendFivePhotos(from = 11)
        assertEquals("沒有先移除舊的", emptyList<Post>(), shown())
        repeat(5) { remove(11 + it) }
        sendFivePhotos(from = 21)
        assertEquals("先移除舊的", emptyList<Post>(), shown())
    }

    /** 移除後馬上又新增，是 iPhone 重新整理同一則，不是又來一則。 */
    @Test
    fun `one removed and added again at once is not announced`() {
        connectForAWhile()
        send(1, "照片")
        assertEquals(1, shown().size)
        remove(1)
        send(2, "照片")
        assertEquals(emptyList<Post>(), shown())
    }

    /** 每通電話結束後，iPhone 都會重新新增舊的未接來電。同一秒不可能有兩通相同的未接來電，所以不必看間隔。 */
    @Test
    fun `a missed call is announced once however quickly the iPhone adds it again`() {
        connectForAWhile()
        send(1, "未接來電", category = CATEGORY_MISSED_CALL)
        assertEquals(1, shown().size)
        send(2, "未接來電", category = CATEGORY_MISSED_CALL)
        assertEquals("先新增才移除", emptyList<Post>(), shown())
        remove(1, CATEGORY_MISSED_CALL)
        send(3, "未接來電", category = CATEGORY_MISSED_CALL)
        remove(2, CATEGORY_MISSED_CALL)
        assertEquals("先移除才新增", emptyList<Post>(), shown())
    }

    /** 同時只有一通進行中的電話，列兩則會讓人不知道要按哪一個掛斷。 */
    @Test
    fun `a call in progress is listed once however quickly the iPhone adds it again`() {
        connectForAWhile()
        send(1, "通話中", category = CATEGORY_ACTIVE_CALL)
        assertEquals(1, shown().size)
        send(2, "通話中", category = CATEGORY_ACTIVE_CALL)
        assertEquals(emptyList<Post>(), shown())
    }
}
