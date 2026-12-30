package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.os.Vibrator
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.Bluetooth
import com.wearos.ancsbridge.ble.RecordingGatt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    private var service = Robolectric.buildService(AncsService::class.java)
    private lateinit var iPhone: FakeIPhone
    private val scope = CoroutineScope(Job() + Dispatchers.Main)
    private val vibrator = shadowOf(app.getSystemService(Vibrator::class.java))
    private var broadcasts = 0

    init {
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE
        )
        connect()
    }

    private fun connect() {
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
        scope.cancel()
        Bluetooth.reset()
        service.destroy()
        idle()
    }

    private fun seconds(seconds: Long) = idleFor(Duration.ofSeconds(seconds))
    private fun uid(name: String) = ReflectionHelpers.getField<Long>(service.get(), name)

    /** 做一件事，然後記下看得到的每一樣結果。 */
    private fun observe(action: () -> Unit) = "${look(action)}, ${Bluetooth.operations.size} ops"

    private fun look(action: () -> Unit): String {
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
            "lists $listed, vibration $vibration"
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

    // region 同時在送健康資料

    private fun press(action: Int, uid: Int) {
        service.get().onStartCommand(
            Intent(AncsService.ACTION_PERFORM_NOTIFICATION_ACTION)
                .putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_UID, uid.toLong())
                .putExtra(AncsService.EXTRA_ACTION_ID, action),
            0, 0
        )
        idle()
    }

    /**
     * 一直有下一則要送。結果由測試回報，所以每一則都會占用藍牙一段時間。
     * 每則之間要隔一下：沒有來電而系統又立刻回報時，會在同一瞬間送個不停，測試就卡住了。
     */
    private fun keepSendingHealthData() {
        val link = checkNotNull(AncsService.sharedHealthLink.value) { "no health link" }
        Bluetooth.holdsResults = true
        scope.launch { while (link.send(byteArrayOf(1))) delay(10) }
        idle()
    }

    private val isHealthDataOnItsWay
        get() = Bluetooth.isBusy && Bluetooth.attempts.last { it.second != "write control point" }.second == "write health upload"

    /** 響鈴時，健康資料的那一筆送完了。沒有在送的時候什麼也不做，兩次的步驟才會相同。 */
    private fun healthDataArrives() {
        if (!Bluetooth.isBusy) return
        Bluetooth.holdsResults = false // 接下來是通知與按鈕的寫入，照常立刻完成
        Bluetooth.report()
        idle()
    }

    /** 同一組步驟，沒有送資料時跑一次，送資料時再跑一次。[rings] 是第幾步會響鈴，那時一定要有資料在路上。 */
    private fun assertSameWhileSending(rings: Set<Int>, vararg steps: () -> Unit) {
        val quiet = steps.map(::look)
        assertEquals("sent without being asked", 0, Bluetooth.uploads.size)
        assertEquals("the call screen opens", rings, quiet.indices.filter { "IncomingCallActivity" in quiet[it] }.toSet())

        service.destroy()
        idle()
        service = Robolectric.buildService(AncsService::class.java)
        connect()
        keepSendingHealthData()
        val sending = steps.mapIndexed { i, step ->
            if (i in rings) assertTrue("health data is on its way before step $i", isHealthDataOnItsWay)
            look(step)
        }
        assertEquals(quiet.joinToString("\n"), sending.joinToString("\n"))
        assertTrue("sent ${Bluetooth.uploads.size}", Bluetooth.uploads.size > rings.size)
    }

    /** 通話結束，健康資料接著送下一則。 */
    private fun healthDataGoesOn() {
        if (scope.coroutineContext[Job]!!.children.any()) Bluetooth.holdsResults = true
        seconds(1)
    }

    @Test
    fun `calls look the same while health data is being sent`() = assertSameWhileSending(
        rings = setOf(0, 6, 12),
        // 在 iPhone 接聽
        { iPhone.notify(2, category = CALL) },
        { healthDataArrives(); seconds(1) },
        { iPhone.answer(2, PHONE, "小明", "電話") },
        { iPhone.notify(2, MODIFIED, CALL) },
        { iPhone.remove(2, CALL) },
        { healthDataGoesOn() },
        // 在手錶接聽
        { iPhone.notify(3, category = CALL) },
        { healthDataArrives(); seconds(1) },
        { iPhone.answer(3, PHONE, "小華", "電話") },
        { press(AncsConstants.ACTION_POSITIVE, uid = 3) },
        { iPhone.remove(3, CALL) },
        { healthDataGoesOn() },
        // 由 iPhone App 回報
        { iPhone.notify(4, category = CALL) },
        { healthDataArrives(); seconds(1) },
        { iPhone.answer(4, PHONE, "小美", "電話") },
        { iPhone.reportCall(AncsConstants.CALL_STATE_ACTIVE) },
        { iPhone.reportCall(AncsConstants.CALL_STATE_ENDED) },
        { healthDataGoesOn() }
    )

    /** 藍牙一直沒有回報結果時，讀不到來電者的名字，但畫面與震動不能跟著等。 */
    @Test
    fun `a call looks the same while health data is stuck`() = assertSameWhileSending(
        rings = setOf(0),
        { iPhone.notify(2, category = CALL) },
        { seconds(3) },
        { iPhone.notify(2, MODIFIED, CALL) },
        { seconds(1) },
        { iPhone.remove(2, CALL) },
        { if (Bluetooth.isBusy) Bluetooth.report() },
        { healthDataGoesOn() }
    )

    // endregion
}
