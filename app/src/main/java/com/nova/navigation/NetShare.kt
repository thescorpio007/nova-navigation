package com.nova.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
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
        @Volatile var ct = ""; @Volatile var code = -1; @Volatile var err: String? = null; @Volatile var retry = 0L
        val parts = java.util.TreeMap<Int, ByteArray>(); @Volatile var total = -1
        fun body(): String = String(parts.values.fold(java.io.ByteArrayOutputStream()) { o, b -> o.write(b); o }.toByteArray(), Charsets.UTF_8)
    }
    private val waits = ConcurrentHashMap<String, Wait>()
    private val pool = Executors.newFixedThreadPool(3)
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    @Volatile var lastNote = ""
    @Volatile var servedCount = 0
    @Volatile var lastServed = ""
    @Volatile var usedCount = 0

    fun hasInternet(c: Context): Boolean = try {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork
        val nc = if (n == null) null else cm.getNetworkCapabilities(n)
        nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (_: Throwable) { true }

    /** Why a phone can or cannot be used: one line per condition, "✓" or "✗". */
    fun readiness(c: Context, p: CarLink.Peer?): List<Pair<Boolean, String>> {
        val l = ArrayList<Pair<Boolean, String>>()
        l.add(Prefs.netShareOn(c) to "Internet sharing switch (23.4) on this phone")
        if (p == null) { l.add(false to "A linked phone is connected now (open Nova on both phones, Car link on)"); return l }
        l.add(true to "Connected: ${p.name} (${CarLink.pathOf(p)})")
        l.add((p.key != null) to "Encrypted code link (a plain paired link is refused)")
        val ph = LinkedPhones.get(c, p.addr)
        l.add((ph?.trusted == true) to "Trusted here (Linked phones)")
        l.add((ph?.netIn == true) to "\"Use this phone's internet\" is on here (Linked phones)")
        return l
    }

    /** The linked phone to borrow internet from: connected, encrypted, Trusted and set "Use this phone's internet". */
    fun provider(c: Context): CarLink.Peer? = CarLink.transferPeers().firstOrNull { p ->
        p.key != null && CarLink.isConnected(p) && LinkedPhones.get(c, p.addr)?.let { it.trusted && it.netIn } == true
    }

    class Raw(val code: Int, val bytes: ByteArray, val ct: String, val retry: Long, val err: String?, val via: String = "")

    /** One request through a chosen phone. Never throws; err says why not. */
    fun fetchVia(p: CarLink.Peer, method: String, url: String, headers: Map<String, String>, body: ByteArray?, ct: String?): Raw {
        val id = java.util.UUID.randomUUID().toString().take(8)
        val w = Wait(); waits[id] = w
        try {
            val j = JSONObject().put("ish", "req").put("id", id).put("m", method).put("u", url)
                .put("h", JSONObject(headers))
                .put("bb", if (body == null) "" else Base64.encodeToString(body, Base64.NO_WRAP)).put("ct", ct ?: "")
            if (!CarLink.sendTo(p, j)) return Raw(-1, ByteArray(0), "", 0, "The link to ${p.name} could not send the request")
            if (!w.latch.await(45, TimeUnit.SECONDS)) return Raw(-1, ByteArray(0), "", 0, "No answer from ${p.name} within 45 s (is Nova open on it, with Internet sharing 23.4 on?)")
            if (w.err != null) return Raw(-1, ByteArray(0), "", 0, w.err)
            val bytes = w.parts.values.fold(java.io.ByteArrayOutputStream()) { o, b -> o.write(b); o }.toByteArray()
            return Raw(w.code, bytes, w.ct, w.retry, null, p.name + " (" + CarLink.pathOf(p) + ")")
        } finally { waits.remove(id) }
    }

    /** Called by Net and by the OkHttp interceptor. Returns null when sharing cannot be used (the caller goes on alone). */
    fun fetchRaw(method: String, url: String, headers: Map<String, String>, body: ByteArray?, ct: String?): Raw? {
        val c = CarLink.ctx ?: return null
        if (!Prefs.netShareOn(c)) return null
        val p = provider(c) ?: return null
        val r = fetchVia(p, method, url, headers, body, ct)
        if (r.err != null) { NovaLog.warn("NETSHARE", "${p.name}: ${r.err}"); lastNote = r.err; return null }
        usedCount++
        lastNote = "Used the internet of ${r.via}: ${hostOf(url)}"
        NovaLog.info("NETSHARE", "$method ${hostOf(url)} via ${r.via}: HTTP ${r.code}, ${r.bytes.size} bytes")
        return r
    }

    fun fetch(method: String, url: String, headers: Map<String, String>, body: String?): Net.Result? {
        val r = fetchRaw(method, url, headers, body?.toByteArray(), headers["Content-Type"]) ?: return null
        val txt = String(r.bytes, Charsets.UTF_8)
        return Net.Result(r.code, try { JSONObject(txt) } catch (_: Exception) { null }, null, r.retry, txt.take(2000))
    }

    fun shouldPrefer(c: Context): Boolean = Prefs.netShareOn(c) && (Prefs.netShareForce(c) || !hasInternet(c)) && provider(c) != null

    /** For every OkHttp client of Nova (search, routes, updates check, key tests, links, voice). Falls back to the direct call. */
    val interceptor = Interceptor { chain ->
        val req = chain.request()
        val c = CarLink.ctx
        val sz = req.body?.contentLength() ?: 0L
        if (c != null && req.url.scheme == "https" && (req.method == "GET" || req.method == "POST") && sz <= 150_000 && shouldPrefer(c)) {
            val bytes = req.body?.let { b -> val buf = okio.Buffer(); b.writeTo(buf); buf.readByteArray() }
            val hs = req.headers.names().associateWith { req.header(it) ?: "" }
            val r = fetchRaw(req.method, req.url.toString(), hs, bytes, req.body?.contentType()?.toString())
            if (r != null) {
                return@Interceptor okhttp3.Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(r.code).message("via phone")
                    .body(r.bytes.toResponseBody(r.ct.toMediaTypeOrNull())).build()
            }
        }
        chain.proceed(req)
    }

    /** Settings 23.5: a real test request through the phone, with the exact reason when it fails. */
    fun test(c: Context, p: CarLink.Peer?, out: (String) -> Unit) {
        Thread {
            val sb = StringBuilder()
            for ((ok, t) in readiness(c, p)) sb.append(if (ok) "✓ " else "✗ ").append(t).append('\n')
            if (p == null || p.key == null) { out(sb.append("\nNot tested: fix the lines marked ✗ first.").toString()); return@Thread }
            val t0 = System.currentTimeMillis()
            val r = fetchVia(p, "GET", "https://www.gstatic.com/generate_204", emptyMap(), null, null)
            val ms = System.currentTimeMillis() - t0
            if (r.err != null) sb.append("\n✗ Test request failed: ").append(r.err).append("\n\nOn ${p.name}: Nova open, Internet sharing 23.4 on, its Linked phones entry for this phone Trusted and \"Share my internet with this phone\" on, and the phone itself has internet.")
            else sb.append("\n✓ Test request worked through ${r.via}: HTTP ${r.code} in $ms ms")
            NovaLog.info("NETSHARE", "Test via ${p.name}: " + (r.err ?: "HTTP ${r.code} in $ms ms"))
            out(sb.toString())
        }.start()
    }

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
            "head" -> waits[id]?.let { it.code = j.optInt("c", -1); it.ct = j.optString("ct"); it.retry = j.optLong("ra", 0); it.total = j.optInt("n", 0); if (it.total == 0) it.latch.countDown() }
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
            hs?.keys()?.forEach { k -> if (!k.equals("Host", true) && !k.equals("Content-Length", true) && !k.equals("Accept-Encoding", true)) b.header(k, hs.getString(k)) }
            if (m == "POST") {
                val ctx0 = j.optString("ct").ifEmpty { hs?.optString("Content-Type") ?: "" }.ifEmpty { "application/json" }
                b.post(Base64.decode(j.optString("bb"), Base64.NO_WRAP).toRequestBody(ctx0.toMediaTypeOrNull()))
            } else b.get()
            http.newCall(b.build()).execute().use { r ->
                if ((r.body?.contentLength() ?: 0L) > MAX_BODY) { no("The answer is too big to share"); return }
                val bytes = r.body?.bytes() ?: ByteArray(0)
                if (bytes.size > MAX_BODY) { no("The answer is too big to share"); return }
                val n = (bytes.size + PART - 1) / PART
                CarLink.sendTo(p, JSONObject().put("ish", "head").put("id", id).put("c", r.code).put("n", n).put("ct", r.header("content-type") ?: "").put("ra", r.header("retry-after")?.toDoubleOrNull()?.toLong() ?: 0L))
                for (i in 0 until n) {
                    val s = i * PART; val e = minOf(bytes.size, s + PART)
                    CarLink.sendTo(p, JSONObject().put("ish", "part").put("id", id).put("i", i).put("b", Base64.encodeToString(bytes, s, e - s, Base64.NO_WRAP)))
                }
            }
            servedCount++; lastServed = "Served ${hostOf(j.optString("u"))} for ${p.name}"
            NovaLog.info("NETSHARE", "Served ${hostOf(j.optString("u"))} for ${p.name}")
        } catch (e: Throwable) {
            no("failed: " + e.javaClass.simpleName)
        }
    }
}
