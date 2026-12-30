package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.MultiPolygon
import com.mapbox.geojson.Polygon
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Build 173: every map download that did not finish is written down here and continued by itself:
 * at every start of Nova and when Wi-Fi comes back. Nova maps continue in their .part file (only the missing pieces
 * are fetched, the exact size is checked again); Mapbox country regions continue from the tiles already stored.
 * A download the user cancels is forgotten. If the server map changed in between, the part starts again (said in the log).
 */
object PendingDl {
    private fun file(c: Context) = File(c.filesDir, "pending_downloads.json")
    private fun read(c: Context): JSONArray = try { JSONArray(file(c).readText()) } catch (_: Throwable) { JSONArray() }
    private fun write(c: Context, a: JSONArray) { try { file(c).writeText(a.toString()) } catch (_: Throwable) {} }

    @Synchronized fun add(c: Context, o: JSONObject) {
        val a = read(c); val b = JSONArray()
        for (i in 0 until a.length()) {
            val x = a.getJSONObject(i)
            if (x.optString("key") != o.optString("key")) b.put(x)
            else if (!o.has("pct") && x.has("pct")) o.put("pct", x.optInt("pct"))   // a restart keeps the percentage already reached
        }
        b.put(o); write(c, b)
    }

    /** Removes a waiting download and the half-saved file it left (the user asked for it). */
    fun discard(c: Context, key: String) {
        try {
            val a = read(c)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (o.optString("key") != key) continue
                when (o.optString("type")) {
                    "nova" -> File(File(NovaTiles.dir(c), NovaTiles.slug(o.optString("name")) + ".novamap").path + ".part").delete()
                    "pack" -> File(RoutePack.file(c, o.optString("id")).path + ".part").delete()
                }
            }
        } catch (_: Throwable) {}
        remove(c, key)
    }
    @Synchronized fun remove(c: Context, key: String) {
        val a = read(c); val b = JSONArray()
        for (i in 0 until a.length()) { val x = a.getJSONObject(i); if (x.optString("key") != key) b.put(x) }
        if (b.length() != a.length()) write(c, b)
    }
    fun count(c: Context): Int = read(c).length()
    /** Build 177: one waiting download with its progress (0..100, -1 = not known yet). */
    class Item(val name: String, val type: String, val at: Long, val pct: Int = -1, val detail: String = "", val key: String = "")

    /** The progress of a running download is written into its pending record (found by name). */
    @Synchronized fun setPct(c: Context, name: String, pct: Int) {
        if (pct < 0) return
        val a = read(c); var ch = false
        for (i in 0 until a.length()) { val x = a.getJSONObject(i); if (x.optString("name") == name && x.optInt("pct", -1) != pct) { x.put("pct", pct); ch = true } }
        if (ch) write(c, a)
    }

    private fun pctOf(c: Context, o: JSONObject): Int {
        var pc = o.optInt("pct", -1)
        if (o.optString("type") == "nova") {
            val by = o.optLong("bytes", 0L)
            val part = File(File(NovaTiles.dir(c), NovaTiles.slug(o.optString("name")) + ".novamap").path + ".part")
            if (by > 0 && part.exists()) pc = maxOf(pc, (part.length() * 100 / by).toInt().coerceIn(0, 99))
        }
        if (o.optString("type") == "pack") {
            val by = o.optLong("bytes", 0L)
            val part = File(RoutePack.file(c, o.optString("id")).path + ".part")
            if (by > 0 && part.exists()) pc = maxOf(pc, (part.length() * 100 / by).toInt().coerceIn(0, 99))
        }
        return pc
    }

    /** Highest progress first. */
    fun items(c: Context): List<Item> {
        val a = read(c)
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            val t = o.optString("type")
            val kind = when (t) { "nova" -> "Nova map"; "mapbox" -> "Mapbox area"; "poi" -> "Map items"; "pack" -> "Routing pack"; else -> t }
            val pc = pctOf(c, o)
            val by = o.optLong("bytes", 0L)
            val det = T.t(kind) + (if ((t == "nova" || t == "pack") && by > 0 && pc >= 0) " · " + NovaTiles.mb(by * pc / 100) + " / " + NovaTiles.mb(by) else "")
            Item(o.optString("name"), t, o.optLong("at"), pc, det, o.optString("key"))
        }.sortedByDescending { it.pct }
    }

    fun novaKey(name: String) = "nova|$name"
    fun novaAdd(c: Context, p: NovaTiles.Plan) =
        add(c, JSONObject().put("key", novaKey(p.name)).put("type", "nova").put("name", p.name).put("kind", p.kind)
            .put("w", p.w).put("s", p.s).put("e", p.e).put("n", p.n).put("z", p.wantZ).put("bytes", p.bytes).put("at", System.currentTimeMillis()))

    fun mapboxAdd(c: Context, id: String, name: String, maxZoom: Int, ts: Long, w: Double, s: Double, e: Double, n: Double, packs: Int) =
        add(c, JSONObject().put("key", "mb|$id").put("type", "mapbox").put("id", id).put("name", name).put("z", maxZoom).put("ts", ts)
            .put("w", w).put("s", s).put("e", e).put("n", n).put("packs", packs).put("at", System.currentTimeMillis()))

    @Volatile private var running = false

    @Volatile private var firstKey: String? = null
    fun resumeAsync(c: Context, first: String? = null) {
        if (first != null) firstKey = first
        if (running || count(c) == 0 || NovaTiles.busy) return
        val app = c.applicationContext
        thread(name = "PendingResume") { try { resumeRun(app) } catch (ex: Throwable) { NovaLog.warn("RESUME", "Resume failed: ${ex.message}") } }
    }

    private fun resumeRun(c: Context) {
        if (running) return
        running = true
        try {
            if (!UpdateFlow.onWifi(c) || SimNet.any || NovaTiles.busy || NetHealth.down || Feature.paused(c, "Resume of downloads")) return
            val a0 = read(c)
            val order = (0 until a0.length()).map { a0.getJSONObject(it) }.sortedWith(compareByDescending<JSONObject> { it.optString("key") == firstKey }.thenByDescending { pctOf(c, it) })
            val man = firstKey
            firstKey = null
            val a = JSONArray(); for (o in order) a.put(o)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (!UpdateFlow.onWifi(c) || NovaTiles.busy) break
                if (!Prefs.routeMapStrip(c) && o.optString("type") == "nova" && o.optString("name").startsWith("Route ") && o.optString("key") != man) continue   // build 183: route map strips are not resumed by themselves
                if (System.currentTimeMillis() - o.optLong("at") > 14L * 86_400_000L) { remove(c, o.optString("key")); continue }
                // build 202: a half-finished download is continued at most every 6 hours and not after 3 failures in a row (a tap on it by hand always works)
                val gk = "resume:" + o.optString("key")
                if (o.optString("key") != man && !AutoGate.allowed(c, gk, AutoGate.SIX_H, 3)) continue
                AutoGate.attempt(c, gk)
                try {
                when (o.optString("type")) { "nova" -> resumeNova(c, o); "poi" -> { NovaLog.info("RESUME", "Continuing the offline map items"); PoiStore.run(c) }; "pack" -> { NovaLog.info("RESUME", "Continuing the routing pack ${o.optString("name")}"); RoutePack.download(c, o.optString("id")) }; else -> resumeMapbox(c, o) }
                } finally {
                    val still = try { val r = read(c); (0 until r.length()).any { r.getJSONObject(it).optString("key") == o.optString("key") } } catch (_: Throwable) { false }
                    AutoGate.result(c, gk, !still)
                    if (!still) Feature.ok(c, "Resume of downloads") else Feature.fail(c, "Resume of downloads", o.optString("name").take(40))
                }
            }
        } finally { running = false }
    }

    private fun resumeNova(c: Context, o: JSONObject) {
        val name = o.getString("name")
        val part = File(File(NovaTiles.dir(c), NovaTiles.slug(name) + ".novamap").path + ".part")
        NovaLog.info("RESUME", "Resuming the Nova map $name (saved part: ${NovaTiles.mb(if (part.exists()) part.length() else 0L)})")
        NovaTiles.notifyPublic(c, T.t("Continuing the download of") + " " + name)
        val l1 = CountDownLatch(1)
        var plan: NovaTiles.Plan? = null; var perr: String? = null
        NovaTiles.plan(c, name, o.optString("kind", "place"), o.getDouble("w"), o.getDouble("s"), o.getDouble("e"), o.getDouble("n"), o.optInt("z", 12), { }) { p, e -> plan = p; perr = e; l1.countDown() }
        l1.await(20, TimeUnit.MINUTES)
        val pl = plan ?: run { NovaLog.warn("RESUME", "$name: cannot check the size now: $perr"); return }
        val oldBytes = o.optLong("bytes", 0L)
        if (oldBytes > 0 && oldBytes != pl.bytes) NovaLog.info("RESUME", "$name: the server map is not the same as when the download started (${NovaTiles.mb(oldBytes)} then, ${NovaTiles.mb(pl.bytes)} now): the pieces are checked again, only the changed ones are fetched")
        else if (oldBytes > 0) NovaLog.info("RESUME", "$name: the server map is the same as when the download started")
        try { val aa = read(c); for (j in 0 until aa.length()) { val x = aa.getJSONObject(j); if (x.optString("key") == o.optString("key")) x.put("bytes", pl.bytes) }; write(c, aa) } catch (_: Throwable) {}
        NovaLog.info("RESUME", "$name: the full map is ${NovaTiles.mb(pl.bytes)}, ${pl.tiles} tiles; the missing pieces are fetched")
        val l2 = CountDownLatch(1)
        var res: String? = "x"
        NovaTiles.execute(c, pl, { }) { e -> res = e; l2.countDown() }
        l2.await(3, TimeUnit.HOURS)
        if (res == null) NovaTiles.notifyPublic(c, "$name: " + T.t("download continued and finished"))
        else NovaLog.warn("RESUME", "$name stopped again: $res")
    }

    private fun resumeMapbox(c: Context, o: JSONObject) {
        if (NovaFlavor.LITE || Prefs.mapboxToken(c).isBlank()) { remove(c, o.optString("key")); return }
        val ts = o.optLong("ts")
        val geoJson = OfflineMaps.geoJsonOf(c, ts) ?: run { remove(c, o.optString("key")); return }
        val geo = try { if (JSONObject(geoJson).getString("type") == "MultiPolygon") MultiPolygon.fromJson(geoJson) else Polygon.fromJson(geoJson) } catch (_: Throwable) { remove(c, o.optString("key")); return }
        val id = o.getString("id"); val name = o.getString("name")
        NovaLog.info("RESUME", "Resuming the Mapbox download $name (tiles already stored are kept)")
        val latch = CountDownLatch(1)
        var res: String? = "x"
        OfflineMaps.load(c, id, geo, o.optInt("z", 12), false, { pc -> NovaTiles.progressNote(c, name, pc) }, { h -> h }) { e -> res = e; latch.countDown() }
        latch.await(4, TimeUnit.HOURS)
        NovaTiles.clearProgress(c)
        if (res == null) {
            OfflineMaps.addMeta(c, OfflineMaps.Meta(id, name, "country", o.optInt("z", 12), ts, ts, o.optDouble("w"), o.optDouble("s"), o.optDouble("e"), o.optDouble("n"), o.optInt("packs", 1)))
            OfflineMaps.dedupe(c)
            remove(c, o.optString("key"))
            NovaTiles.notifyPublic(c, "$name: " + T.t("download continued and finished"))
        } else NovaLog.warn("RESUME", "$name stopped again: $res")
    }
}
