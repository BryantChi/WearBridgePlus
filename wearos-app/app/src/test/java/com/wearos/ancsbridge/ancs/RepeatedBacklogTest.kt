package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ble.AncsConstants
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * iPhone 可能在連線途中把整個通知中心再送一次，而且沒有標成舊通知。這時只能靠內容認出看過的，
 * 認不出來就會連續提醒上百次，清單上的 20 則也全部被擠掉。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class])
class RepeatedBacklogTest : BurstHarness() {

    @Test
    fun `old ones skipped on connecting stay hidden when they come again unmarked`() {
        connect()
        sendOldOnes(from = 1000, flags = OLD)
        assertEquals(emptyList<Post>(), shown())
        pass(170)
        sendOldOnes(from = 2000)
        send(3000, "新的")
        assertEquals("只有真的新訊息，而且要提醒", listOf(Post("新的", alerts = true)), shown())
    }

    /** iPhone 不一定會標成舊通知，這時是看時間略過的。同樣從來沒有顯示過，一樣要記得，否則再送來就全部提醒。 */
    @Test
    fun `old ones skipped without a mark stay hidden when they come again`() {
        connect()
        sendOldOnes(from = 1000)
        assertEquals(emptyList<Post>(), shown())
        pass(170)
        sendOldOnes(from = 2000)
        send(3000, "新的")
        assertEquals(listOf(Post("新的", alerts = true)), shown())
    }

    /**
     * 3 秒內的例外只給內容完全相同的幾則。剛好有新訊息時整批重送的話，
     * 只看時間接近就放行，上百則舊通知會跟著那一則全部提醒。
     */
    @Test
    fun `a new message just before does not let the old ones through`() {
        connect()
        sendOldOnes(from = 1000, flags = OLD)
        assertEquals(emptyList<Post>(), shown())
        pass(170)
        send(3000, "新的")
        sendOldOnes(from = 2000)
        assertEquals(listOf(Post("新的", alerts = true)), shown())
    }

    /** 略過的從來沒有列出來過。隔多短再送來都是重送，不能當成連續幾則相同的訊息。 */
    @Test
    fun `old ones that come again at once stay hidden too`() {
        connect()
        sendOldOnes(from = 1000, flags = OLD)
        answerAll()
        moveSessionBack(170)
        sendOldOnes(from = 2000)
        assertEquals(emptyList<Post>(), shown())
    }

    /** 有人遇過一次重送 417 則。記得的數量不夠時，會從最早的開始忘記，那些就又全部提醒一次。 */
    @Test
    fun `a notification centre with hundreds of old ones is remembered as a whole`() {
        connect()
        sendOldOnes(from = 1000, flags = OLD, count = 417)
        shown()
        pass(170)
        sendOldOnes(from = 2000, count = 417)
        assertEquals(emptyList<Post>(), shown())
    }

    /** 記得略過的，不能連累真的新訊息。只要有一處不同，就是另一則。 */
    @Test
    fun `a new message that differs from an old one in any way is shown`() {
        val old = now - 3_600_000
        connect()
        send(1, "晚安", old, OLD)
        assertEquals(emptyList<Post>(), shown())
        pass(170)
        send(2, "晚安", old + 1000)
        send(3, "晚安！", old)
        send(4, "晚安", old, title = "小華")
        assertEquals(listOf(Post("晚安", true), Post("晚安！", true), Post("晚安", true)), shown())
    }

    /** 每通電話結束後，iPhone 都會把舊的未接來電移除再新增，沒有標成舊通知。連線前就有的那則也一樣。 */
    @Test
    fun `a missed call from before the connection is not announced after a later call`() {
        connect()
        send(1, "未接來電", now - 3_600_000, OLD, category = AncsConstants.CATEGORY_MISSED_CALL)
        assertEquals(emptyList<Post>(), shown())
        pass(1800)
        remove(1, AncsConstants.CATEGORY_MISSED_CALL)
        send(2, "未接來電", now - 3_600_000, category = AncsConstants.CATEGORY_MISSED_CALL)
        assertEquals(emptyList<Post>(), shown())
        send(3, "未接來電", now, category = AncsConstants.CATEGORY_MISSED_CALL)
        assertEquals("同一個人又打來，是新的", listOf(Post("未接來電", alerts = true)), shown())
    }

    /** 手錶連上時已經講了一陣子的電話會被略過。之後 iPhone 更新它時要列出來，那是用手錶掛斷的唯一入口。 */
    @Test
    fun `a call in progress skipped on connecting is listed when the iPhone updates it`() {
        connect()
        send(1, "通話中", now - 600_000, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        assertEquals(emptyList<Post>(), shown())
        pass(170)
        send(1, "通話中", now - 600_000, event = AncsConstants.EVENT_ID_MODIFIED, category = AncsConstants.CATEGORY_ACTIVE_CALL)
        assertEquals(1, shown().size)
    }

    /** 沒有時間就無法確定是同一則。多顯示一則，好過漏掉一則。 */
    @Test
    fun `one without a time is still shown when it comes again`() {
        connect()
        send(1, "沒有時間", time = null, flags = OLD)
        assertEquals(emptyList<Post>(), shown())
        send(2, "沒有時間", time = null)
        assertEquals(listOf(Post("沒有時間", alerts = true)), shown())
    }
}
