package com.wearos.ancsbridge.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 在同一條連線上重新尋找服務並訂閱。什麼時候做、最多做幾次、等多久，都只在這裡決定。
 *
 * iPhone 的服務改變時，系統會清掉通知登記（Android 16 的 bta_gattc_clear_notif_registration），
 * 之後 iPhone 送來的都到不了 App，連線卻還在。
 *
 * @param forget 舊的服務與訂閱都不能再用
 * @param search 重新尋找服務；false 表示系統沒有接受
 * @param onSlow 沒有很快完成，不能再顯示「已連線」了
 * @param giveUp 這條連線沒有回應，放掉它，由平常的重新連線接手
 */
internal class Resubscription(
    private val scope: CoroutineScope,
    private val forget: () -> Unit,
    private val search: () -> Boolean,
    private val onSlow: () -> Unit,
    private val giveUp: () -> Unit
) {
    private var job: Job? = null
    private var slowTimer: Job? = null

    /** 最近做了幾次，決定下次先等多久。 */
    private var rounds = 0

    /** 連續幾次沒有得到結果。iPhone 有回答就重新計算，即使回答的是現在沒有 ANCS。 */
    private var unanswered = 0

    /** 從決定要重新訂閱，到訂閱成功為止。 */
    var isActive = false
        private set

    /** 才剛開始，通常幾秒就好，使用者不必知道。 */
    var isBrief = false
        private set

    /** 還沒開始尋找。這時到的尋找結果是上一次的，不能拿來訂閱。 */
    var isPausing = false
        private set

    /** 服務改變了，或這次沒有成功。iPhone 常一次送來好幾個改變，等一下再做，合併成一次。 */
    fun request() {
        if (!isActive) {
            isBrief = true
            slowTimer = scope.launch {
                delay(BRIEF_MS)
                isBrief = false
                onSlow()
            }
        }
        isActive = true
        forget()
        if (isPausing) return
        isPausing = true
        job?.cancel()
        job = scope.launch {
            if (unanswered++ >= MAX_UNANSWERED) return@launch giveUp()
            delay(PAUSES_MS.getOrElse(rounds++) { PAUSES_MS.last() })
            isPausing = false
            if (search()) delay(ANSWER_TIMEOUT_MS)
            request()
        }
    }

    /**
     * iPhone 有回應，只是現在沒有 ANCS，例如重新開機後還沒解鎖。保持連線，它出現時 iPhone 會通知（[request]）。
     * 怕漏掉那次通知，所以隔一陣子也自己看一次；iPhone 都有回應，不算失敗。
     */
    fun awaitAncs() {
        unanswered = 0
        job?.cancel()
        job = scope.launch {
            delay(STABLE_MS)
            rounds = 0
            delay(LOOK_AGAIN_MS - STABLE_MS)
            request()
        }
    }

    /** 訂閱成功。穩定一陣子才恢復原本的間隔：iPhone 不停改變服務時，不能每秒重新訂閱一次。 */
    fun onSubscribed() {
        end()
        unanswered = 0
        job = scope.launch {
            delay(STABLE_MS)
            rounds = 0
        }
    }

    /** 連線沒有了，或換成別的連線。 */
    fun cancel() {
        end()
        isPausing = false
        rounds = 0
        unanswered = 0
    }

    private fun end() {
        job?.cancel()
        slowTimer?.cancel()
        isActive = false
        isBrief = false
    }

    private companion object {
        /** 第幾次要先等多久，之後都等最後一個。 */
        val PAUSES_MS = listOf(1_000L, 2_000L, 5_000L, 10_000L, 30_000L, 60_000L)

        /** 這麼多次都沒有結果，就放掉這條連線。 */
        const val MAX_UNANSWERED = 3

        /** 尋找服務加上訂閱通常只要幾秒。 */
        const val ANSWER_TIMEOUT_MS = 20_000L
        const val BRIEF_MS = 30_000L
        const val LOOK_AGAIN_MS = 10 * 60_000L
        const val STABLE_MS = 60_000L
    }
}
