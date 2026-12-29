package com.wearos.ancsbridge.health.sync

import kotlinx.coroutines.flow.Flow

/**
 * 一次連線中可用的健康同步通道。ANCS 已就緒、裝置已配對、找到健康服務，而且回覆已訂閱成功，才會出現。
 * 斷線或服務失效後就作廢，再次可用時是新的物件：[incoming] 會結束，[send] 立即返回 false。
 * 直接由舊物件換成新物件時，中間的 null 可能看不到，要用「是不是同一個物件」判斷。
 */
interface HealthLink {
    /** 單則訊息的上限：MTU 減 3，不超過 512。 */
    val maxMessageBytes: Int

    /** iPhone 的回覆，依收到的順序，只能收集一次，物件存在期間要一直收集。可能比 [send] 返回還早到，所以物件一出現就要開始保留。 */
    val incoming: Flow<ByteArray>

    /**
     * 一次只會有一則。先等通知與來電，輪到才寫入，等藍牙回報結果才返回。
     * 寫入後沒有回報，最多等 10 秒就返回 false。
     * 還沒寫入時取消，就不再寫入。
     * 只在主執行緒呼叫。返回 true 只代表這次寫入成功，不代表 iPhone 已處理；有沒有存入一律以 COMMIT 為準。
     * @return 這次寫入是否成功。斷線、超過 [maxMessageBytes]、被拒絕、沒有回報，或等了 60 秒仍輪不到時是 false
     */
    suspend fun send(message: ByteArray): Boolean
}
