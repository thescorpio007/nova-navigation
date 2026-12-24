package com.nova.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Build 110: internet sharing through Nova, per linked phone and in both ways. A phone without internet sends Nova's own web requests
 * (search, routes, traffic, AI, updates) over the encrypted Car link (Wi-Fi path when open, else Bluetooth) to a trusted phone that
 * has internet and has switched "Share my internet with this phone" on; that phone makes the request and sends the answer back.
 * Only Nova's own requests; nothing else on the phone gets internet. Map pictures drawn by the Mapbox engine use their own network
 * stack and are not carried.
 */
object NetShare {
    private const val MAX_BODY = 3 * 1024 * 1024
    private const val PART = 24 * 1024

    private class Wait(val latch: CountDownLatch = CountDownLatch(1)) {
        @Volatile var code = -1; @Volatile var err: String? = null; @Volatile var retry = 0L
        val parts = java.util.TreeMap<Int, ByteArray>(); @Volatile var total = -1
        fun body(): String = String(parts.values.fold(java.io.ByteArrayOutputStream()) { o, b -> o.write(b); o }.toByteArray(), Charsets.UTF_8)
    }
    private val waits = ConcurrentHashMap<String, Wait>()
    private val pool = Executors.newFixedThreadPool(3)
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    @Volatile var lastNote = ""
    @Volatile var servedCount = 0
    @Volatile var usedCount = 0

    fun hasInternet(c: Context): Boolean = try {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork
        val nc = if (n == null) null else cm.getNetworkCapabilities(n)
        nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (_: Throwable) { true }

    /** The linked phone to borrow internet from: connected, encrypted, Trusted and set "Use this phone's internet". */
    private fun provider(c: Context): CarLink.Peer? = CarLink.transferPeers().firstOrNull { p ->
        p.key != null && CarLink.isConnected(p) && LinkedPhones.get(c, p.addr)?.let { it.trusted && it.netIn } == true
    }

    /** Called by Net before and after its own try. Returns null when sharing cannot be used (the caller goes on alone). */
    fun fetch(method: String, url: String, headers: Map<String, String>, body: String?): Net.Result? {
        val c = CarLink.ctx ?: return null
        if (!Prefs.netShareOn(c)) return null
        val p = provider(c) ?: return null
        val id = java.util.UUID.randomUUID().toString().take(8)
        val w = Wait(); waits[id] = w
        try {
            val j = JSONObject().put("ish", "req").put("id", id).put("m", method).put("u", url)
                .put("h", JSONObject(headers)).put("b", body ?: "")
            if (!CarLink.sendTo(p, j)) return null
            if (!w.latch.await(45, TimeUnit.SECONDS)) { NovaLog.warn("NETSHARE", "No answer from ${p.name} for $method ${hostOf(url)}"); return null }
            if (w.err != null) { NovaLog.warn("NETSHARE", "${p.name}: ${w.err}"); lastNote = w.err ?: ""; return null }
            usedCount++
            lastNote = "Used the internet of ${p.name} (${hostOf(url)})"
            NovaLog.info("NETSHARE", "$method ${hostOf(url)} via ${p.name} (${CarLink.pathOf(p)}): HTTP ${w.code}")
            val txt = w.body()
            return Net.Result(w.code, try { JSONObject(txt) } catch (_: Exception) { null }, null, w.retry, txt.take(2000))
        } finally { waits.remove(id) }
    }

    fun shouldPrefer(c: Context): Boolean = Prefs.netShareOn(c) && !hasInternet(c) && provider(c) != null

    private fun hostOf(u: String) = try { java.net.URI(u).host ?: u } catch (_: Throwable) { u }

    private fun privateHost(h: String?): Boolean {
        if (h == null) return true
        val x = h.lowercase()
        if (x == "localhost" || x.endsWith(".local") || x.endsWith(".internal")) return true
        return try {
            java.net.InetAddress.getAllByName(x).any { it.isAnyLocalAddress || it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress }
        } catch (_: Throwable) { true }
    }

    /** Lines "ish" from the other phone (called on the Car link reader thread: real work goes to the pool). */
    fun onLine(c: Context, j: JSONObject, p: CarLink.Peer) {
        val id = j.optString("id")
        when (j.optString("ish")) {
            "req" -> pool.execute { serve(c, j, p, id) }
            "head" -> waits[id]?.let { it.code = j.optInt("c", -1); it.retry = j.optLong("ra", 0); it.total = j.optInt("n", 0); if (it.total == 0) it.latch.countDown() }
            "part" -> waits[id]?.let {
                it.parts[j.optInt("i")] = Base64.decode(j.optString("b"), Base64.NO_WRAP)
                if (it.total >= 0 && it.parts.size >= it.total) it.latch.countDown()
            }
            "no" -> waits[id]?.let { it.err = j.optString("why", "refused"); it.latch.countDown() }
        }
    }

    private fun serve(c: Context, j: JSONObject, p: CarLink.Peer, id: String) {
        fun no(why: String) { CarLink.sendTo(p, JSONObject().put("ish", "no").put("id", id).put("why", why)) }
        try {
            val ph = LinkedPhones.get(c, p.addr)
            if (!Prefs.netShareOn(c) || ph == null || !ph.trusted || !ph.netOut || p.key == null) { no("${CarLink.myDeviceName()} does not share its internet with this phone"); return }
            if (!hasInternet(c)) { no("${CarLink.myDeviceName()} has no internet either"); return }
            val url = j.optString("u")
            val uri = try { java.net.URI(url) } catch (_: Throwable) { null }
            if (uri == null || uri.scheme != "https") { no("Only https requests are shared"); return }
            if (privateHost(uri.host)) { no("Addresses on a local network are not shared"); return }
            val m = j.optString("m", "GET")
            val b = Request.Builder().url(url).header("User-Agent", "NovaNavigation")
            val hs = j.optJSONObject("h")
            hs?.keys()?.forEach { k -> b.header(k, hs.getString(k)) }
            if (m == "POST") b.post(j.optString("b").toRequestBody((hs?.optString("Content-Type")?.takeIf { it.contains("/") } ?: "application/json").toMediaType()))
            else b.get()
            http.newCall(b.build()).execute().use { r ->
                val bytes = r.body?.bytes() ?: ByteArray(0)
                if (bytes.size > MAX_BODY) { no("The answer is too big to share"); return }
                val n = (bytes.size + PART - 1) / PART
                CarLink.sendTo(p, JSONObject().put("ish", "head").put("id", id).put("c", r.code).put("n", n).put("ra", r.header("retry-after")?.toDoubleOrNull()?.toLong() ?: 0L))
                for (i in 0 until n) {
                    val s = i * PART; val e = minOf(bytes.size, s + PART)
                    CarLink.sendTo(p, JSONObject().put("ish", "part").put("id", id).put("i", i).put("b", Base64.encodeToString(bytes, s, e - s, Base64.NO_WRAP)))
                }
            }
            servedCount++
            NovaLog.info("NETSHARE", "Served ${hostOf(j.optString("u"))} for ${p.name}")
        } catch (e: Throwable) {
            no("failed: " + e.javaClass.simpleName)
        }
    }
}
