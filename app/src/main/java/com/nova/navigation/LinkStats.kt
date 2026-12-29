package com.nova.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/**
 * Build 189: the link and speed record. One CSV line every 30 s while Nova runs (Wi-Fi, mobile data, Bluetooth, internet sharing, speed),
 * one file per day, exactly the last 7 days kept. It never holds the Wi-Fi name, MAC address, IP address, positions or places.
 * The live speed (what the navigation screen shows) and the speed test (Settings 16.12) also live here.
 */
object LinkStats {
    private const val DAYS = 7
    private const val HEADER = "time,wifi,band,mhz,rssi_dbm,link_mbps,transport,validated,down_kbps_est,bt_on,bt_ok,bt_fail,share_on,via_on,share_req,share_bytes,share_avg_ms,live_kbs,live_path,hotspot\n"
    private const val COLS = 20

    @Volatile private var app: Context? = null
    @Volatile private var started = false
    private var btOk = 0
    private var btFail = 0
    private var reqN = 0
    private var reqBytes = 0L
    private var reqMs = 0L
    private var lastRelay = 0L
    private var lastCopy = 0L
    private val lock = Any()

    private class Rec(val at: Long, val bytes: Int, val ms: Long, val via: String)
    private val recent = ConcurrentLinkedQueue<Rec>()
    private val bt5 = ConcurrentLinkedQueue<Long>()

    private val http: OkHttpClient by lazy { OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build() }

