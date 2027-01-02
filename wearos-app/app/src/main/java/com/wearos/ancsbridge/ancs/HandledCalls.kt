package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.model.AncsNotification

/**
 * 已經接聽或拒接的來電。接聽後 iPhone 仍把它列為來電，重新訂閱後會換編號再列一次，那時不能又響起來；
 * 但空檔中打來的另一通一定要響。
 *
 * 編號會換，所以比對來電者與 iPhone 標示的時間，讀到內容才知道。認不出來就當成另一通：多響一次，好過漏接。
 * 只放在記憶體。
 */
internal class HandledCalls {

    private val callers = HashMap<Long, String>()

    /** 在手錶上響過的，不論讀到內容了沒有。 */
    private val rung = HashSet<Long>()
    private val handled = HashSet<Long>()

    /** 換編號之前處理過的。 */
    private var before = emptySet<String>()

    /** 重列的可能是處理過的，要先讀內容再決定響不響。 */
    val mayBeListedAgain get() = before.isNotEmpty()

    /**
     * 新的工作階段，編號全部失效。
     * @param wasListed 上一個工作階段已經重列完了，那時沒有重列的就是掛斷了。沒列完的話，再之前的也還算
     */
    fun onConnected(wasListed: Boolean) {
        val known = handled.mapNotNull { callers[it] }.toSet()
        before = if (wasListed) known else before + known
        callers.clear()
        rung.clear()
        handled.clear()
    }

    fun onRead(call: AncsNotification) {
        val date = call.date?.ifEmpty { null } ?: return
        // 內文不比：接聽後 iPhone 可能會改寫
        val caller = listOf(call.appIdentifier, call.title, date).joinToString(RedeliveryFilter.SEPARATOR)
        // 有些 App 用更新把同一個編號變成下一通來電，處理過的是上一通
        val previous = callers.put(call.uid, caller)
        if (previous != null && previous != caller) handled -= call.uid
        if (caller in before) handled += call.uid
    }

    fun onRinging(uid: Long) {
        rung += uid
    }

    /** 在手錶上按了按鈕，也已經送出。插播時按的可能不是畫面上那一通；[uid] 是訊息時不算。 */
    fun onAction(uid: Long) {
        if (uid in rung) handled += uid
    }

    fun onHandled(uid: Long) {
        handled += uid
    }

    fun onEnded(uid: Long) {
        handled -= uid
        rung -= uid
        callers -= uid
    }

    fun isHandled(uid: Long) = uid in handled

    fun hasRung(uid: Long) = uid in rung
}
