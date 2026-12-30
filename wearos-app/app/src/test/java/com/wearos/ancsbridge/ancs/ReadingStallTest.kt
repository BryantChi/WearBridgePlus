package com.wearos.ancsbridge.ancs

import android.app.NotificationManager
import com.wearos.ancsbridge.ble.AncsConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 連線時就送來的舊通知，iPhone 停住不回答時會拖到很久以後才讀到。
 * 是不是舊通知要看何時收到：看何時讀到的話，停住多久，上百則舊通知就有多少會變成新訊息。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [TrackingBluetoothManager::class, PostLog::class])
class ReadingStallTest : BurstHarness() {

    @Test
    fun `old ones sent on connecting stay hidden however late they are read`() {
        connect()
        sendOldOnes(from = 1000)
        pass(170)
        send(3000, "新的")
        assertEquals("只有真的新訊息，而且要提醒", listOf(Post("新的", alerts = true)), shown())
    }

    /** 斷線期間收到的要補上，但和立刻讀到時一樣不提醒。 */
    @Test
    fun `messages from the disconnection are listed quietly however late they are read`() {
        lastHandled(now - 1_800_000)
        connect()
        sendOldOnes(from = 1000)
        repeat(3) { send(1 + it, "斷線期間 $it", now - 600_000 + it * 60_000) }
        pass(170)
        assertEquals(List(3) { Post("斷線期間 $it", alerts = false) }, shown())
    }

    /** 斷線期間的好幾則一起送到時，只有第一則提醒，否則手錶會震個不停。 */
    @Test
    fun `messages from a short disconnection alert only once however late they are read`() {
        connect()
        pass(50)
        repeat(3) { send(1 + it, "剛才 $it", now - 80_000 + it * 1000) }
        pass(14) // 再久的話，讀三次都沒有回答就會放棄
        val posts = shown()
        assertEquals(setOf("剛才 0", "剛才 1", "剛才 2"), posts.map { it.text }.toSet())
        assertEquals("先讀到的那則提醒，其餘只列出", listOf(true, false, false), posts.map { it.alerts })
    }

    /**
     * 每一種情況都跑兩次：iPhone 立刻回答，以及停住 14 秒才回答。連線後 50 秒收到，所以第二次讀到時已經超過 60 秒。
     * 結果必須相同。停住不能讓舊通知變成新訊息，也不能比平常多漏任何一則。
     */
    @Test
    fun `the result does not depend on how long the iPhone took to answer`() {
        fun result(isStalled: Boolean, last: Long?, before: Int, arrive: () -> Unit): List<Post> {
            app.getSystemService(NotificationManager::class.java).cancelAll()
            lastHandled(last)
            restart()
            pass(50)
            repeat(before) { send(200 + it, "較新 $it", now - it * 1000L) }
            shown()
            arrive()
            assertTrue("60 秒內收到", connectedFor() in 50_000..59_000)
            if (isStalled) {
                pass(14) // 再久的話，讀三次都沒有回答就會放棄
                assertTrue("超過 60 秒才讀到", connectedFor() > 61_000)
            }
            return shown().sortedBy { it.text }
        }

        fun compare(name: String, last: Long? = now - 1_800_000, before: Int = 0, arrive: () -> Unit): List<Post> {
            val prompt = result(isStalled = false, last, before, arrive)
            assertEquals(name, prompt, result(isStalled = true, last, before, arrive))
            return prompt
        }

        connect()
        val hourAgo = now - 3_600_000
        val tenMinutesAgo = now - 600_000
        val all = listOf(
            compare("時間比上次處理到的還早") { send(1, "x", hourAgo) },
            compare("第一次連線，沒有上次可比", last = null) { send(1, "x", tenMinutesAgo) },
            compare("斷線期間的，但清單已有 20 則較新的", before = 20) { send(1, "x", tenMinutesAgo) },
            compare("已經講了一陣子的電話") { send(1, "x", hourAgo, category = AncsConstants.CATEGORY_ACTIVE_CALL) },
            compare("斷線期間的") { send(1, "x", tenMinutesAgo) },
            compare("連線前不久的") { send(1, "x", now - 60_000) },
            compare("沒有時間的") { send(1, "x", time = null) },
            compare("剛傳來的") { send(1, "x", now) },
            compare("未接來電") { send(1, "x", now, category = AncsConstants.CATEGORY_MISSED_CALL) },
            compare("新舊混在一起") {
                send(1, "a", hourAgo)
                send(2, "b", tenMinutesAgo)
                send(3, "c", now)
            }
        )
        assertEquals("三種結果都要比到，否則全部不顯示也會通過", setOf(0, 1, 2), all.map { it.size }.toSet())
        assertEquals(setOf(true, false), all.flatten().map { it.alerts }.toSet())
    }

    /** 連線 60 秒後才收到的，不管時間多早、讀了多久都是新訊息，例如對方剛才沒有網路。 */
    @Test
    fun `a message that arrives later is never taken for an old one`() {
        connect()
        for (last in listOf(now - 1_800_000, null)) {
            for (time in listOf(now - 86_400_000, now - 3_600_000, now - 600_000, now, null)) {
                for (stall in listOf(0L, 14L)) {
                    lastHandled(last)
                    restart()
                    pass(61)
                    assertTrue(connectedFor() > 60_000)
                    send(1, "晚到", time)
                    pass(stall)
                    assertEquals("時間 $time，停住 $stall 秒", listOf(Post("晚到", alerts = true)), shown())
                }
            }
        }
    }
}