    private fun dir(c: Context) = File(c.filesDir, "linkstat").apply { mkdirs() }
    private fun day(t: Long = System.currentTimeMillis()) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(t))
    private fun nameOf(d: String) = "NovaLink-$d.csv"

    fun start(c: Context) {
        if (started) return
        started = true
        app = c.applicationContext
        val t = Thread {
            try { Thread.sleep(20_000) } catch (_: Throwable) {}
            while (true) {
                try { sample() } catch (_: Throwable) {}
                try { Thread.sleep(30_000) } catch (_: Throwable) {}
            }
        }
        t.name = "LinkStats"; t.isDaemon = true; t.start()
    }

    // ------------------------------------------------------------ notes from the link code

    fun noteBt(ok: Boolean) {
        synchronized(lock) { if (ok) btOk++ else btFail++ }
        val now = System.currentTimeMillis()
        if (!ok) bt5.add(now)
        while (true) { val h = bt5.peek() ?: break; if (now - h > 300_000L) bt5.poll() else break }
    }

    fun btFailLast5min(): Int { val now = System.currentTimeMillis(); return bt5.count { now - it <= 300_000L } }

    fun noteShare(bytes: Int, ms: Long, via: String) {
        val now = System.currentTimeMillis()
        synchronized(lock) { reqN++; reqBytes += bytes; reqMs += ms }
        recent.add(Rec(now, bytes, ms, via))
        while (true) { val h = recent.peek() ?: break; if (now - h.at > 60_000L) recent.poll() else break }
    }

    /** KB/s of Nova's own requests through the link in the last 20 s (null when nothing went through the link). */
    fun liveKBs(): Double? {
        val now = System.currentTimeMillis()
        val l = recent.filter { now - it.at <= 20_000L }
        if (l.isEmpty()) return null
        val ms = l.sumOf { it.ms.coerceAtLeast(1L) }
        return l.sumOf { it.bytes.toLong() } / 1024.0 / (ms / 1000.0)
    }

    fun livePath(): String {
        val l = recent.lastOrNull() ?: return ""
        return if (l.via.contains("Bluetooth", true)) "Bluetooth" else if (l.via.contains("Wi-Fi", true)) "Wi-Fi" else ""
    }

    /** The text of the small speed line on the navigation screen ("" = nothing to show). */
    fun liveText(): String {
        val k = liveKBs() ?: return ""
        val s = if (k >= 1000) String.format(Locale.US, "%.1f MB/s", k / 1024.0) else String.format(Locale.US, "%.0f KB/s", k)
        val p = livePath()
        return "▼ $s" + (if (p.isNotEmpty()) "  $p" else "")
    }

    fun liveColor(): Int {
        val k = liveKBs() ?: return 0xFF5E5E5E.toInt()
        return if (k >= 150) 0xFF2E9E4F.toInt() else if (k >= 40) 0xFFBA7517.toInt() else 0xFFC62828.toInt()
    }

    // ------------------------------------------------------------ the 30 s sample

    private fun sample() {
        val c = app ?: return
        val now = System.currentTimeMillis()
        var wifi = 0; var band = ""; var mhz = 0; var rssi = 0; var link = 0
        try {
            val wm = c.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val info = wm.connectionInfo
            if (wm.isWifiEnabled && info != null && info.networkId != -1) {
                wifi = 1; mhz = info.frequency; rssi = info.rssi; link = info.linkSpeed
                band = if (mhz >= 5925) "6GHz" else if (mhz >= 4900) "5GHz" else if (mhz > 0) "2.4GHz" else ""
            }
        } catch (_: Throwable) {}
        var tr = "none"; var valid = 0; var down = 0
        try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null) {
                tr = if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) "wifi" else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) "mobile"
                else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) "ethernet" else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) "bluetooth" else "other"
                valid = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 1 else 0
                down = caps.linkDownstreamBandwidthKbps
            }
        } catch (_: Throwable) {}
        var bt = 0
        try { bt = if (android.bluetooth.BluetoothAdapter.getDefaultAdapter()?.isEnabled == true) 1 else 0 } catch (_: Throwable) {}
        var ap = 0
        try {
            val wm = c.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val m = wm.javaClass.getDeclaredMethod("isWifiApEnabled"); m.isAccessible = true
            ap = if (m.invoke(wm) as Boolean) 1 else 0
        } catch (_: Throwable) {}
        val ok: Int; val fail: Int; val n: Int; val by: Long; val ms: Long
        synchronized(lock) { ok = btOk; fail = btFail; n = reqN; by = reqBytes; ms = reqMs; btOk = 0; btFail = 0; reqN = 0; reqBytes = 0L; reqMs = 0L }
        val kbs = liveKBs()
        val line = listOf(
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(now)), wifi, band, mhz, rssi, link, tr, valid, down, bt, ok, fail,
            if (Prefs.netShareOn(c)) 1 else 0, if (Prefs.useNova(c)) 1 else 0, n, by, if (n > 0) ms / n else 0,
            if (kbs != null) String.format(Locale.US, "%.1f", kbs) else "", livePath(), ap
        ).joinToString(",")
        val f = File(dir(c), nameOf(day(now)))
        val fresh = !f.exists()
        try { f.appendText((if (fresh) HEADER else "") + line + "\n") } catch (_: Throwable) {}
        if (fresh) cleanOld(c)
        if (now - lastCopy > 3_600_000L) { lastCopy = now; copyOut(c) }
    }

    /** Exactly the last 7 days (today and the six before) stay. */
    private fun cleanOld(c: Context) {
        val cutoff = day(System.currentTimeMillis() - (DAYS - 1) * 86_400_000L)
        for (f in dir(c).listFiles() ?: emptyArray()) {
            val d = f.name.removePrefix("NovaLink-").removeSuffix(".csv")
            if (f.name.startsWith("NovaLink-") && d < cutoff) f.delete()
        }
        try {
            for (f in DownloadStore.folder("Logs").listFiles() ?: emptyArray()) {
                val d = f.name.removePrefix("NovaLink-").removeSuffix(".csv")
                if (f.name.startsWith("NovaLink-") && d < cutoff) DownloadStore.delete(c, "Logs", f.name)
            }
        } catch (_: Throwable) {}
    }

    /** A copy of each day in Download/NovaNavigation/Logs (the 7 days). */
    fun copyOut(c: Context) {
        try {
            for (f in dir(c).listFiles() ?: emptyArray()) {
                if (!f.name.startsWith("NovaLink-") || f.length() == 0L) continue
                if (DownloadStore.sizeOf(c, "Logs", f.name) == f.length()) continue
                DownloadStore.delete(c, "Logs", f.name)
                DownloadStore.copyFile(c, "Logs", f.name, f, "text/csv")
            }
        } catch (_: Throwable) {}
    }

    fun sizeText(c: Context): String {
        val fs = (dir(c).listFiles() ?: emptyArray()).filter { it.name.startsWith("NovaLink-") }
        val kb = fs.sumOf { it.length() } / 1024
        return "${fs.size} " + T.t("days") + " · " + (if (kb > 1024) "${kb / 1024} MB" else "$kb KB")
    }

    // ------------------------------------------------------------ for the relay (no Wi-Fi name, no MAC, no IP, no positions)

    fun relayDue(): Boolean { val now = System.currentTimeMillis(); if (now - lastRelay < 600_000L) return false; lastRelay = now; return true }

    /** Averages per 5 minutes (last `days` days). */
    fun relayCsv(c: Context, days: Int): String {
        val out = StringBuilder("time,wifi,band,rssi_avg,link_mbps_avg,transport,validated,bt_ok,bt_fail,share_req,share_kb,share_ms_avg,live_kbs_avg,live_kbs_min,path,hotspot\n")
        val cutoff = day(System.currentTimeMillis() - (days - 1) * 86_400_000L)
        val files = (dir(c).listFiles() ?: emptyArray()).filter { it.name.startsWith("NovaLink-") && it.name.removePrefix("NovaLink-").removeSuffix(".csv") >= cutoff }.sortedBy { it.name }
        for (f in files) {
            val rows = try { f.readLines().drop(1).map { it.split(",") }.filter { it.size >= COLS } } catch (_: Throwable) { emptyList() }
            val groups = LinkedHashMap<String, ArrayList<List<String>>>()
            for (r in rows) {
                val t = r[0]; val key = t.substring(0, 15) + (if (t[15] >= '5') "5" else "0")
                groups.getOrPut(key) { ArrayList() }.add(r)
            }
            for ((k, g) in groups) {
                fun avg(i: Int): String { val v = g.mapNotNull { it[i].toDoubleOrNull() }.filter { it != 0.0 }; return if (v.isEmpty()) "" else String.format(Locale.US, "%.0f", v.average()) }
                val live = g.mapNotNull { it[17].toDoubleOrNull() }
                val reqs = g.sumOf { it[14].toIntOrNull() ?: 0 }
                val msAvg = g.mapNotNull { it[16].toLongOrNull() }.filter { it > 0 }.let { if (it.isEmpty()) "" else (it.sum() / it.size).toString() }
                out.append(listOf(
                    k, g.last()[1], g.last()[2], avg(4), avg(5), g.last()[6], g.last()[7], g.sumOf { it[10].toIntOrNull() ?: 0 }, g.sumOf { it[11].toIntOrNull() ?: 0 },
                    reqs, g.sumOf { it[15].toLongOrNull() ?: 0L } / 1024, msAvg,
                    if (live.isEmpty()) "" else String.format(Locale.US, "%.0f", live.average()), if (live.isEmpty()) "" else String.format(Locale.US, "%.0f", live.min()),
                    g.lastOrNull { it[18].isNotEmpty() }?.get(18) ?: "", g.last()[19]
                ).joinToString(",")).append('\n')
            }
        }
        return out.toString()
    }

    // ------------------------------------------------------------ the speed test (Settings 16.12)

    class Result(val text: String, val csv: String)

    private fun timedGet(url: String, big: Boolean): Pair<Double?, Long> {
        val t0 = System.currentTimeMillis()
        return try {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val n = r.body?.bytes()?.size ?: 0
                val ms = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                if (!r.isSuccessful && r.code != 204) Pair(null, ms) else Pair(if (big) n / 1024.0 / (ms / 1000.0) else null, ms)
            }
        } catch (_: Throwable) { Pair(null, -1L) }
    }

    /** Runs in its own thread, calls `out` with the text for the person. About 256 KB in all. */
    fun speedTest(c: Context, out: (String) -> Unit) {
        Thread {
            val sb = StringBuilder()
            val (_, delay) = timedGet("https://www.gstatic.com/generate_204", false)
            val (kbs, _) = timedGet("https://speed.cloudflare.com/__down?bytes=131072", true)
            var info = ""
            try {
                val wm = c.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val i = wm.connectionInfo
                if (wm.isWifiEnabled && i != null && i.networkId != -1) {
                    val b = if (i.frequency >= 5925) "6 GHz" else if (i.frequency >= 4900) "5 GHz" else "2.4 GHz"
                    info = "$b · ${i.rssi} dBm · link ${i.linkSpeed} Mbps"
                }
            } catch (_: Throwable) {}
            sb.append("This phone's network\n")
            if (kbs == null) sb.append("Download test failed" + (if (delay > 0) " · delay $delay ms" else "") + "\n")
            else sb.append(String.format(Locale.US, "%.0f KB/s", kbs) + " · delay $delay ms\n")
            if (info.isNotEmpty()) sb.append(info).append('\n')
            // over the Nova link (only when this phone really uses another phone's internet now)
            var linkKbs: Double? = null
            var linkLine: String
            try {
                val t0 = System.currentTimeMillis()
                val g = NetShare.fetchRaw("GET", "https://www.gstatic.com/generate_204", emptyMap(), null, null)
                val d = System.currentTimeMillis() - t0
                if (g == null) linkLine = "Not used now: this phone has its own internet, or no link to a sharing phone is open."
                else {
                    val t1 = System.currentTimeMillis()
                    val r = NetShare.fetchRaw("GET", "https://speed.cloudflare.com/__down?bytes=131072", emptyMap(), null, null)
                    val ms = (System.currentTimeMillis() - t1).coerceAtLeast(1L)
                    if (r != null && r.bytes.isNotEmpty()) { linkKbs = r.bytes.size / 1024.0 / (ms / 1000.0); linkLine = String.format(Locale.US, "%.0f KB/s", linkKbs) + " · delay $d ms · via ${g.via}" }
                    else linkLine = "Delay $d ms · via ${g.via} · the download part was refused or failed"
                }
            } catch (e: Throwable) { linkLine = "Not measured: ${e.javaClass.simpleName}" }
            sb.append("\nOver the Nova link\n").append(linkLine).append('\n')
            val f = btFailLast5min()
            if (f > 0) sb.append("Bluetooth tries failed in the last 5 minutes: $f\n")
            if (kbs != null && linkKbs != null && linkKbs < kbs / 3) {
                sb.append(String.format(Locale.US, "\nThe Nova link is %.0f times slower than the network itself", kbs / linkKbs)).append(if (f > 3) ": Bluetooth tries may be the cause." else ".").append('\n')
            } else if (kbs != null && kbs < 100) sb.append("\nThe network itself is slow: check the signal and the hotspot.\n")
            NovaLog.info("SPEEDTEST", sb.toString().replace('\n', ' ').trim())
            out(sb.toString())
        }.start()
    }
}
