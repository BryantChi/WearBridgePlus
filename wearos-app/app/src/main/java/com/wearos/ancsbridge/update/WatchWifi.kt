package com.wearos.ancsbridge.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

private const val WIFI_TIMEOUT_MS = 20_000L

/**
 * 手錶平常會關掉 Wi-Fi 省電，要明確提出要求，系統才會打開並在用完前保持連線。
 * 等不到 Wi-Fi 也照樣執行 [block]，由它回報連不上。
 */
internal suspend fun <T> Context.withWifi(block: suspend () -> T): T {
    val manager = getSystemService(ConnectivityManager::class.java)
    val connected = CompletableDeferred<Unit>()
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            connected.complete(Unit)
        }
    }
    val wifi = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .build()
    manager.requestNetwork(wifi, callback)
    try {
        if (manager.activeNetwork == null) withTimeoutOrNull(WIFI_TIMEOUT_MS) { connected.await() }
        return block()
    } finally {
        manager.unregisterNetworkCallback(callback)
    }
}
