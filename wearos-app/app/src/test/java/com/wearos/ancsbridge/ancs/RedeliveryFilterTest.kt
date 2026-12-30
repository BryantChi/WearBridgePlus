package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ble.AncsConstants.CATEGORY_SOCIAL
import com.wearos.ancsbridge.model.AncsNotification
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedeliveryFilterTest {

    private fun notification(
        uid: Long,
        title: String = "Missed Call",
        message: String = "Someone",
        date: String? = "20261203T145000",
        category: Int = 2
    ) = AncsNotification(
        uid = uid,
        appIdentifier = "com.apple.mobilephone",
        appDisplayName = "Phone",
        title = title,
        subtitle = null,
        message = message,
        date = date,
        categoryId = category,
        eventFlags = 0x18,
        positiveActionLabel = "Dial",
        negativeActionLabel = "Clear"
    )

    @Test
    fun `same notification under a new uid is a redelivery`() {
        val filter = RedeliveryFilter()

        assertFalse(filter.isRedelivery(notification(uid = 24)))
        assertFalse("還沒處理完，再送來一次仍然要顯示", filter.isRedelivery(notification(uid = 26)))
        filter.remember(notification(uid = 26))
        assertTrue(filter.isRedelivery(notification(uid = 28)))
        assertTrue(filter.isRedelivery(notification(uid = 30)))
    }

    @Test
    fun `a later notification with the same text is not a redelivery`() {
        val filter = RedeliveryFilter()
        filter.remember(notification(uid = 1, date = "20261203T145000"))

        assertFalse(filter.isRedelivery(notification(uid = 2, date = "20261203T201013")))
    }

    @Test
    fun `different content at the same second is not a redelivery`() {
        val filter = RedeliveryFilter()
        filter.remember(notification(uid = 1, message = "Someone"))

        assertFalse(filter.isRedelivery(notification(uid = 2, message = "Someone else")))
    }

    @Test
    fun `a notification without a timestamp is never a redelivery`() {
        val filter = RedeliveryFilter()

        filter.remember(notification(uid = 1, date = null))
        assertFalse(filter.isRedelivery(notification(uid = 2, date = null)))
    }

    @Test
    fun `the oldest entry is forgotten once capacity is exceeded`() {
        val filter = RedeliveryFilter(capacity = 2)
        filter.remember(notification(uid = 1, message = "a"))
        filter.remember(notification(uid = 2, message = "b"))
        filter.remember(notification(uid = 3, message = "c"))

        assertFalse(filter.isRedelivery(notification(uid = 4, message = "a")))
        assertTrue(filter.isRedelivery(notification(uid = 5, message = "c")))
    }

    /**
     * 3 秒是取捨：太短會漏掉一次傳來的照片，太長會讓整批重送又全部提醒。
     * 要改就得先在手錶上量過照片的間隔（TEST_PLAN B23），所以兩邊都固定住。
     */
    @Test
    fun `equal messages count as several only up to three seconds apart`() {
        val filter = RedeliveryFilter()
        filter.remember(notification(uid = 1, category = CATEGORY_SOCIAL), receivedAt = 10_000)

        fun isShown(receivedAt: Long) = !filter.isRedelivery(notification(uid = 2, category = CATEGORY_SOCIAL), receivedAt)
        assertTrue("剛好 3 秒", isShown(13_000))
        assertFalse("超過 3 秒", isShown(13_001))
    }

    /** 讀取失敗的那張照片會排到後面重讀，所以先收到的可能比較晚讀到。它仍然是另一張，不是重送。 */
    @Test
    fun `one received earlier but read later is not a redelivery`() {
        val filter = RedeliveryFilter()
        filter.remember(notification(uid = 2, category = CATEGORY_SOCIAL), receivedAt = 10_000)

        fun isShown(receivedAt: Long) = !filter.isRedelivery(notification(uid = 1, category = CATEGORY_SOCIAL), receivedAt)
        assertTrue("早 1 秒收到", isShown(9_000))
        assertTrue("剛好早 3 秒", isShown(7_000))
        assertFalse("早超過 3 秒", isShown(6_999))
    }

    /** 記得越多，越不能把新的當成看過的。 */
    @Test
    fun `a full memory never takes a new notification for a redelivery`() {
        val filter = RedeliveryFilter()
        val old = (0 until 1000).map { notification(uid = it.toLong(), message = "舊 $it") }
        old.forEach(filter::remember)
        assertTrue("整個通知中心都要記得", old.all(filter::isRedelivery))

        repeat(1000) {
            assertFalse(filter.isRedelivery(notification(uid = 2000L + it, message = "舊 $it", date = "20261203T145001")))
            val new = notification(uid = 3000L + it, message = "新 $it")
            assertFalse(filter.isRedelivery(new))
            filter.remember(new)
        }
    }
}
