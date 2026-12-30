package com.nova.navigation

import android.content.Context
import android.os.SystemClock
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
        @Volatile var ct = ""; @Volatile var code = -1; @Volatile var err: String? = null; @Volatile var retry = 0L; @Volatile var z = false
        val parts = java.util.TreeMap<Int, ByteArray>(); @Volatile var total = -1
        fun body(): String = String(parts.values.fold(java.io.ByteArrayOutputStream()) { o, b -> o.write(b); o }.toByteArray(), Charsets.UTF_8)
    }
    private val waits = ConcurrentHashMap<String, Wait>()
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "nova-serve").also { it.priority = Thread.MIN_PRIORITY + 1 } }   // build 201: serving others never beats this device's own work
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    /** Per phone traffic through Nova's internet sharing (this phone's view: tx = sent to that phone, rx = received from it). */
    class Stat(val name: String) {
        @Volatile var tx = 0L; @Volatile var rx = 0L
        @Volatile var lastGive = 0L; @Volatile var lastGet = 0L
        @Volatile var pTx = 0L; @Volatile var pRx = 0L; @Volatile var pAt = 0L
        @Volatile var txRate = 0L; @Volatile var rxRate = 0L
    }
    val stats = ConcurrentHashMap<String, Stat>()
    @Volatile private var todayKey = ""
    @Volatile var todayBytes = 0L
    private fun stat(p: CarLink.Peer) = stats.getOrPut(p.addr.ifEmpty { p.name }) { Stat(p.name) }
    fun account(p: CarLink.Peer, tx: Long, rx: Long, giving: Boolean) {
        val st = stat(p); st.tx += tx; st.rx += rx
        if (giving) st.lastGive = System.currentTimeMillis() else st.lastGet = System.currentTimeMillis()
        val k = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
        if (k != todayKey) { todayKey = k; todayBytes = 0 }
        todayBytes += tx + rx
    }
    /** Called about every 2 s by the notification: turns the counters into KB/s. */
    fun sampleRates() {
        val now = System.currentTimeMillis()
        for (st in stats.values) {
            if (st.pAt != 0L && now > st.pAt) { st.txRate = (st.tx - st.pTx) * 1000 / (now - st.pAt); st.rxRate = (st.rx - st.pRx) * 1000 / (now - st.pAt) }
            st.pTx = st.tx; st.pRx = st.rx; st.pAt = now
        }
    }
    fun rate(b: Long): String = if (b >= 1_000_000) String.format(java.util.Locale.US, "%.1f MB/s", b / 1_000_000.0) else if (b >= 1000) "${b / 1000} KB/s" else "$b B/s"
    private fun mb(b: Long) = String.format(java.util.Locale.US, "%.1f MB", b / 1_000_000.0)

    class Banner(val title: String, val collapsed: String, val lines: List<String>)

    /** The text of the Car link notification: who gets my internet, or where my internet comes from, with speeds. */
    fun banner(c: Context): Banner? {
        if (!Prefs.netShareOn(c)) return null
        sampleRates()
        val peers = CarLink.transferPeers()
        val all = LinkedPhones.all(c)
        val giveList = all.filter { it.trusted && it.netOut }
        val getList = all.filter { it.trusted && it.netIn }
        val now = System.currentTimeMillis()
        val lines = ArrayList<String>()
        var totTx = 0L; var totRx = 0L
        var title = ""; var coll = ""
        val connectedGive = giveList.filter { ph -> peers.any { it.addr == ph.addr && it.key != null } }
        if (giveList.isNotEmpty()) {
            if (connectedGive.isNotEmpty()) title = "Nova Car link · sharing internet with ${connectedGive.size} phone" + (if (connectedGive.size > 1) "s" else "")
            giveList.forEachIndexed { i, ph ->
                val pr = peers.firstOrNull { it.addr == ph.addr && it.key != null }
                if (pr == null) lines.add("${i + 1}  ${ph.name} · not connected now")
                else { val st = stat(pr); totTx += st.txRate; totRx += st.rxRate
                    lines.add("${i + 1}  ${ph.name} · ${CarLink.pathOf(pr)} · ↓ ${rate(st.rxRate)}  ↑ ${rate(st.txRate)}") }
            }
        }
        val usingNow = getList.any { ph -> stats.values.any { it.name == ph.name && now - it.lastGet < 60_000 } }
        if (getList.isNotEmpty() && (usingNow || !hasInternet(c) || Prefs.netShareForce(c))) {
            val active = provider(c)
            if (title.isEmpty()) {
                if (active != null) { title = "Nova Car link · internet from ${active.name}"; val st = stat(active); coll = "↓ ${rate(st.rxRate)}   ↑ ${rate(st.txRate)} · ${CarLink.pathOf(active)}" }
                else { title = "Nova Car link · no internet source"; coll = getList.first().name + " is not connected. Searching…" }
            }
            if (lines.isNotEmpty()) lines.add("Internet taken from:")
            getList.forEachIndexed { i, ph ->
                val pr = peers.firstOrNull { it.addr == ph.addr && it.key != null }
                if (pr == null) lines.add("${i + 1}  ${ph.name} · not connected now")
                else if (pr === active) { val st = stat(pr); totTx += st.txRate; totRx += st.rxRate
                    lines.add("${i + 1}  ${ph.name} · source of internet · ${CarLink.pathOf(pr)} · ↓ ${rate(st.rxRate)}  ↑ ${rate(st.txRate)}") }
                else lines.add("${i + 1}  ${ph.name} · reserve, not used now")
            }
        }
        if (title.isEmpty()) return null
        if (coll.isEmpty()) coll = "↓ ${rate(totRx)}   ↑ ${rate(totTx)}"
        lines.add("Total ↓ ${rate(totRx)} · ↑ ${rate(totTx)} · ${mb(todayBytes)} today")
        return Banner(title, coll, lines)
    }

    @Volatile var lastNote = ""
    @Volatile var servedCount = 0
    @Volatile var lastServed = ""
    @Volatile var usedCount = 0

    fun hasInternet(c: Context): Boolean = try {
        if (SimNet.noInternet) false else run {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork
        val nc = if (n == null) null else cm.getNetworkCapabilities(n)
        nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    } catch (_: Throwable) { true }

    /** Why a phone can or cannot be used: one line per condition, "✓" or "✗". */
    fun readiness(c: Context, p: CarLink.Peer?): List<Pair<Boolean, String>> {
        val l = ArrayList<Pair<Boolean, String>>()
        l.add(Prefs.netShareOn(c) to "Internet sharing switch (16.4) on this phone")
        if (p == null) { l.add(false to "A linked phone is connected now (open Nova on both phones, Car link on)"); return l }
        l.add(true to "Connected: ${p.name} (${CarLink.pathOf(p)})")
        l.add((p.key != null) to "Encrypted code link (a plain paired link is refused)")
        val ph = LinkedPhones.get(c, p.addr)
        l.add((ph?.trusted == true) to "Trusted here (Linked phones)")
        l.add((ph?.netIn == true) to "\"Use this phone's internet\" is on here (Linked phones)")
        return l
    }

    /** Same checks for a phone from the Linked phones list, connected or not. */
    fun readinessFor(c: Context, ph: LinkedPhones.Phone, p: CarLink.Peer?): List<Pair<Boolean, String>> {
        val l = ArrayList<Pair<Boolean, String>>()
        l.add(Prefs.netShareOn(c) to "Internet sharing switch (16.4) on this phone")
        l.add((p != null && p.wifi != null) to (if (p != null && p.wifi != null) "Connected: ${ph.name} (Wi-Fi)" else if (p != null) "Linked with ${ph.name} but no Wi-Fi path yet: join its hotspot (internet is shared over Wi-Fi only)" else "Not connected now: Nova open on ${ph.name}, Car link on, Bluetooth on to find it, and join its hotspot (tap Connect now)"))
        if (p != null) l.add((p.bld.isNotEmpty() && (p.bld.filter { it.isDigit() }.toIntOrNull() ?: 0) >= 113) to (if (p.bld.isEmpty()) "Nova on ${ph.name} is an old build: update it (it must be build 113 or newer)" else "Nova on ${ph.name}: build ${p.bld}" + (if ((p.bld.filter { it.isDigit() }.toIntOrNull() ?: 0) < 113) " (update to 113 or newer)" else "")))
        if (p != null) l.add((p.key != null) to "Encrypted code link (a plain paired link is refused)")
        l.add(ph.trusted to "Trusted here (Linked phones)")
        l.add(ph.netIn to "\"Use this phone's internet\" is on here (Linked phones)")
        return l
    }

    /** The linked phone to borrow internet from: connected, encrypted, Trusted and set "Use this phone's internet". */
    fun provider(c: Context): CarLink.Peer? = providerNow(c) ?: run { CarLink.shareWake(); null }
    private fun providerNow(c: Context): CarLink.Peer? = CarLink.transferPeers().firstOrNull { p ->
        p.key != null && Room.isMember(c, p.addr) && CarLink.isConnected(p) && LinkedPhones.get(c, p.addr)?.let { it.trusted && it.netIn } == true
    }

    class Raw(val code: Int, val bytes: ByteArray, val ct: String, val retry: Long, val err: String?, val via: String = "")

    /** One request through a chosen phone. Never throws; err says why not. */
    fun fetchVia(p: CarLink.Peer, method: String, url: String, headers: Map<String, String>, body: ByteArray?, ct: String?): Raw {
        val id = java.util.UUID.randomUUID().toString().take(8)
        val w = Wait(); waits[id] = w
        try {
            // build 164: Wi-Fi first, always: if there is no Wi-Fi path yet it is tried now (up to 4 s); Bluetooth only when no Wi-Fi path can open
            if (p.wifi == null && !CarLink.awaitWifi(p, 12)) {
                LinkLog.add("NET", "No Wi-Fi path to ${p.name}: internet is shared over Wi-Fi only")
                return Raw(-1, ByteArray(0), "", 0, "No Wi-Fi path to ${p.name}: join its hotspot (internet is shared over Wi-Fi only)")
            }
            val j = JSONObject().put("ish", "req").put("id", id).put("m", method).put("u", url)
                .put("h", JSONObject(headers))
                .put("bb", if (body == null) "" else Base64.encodeToString(body, Base64.NO_WRAP)).put("ct", ct ?: "").put("z", 1)
            account(p, j.toString().length.toLong(), 0, false)
            if (!CarLink.sendTo(p, j)) return Raw(-1, ByteArray(0), "", 0, "The link to ${p.name} could not send the request")
            if (!w.latch.await(25, TimeUnit.SECONDS)) {
                LinkLog.add("NET", "No answer from ${p.name} within 25 s over ${CarLink.pathOf(p)}")
                if (android.os.SystemClock.elapsedRealtime() - p.wifiRx > 20_000L) CarLink.dropWifi(p, "no answer to an internet request")   // build 211: one slow answer no longer closes a working Wi-Fi path
                return Raw(-1, ByteArray(0), "", 0, "No answer from ${p.name} within 25 s (is Nova open on it, with Share my internet 16.4 on?)")
            }
            if (w.err != null) return Raw(-1, ByteArray(0), "", 0, w.err)
            var bytes = w.parts.values.fold(java.io.ByteArrayOutputStream()) { o, b -> o.write(b); o }.toByteArray()
            if (w.z) bytes = try { java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).use { it.readBytes() } } catch (e: Throwable) { return Raw(-1, ByteArray(0), "", 0, "The compressed answer from ${p.name} was damaged") }
            account(p, 0, bytes.size.toLong(), false)
            return Raw(w.code, bytes, w.ct, w.retry, null, p.name + " (" + CarLink.pathOf(p) + ")")
        } finally { waits.remove(id) }
    }

    /** Called by Net and by the OkHttp interceptor. Returns null when sharing cannot be used (the caller goes on alone). */
    fun fetchRaw(method: String, url: String, headers: Map<String, String>, body: ByteArray?, ct: String?): Raw? {
        val c = CarLink.ctx ?: return null
        if (!Prefs.netShareOn(c) || !Prefs.linkData(c)) return null
        val urgent = isUrgent(url)
        val onMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        var p = provider(c)
        if (p == null && !onMain) {
            // the link is being woken: wait a few seconds for it instead of failing at once
            val until = SystemClock.elapsedRealtime() + (if (urgent) 9000L else 3000L)
            while (p == null && SystemClock.elapsedRealtime() < until) { try { Thread.sleep(250) } catch (_: Throwable) {}; p = providerNow(c) }
        }
        if (p == null) return null
        if (urgent) { urgentCount.incrementAndGet() }
        else if (!onMain) {
            // background work waits while a route or a search is being asked; the rest is limited to 3 at a time
            var waited = 0
            while ((urgentCount.get() > 0 || SystemClock.elapsedRealtime() - lastUrgentEnd < 2500L) && waited < 40_000 && isBackground(url)) { try { Thread.sleep(250) } catch (_: Throwable) {}; waited += 250 }
            try { slow.acquire() } catch (_: Throwable) {}
        }
        val t0Link = SystemClock.elapsedRealtime()
        val r = try { fetchVia(p, method, url, headers, body, ct) } finally {
            if (urgent) { urgentCount.decrementAndGet(); lastUrgentEnd = SystemClock.elapsedRealtime() }
            else if (!onMain) slow.release()
        }
        if (r.err != null) { NovaLog.warn("NETSHARE", "${p.name}: ${r.err}"); lastNote = r.err; return null }
        usedCount++
        try { LinkStats.noteShare(r.bytes.size, SystemClock.elapsedRealtime() - t0Link, r.via) } catch (_: Throwable) {}
        lastNote = "Used the internet of ${r.via}: ${hostOf(url)}"
        NovaLog.info("NETSHARE", "$method ${hostOf(url)} via ${r.via}: HTTP ${r.code}, ${r.bytes.size} bytes")
        return r
    }

    private val urgentCount = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var lastUrgentEnd = 0L
    private val slow = java.util.concurrent.Semaphore(3)

    /** Routes and searches: they go first on the link. */
    private fun isUrgent(u: String): Boolean {
        val x = u.lowercase()
        return x.contains("/directions") || x.contains("/routing/") || x.contains("osrm") || x.contains("/geocod") || x.contains("/search/") ||
            x.contains("photon.komoot") || x.contains("/autocomplete") || x.contains("routes.googleapis") || x.contains("maps.googleapis.com/maps/api/place") || x.contains("/api/v1/search")
    }

    /** Things that can wait while a route is being asked: map items, log upload, key tests, update checks. */
    private fun isBackground(u: String): Boolean {
        val x = u.lowercase()
        return x.contains("overpass") || x.contains("maps.mail.ru") || x.contains("api.github.com") || x.contains("github.com") || x.contains("/traffic/") || x.contains("flow/") || x.contains("incidentdetails") || x.contains("/map/")
    }

    /** True while this device has no internet of its own and borrows another phone's. */
    fun borrowing(c: Context): Boolean = Prefs.netShareOn(c) && !hasInternet(c)

    private var keepStarted = false
    /** Keeps the Bluetooth link to the sharing phone alive while this device borrows its internet. */
    fun startKeepAlive(c: Context) {
        if (keepStarted) return
        keepStarted = true
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val app = c.applicationContext
        h.post(object : Runnable {
            override fun run() {
                try { if (borrowing(app) && CarLink.ctx != null && providerNow(app) == null) CarLink.shareWake() } catch (_: Throwable) {}
                try { NetSource.tick(app) } catch (_: Throwable) {}
                h.postDelayed(this, 20_000L)
            }
        })
    }

    fun fetch(method: String, url: String, headers: Map<String, String>, body: String?): Net.Result? {
        val r = fetchRaw(method, url, headers, body?.toByteArray(), headers["Content-Type"]) ?: return null
        val txt = String(r.bytes, Charsets.UTF_8)
        return Net.Result(r.code, try { JSONObject(txt) } catch (_: Exception) { null }, null, r.retry, txt.take(2000))
    }

    fun shouldPrefer(c: Context): Boolean = Prefs.netShareOn(c) && Prefs.linkData(c) && !NetSource.useOwn && (Prefs.netShareForce(c) || !hasInternet(c)) && provider(c) != null

    /** True while this device's internet really comes through the Nova link (the saved map is used then). */
    fun viaLink(c: Context): Boolean = try { shouldPrefer(c) } catch (_: Throwable) { false }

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
    fun test(c: Context, p: CarLink.Peer?, ph: LinkedPhones.Phone? = null, out: (String) -> Unit) {
        Thread {
            val sb = StringBuilder()
            for ((ok, t) in (if (ph != null) readinessFor(c, ph, p) else readiness(c, p))) sb.append(if (ok) "✓ " else "✗ ").append(t).append('\n')
            if (p == null || p.key == null) { out(sb.append("\nNot tested: fix the lines marked ✗ first.").toString()); return@Thread }
            val t0 = System.currentTimeMillis()
            val r = fetchVia(p, "GET", "https://www.gstatic.com/generate_204", emptyMap(), null, null)
            val ms = System.currentTimeMillis() - t0
            if (r.err != null) sb.append("\n✗ Test request failed: ").append(r.err).append("\n\nOn ${p.name}: Nova open, Internet sharing 16.4 on, its Linked phones entry for this phone Trusted and \"Share my internet with this phone\" on, and the phone itself has internet.")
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
            "head" -> waits[id]?.let { it.code = j.optInt("c", -1); it.ct = j.optString("ct"); it.retry = j.optLong("ra", 0); it.z = j.optInt("z", 0) == 1; it.total = j.optInt("n", 0); if (it.total == 0) it.latch.countDown() }
            "part" -> waits[id]?.let {
                it.parts[j.optInt("i")] = Base64.decode(j.optString("b"), Base64.NO_WRAP)
                if (it.total >= 0 && it.parts.size >= it.total) it.latch.countDown()
            }
            "no" -> waits[id]?.let { it.err = j.optString("why", "refused"); it.latch.countDown() }
            else -> VpnRelay.onLine(c, j, p)
        }
    }

    private fun serve(c: Context, j: JSONObject, p: CarLink.Peer, id: String) {
        fun no(why: String) { CarLink.sendTo(p, JSONObject().put("ish", "no").put("id", id).put("why", why)) }
        try {
            val ph = LinkedPhones.get(c, p.addr)
            if (!Prefs.netShareOn(c) || !Prefs.linkData(c) || ph == null || !ph.trusted || !ph.netOut || p.key == null || !Room.isMember(c, p.addr)) { no("${CarLink.myDeviceName()} does not share its internet with this phone"); return }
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
                account(p, bytes.size.toLong(), j.toString().length.toLong(), true)
                val zip = j.optInt("z", 0) == 1 && bytes.size > 1200
                val out = if (zip) { val bo = java.io.ByteArrayOutputStream(); java.util.zip.GZIPOutputStream(bo).use { it.write(bytes) }; bo.toByteArray() } else bytes
                val n = (out.size + PART - 1) / PART
                CarLink.sendTo(p, JSONObject().put("ish", "head").put("id", id).put("c", r.code).put("n", n).put("z", if (zip) 1 else 0).put("ct", r.header("content-type") ?: "").put("ra", r.header("retry-after")?.toDoubleOrNull()?.toLong() ?: 0L))
                for (i in 0 until n) {
                    val s = i * PART; val e = minOf(out.size, s + PART)
                    CarLink.sendTo(p, JSONObject().put("ish", "part").put("id", id).put("i", i).put("b", Base64.encodeToString(out, s, e - s, Base64.NO_WRAP)))
                }
            }
            servedCount++; lastServed = "Served ${hostOf(j.optString("u"))} for ${p.name}"
            NovaLog.info("NETSHARE", "Served ${hostOf(j.optString("u"))} for ${p.name}")
        } catch (e: Throwable) {
            no("failed: " + e.javaClass.simpleName)
        }
    }
}
