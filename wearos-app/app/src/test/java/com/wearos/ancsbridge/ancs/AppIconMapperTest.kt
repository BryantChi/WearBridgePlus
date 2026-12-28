package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.R
import com.wearos.ancsbridge.ble.AncsConstants
import org.junit.Assert.assertEquals
import org.junit.Test

/** Bundle ID 均以 App Store 查詢 API（itunes.apple.com/lookup）查證，2026-12-28。 */
class AppIconMapperTest {

    @Test
    fun `messaging apps get their icon from the real App Store bundle id`() {
        val expected = mapOf(
            "jp.naver.line" to R.drawable.ic_messages,
            "com.tencent.xin" to R.drawable.ic_messages,
            "ph.telegra.Telegraph" to R.drawable.ic_telegram,
            "com.tinyspeck.chatlyio" to R.drawable.ic_slack,
            "net.whatsapp.WhatsApp" to R.drawable.ic_whatsapp,
            "com.facebook.Messenger" to R.drawable.ic_messenger,
            "com.hammerandchisel.discord" to R.drawable.ic_discord
        )
        for ((bundleId, icon) in expected) {
            assertEquals(bundleId, icon, AppIconMapper.getIconResId(bundleId, AncsConstants.CATEGORY_OTHER))
        }
    }
}
