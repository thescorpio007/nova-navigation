package com.nova.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.mapbox.geojson.Point
import org.json.JSONObject

/**
 * Keeps one offline map area ("Around me (auto)", 25 km each side) around the phone, downloaded and refreshed by itself
 * while Nova is open: on the first start, when the phone is more than 5 km from the area's centre, and when the area is older than 7 days.
 */
object AutoMap {
    private const val LABEL = "Around me (auto)"
    private const val KM = 25.0
    private const val MOVE_KM = 5.0
    private const val MAX_AGE = 7L * 24 * 3600 * 1000
    private const val NID = 79
    @Volatile private var running = false

    class State(val lat: Double, val lon: Double, val at: Long, val id: String)

    fun state(c: Context): State? = try {
        val o = JSONObject(Prefs.autoMapState(c)); State(o.getDouble("lat"), o.getDouble("lon"), o.getLong("at"), o.getString("id"))
    } catch (_: Throwable) { null }

    private fun km(a: Point, lat: Double, lon: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat - a.latitude()); val dLon = Math.toRadians(lon - a.longitude())
        val h = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(a.latitude())) * Math.cos(Math.toRadians(lat)) * Math.sin(dLon / 2).let { it * it }
        return 2 * r * Math.asin(Math.sqrt(h))
    }

    private fun onWifi(c: Context): Boolean = try {
        if (SimNet.noInternet || SimNet.noWifi) false else run {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.getNetworkCapabilities(Compat.activeNet(cm))?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    } catch (_: Throwable) { false }

    private fun hasNet(c: Context): Boolean = try {
        if (SimNet.noInternet) false else run {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.getNetworkCapabilities(Compat.activeNet(cm))?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
    } catch (_: Throwable) { false }

    private fun notify(c: Context, text: String) {
        try {
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("automap", "Automatic map", NotificationManager.IMPORTANCE_LOW))
            val n = Compat.nb(c, "automap").setSmallIcon(c.applicationInfo.icon)
                .setContentTitle(T.t("Map around you")).setContentText(text)
                .setOnlyAlertOnce(true).also { if (android.os.Build.VERSION.SDK_INT >= 26) it.setTimeoutAfter(3000) }.build()
            nm.notify(NID, n)
        } catch (_: Throwable) {}
    }

    /** Called every few minutes while Nova is open. pos is the latest known position, busy tells that a trip or simulation runs. */
    @Volatile private var lastFailAt = 0L

    fun check(c: Context, pos: Point?, busy: Boolean) {
        try {
            if (true) return   // build 187: the automatic map around me was removed; the full country map is kept instead
            if (!Prefs.autoMapOn(c) || running || busy || pos == null) return
            if (FileTransfer.busy.isNotEmpty() || System.currentTimeMillis() - lastFailAt < 20L * 60_000L) return   // build 162: not while a file moves; 20 min rest after a failure
            if (Prefs.mapboxToken(c).isBlank()) return
            val st = state(c)
            val why = when {
                st == null -> "first start"
                km(pos, st.lat, st.lon) > MOVE_KM -> "moved ${km(pos, st.lat, st.lon).toInt()} km from the area centre"
                System.currentTimeMillis() - st.at > MAX_AGE -> "area older than 7 days"
                else -> return
            }
            if (!hasNet(c)) { NovaLog.info("AUTOMAP", "Due ($why) but no internet; will retry"); return }
            if (Prefs.autoMapNet(c) == "wifi" && !onWifi(c)) { NovaLog.info("AUTOMAP", "Due ($why) but not on Wi-Fi (Settings 10.27); will retry"); return }
            running = true
            NovaLog.info("AUTOMAP", "Start: $why")
            notify(c, T.t("Updating the map") + " 0 %")
            var last = 0
            OfflineMaps.download(c, LABEL, pos, KM, { pc ->
                if (pc >= last + 10) { last = pc; notify(c, T.t("Updating the map") + " $pc %") }
            }, Prefs.autoMapNet(c)) { err ->
                running = false
                if (err == null) {
                    val old = st?.id
                    val id = OfflineMaps.lastId
                    Prefs.setAutoMapState(c, JSONObject().put("lat", pos.latitude()).put("lon", pos.longitude()).put("at", System.currentTimeMillis()).put("id", id).toString())
                    if (!old.isNullOrBlank() && old != id) OfflineMaps.remove(c, old)
                    NovaLog.info("AUTOMAP", "Area saved")
                    notify(c, T.t("Map updated"))
                } else {
                    lastFailAt = System.currentTimeMillis()
                    NovaLog.warn("AUTOMAP", "Failed: $err (next try in 20 minutes)")
                    try { (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NID) } catch (_: Throwable) {}
                }
            }
        } catch (e: Throwable) {
            running = false
            NovaLog.error("AUTOMAP", "Check failed", e)
        }
    }
}
