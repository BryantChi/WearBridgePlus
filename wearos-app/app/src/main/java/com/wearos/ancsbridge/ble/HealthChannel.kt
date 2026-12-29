package com.wearos.ancsbridge.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import android.util.Log
import com.wearos.ancsbridge.health.sync.HealthLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

private const val TAG = "HealthChannel"
private const val DEFAULT_MTU = 23 // 藍牙規格的預設值，協商成功以前都是它
private const val WRITE_OVERHEAD = 3
private const val MAX_VALUE_BYTES = 512
private const val RETRY_DELAY_MS = 300L
private const val TURN_TIMEOUT_MS = 60_000L
private const val RESULT_TIMEOUT_MS = 10_000L

/**
 * iPhone App 的健康同步服務。每次連線各有一個 [GattHealthLink]，這裡負責建立、作廢，並把藍牙的回報交給它。
 *
 * 通知與健康資料共用同一條連線，所以這裡的任何失敗都只放棄健康通道，不斷線、不配對，也不要求重新找服務。
 * 所有方法都在主執行緒呼叫。
 *
 * @param mayWrite 現在可不可以占用藍牙：沒有來電、沒有未讀完的通知，也沒有其他訂閱在等
 */
internal class HealthChannel(private val scope: CoroutineScope, private val mayWrite: () -> Boolean) {

    private val _link = MutableStateFlow<HealthLink?>(null)
    val link: StateFlow<HealthLink?> = _link.asStateFlow()

    /** 這次連線找到的服務。回覆訂閱成功後才會成為 [link]。 */
    var found: GattHealthLink? = null
        private set

    private var gatt: BluetoothGatt? = null
    private var mtu = DEFAULT_MTU

    fun onConnected(gatt: BluetoothGatt) {
        drop()
        this.gatt = gatt
        mtu = DEFAULT_MTU
    }

    /** 小米 Watch 5 同一次連線可能回報兩次，第二次有時是失敗，附帶的數字不能用。 */
    fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
        if (gatt === this.gatt && status == BluetoothGatt.GATT_SUCCESS) this.mtu = mtu
    }

    /** 只在開始訂閱 ANCS 的那一次呼叫。連線途中為了它重新找服務的話，Android 可能丟掉那段時間的通知。 */
    fun find(gatt: BluetoothGatt) {
        drop()
        val service = gatt.getService(AncsConstants.HEALTH_SERVICE_UUID) ?: return
        val upload = service.getCharacteristic(AncsConstants.HEALTH_UPLOAD_UUID)
        val subscription = service.getCharacteristic(AncsConstants.HEALTH_REPLY_UUID)?.getDescriptor(AncsConstants.CCCD_UUID)
        if (upload == null || subscription == null) {
            Log.w(TAG, "Incomplete health service")
            return
        }
        found = GattHealthLink(gatt, upload, subscription, scope, mayWrite) { mtu }
    }

    /**
     * 因為別的原因又找了一次服務。系統會換成新的物件，但 handle（特徵值在 iPhone 上的編號）沒變就能繼續用；
     * 不見了或換了位置，就等下次連線。
     */
    fun onServicesDiscovered(gatt: BluetoothGatt) {
        val current = found?.takeIf { it.gatt === gatt } ?: return
        val upload = gatt.getService(AncsConstants.HEALTH_SERVICE_UUID)?.getCharacteristic(AncsConstants.HEALTH_UPLOAD_UUID)
        if (upload?.instanceId != current.upload.instanceId) drop()
    }

    /** @return 是不是健康服務的訂閱 */
    fun onDescriptorWritten(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int): Boolean {
        if (descriptor.characteristic.uuid != AncsConstants.HEALTH_REPLY_UUID) return false
        val current = listening(gatt) ?: return true
        if (status == BluetoothGatt.GATT_SUCCESS) {
            val limit = current.maxMessageBytes
            Log.i(TAG, "Health link ready, limit=$limit")
            _link.value = current
        } else {
            Log.w(TAG, "Health subscription failed: $status")
            drop()
        }
        return true
    }

    fun onWritten(gatt: BluetoothGatt, uuid: UUID, status: Int) {
        if (uuid == AncsConstants.HEALTH_UPLOAD_UUID) listening(gatt)?.onWritten(status)
    }

    fun onReply(gatt: BluetoothGatt, value: ByteArray) {
        listening(gatt)?.onReply(value)
    }

    /** 只比對連線，不比對特徵值物件：重新找過服務後，系統會換成新的物件。 */
    private fun listening(gatt: BluetoothGatt) = found?.takeIf { it.gatt === gatt && it.isListening }

    fun drop() {
        _link.value = null
        found?.close()
        found = null
    }
}

