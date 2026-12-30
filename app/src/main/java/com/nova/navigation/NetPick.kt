package com.nova.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper

/**
 * Settings 11.12: which internet connection the offline map download may use. Any (as before), Wi-Fi with Bluetooth
 * as a backup, Wi-Fi only, or Bluetooth tethering only. The choice binds this app to that connection while it downloads.
 */
object NetPick {
    private var cb: ConnectivityManager.NetworkCallback? = null
    private val main = Handler(Looper.getMainLooper())

    fun describe(c: Context): String = when (Prefs.dlNet(c)) {
        "wifi_bt" -> "Wi-Fi, or Bluetooth if there is no Wi-Fi"
        "wifi" -> "Wi-Fi only"
        "bt" -> "Bluetooth tethering only"
        else -> "any connection"
    }

    fun acquire(c: Context, modeOverride: String? = null, done: (String?) -> Unit) {
        release(c)
        val mode = modeOverride ?: Prefs.dlNet(c)
        if (mode == "any") { done(null); return }
        val cm = c.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val order = when (mode) { "wifi" -> listOf(NetworkCapabilities.TRANSPORT_WIFI); "bt" -> listOf(NetworkCapabilities.TRANSPORT_BLUETOOTH); else -> listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_BLUETOOTH) }
        val fail = when (mode) {
            "wifi" -> "No Wi-Fi internet. Connect to Wi-Fi, or change Settings 14.12."
            "bt" -> "No internet over Bluetooth. On the phone turn on Bluetooth tethering and pair it, or change Settings 14.12."
            else -> "Neither Wi-Fi nor Bluetooth internet is available. Connect one, or change Settings 14.12."
        }
        next(c, cm, order, 0, fail, done)
    }

    private fun next(c: Context, cm: ConnectivityManager, order: List<Int>, i: Int, fail: String, done: (String?) -> Unit) {
        if (i >= order.size) { main.post { done(fail) }; return }
        val t = order[i]
        val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).addTransportType(t).build()
        var finished = false
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                if (finished) return
                finished = true
                try { cm.bindProcessToNetwork(n) } catch (e: Throwable) { NovaLog.warn("OFFLINE", "Could not use the chosen connection: ${e.message}") }
                NovaLog.info("OFFLINE", "Download uses ${if (t == NetworkCapabilities.TRANSPORT_WIFI) "Wi-Fi" else "Bluetooth"}")
                main.post { done(null) }
            }
            override fun onUnavailable() {
                if (finished) return
                finished = true
                try { cm.unregisterNetworkCallback(this) } catch (_: Throwable) {}
                next(c, cm, order, i + 1, fail, done)
            }
        }
        cb = callback
        try { if (android.os.Build.VERSION.SDK_INT >= 26) cm.requestNetwork(req, callback, if (t == NetworkCapabilities.TRANSPORT_WIFI) 4000 else 8000) else cm.requestNetwork(req, callback) }
        catch (e: Throwable) {
            NovaLog.warn("OFFLINE", "Connection request failed: ${e.message}")
            finished = true
            next(c, cm, order, i + 1, fail, done)
        }
    }

    fun release(c: Context) {
        val cm = c.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        try { cm.bindProcessToNetwork(null) } catch (_: Throwable) {}
        cb?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Throwable) {} }
        cb = null
    }
}
