package com.nova.navigation

import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Build 109: when two trusted phones are on the same Wi-Fi network (or one is the hotspot of the other), files travel over a
 * direct encrypted connection between them instead of Bluetooth. The phones tell each other their addresses over the
 * encrypted Bluetooth Car link; the connection proves it knows the same session key before anything is sent.
 * Build 182: internet and files use this Wi-Fi path only; Bluetooth carries GPS, pairing and the addresses, never data.
 */
object WifiLink {
    @Volatile private var server: ServerSocket? = null
    @Volatile var port = 0
        private set

    /** This phone's addresses on Wi-Fi, hotspot or Ethernet (never mobile data). */
    fun addresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { n -> n.isUp && !n.isLoopback && listOf("wlan", "ap", "swlan", "eth", "p2p").any { n.name.startsWith(it) } }
            .flatMap { n -> n.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.mapNotNull { it.hostAddress }
    } catch (_: Throwable) { emptyList() }

    /** Build 182: the address of the Wi-Fi router or hotspot phone this device has joined (so a box on a hotspot can reach the phone without Bluetooth). */
    fun gateway(c: android.content.Context): String? = try {
        val wm = c.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        @Suppress("DEPRECATION") val g = wm.dhcpInfo?.gateway ?: 0
        if (g == 0) null else "${g and 255}.${(g shr 8) and 255}.${(g shr 16) and 255}.${(g shr 24) and 255}"
    } catch (_: Throwable) { null }

    fun start() {
        if (server != null) return
        try {
            val s = ServerSocket(0)
            server = s; port = s.localPort
            thread(name = "nova-wifi-accept") {
                while (!s.isClosed) {
                    try {
                        val x = s.accept(); x.tcpNoDelay = true
                        CarLink.wifiAccept(x)
                    } catch (e: Throwable) { if (s.isClosed) break }
                }
            }
            NovaLog.info("WIFI", "Listening for a Wi-Fi path on port $port")
        } catch (e: Throwable) { NovaLog.warn("WIFI", "Could not listen: ${e.message}") }
    }

    fun stop() {
        try { server?.close() } catch (_: Throwable) {}
        server = null; port = 0
    }

    /** The line sent over Bluetooth: where this phone can be reached on the local network. */
    fun advert(): JSONObject {
        start()
        return JSONObject().put("wf", 1).put("ips", JSONArray(addresses())).put("port", port)
    }
}