/** 一次連線的健康通道。 */
@SuppressLint("MissingPermission")
internal class GattHealthLink(
    val gatt: BluetoothGatt,
    val upload: BluetoothGattCharacteristic,
    private val subscription: BluetoothGattDescriptor,
    scope: CoroutineScope,
    private val mayWrite: () -> Boolean,
    private val mtu: () -> Int
) : HealthLink {

    private val life = Job(scope.coroutineContext[Job])
    private val scope = scope + life
    private val replies = Channel<ByteArray>(Channel.UNLIMITED)

    /**
     * 藍牙還沒回報結果的寫入，依照先後。系統依序回報，所以每次回報都屬於最早的那一筆：
     * 逾時的也要留著，它遲到的結果才不會被當成下一則的。
     */
    private val unanswered = ArrayDeque<CompletableDeferred<Boolean>>()

    /** 開始訂閱了。重新配對時沿用同一條連線，在這之前收到的是給前一個物件的。 */
    var isListening = false
        private set

    override val maxMessageBytes: Int get() = (mtu() - WRITE_OVERHEAD).coerceAtMost(MAX_VALUE_BYTES)

    // 不用 consumeAsFlow：再收集一次會丟出例外，而使用端沒有攔截
    override val incoming = replies.receiveAsFlow()

    /** 訂閱回覆。不放進 [SubscriptionQueue]：等通知讀完的這段時間，不能擋住其他訂閱。 */
    fun subscribe() {
        scope.launch {
            isListening = true
            gatt.setCharacteristicNotification(subscription.characteristic, true)
            while (!mayWrite() || !writeSubscription()) delay(RETRY_DELAY_MS)
        }
    }

    private fun writeSubscription() =
        tryWrite { gatt.writeDescriptor(subscription, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) }

    /**
     * 系統的藍牙程序當掉時，新版的寫入函式會丟出例外（舊版只返回 false）。不攔截的話整個 App 會閃退，
     * 通知也跟著中斷。當成被拒絕就好：稍後再試，斷線時通道會作廢。
     */
    private fun tryWrite(write: () -> Int) = try {
        write() == BluetoothStatusCodes.SUCCESS
    } catch (_: RuntimeException) {
        Log.w(TAG, "The Bluetooth process failed during a write")
        false
    }

    override suspend fun send(message: ByteArray): Boolean {
        if (message.size > maxMessageBytes) return false
        return withTimeoutOrNull(TURN_TIMEOUT_MS) { writeInTurn(message) }?.await() ?: false
    }

    /** @return 寫入的結果；通道作廢時是 null，沒有寫入 */
    private suspend fun writeInTurn(bytes: ByteArray): CompletableDeferred<Boolean>? {
        while (life.isActive) {
            currentCoroutineContext().ensureActive()
            write(bytes)?.let { return it }
            withTimeoutOrNull(RETRY_DELAY_MS) { life.join() } // 作廢時不必等完
        }
        return null
    }

    /**
     * 從確認可以送到寫入都不能暫停，否則中間可能來了通知或電話。
     *
     * @return 還不能寫入時是 null
     */
    private fun write(bytes: ByteArray): CompletableDeferred<Boolean>? {
        if (!mayWrite() || unanswered.any { it.isActive }) return null
        val result = CompletableDeferred<Boolean>()
        unanswered += result
        if (!tryWrite { gatt.writeCharacteristic(upload, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) }) {
            unanswered -= result // 當場被拒絕的不會有回報
            return null
        }
        Log.d(TAG, "Wrote ${bytes.size} bytes")
        // 由通道計時，不由呼叫的人：他可能已經取消，下一則仍然要等這一則
        scope.launch {
            withTimeoutOrNull(RESULT_TIMEOUT_MS) { result.join() }
            if (result.complete(false)) Log.w(TAG, "No result for the last write")
        }
        return result
    }

    fun onWritten(status: Int) {
        // 壅塞代表系統已經收下，只是晚一點才送出（AOSP 14～16 的 att_protocol.cc）
        val isAccepted = status == BluetoothGatt.GATT_SUCCESS || status == BluetoothGatt.GATT_CONNECTION_CONGESTED
        if (!isAccepted) Log.w(TAG, "Health write failed: $status")
        unanswered.removeFirstOrNull()?.complete(isAccepted)
    }

    fun onReply(value: ByteArray) {
        Log.d(TAG, "Received ${value.size} bytes")
        replies.trySend(value)
    }

    fun close() {
        life.cancel()
        replies.close()
        unanswered.forEach { it.complete(false) }
    }
}
