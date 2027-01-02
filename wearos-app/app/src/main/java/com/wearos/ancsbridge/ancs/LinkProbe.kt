package com.wearos.ancsbridge.ancs

import com.wearos.ancsbridge.ble.SubscriptionReader.State

/**
 * 查證收不收得到 iPhone 的通知：訂閱還開著，而且問得到 App 名稱（回答走的是同一組服務與登記）。
 *
 * 只有兩種算失敗：以前讀到訂閱開著、現在讀到關閉，或是以前回答過的兩個 App 都沒有回答。
 * 其他都是不知道：沒送出去、系統忙碌、任何錯誤碼、讀取沒有結果，或是它本來就不回答的問題。通過也不能證明 iPhone 還會推送，所以另外有保底（[LinkCheck.Step.RENEW]）。
 */
internal class LinkProbe(
    private val readSubscription: suspend () -> State,
    private val requester: AncsRequester,
    private val onPassed: () -> Unit = {}
) {
    /** [code] 寫進連線紀錄，之後才看得出是哪一種。只有明確失敗才有。 */
    enum class Result(val code: Int? = null) { PASSED, NOT_SUBSCRIBED(1), NO_ANSWER(2), UNKNOWN }

    private var wasSubscribed = false

    suspend fun check(): Result {
        val subscription = readSubscription()
        if (subscription == State.ON) wasSubscribed = true
        if (subscription == State.OFF && wasSubscribed) return Result.NOT_SUBSCRIBED
        // 讀不出來時也要問 App，否則 iPhone 完全不回答會查不出來
        // iPhone 可能不回答某一個 App（例如剛被刪除），所以要兩個都沒回答才算
        var unanswered = 0
        for (app in requester.answeredApps.take(APPS_TO_ASK)) {
            when (requester.ask(app)) {
                AncsRequester.Answer.ANSWERED -> {
                    if (subscription != State.ON) return Result.UNKNOWN
                    onPassed()
                    return Result.PASSED
                }
                AncsRequester.Answer.SILENT -> if (++unanswered == UNANSWERED_TO_FAIL) return Result.NO_ANSWER
                AncsRequester.Answer.REJECTED -> Unit
                AncsRequester.Answer.NOT_ASKED -> return Result.UNKNOWN
            }
        }
        return Result.UNKNOWN
    }

    private companion object {
        const val UNANSWERED_TO_FAIL = 2
        const val APPS_TO_ASK = 3
    }
}
