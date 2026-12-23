package com.nova.navigation

import com.mapbox.geojson.Point
import org.json.JSONArray

/** Build 84: one place for Overpass questions along a route (tunnels, speed limits): the five servers in turn, never throws. */
object Overpass {
    @Volatile private var mirror = 0

    /** Runs the query on the servers in turn; returns the elements, or null when no server answered. */
    fun run(tag: String, q: String): JSONArray? {
        val m = PoiMap.MIRRORS
        for (k in m.indices) {
            val idx = (mirror + k) % m.size
            try {
                val r = Net.getJsonOnce(tag, m[idx] + Net.enc(q))
                val a = r.json?.optJSONArray("elements")
                if (a != null) { mirror = idx; return a }
                NovaLog.warn(tag, "Overpass server ${m[idx].substringAfter("//").substringBefore("/")} gave HTTP ${r.code}; trying the next one")
            } catch (t: Throwable) {
                NovaLog.warn(tag, "Overpass query failed: ${t.message?.take(80)}")
            }
        }
        return null
    }

    /** Points about every [stepM] metres along the route (at most [max]). */
    fun samples(route: List<Point>, stepM: Double, max: Int): List<Point> {
        val out = ArrayList<Point>()
        var acc = 0.0
        var last: Point? = null
        for (p in route) {
            if (last == null || acc >= stepM) { out.add(p); acc = 0.0 }
            if (last != null) acc += NavEngine.dist(last, p)
            last = p
            if (out.size >= max) break
        }
        return out
    }

    /** "lat,lon,lat,lon..." for an around filter. */
    fun pts(c: List<Point>): String = c.joinToString(",") { "${it.latitude()},${it.longitude()}" }

    /** A way with its geometry and tags. */
    class Way(val tags: org.json.JSONObject, val geom: List<Point>) {
        val minLat = geom.minOf { it.latitude() } - 0.0004
        val maxLat = geom.maxOf { it.latitude() } + 0.0004
        val minLon = geom.minOf { it.longitude() } - 0.0004
        val maxLon = geom.maxOf { it.longitude() } + 0.0004
        fun near(p: Point) = p.latitude() in minLat..maxLat && p.longitude() in minLon..maxLon
    }

    /** Reads the ways (with geometry) from an answer. */
    fun ways(els: JSONArray): List<Way> {
        val out = ArrayList<Way>()
        for (i in 0 until els.length()) {
            try {
                val e = els.getJSONObject(i)
                if (e.optString("type") != "way") continue
                val g = e.optJSONArray("geometry") ?: continue
                if (g.length() < 2) continue
                val pts = ArrayList<Point>(g.length())
                for (k in 0 until g.length()) {
                    val o = g.getJSONObject(k)
                    pts.add(Point.fromLngLat(o.getDouble("lon"), o.getDouble("lat")))
                }
                out.add(Way(e.optJSONObject("tags") ?: org.json.JSONObject(), pts))
            } catch (_: Throwable) {}
        }
        return out
    }

    /**
     * For each route segment i (point i to point i+1): the best way that runs along it (within [maxOffM] metres and roughly parallel), or null.
     * The route is checked at its points; [ok] decides which ways count.
     */
    fun matchRoute(route: List<Point>, ways: List<Way>, maxOffM: Double, ok: (Way) -> Boolean = { true }): Array<Way?> {
        val n = route.size
        val res = arrayOfNulls<Way>(maxOf(0, n - 1))
        val use = ways.filter(ok)
        if (use.isEmpty()) return res
        for (i in 0 until n - 1) {
            val a = route[i]
            val b = route[i + 1]
            val mid = Point.fromLngLat((a.longitude() + b.longitude()) / 2, (a.latitude() + b.latitude()) / 2)
            val rb = NavEngine.bearing(a, b)
            var best = Double.MAX_VALUE
            for (w in use) {
                if (!w.near(mid)) continue
                for (k in 0 until w.geom.size - 1) {
                    val (d, _) = NavEngine.project(mid.longitude(), mid.latitude(), w.geom[k], w.geom[k + 1])
                    if (d >= best || d > maxOffM) continue
                    val wb = NavEngine.bearing(w.geom[k], w.geom[k + 1])
                    val diff = Math.abs(((rb - wb) % 360 + 540) % 360 - 180)
                    if (diff > 35 && diff < 145) continue
                    best = d
                    res[i] = w
                }
            }
        }
        return res
    }
}
