package com.wearos.ancsbridge.ancs

import android.Manifest
import android.app.NotificationManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.content.Intent
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ams.AmsConstants
import com.wearos.ancsbridge.ble.AncsConstants
import com.wearos.ancsbridge.ble.BleConnectionManager
import com.wearos.ancsbridge.ble.PairedIPhone
import com.wearos.ancsbridge.ble.ReconnectMode
import com.wearos.ancsbridge.diagnostics.DiagnosticEvent
import com.wearos.ancsbridge.model.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothGatt
import java.time.Duration
import java.util.UUID

/**
 * iPhone 的服務可能在連線途中改變（Apple 規格：ANCS 不保證一直存在）。系統會清掉 App 的通知登記，
 * 之後 iPhone 送來的都到不了 App，畫面卻還是「已連線」。所以要在同一條連線上重新訂閱。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [TrackingBluetoothManager::class, ServiceGatt::class, PostLog::class])
class ServiceChangeTest {

    private val app = RuntimeEnvironment.getApplication() as AncsApplication
    private val iPhone: FakeIPhone
    private val service = Robolectric.buildService(AncsService::class.java)
    private val link get() = iPhone.link as ServiceGatt
    private val state get() = AncsService.sharedConnectionState.value
    private val manager: BleConnectionManager get() = field("connectionManager")

    /** 真的收得到通知。剛開始重新訂閱的幾秒，畫面仍顯示「已連線」，不能只看畫面。 */
    private val isConnected get() = state is ConnectionState.Connected && field("isSessionActive")

    private fun <T> field(name: String): T {
        @Suppress("UNCHECKED_CAST")
        return AncsService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(service.get()) as T
    }

    init {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        iPhone = FakeIPhone(app)
        PairedIPhone.remember(app, iPhone.device)
    }

    @After
    fun stop() {
        service.destroy()
        idle()
    }

    private fun start() {
        service.create()
        send(AncsService.ACTION_START)
    }

    private fun connect() {
        start()
        iPhone.accept()
        pass(70)
        assertTrue("$state", isConnected)
        link.writes.clear()
        link.searches = 0
    }

    private fun send(action: String) {
        service.get().onStartCommand(Intent(action), 0, 0)
        idle()
    }

    private fun pass(seconds: Long) = idleFor(Duration.ofSeconds(seconds))

    private fun receive(uid: Int, text: String) {
        iPhone.notify(uid)
        iPhone.answer(uid, "jp.naver.line", "小明", text)
        iPhone.answerAppName("jp.naver.line", "LINE")
    }

    private val listed get() = app.messages.map { it.message }

    /** 先取消再訂閱，才確定是新的工作階段，iPhone 會把通知中心重列一次。DS 要先於 NS（Apple 的要求）。 */
    private fun assertSubscribedAgainOnce() {
        assertEquals(1, link.searches)
        assertEquals(listOf(NS to false, DS to true, NS to true), link.writes.filter { it.first in setOf(NS, DS) })
        assertTrue("$state", isConnected)
    }

    // region 訂閱之後

    @Test
    fun `messages arrive after the services changed`() {
        connect()
        receive(1, "改變之前")
        assertEquals("前提", listOf("改變之前"), listed)
        iPhone.changeServices()
        pass(5)
        receive(2, "改變之後")
        assertEquals(listOf("改變之前", "改變之後"), listed)
        assertSubscribedAgainOnce()
        assertEquals("同一條連線", 1, iPhone.connectionAttempts)
    }

    @Test
    fun `several changes in a row subscribe once`() {
        connect()
        repeat(6) {
            iPhone.changeServices()
            idleFor(Duration.ofMillis(100))
        }
        pass(1)
        assertSubscribedAgainOnce()
    }

    /** 重新訂閱途中又改變，剛登記的可能又被清掉，要再來一次。 */
    @Test
    fun `a change while subscribing again starts over`() {
        connect()
        link.answersSubscriptions = false
        iPhone.changeServices()
        pass(2)
        assertFalse(isConnected)
        link.answersSubscriptions = true
        iPhone.changeServices()
        pass(5)
        assertTrue("$state", isConnected)
        receive(1, "訊息")
        assertEquals(listOf("訊息"), listed)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 尋找途中又改變：那次找到的可能已經不能用。 */
    @Test
    fun `a search result from before the latest change is not used`() {
        connect()
        link.answersSearches = false
        iPhone.changeServices()
        pass(1)
        iPhone.changeServices()
        link.finishSearch()
        assertEquals(emptyList<Pair<UUID, Boolean>>(), link.writes)
        link.answersSearches = true
        pass(5)
        assertEquals(listOf(NS to false, DS to true, NS to true), link.writes)
        assertTrue("$state", isConnected)
    }

    /**
     * 上一輪送出的還沒有結果，服務又改變了。系統同一時間只收一筆，所以新一輪的第一筆會先被拒絕、等著重試，
     * 這時上一輪的結果才到。兩筆都是 Notification Source，只看特徵值分不出來；不能當成新一輪的結果，
     * 否則會跳過取消，接著亂了順序。
     */
    @Test
    fun `a late result from the previous round is not taken for the new one`() {
        connect()
        link.answersSubscriptions = false
        link.takesOneAtATime = true
        iPhone.changeServices()
        pass(1)
        assertEquals("前提", listOf(NS to false), link.writes)
        iPhone.changeServices()
        idleFor(Duration.ofMillis(2_100))
        link.confirmSubscription()
        assertEquals("還沒送出新的", listOf(NS to false), link.writes)
        idleFor(Duration.ofMillis(300))
        repeat(3) { link.confirmSubscription() }
        assertEquals(listOf(NS to false, NS to false, DS to true, NS to true), link.writes)
        assertTrue("$state", isConnected)
    }

    /** 系統忙碌而等著重試的那一筆，屬於舊的服務。 */
    @Test
    fun `a subscription waiting to be retried is dropped when the services change`() {
        connect()
        link.isBusy = true
        iPhone.changeServices()
        idleFor(Duration.ofMillis(1_100))
        iPhone.changeServices()
        link.isBusy = false
        pass(1)
        assertEquals(emptyList<Pair<UUID, Boolean>>(), link.writes)
        pass(5)
        assertTrue("$state", isConnected)
    }

    @Test
    fun `an MTU report while pausing does not search`() {
        connect()
        iPhone.changeServices()
        link.reportMtu()
        pass(5)
        assertSubscribedAgainOnce()
    }

    /** 第一次訂閱還沒完成就改變：之前送出的訂閱結果不能算數。 */
    @Test
    fun `a change while subscribing for the first time starts over`() {
        start()
        link.answersSubscriptions = false
        iPhone.accept()
        iPhone.changeServices()
        link.confirmSubscription()
        assertFalse("舊的結果", isConnected)
        link.answersSubscriptions = true
        pass(5)
        receive(1, "訊息")
        assertEquals(listOf("訊息"), listed)
    }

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

    // endregion

    // region 新的工作階段

    /** iPhone 重新訂閱後重列通知中心，換了新編號，並標成舊通知。 */
    private fun relist(uid: Int, text: String, time: Long) {
        iPhone.notify(uid, flags = AncsConstants.EVENT_FLAG_PRE_EXISTING)
        if (iPhone.lastReadUid == uid) iPhone.answer(uid, "jp.naver.line", "小明", text, time = time)
        if (iPhone.lastCommand == AncsConstants.COMMAND_GET_APP_ATTRIBUTES) iPhone.answerAppName("jp.naver.line", "LINE")
    }

    /** 改變到重新訂閱之間到的，iPhone 有送、手錶沒收到，只能靠重列補上。 */
    @Test
    fun `a message that came in between is listed and the earlier one is not repeated`() {
        connect()
        val time = System.currentTimeMillis() + 10_000
        iPhone.notify(1)
        iPhone.answer(1, "jp.naver.line", "小明", "看過的", time = time)
        iPhone.answerAppName("jp.naver.line", "LINE")
        val before = posted
        iPhone.changeServices()
        iPhone.notify(2) // 這時系統已經沒有登記
        assertEquals("前提", listOf("看過的"), listed)
        pass(5)
        relist(1, "中間到的", time + 5_000)
        relist(2, "看過的", time)
        assertEquals(listOf("看過的", "中間到的"), listed)
        assertEquals("看過的不再貼一次", before + 1, posted)
    }

    private val posted get() = app.diagnostics.state.value.count(DiagnosticEvent.NOTIFICATION_SHOWN)

    /** 編號從頭算起，舊按鈕的編號現在可能是別則。 */
    @Test
    fun `a button from before the change is refused`() {
        connect()
        iPhone.notify(1, flags = AncsConstants.EVENT_FLAG_NEGATIVE_ACTION)
        iPhone.answer(1, "jp.naver.line", "小明", "訊息", actions = listOf("打開", "清除"))
        iPhone.answerAppName("jp.naver.line", "LINE")
        val clear = shadowOf(app.messages.single().actions.last().actionIntent).savedIntent
        iPhone.changeServices()
        pass(5)
        NotificationActionReceiver().onReceive(app, clear)
        generateSequence { shadowOf(app).nextStartedService }
            .filter { it.action == AncsService.ACTION_PERFORM_NOTIFICATION_ACTION }
            .forEach { service.get().onStartCommand(it, 0, 0) }
        idle()
        assertNotEquals(AncsConstants.COMMAND_PERFORM_NOTIFICATION_ACTION, iPhone.lastCommand)
        assertEquals(listOf("訊息"), listed)
    }

    // endregion

    // region 使用者看得到的

    private val shownStates = mutableListOf<ConnectionState>()
    private val statusPosts get() = Shadow.extract<PostLog>(app.getSystemService(NotificationManager::class.java))
        .all.count { it.first == AncsService.SERVICE_NOTIFICATION_ID }

    private fun watchScreen() = CoroutineScope(Dispatchers.Main).launch {
        AncsService.sharedConnectionState.collect { shownStates += it }
    }

    /** 通常幾秒就好。畫面、狀態通知、音樂控制與連線紀錄都不必跟著變動，也不能震動。 */
    @Test
    fun `a quick change is not visible`() {
        iPhone.offersMusic = true
        connect()
        link.reportMusic("歌名")
        val music = mutableListOf<String?>()
        val watching = listOf(
            watchScreen(),
            CoroutineScope(Dispatchers.Main).launch { manager.ams.state.collect { music += it?.title } }
        )
        idle()
        val posts = statusPosts
        val log = app.diagnostics.state.value.log.map { it.event }
        iPhone.changeServices()
        pass(20)
        watching.forEach { it.cancel() }
        assertTrue(isConnected)
        assertEquals(1, shownStates.size)
        assertEquals(posts, statusPosts)
        assertEquals("音樂不能消失再出現", listOf<String?>("歌名"), music)
        val entries = app.diagnostics.state.value.log.map { it.event }
        assertFalse(entries.take(entries.size - log.size).any { it == DiagnosticEvent.CONNECTED || it == DiagnosticEvent.DISCONNECTED })
        assertEquals("沒有貼出任何訊息", emptyList<Post>(), Shadow.extract<PostLog>(app.getSystemService(NotificationManager::class.java)).posts)
    }

    /** 一直沒有好，就要照實說。 */
    @Test
    fun `a slow change is shown`() {
        iPhone.offersMusic = true
        connect()
        link.reportMusic("歌名")
        iPhone.changeServices(hasAncs = false)
        pass(29)
        assertTrue("$state", state is ConnectionState.Connected)
        pass(2)
        assertTrue("$state", state is ConnectionState.Connecting)
        assertNull("不知道還有沒有在播", manager.ams.state.value)
        iPhone.changeServices()
        pass(5)
        assertTrue("$state", isConnected)
    }

    /** 音樂服務沒有跟著回來：不能一直留著舊的歌名。 */
    @Test
    fun `music that does not come back is removed`() {
        iPhone.offersMusic = true
        connect()
        link.reportMusic("歌名")
        iPhone.stopsOfferingMusic()
        iPhone.changeServices()
        pass(10)
        assertTrue(isConnected)
        assertNull(manager.ams.state.value)
    }

    /** 斷線不是「幾秒就好」，要馬上顯示。 */
    @Test
    fun `losing the link during a quick change is shown at once`() {
        connect()
        iPhone.changeServices()
        iPhone.dropLink()
        idle()
        assertTrue("$state", state is ConnectionState.Disconnected)
        assertNull(manager.ams.state.value)
    }

    // endregion

    // region 沒有回應

    /** 每次都要有結果，不能永遠停著；也不能一直在同一條連線上重試。 */
    private fun assertGivesUp(seconds: Long = 120) {
        val first = link
        pass(seconds)
        assertTrue("還在用沒有回應的連線", first.isClosed)
        assertTrue("${first.searches}", first.searches in 1..3)
        assertFalse(isConnected)
    }

    @Test
    fun `a search without an answer is given up and the link is replaced`() {
        connect()
        link.answersSearches = false
        iPhone.changeServices()
        assertGivesUp()
        iPhone.accept()
        pass(5)
        receive(1, "訊息")
        assertEquals(listOf("訊息"), listed)
    }

    @Test
    fun `a failed search is tried again on the same link`() {
        connect()
        link.answersSearches = false
        iPhone.changeServices()
        pass(1)
        link.failSearch()
        link.answersSearches = true
        pass(5)
        assertTrue("$state", isConnected)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 重新訂閱有自己的時限，第一次訂閱的 20 秒不能繼續算。 */
    @Test
    fun `the first time limit ends when the services change`() {
        start()
        link.answersSubscriptions = false
        iPhone.accept()
        link.answersSearches = false
        iPhone.changeServices()
        val first = link
        pass(30)
        assertFalse(first.isClosed)
    }

    @Test
    fun `a subscription without an answer is given up`() {
        connect()
        link.answersSubscriptions = false
        iPhone.changeServices()
        assertGivesUp()
    }

    @Test
    fun `a subscription that is always refused is given up`() {
        connect()
        link.isBusy = true
        iPhone.changeServices()
        assertGivesUp()
    }

    /** 沒有登記成功的話，iPhone 送了也收不到。 */
    @Test
    fun `a failed registration is not taken for connected`() {
        connect()
        link.registers = false
        iPhone.changeServices()
        pass(5)
        assertFalse(isConnected)
        link.registers = true
        pass(5)
        assertTrue("$state", isConnected)
    }

    @Test
    fun `a subscription the iPhone refuses is tried again`() {
        connect()
        link.answersSubscriptions = false
        iPhone.changeServices()
        pass(2)
        link.confirmSubscription()
        link.confirmSubscription(status = 1)
        link.answersSubscriptions = true
        pass(5)
        assertTrue("$state", isConnected)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 少了 Control Point 就讀不到任何內容，不能顯示已連線。剛連上與重新訂閱都一樣。 */
    @Test
    fun `ANCS without a control point is not taken for connected`() {
        iPhone.lacksControlPoint = true
        start()
        iPhone.accept()
        pass(5)
        assertFalse("$state", isConnected)
        assertFalse("訂閱了也沒有用", NS to true in link.writes)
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

    /** 剛連上時也一樣。原本沒有時限，會永遠停在「正在連線」。 */
    @Test
    fun `a first subscription without an answer is given up`() {
        start()
        link.answersSubscriptions = false
        iPhone.accept()
        val first = link
        pass(19)
        assertFalse(first.isClosed)
        pass(3)
        assertTrue(first.isClosed)
    }

    /** iPhone 一直改變服務時，不能每秒重新訂閱一次。 */
    @Test
    fun `endless changes do not subscribe endlessly`() {
        connect()
        val first = link
        repeat(120) {
            if (!first.isClosed) iPhone.changeServices()
            pass(1)
        }
        assertTrue("${first.searches}", first.searches <= 3)
    }

    /** 每天改變幾次是正常的，次數不能一直累積。 */
    @Test
    fun `changes far apart never run out`() {
        connect()
        repeat(10) {
            iPhone.changeServices()
            pass(120)
            assertTrue("第 $it 次", isConnected)
        }
        assertEquals(1, iPhone.connectionAttempts)
    }

    // endregion

    // region 不能影響的

    /** 配對後正在訂閱：不打斷，也不再要求一次配對，訂閱完成後才重來。 */
    @Test
    fun `a change right after pairing does not interrupt it`() {
        PairedIPhone.forget(app)
        iPhone.notPairedYet()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        service.get().onStartCommand(
            Intent(AncsService.ACTION_CONNECT).putExtra(AncsService.EXTRA_DEVICE_ADDRESS, iPhone.device.address), 0, 0
        )
        idle()
        iPhone.accept()
        link.answersSubscriptions = false
        iPhone.acceptPairing()
        iPhone.changeServices()
        pass(3)
        assertTrue("$state", state is ConnectionState.Bonding)
        assertEquals(listOf(DS to true), link.writes)
        link.confirmSubscription()
        link.answersSubscriptions = true
        link.confirmSubscription()
        pass(5)
        assertTrue("$state", isConnected)
        receive(1, "訊息")
        assertEquals(listOf("訊息"), listed)
        assertEquals(1, iPhone.connectionAttempts)
    }

    /** 系統已經配對好，App 還沒收到廣播就開始訂閱：之後重新尋找時，先前那筆的結果不能讓連線中斷。 */
    @Test
    fun `a subscription sent just before the pairing was reported does not drop the link`() {
        PairedIPhone.forget(app)
        iPhone.notPairedYet()
        ReconnectMode.set(app, ReconnectMode.ADVERTISE)
        service.create()
        service.get().onStartCommand(
            Intent(AncsService.ACTION_CONNECT).putExtra(AncsService.EXTRA_DEVICE_ADDRESS, iPhone.device.address), 0, 0
        )
        idle()
        shadowOf(iPhone.device).setBondState(BluetoothDevice.BOND_BONDED)
        link.answersSubscriptions = false
        iPhone.accept()
        assertEquals("前提", listOf(DS to true), link.writes)
        app.sendBroadcast(
            Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                .putExtra(BluetoothDevice.EXTRA_DEVICE, iPhone.device)
                .putExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_BONDED)
        )
        idle()
        link.confirmSubscription()
        link.answersSubscriptions = true
        pass(3)
        assertTrue("$state", isConnected)
        assertEquals(1, iPhone.connectionAttempts)
    }

    @Test
    fun `disconnecting while subscribing again stays disconnected`() {
        connect()
        iPhone.changeServices()
        send(AncsService.ACTION_DISCONNECT)
        pass(3600)
        assertEquals(ConnectionState.Idle, state)
        assertEquals(1, iPhone.connectionAttempts)
    }

    @Test
    fun `losing the link while subscribing again reconnects as usual`() {
        connect()
        iPhone.changeServices()
        iPhone.dropLink()
        pass(4)
        iPhone.accept()
        pass(5)
        receive(1, "訊息")
        assertEquals(listOf("訊息"), listed)
        assertEquals(2, iPhone.connectionAttempts)
        assertEquals("新的連線只訂閱一次", listOf(DS to true, NS to true), link.writes)
    }

    /** 換成新連線之後，舊連線遲到的結果不能改到新的狀態。 */
    @Test
    fun `late answers from an earlier link are ignored`() {
        connect()
        val old = link
        iPhone.dropLink()
        pass(4)
        old.reportEverything()
        assertFalse("$state", isConnected)
        assertEquals(emptyList<String?>(), listed)
        iPhone.accept()
        pass(5)
        assertTrue(isConnected)
        link.writes.clear()
        link.searches = 0
        old.reportEverything()
        pass(5)
        assertEquals("新的連線不受影響", 0 to 0, link.searches to link.writes.size)
        assertEquals("iPhone", (state as ConnectionState.Connected).deviceName)
    }

    /** 讀 iPhone 名稱的結果可能在服務改變之後才到，不能因此又顯示「已連線」。 */
    @Test
    fun `the name that arrives late does not mean connected`() {
        connect()
        iPhone.changeServices(hasAncs = false)
        pass(5)
        link.reportName("My Phone")
        assertFalse("$state", isConnected)
    }

    @Test
    fun `music and the call status are restored`() {
        iPhone.offersCompanion = true
        iPhone.offersMusic = true
        connect()
        iPhone.changeServices()
        pass(10)
        val restored = link.writes.map { it.first }
        assertEquals(1, restored.count { it == AncsConstants.CALL_STATE_CHARACTERISTIC_UUID })
        assertEquals(1, restored.count { it == AmsConstants.REMOTE_COMMAND_UUID })
        assertEquals(1, restored.count { it == AmsConstants.ENTITY_UPDATE_UUID })
        assertTrue("ANCS 要先恢復", restored.take(3).all { it == NS || it == DS })
    }

    /** 系統一直拒絕音樂的訂閱：不能每 0.3 秒試一次、試到永遠，也不能擋住後面的。 */
    @Test
    fun `a subscription that is refused forever is skipped`() {
        iPhone.offersMusic = true
        start()
        link.refused = AmsConstants.REMOTE_COMMAND_UUID
        iPhone.accept()
        pass(120)
        val tries = link.refusals
        pass(120)
        assertEquals("$tries 次之後還在試", tries, link.refusals)
        assertTrue(AmsConstants.ENTITY_UPDATE_UUID to true in link.writes)
        receive(1, "訊息")
        assertEquals(listOf("訊息"), listed)
    }

    /** 剛連上就改變：上一次還沒做的音樂訂閱不能留到新的一次之後又做一遍。 */
    @Test
    fun `music is subscribed once when the services change right after connecting`() {
        iPhone.offersMusic = true
        connect()
        iPhone.changeServices()
        idleFor(Duration.ofMillis(1_200))
        assertTrue("前提", isConnected)
        iPhone.changeServices()
        pass(10)
        assertEquals(1, link.writes.count { it.first == AmsConstants.ENTITY_UPDATE_UUID })
    }

    // endregion

    private companion object {
        val NS: UUID = AncsConstants.NOTIFICATION_SOURCE_UUID
        val DS: UUID = AncsConstants.DATA_SOURCE_UUID
    }
}

/** 分開記錄「系統有沒有登記」與「iPhone 有沒有收到訂閱」，兩邊都有，通知才到得了 App。 */
@Implements(BluetoothGatt::class)
class ServiceGatt : ShadowBluetoothGatt() {
    @RealObject
    private lateinit var real: BluetoothGatt

    private val registered = mutableSetOf<UUID>()
    private val enabled = mutableSetOf<UUID>()
    private val unconfirmed = ArrayDeque<BluetoothGattDescriptor>()

    var searches = 0

    /** App 寫入的訂閱（true）與取消訂閱（false），依照先後。 */
    val writes = mutableListOf<Pair<UUID, Boolean>>()
    var answersSearches = true
    var answersSubscriptions = true
    var registers = true

    /** 系統一直說正在忙，拒絕寫入。 */
    var isBusy = false

    /** 系統一直拒絕寫入的那一項，以及拒絕了幾次。 */
    var refused: UUID? = null
    var refusals = 0

    /** 前一筆還沒有結果時，拒絕下一筆。Android 就是這樣（BluetoothGatt 的 mDeviceBusy）。 */
    var takesOneAtATime = false

    fun isReceiving(uuid: UUID) = uuid in registered && uuid in enabled

    fun forgetSubscriptions() {
        registered.clear()
        enabled.clear()
    }

    fun confirmSubscription(status: Int = BluetoothGatt.GATT_SUCCESS) {
        gattCallback.onDescriptorWrite(real, unconfirmed.removeFirst(), status)
        idle()
    }

    fun finishSearch() {
        super.discoverServices()
        idle()
    }

    fun failSearch() {
        gattCallback.onServicesDiscovered(real, 129)
        idle()
    }

    fun reportMtu() {
        gattCallback.onMtuChanged(real, 512, BluetoothGatt.GATT_SUCCESS)
        idle()
    }

    fun reportName(name: String) {
        val characteristic = BluetoothGattCharacteristic(UUID.fromString("00002A00-0000-1000-8000-00805f9b34fb"), 2, 1)
        @Suppress("DEPRECATION")
        characteristic.value = name.toByteArray()
        @Suppress("DEPRECATION")
        gattCallback.onCharacteristicRead(real, characteristic, BluetoothGatt.GATT_SUCCESS)
        idle()
    }

    /** iPhone 送來正在播放的歌名（AMS 的 Entity Update）。 */
    fun reportMusic(title: String) {
        val update = BluetoothGattCharacteristic(AmsConstants.ENTITY_UPDATE_UUID, 16, 0)
        val value = byteArrayOf(AmsConstants.ENTITY_TRACK.toByte(), AmsConstants.TRACK_ATTR_TITLE.toByte(), 0) + title.toByteArray()
        gattCallback.onCharacteristicChanged(real, update, value)
        idle()
    }

    /** 這條連線的每一種結果都再送一次。 */
    fun reportEverything() {
        val source = BluetoothGattCharacteristic(AncsConstants.NOTIFICATION_SOURCE_UUID, 16, 0)
        val cccd = BluetoothGattDescriptor(AncsConstants.CCCD_UUID, 16).also(source::addDescriptor)
        gattCallback.onMtuChanged(real, 512, 0)
        gattCallback.onServiceChanged(real)
        gattCallback.onDescriptorWrite(real, cccd, 0)
        gattCallback.onServicesDiscovered(real, 0)
        gattCallback.onCharacteristicChanged(real, source, byteArrayOf(0, 0, 4, 1, 9, 0, 0, 0))
        reportName("My Phone")
    }

    @Implementation
    public override fun setCharacteristicNotification(characteristic: BluetoothGattCharacteristic, enable: Boolean): Boolean {
        if (!registers) return false
        if (enable) registered += characteristic.uuid else registered -= characteristic.uuid
        return true
    }

    @Implementation
    public override fun discoverServices(): Boolean {
        searches++
        return !answersSearches || super.discoverServices()
    }

    @Implementation
    public override fun writeDescriptor(descriptor: BluetoothGattDescriptor): Boolean {
        if (isBusy || takesOneAtATime && unconfirmed.isNotEmpty()) return false
        @Suppress("DEPRECATION")
        val enable = descriptor.value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        val uuid = descriptor.characteristic.uuid
        if (uuid == refused) {
            refusals++
            return false
        }
        writes += uuid to enable
        if (enable) enabled += uuid else enabled -= uuid
        if (answersSubscriptions) return super.writeDescriptor(descriptor)
        unconfirmed += descriptor
        return true
    }
}
