package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Vibrator
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.Bluetooth
import com.wearos.ancsbridge.ble.RecordingGatt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

private const val WHATSAPP = "net.whatsapp.WhatsApp"
private const val PHONE = "com.apple.mobilephone"
private const val CALL = AncsConstants.CATEGORY_INCOMING_CALL
private const val ACTIVE = AncsConstants.CATEGORY_ACTIVE_CALL
private const val MODIFIED = AncsConstants.EVENT_ID_MODIFIED

/**
 * 來電的行為：畫面、震動、通知、兩個來電編號，以及用了幾次藍牙。
 *
 * 預期的內容是在健康資料的讓路條件改變之前量到的。那個條件只能影響健康資料，這裡的每一行都不能變。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, RecordingGatt::class])
class CallBehaviorTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val service = Robolectric.buildService(AncsService::class.java)
    private val iPhone: FakeIPhone
    private val vibrator = shadowOf(app.getSystemService(Vibrator::class.java))
    private var broadcasts = 0

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        Bluetooth.reset()
        iPhone = FakeIPhone(app)
        iPhone.offersCompanion = true
        iPhone.offersMusic = true
        iPhone.offersHealth = true
        service.create()
        service.get().onStartCommand(Intent(AncsService.ACTION_START), 0, 0)
        idle()
        iPhone.accept()
        seconds(5)
        observe {}
    }

    @After
    fun stop() {
        Bluetooth.reset()
        service.destroy()
        idle()
    }

    private fun seconds(seconds: Long) = idleFor(Duration.ofSeconds(seconds))
    private fun uid(name: String) = ReflectionHelpers.getField<Long>(service.get(), name)

    /** 做一件事，然後記下看得到的每一樣結果。 */
    private fun observe(action: () -> Unit): String {
        ReflectionHelpers.setField(vibrator, "cancelled", false)
        Bluetooth.operations.clear()
        action()
        val sent = shadowOf(app).broadcastIntents.drop(broadcasts)
            .mapNotNull { it.action }.filter { app.packageName in it }.map { it.substringAfterLast('.') }
        broadcasts = shadowOf(app).broadcastIntents.size
        val screens = generateSequence { shadowOf(app).nextStartedActivity }
            .mapNotNull { it.component?.shortClassName?.substringAfterLast('.') }
        val listed = app.getSystemService(NotificationManager::class.java).activeNotifications
            .filter { it.tag == null && it.id != AncsService.SERVICE_NOTIFICATION_ID }
            .map { "${it.id} ${it.notification.channelId.removePrefix("ancs_")}" }.sorted()
        val vibration = if (vibrator.isCancelled) "stopped" else if (vibrator.isVibrating) "on" else "-"
        return "ringing ${uid("activeCallUid")}, active ${uid("ongoingCallUid")}, opens ${screens.toList()}, sends $sent, " +
            "lists $listed, vibration $vibration, ${Bluetooth.operations.size} ops"
    }

    private fun assertBehavior(expected: String, vararg steps: () -> Unit) =
        assertEquals(expected.trimIndent(), steps.joinToString("\n", transform = ::observe))

    private fun textCall(uid: Int, event: Int = AncsConstants.EVENT_ID_ADDED, text: String = "☎ Incoming voice call") {
        iPhone.notify(uid, event)
        iPhone.answer(uid, WHATSAPP, "小明", text)
        iPhone.answerAppName(WHATSAPP, "WhatsApp")
    }

    private fun phoneCall(uid: Int, category: Int = CALL, event: Int = AncsConstants.EVENT_ID_ADDED) {
        iPhone.notify(uid, event, category)
        iPhone.answer(uid, PHONE, "小明", "電話")
        iPhone.answerAppName(PHONE, "電話")
    }

    @Test
    fun `a call recognised by its text`() = assertBehavior(
        """
        ringing 5, active -1, opens [IncomingCallActivity], sends [], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 5, active -1, opens [], sends [], lists [999 incoming_call_v7], vibration -, 0 ops
        ringing 5, active -1, opens [], sends [CALLER_NAME_UPDATED], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 5, active -1, opens [], sends [], lists [999 incoming_call_v7], vibration -, 0 ops
        ringing 6, active -1, opens [IncomingCallActivity], sends [], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 6, active -1, opens [], sends [], lists [999 incoming_call_v7], vibration -, 0 ops
        ringing 6, active -1, opens [], sends [], lists [999 incoming_call_v7], vibration -, 0 ops
        ringing 6, active -1, opens [], sends [], lists [999 incoming_call_v7], vibration -, 0 ops
        ringing -1, active -1, opens [], sends [CALL_ENDED], lists [], vibration stopped, 0 ops
        """,
        { textCall(5) },
        { seconds(240) },
        { textCall(5, MODIFIED) },
        { seconds(120) },
        { textCall(6) },
        { iPhone.remove(5) },
        { seconds(600) },
        { iPhone.remove(5) }, // 健康資料早就不等了，來電仍要照舊
        { iPhone.remove(6) }
    )

    @Test
    fun `a call recognised by its text that was missed`() = assertBehavior(
        """
        ringing 5, active -1, opens [IncomingCallActivity], sends [], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 5, active -1, opens [], sends [], lists [1000 social_v7, 999 incoming_call_v7], vibration -, 2 ops
        ringing 5, active -1, opens [], sends [], lists [1000 social_v7, 999 incoming_call_v7], vibration -, 0 ops
        ringing -1, active -1, opens [], sends [CALL_ENDED], lists [], vibration stopped, 0 ops
        """,
        { textCall(5) },
        { textCall(5, MODIFIED, "Missed voice call") },
        { seconds(600) },
        { iPhone.remove(5) }
    )

    @Test
    fun `a phone call during a call recognised by its text`() = assertBehavior(
        """
        ringing 5, active -1, opens [IncomingCallActivity], sends [], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 2, active -1, opens [IncomingCallActivity], sends [CALLER_NAME_UPDATED], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 2, active -1, opens [], sends [], lists [999 incoming_call_v7], vibration -, 0 ops
        ringing -1, active -1, opens [], sends [CALL_ENDED], lists [], vibration stopped, 0 ops
        ringing -1, active -1, opens [], sends [], lists [], vibration -, 0 ops
        """,
        { textCall(5) },
        { phoneCall(2) },
        { seconds(600) },
        { iPhone.remove(2, CALL) },
        { iPhone.remove(5) }
    )

    @Test
    fun `an answered phone call`() = assertBehavior(
        """
        ringing 2, active -1, opens [IncomingCallActivity], sends [CALLER_NAME_UPDATED], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 2, active -1, opens [], sends [CALL_ANSWERED], lists [], vibration stopped, 0 ops
        ringing 2, active -1, opens [], sends [], lists [], vibration -, 0 ops
        ringing -1, active -1, opens [], sends [CALL_ENDED], lists [], vibration stopped, 0 ops
        """,
        { phoneCall(2) },
        { iPhone.notify(2, MODIFIED, CALL) },
        { seconds(5 * 3600) },
        { iPhone.remove(2, CALL) }
    )

    @Test
    fun `a phone call that turns into a missed one`() = assertBehavior(
        """
        ringing 2, active -1, opens [IncomingCallActivity], sends [CALLER_NAME_UPDATED], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 2, active -1, opens [], sends [], lists [1000 messages_v7, 999 incoming_call_v7], vibration -, 2 ops
        ringing 2, active -1, opens [], sends [], lists [1000 messages_v7, 999 incoming_call_v7], vibration -, 0 ops
        ringing -1, active -1, opens [], sends [CALL_ENDED], lists [], vibration stopped, 0 ops
        """,
        { phoneCall(2) },
        { phoneCall(2, AncsConstants.CATEGORY_MISSED_CALL, MODIFIED) },
        { seconds(600) },
        { iPhone.remove(2, AncsConstants.CATEGORY_MISSED_CALL) }
    )

    @Test
    fun `a call in progress`() = assertBehavior(
        """
        ringing -1, active 3, opens [], sends [], lists [1000 other_v7], vibration -, 2 ops
        ringing -1, active 3, opens [], sends [], lists [1000 other_v7], vibration -, 1 ops
        ringing -1, active 3, opens [], sends [], lists [1000 other_v7], vibration -, 0 ops
        ringing -1, active -1, opens [], sends [ACTIVE_CALL_ENDED], lists [], vibration -, 0 ops
        """,
        { phoneCall(3, ACTIVE) },
        { phoneCall(3, ACTIVE, MODIFIED) },
        { seconds(5 * 3600) },
        { iPhone.remove(3, ACTIVE) }
    )

    @Test
    fun `calls that end with the connection or the iPhone app`() = assertBehavior(
        """
        ringing 2, active -1, opens [IncomingCallActivity], sends [CALLER_NAME_UPDATED], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing -1, active -1, opens [], sends [CALL_ENDED], lists [], vibration stopped, 0 ops
        ringing 5, active -1, opens [IncomingCallActivity], sends [], lists [999 incoming_call_v7], vibration -, 1 ops
        ringing 5, active 3, opens [], sends [], lists [1000 other_v7, 999 incoming_call_v7], vibration -, 2 ops
        ringing -1, active -1, opens [], sends [CALL_ENDED, ACTIVE_CALL_ENDED], lists [], vibration stopped, 1 ops
        """,
        { phoneCall(2) },
        { iPhone.reportCall(AncsConstants.CALL_STATE_ENDED) },
        { textCall(5) },
        { phoneCall(3, ACTIVE) },
        { iPhone.dropLink() }
    )
}
