package com.nova.navigation

import com.mapbox.geojson.Point
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Build 84: speed limits from OpenStreetMap for routes whose provider gives none (OpenStreetMap, TomTom, Google).
 * While a trip runs, the next few kilometres are looked up through Overpass (maxspeed tag of the road next to the route) and written into
 * the route's speed limit list. Only roads that carry a number get a limit; the others stay unknown, as before.
 */
object OsmLimits {
    private var forRoute: Routing.RouteInfo? = null
    private var doneAlong = 0.0
    private var nextTryAt = 0L
    @Volatile private var busy = false
    private var filled = 0
    private var asked = 0
    private var active = false

    /** Called about twice a second during a trip. */
    fun tick(eng: NavEngine) {
        val r = eng.route
        if (r.points.size < 3) return
        if (forRoute !== r) {
            forRoute = r; doneAlong = 0.0; nextTryAt = 0L; filled = 0; asked = 0; busy = false
            active = r.maxSpeed.isEmpty()   // when the provider has limits, nothing is done for this route
            if (active) r.maxSpeed = DoubleArray(r.points.size - 1) { -1.0 }
        }
        if (!active) return
        if (r.maxSpeed.size != r.points.size - 1) return
        if (busy || android.os.SystemClock.elapsedRealtime() < nextTryAt) return
        val total = eng.alongOfIndex(r.points.size - 1)
        if (doneAlong >= total - 5.0) return
        if (doneAlong - eng.along > 3000.0) return
        val from = doneAlong
        val to = minOf(total, from + 6000.0)
        busy = true
        thread {
            var ok = false
            try { ok = fill(eng, r, from, to) } catch (t: Throwable) { NovaLog.warn("SPEEDLIMIT", "Lookup failed: ${t.message?.take(100)}") }
            if (ok) doneAlong = to else nextTryAt = android.os.SystemClock.elapsedRealtime() + 30_000L
            busy = false
        }
    }

    private fun fill(eng: NavEngine, r: Routing.RouteInfo, from: Double, to: Double): Boolean {
        val n = r.points.size
        var i0 = 0
        while (i0 < n - 1 && eng.alongOfIndex(i0 + 1) < from) i0++
        var i1 = i0
        while (i1 < n - 1 && eng.alongOfIndex(i1) < to) i1++
        if (i1 <= i0) return true
        val win = r.points.subList(i0, minOf(n, i1 + 1))
        val samples = Overpass.samples(win, 250.0, 50)
        val q = "[out:json][timeout:20];way[\"highway\"][\"maxspeed\"](around:20,${Overpass.pts(samples)});out tags geom;"
        val els = Overpass.run("SPEEDLIMIT", q) ?: return false
        val ways = Overpass.ways(els).filter { parse(it.tags.optString("maxspeed")) > 0 }
        val m = Overpass.matchRoute(win, ways, 15.0)
        var got = 0
        for (k in m.indices) {
            val w = m[k] ?: continue
            val v = parse(w.tags.optString("maxspeed"))
            if (v > 0 && i0 + k < r.maxSpeed.size) { r.maxSpeed[i0 + k] = v; got++ }
        }
        filled += got; asked += m.size
        NovaLog.info("SPEEDLIMIT", "OpenStreetMap limits ${"%.0f".format(Locale.US, from / 1000)} to ${"%.0f".format(Locale.US, to / 1000)} km: $got of ${m.size} route segments (${ways.size} tagged roads); so far $filled of $asked")
        return true
    }

    /** "60", "60 km/h", "40 mph" to km/h; anything else (none, walk, signals) is not a number: -1. */
    fun parse(s: String): Double {
        val t = s.trim().lowercase(Locale.US)
        if (t.isEmpty()) return -1.0
        t.toDoubleOrNull()?.let { return if (it in 5.0..200.0) it else -1.0 }
        val num = t.takeWhile { it.isDigit() || it == '.' }.toDoubleOrNull() ?: return -1.0
        val v = when {
            t.endsWith("mph") -> num * 1.609344
            t.endsWith("km/h") || t.endsWith("kmh") -> num
            else -> return -1.0
        }
        return if (v in 5.0..200.0) v else -1.0
    }
}
