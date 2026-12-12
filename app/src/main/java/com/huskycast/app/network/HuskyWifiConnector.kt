package com.huskycast.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import com.huskycast.app.core.CastStateHolder
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Connects to the SYM Husky 150 EasyConn 5GHz AP without claiming NET_CAPABILITY_INTERNET,
 * allowing Android to keep 4G/5G mobile data active for Amap/Baidu Maps and music streaming.
 */
class HuskyWifiConnector(private val context: Context) {

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private var activeCallback: ConnectivityManager.NetworkCallback? = null

    suspend fun connectToHuskyAp(ssid: String, password: String): Network? =
        suspendCancellableCoroutine { cont ->
            disconnect()
            CastStateHolder.log("Wi-Fi: 正在请求连接 $ssid ...")

            val specifier = WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setWpa2Passphrase(password)
                .build()

            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    CastStateHolder.log("Wi-Fi: 已连接 $ssid，绑定局域网路由")
                    connectivityManager.bindProcessToNetwork(network)
                    if (cont.isActive) cont.resume(network)
                }

                override fun onUnavailable() {
                    CastStateHolder.log("Wi-Fi: 无法连接 $ssid（请确认仪表处于投屏界面）")
                    if (cont.isActive) cont.resume(null)
                }

                override fun onLost(network: Network) {
                    CastStateHolder.log("Wi-Fi: 与 $ssid 的连接已断开")
                    connectivityManager.bindProcessToNetwork(null)
                }
            }

            activeCallback = callback
            connectivityManager.requestNetwork(request, callback)

            cont.invokeOnCancellation {
                disconnect()
            }
        }

    fun disconnect() {
        activeCallback?.let {
            runCatching { connectivityManager.unregisterNetworkCallback(it) }
        }
        activeCallback = null
        connectivityManager.bindProcessToNetwork(null)
    }
}
