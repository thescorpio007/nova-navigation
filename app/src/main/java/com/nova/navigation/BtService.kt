package com.nova.navigation

import android.content.Context
import android.util.Base64
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread

/**
 * Build 213: small services between two linked devices over the Bluetooth GPS link (no Wi-Fi needed).
 * The device WITHOUT internet (the car box) asks the one WITH internet (the master phone):
 *   rnq  road notices, traffic and weather ahead        (box -> phone, answer rnr)
 *   plq  plan a route                                    (box -> phone, answer plr)
 *   aiq  ask an AI assistant                             (box -> phone, answer air)
 *   webq read a small web page (text, https only)        (box -> phone, answer webr)
 *   logp send the box log to the relay                   (box -> phone, answer logr)
 *   rs   a faster route was found                        (phone -> box, no answer)
 * Every message is compressed, cut into 5000-character pieces and sent as encrypted lines of the existing link.
 * Maps, packs and big files still use Wi-Fi.
 */
object BtService {
    private class Waiter { val latch = CountDownLatch(1); @Volatile var body: JSONObject? = null }
    private val waiters = ConcurrentHashMap<String, Waiter>()
    private val parts = ConcurrentHashMap<String, Array<String?>>()
    private val counter = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis() % 1_000_000L)
    private const val CH = 5000

    fun hasPeer(): Boolean = CarLink.btPeers().isNotEmpty()

    // ---------------------------------------------------------------- wire
    private fun pack(s: String): String {
        val bo = ByteArrayOutputStream()
        GZIPOutputStream(bo).use { it.write(s.toByteArray()) }
        return Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)
    }
    private fun unpack(s: String): String = GZIPInputStream(ByteArrayInputStream(Base64.decode(s, Base64.NO_WRAP))).use { String(it.readBytes()) }

    private fun send(p: CarLink.Peer, kind: String, id: String, body: JSONObject): Boolean {
        val z = pack(body.toString())
        val n = (z.length + CH - 1) / CH
        for (i in 0 until n) {
            val ok = CarLink.sendTo(p, JSONObject().put("bt", kind).put("id", id).put("i", i).put("n", n).put("d", z.substring(i * CH, minOf(z.length, (i + 1) * CH))))
            if (!ok) return false
        }
        return true
    }

    /** A line of the link arrived (called by CarLink.receive). */
    fun onLine(c: Context, j: JSONObject, p: CarLink.Peer) {
        val kind = j.optString("bt")
        val id = j.optString("id")
        val n = j.optInt("n", 1)
        val i = j.optInt("i", 0)
        if (kind.isEmpty() || id.isEmpty() || n < 1 || n > 600 || i < 0 || i >= n) return
        if (parts.size > 30) parts.clear()
        val key = p.addr + "|" + id + "|" + kind + "|" + n
        val arr = parts.getOrPut(key) { arrayOfNulls<String>(n) }
        arr[i] = j.optString("d")
        if (arr.any { it == null }) return
        parts.remove(key)
        val body = try { JSONObject(unpack(arr.joinToString(""))) } catch (_: Throwable) { return }
        thread(name = "nova-btsvc") {
            answering.set(true)
            try { dispatch(c, kind, id, body, p) }
            catch (e: Throwable) { NovaLog.warn("BTSVC", "$kind failed: ${e.javaClass.simpleName} ${e.message}"); reply(p, kind, id, JSONObject().put("err", "failed")) }
        }
    }

    private fun replyKind(kind: String) = kind.dropLast(1) + "r"
    private fun reply(p: CarLink.Peer, kind: String, id: String, body: JSONObject) {
        if (kind.endsWith("r") || kind == "rs") return
        send(p, replyKind(kind), id, body)
    }

    /** Asks the linked device(s) in turn; returns the first good answer or null. */
    private val answering = ThreadLocal<Boolean>()

    fun request(kind: String, payload: JSONObject, timeoutMs: Long): JSONObject? {
        if (answering.get() == true) return null   // a device that is answering never asks the other one (no loops)
        for (p in CarLink.btPeers()) {
            val id = counter.incrementAndGet().toString()
            val w = Waiter()
            waiters[id] = w
            try {
                if (!send(p, kind, id, payload)) continue
                w.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {} finally { waiters.remove(id) }
            val b = w.body ?: run { NovaLog.info("BTSVC", "$kind: no answer from ${p.name} within ${timeoutMs / 1000} s"); null } ?: continue
            if (b.has("err")) { NovaLog.info("BTSVC", "$kind: ${p.name} answered with an error: ${b.optString("err")}"); continue }
            return b
        }
        return null
    }

    private fun dispatch(c: Context, kind: String, id: String, body: JSONObject, p: CarLink.Peer) {
        when (kind) {
            "rnr", "plr", "air", "webr", "logr" -> waiters[id]?.let { it.body = body; it.latch.countDown() }
            "rs" -> suggestion(c, body, p)
            "rnq" -> reply(p, kind, id, answerNotices(c, body, p))
            "plq" -> reply(p, kind, id, answerPlan(c, body))
            "aiq" -> reply(p, kind, id, answerAi(c, body))
            "webq" -> reply(p, kind, id, answerWeb(c, body))
            "logp" -> reply(p, kind, id, acceptLogs(c, body, p))
        }
    }

    private fun online(c: Context) = try { NovaTiles.online(c) } catch (_: Throwable) { false }

    // ---------------------------------------------------------------- web page (text, https only)
    private fun safeUrl(u: String): Boolean = try {
        val uri = java.net.URI(u)
        val h = (uri.host ?: "").lowercase()
        if (uri.scheme != "https" || h.isEmpty() || !h.contains('.') || h.contains(':') || h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".internal")) false
        else if (Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$").matches(h)) {
            val a = h.split('.').map { it.toInt() }
            !(a[0] == 10 || a[0] == 127 || a[0] == 0 || (a[0] == 192 && a[1] == 168) || (a[0] == 172 && a[1] in 16..31) || (a[0] == 169 && a[1] == 254) || a[0] >= 224)
        } else true
    } catch (_: Throwable) { false }

    private fun answerWeb(c: Context, b: JSONObject): JSONObject {
        if (!online(c)) return JSONObject().put("err", "no internet")
        val u = b.optString("u")
        if (!safeUrl(u)) return JSONObject().put("err", "address refused")
        val t = Net.getTextDirect("BTWEB", u, b.optInt("m", 200_000).coerceIn(10_000, 300_000)) ?: return JSONObject().put("err", "not read")
        return JSONObject().put("t", t)
    }

    /** The device without internet reads a page through the linked device. */
    fun fetch(url: String, maxBytes: Int): String? {
        if (!hasPeer() || !safeUrl(url)) return null
        return request("webq", JSONObject().put("u", url).put("m", maxBytes), 30_000L)?.optString("t")?.takeIf { it.isNotEmpty() }
    }

    // ---------------------------------------------------------------- AI
    private fun answerAi(c: Context, b: JSONObject): JSONObject {
        if (!online(c)) return JSONObject().put("err", "no internet")
        val q = b.optString("q").take(4000)
        if (q.isBlank()) return JSONObject().put("err", "empty question")
        val extra = b.optString("x").take(8000).ifEmpty { null }
        val wanted = b.optString("p")
        val prov = if (wanted.isNotEmpty() && Prefs.aiKeys(c, wanted).isNotEmpty()) wanted else Prefs.aiProvider(c)
        val au = Ai.askAuto(c, q, prov, extra)
        val ans = au.out.answer ?: return JSONObject().put("err", au.out.error ?: "no answer")
        return JSONObject().put("a", ans).put("by", au.by ?: prov)
    }

    /** Ask AI on a device that has no internet or no key: the linked device answers. Null = not used. */
    fun askViaPhone(c: Context, q: String, provider: String, extra: String?): Ai.Auto? {
        if (!hasPeer()) return null
        val noKeys = Ai.providers.none { Prefs.aiKeys(c, it.first).isNotEmpty() }
        if (online(c) && !noKeys) return null
        val b = request("aiq", JSONObject().put("q", q).put("x", extra ?: "").put("p", provider), 75_000L) ?: return null
        val a = b.optString("a")
        if (a.isEmpty()) return null
        NovaLog.info("AI", "Answered through the linked device over Bluetooth")
        return Ai.Auto(Ai.Outcome(a, null, false), b.optString("by").ifEmpty { null })
    }

    // ---------------------------------------------------------------- route planning
    private fun pt(a: JSONArray) = Point.fromLngLat(a.getDouble(1), a.getDouble(0))
    private fun arr(p: Point) = JSONArray().put(p.latitude()).put(p.longitude())

    private fun answerPlan(c: Context, b: JSONObject): JSONObject {
        if (!online(c)) return JSONObject().put("err", "no internet")
        val from = pt(b.getJSONArray("f")); val to = pt(b.getJSONArray("t"))
        val via = b.optJSONArray("v")?.let { v -> (0 until v.length()).map { pt(v.getJSONArray(it)) } }
        val r = Providers.routes(c, from, to, b.optString("l", "en"), null, via)
        val list = r.first
        if (list.isNullOrEmpty()) return JSONObject().put("err", r.second?.message ?: "no route")
        val out = JSONArray()
        for (x in list.take(2)) out.put(SavedRoutes.toJson(x))
        return JSONObject().put("r", out).put("n", Providers.lastNote() ?: "")
    }

    /** The device without internet asks the linked device to plan the route (Bluetooth only). Null = not available. */
    fun planViaPhone(from: Point, to: Point, via: List<Point>, lang: String): List<Routing.RouteInfo>? {
        if (!hasPeer()) return null
        val j = JSONObject().put("f", arr(from)).put("t", arr(to)).put("l", lang)
        if (via.isNotEmpty()) j.put("v", JSONArray().also { a -> via.forEach { a.put(arr(it)) } })
        val b = request("plq", j, 45_000L) ?: return null
        val a = b.optJSONArray("r") ?: return null
        val list = (0 until a.length()).mapNotNull { try { SavedRoutes.fromJson(a.getJSONObject(it)) } catch (_: Throwable) { null } }
        if (list.isEmpty()) return null
        NovaLog.info("ROUTE", "${list.size} route(s) planned by the linked device over Bluetooth")
        return list
    }

    // ---------------------------------------------------------------- road notices, traffic, weather ahead (and the faster-route check)
    @Volatile private var lastTickAt = 0L
    @Volatile private var lastNotice = ""
    @Volatile private var wxShown = false
    @Volatile private var lastSuggestAt = 0L
    @Volatile private var busy = false

    /** Called every second by the navigation: every 2 minutes, on a device without internet, it asks the linked device what is ahead. */
    fun navTick(c: Context, eng: NavEngine, dest: Point) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (busy || now - lastTickAt < 120_000L) return
        if (online(c) || !hasPeer()) return
        lastTickAt = now
        busy = true
        val pos = eng.currentFix().snapped
        val along = eng.along
        val total = eng.totalM
        val remS = eng.remainingSeconds()
        val step = ((total - along).coerceAtMost(25_000.0)) / 7.0
        val pts = JSONArray()
        for (k in 1..7) pts.put(arr(eng.pointAt(along + step * k)))
        val lang = Prefs.guideLang(c)
        thread(name = "nova-btnotice") {
            try {
                val j = JSONObject().put("p", arr(pos)).put("d", arr(dest)).put("a", pts).put("s", remS.toLong()).put("l", lang)
                val b = request("rnq", j, 40_000L)
                if (b != null) showNotices(c, b)
            } catch (_: Throwable) {} finally { busy = false }
        }
    }

    private fun showNotices(c: Context, b: JSONObject) {
        val inc = b.optString("inc")
        if (inc.isNotEmpty() && inc != lastNotice) {
            lastNotice = inc
            Notices.post(c, T.t("Ahead") + ": " + inc, android.widget.Toast.LENGTH_LONG)
        } else if (inc.isEmpty()) lastNotice = ""
        val wx = b.optString("wx")
        if (wx.isNotEmpty() && !wxShown) { wxShown = true; Notices.post(c, T.t("Weather at the destination") + ": " + wx, android.widget.Toast.LENGTH_LONG) }
        NovaLog.info("BTSVC", "Notices from the linked device: ${if (inc.isEmpty()) "nothing reported ahead" else inc}; flow: ${b.optString("flow")}")
    }

    fun tripEnded() { wxShown = false; lastNotice = ""; lastTickAt = 0L }

    private fun answerNotices(c: Context, b: JSONObject, p: CarLink.Peer): JSONObject {
        if (!online(c)) return JSONObject().put("err", "no internet")
        val pos = pt(b.getJSONArray("p")); val dest = pt(b.getJSONArray("d")); val a = b.getJSONArray("a")
        val samples = listOf(0, 3, 6).filter { it < a.length() }.map { pt(a.getJSONArray(it)) }
        val bad = ArrayList<String>()
        for (s in samples) {
            val t = LiveFacts.incidents(c, s.latitude(), s.longitude(), 0.05) ?: continue
            if (!t.startsWith("no accident")) bad.add(t.removePrefix("reported within about ").trim())
        }
        val inc = bad.distinct().take(2).joinToString("; ")
        val out = JSONObject().put("inc", inc)
        LiveFacts.weather(dest.latitude(), dest.longitude())?.let { out.put("wx", it) }
        LiveFacts.flow(c, pos.latitude(), pos.longitude())?.let { out.put("flow", it) }
        // a faster route? at most every 5 minutes, only when it saves 3 minutes and 10 percent and takes another way
        val now = android.os.SystemClock.elapsedRealtime()
        val remS = b.optLong("s", 0L)
        if (remS > 600 && now - lastSuggestAt > 300_000L) {
            lastSuggestAt = now
            thread(name = "nova-btsuggest") {
                try {
                    val r = Providers.routes(c, pos, dest, b.optString("l", "en"))
                    val best = r.first?.minByOrNull { it.durationS } ?: return@thread
                    val save = remS - best.durationS
                    if (save >= 180 && save >= remS * 0.10 && differs(best, a)) {
                        val j = JSONObject().put("save", (save / 60).toInt()).put("label", best.provider).put("route", SavedRoutes.toJson(best))
                        send(p, "rs", counter.incrementAndGet().toString(), j)
                        NovaLog.info("BTSVC", "A faster route (${(save / 60).toInt()} min) was sent to ${p.name}")
                    }
                } catch (_: Throwable) {}
            }
        }
        return out
    }

    /** The best route takes another way when two of the points ahead of the box lie more than 400 m away from it. */
    private fun differs(r: Routing.RouteInfo, ahead: JSONArray): Boolean {
        val geo = r.points
        if (geo.isEmpty()) return false
        var far = 0
        for (i in 0 until ahead.length()) {
            val q = pt(ahead.getJSONArray(i))
            var min = Double.MAX_VALUE
            var k = 0
            while (k < geo.size) { val d = NavEngine.dist(q, geo[k]); if (d < min) min = d; k += 3 }
            if (min > 400.0) far++
        }
        return far >= 2
    }

    private fun suggestion(c: Context, b: JSONObject, p: CarLink.Peer) {
        val r = try { SavedRoutes.fromJson(b.getJSONObject("route")) } catch (_: Throwable) { return }
        val a = UpdateWatcher.foreground as? MainActivity ?: return
        a.runOnUiThread { try { a.offerFasterRoute(b.optInt("save"), p.name, r) } catch (_: Throwable) {} }
    }

    // ---------------------------------------------------------------- box logs through the linked device
    private fun acceptLogs(c: Context, b: JSONObject, p: CarLink.Peer): JSONObject {
        if (!Prefs.connectorActive(c) || Prefs.relayToken(c).isEmpty()) return JSONObject().put("err", "the connector is off")
        if (!online(c)) return JSONObject().put("err", "no internet")
        val dev = b.optString("dev").replace(Regex("[^A-Za-z0-9_-]"), "").take(40)
        if (dev.isEmpty() || dev == Relay.device()) return JSONObject().put("err", "bad device name")
        val files = b.optJSONObject("files") ?: return JSONObject().put("err", "no files")
        var ok = true
        for (name in listOf("status.md", "record.log")) {
            val t = files.optString(name)
            if (t.isEmpty() || t.length > 400_000) continue
            ok = Relay.putVia(c, "navigation/$dev/$name", t, "Log $dev via ${p.name}") && ok
        }
        NovaLog.info("BTSVC", "Log of ${p.name} ($dev) sent to the relay for it: ${if (ok) "ok" else "failed"}")
        return JSONObject().put("ok", ok)
    }

    /** The device without internet sends its log through the linked device. True when it was sent. */
    fun pushLogs(c: Context): Boolean {
        if (!hasPeer()) return false
        val files = JSONObject().put("status.md", Report.status(c)).put("record.log", Report.nameLine(c) + "\n" + Report.errors(300))
        val b = request("logp", JSONObject().put("dev", Relay.device()).put("files", files), 60_000L) ?: return false
        return b.optBoolean("ok", false)
    }
}
