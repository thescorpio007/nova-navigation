package com.nova.navigation

import com.mapbox.geojson.Point
import java.util.Locale

/**
 * Build 84: tunnel stretches of a route, as distances along the route.
 * Sources, best first: TomTom (sectionType=tunnel), Mapbox (intersections with the tunnel class), OpenStreetMap (roads tagged tunnel).
 * Used to hide traffic light and camera warnings inside tunnels and to start tunnel mode at the entrance.
 */
object Tunnels {
    class Span(val from: Double, val to: Double)

    class Result(val spans: List<Span>, val source: String, val cams: List<Point>) {
        fun inside(along: Double, margin: Double = 10.0): Boolean = spans.any { along >= it.from - margin && along <= it.to + margin }
        fun at(along: Double, before: Double = 0.0): Span? = spans.firstOrNull { along >= it.from - before && along <= it.to }
    }

    val NONE = Result(emptyList(), "none", emptyList())

    /** Runs on a background thread (network). Never throws. */
    fun compute(eng: NavEngine): Result {
        var spans: List<Span> = emptyList()
        var src = "none"
        try {
            val r = eng.route
            if (r.tunnelIdx.isNotEmpty()) {
                spans = r.tunnelIdx.map { Span(eng.alongOfIndex(minOf(it[0], it[1])), eng.alongOfIndex(maxOf(it[0], it[1]))) }.filter { it.to - it.from >= 20.0 }
                if (spans.isNotEmpty()) src = "TomTom"
            }
            if (spans.isEmpty()) {
                spans = fromMapbox(eng)
                if (spans.isNotEmpty()) src = "Mapbox"
            }
            if (spans.isEmpty()) {
                spans = fromOsm(eng)
                if (spans.isNotEmpty()) src = "OpenStreetMap"
            }
        } catch (t: Throwable) {
            NovaLog.warn("TUNNEL", "Tunnel lookup failed: ${t.message?.take(100)}")
        }
        spans = merge(spans)
        var cams: List<Point> = emptyList()
        if (spans.isNotEmpty()) {
            try { cams = Cameras.fetchInTunnel(eng.route.points) } catch (_: Throwable) {}
        }
        val text = if (spans.isEmpty()) "no tunnel found on the route" else
            spans.joinToString("; ") { "${"%.0f".format(Locale.US, it.from)} to ${"%.0f".format(Locale.US, it.to)} m" }
        NovaLog.info("TUNNEL", "Tunnels on the route: ${spans.size} (source $src): $text; cameras mapped inside tunnels: ${cams.size}")
        return Result(spans, src, cams)
    }

    private fun merge(s: List<Span>): List<Span> {
        val sorted = s.filter { it.to > it.from }.sortedBy { it.from }
        val out = ArrayList<Span>()
        for (x in sorted) {
            val last = out.lastOrNull()
            if (last != null && x.from <= last.to + 20.0) out[out.size - 1] = Span(last.from, maxOf(last.to, x.to))
            else out.add(x)
        }
        return out
    }

    /** Mapbox: a run of intersections whose road is a tunnel, up to the next intersection. */
    private fun fromMapbox(eng: NavEngine): List<Span> {
        val out = ArrayList<Span>()
        val steps = eng.route.steps
        for ((si, st) in steps.withIndex()) {
            val ints = st.intersections
            var k = 0
            while (k < ints.size) {
                if (!ints[k].tunnel || (ints[k].lon == 0.0 && ints[k].lat == 0.0)) { k++; continue }
                var j = k
                while (j + 1 < ints.size && ints[j + 1].tunnel) j++
                val from = eng.alongOf(Point.fromLngLat(ints[k].lon, ints[k].lat), 60.0)
                val nx = if (j + 1 < ints.size && !(ints[j + 1].lon == 0.0 && ints[j + 1].lat == 0.0)) ints[j + 1] else null
                val to = (if (nx != null) eng.alongOf(Point.fromLngLat(nx.lon, nx.lat), 60.0) else null) ?: eng.stepEndAlong(si)
                if (from != null && to > from + 20.0) out.add(Span(from, to))
                k = j + 1
            }
        }
        return out
    }

    /** OpenStreetMap: tunnel roads next to the route points, running the same way. */
    private fun fromOsm(eng: NavEngine): List<Span> {
        val pts = eng.route.points
        if (pts.size < 2) return emptyList()
        val samples = Overpass.samples(pts, 300.0, 300)
        val ways = ArrayList<Overpass.Way>()
        for (chunk in samples.chunked(50)) {
            val q = "[out:json][timeout:20];way[\"tunnel\"~\"^(yes|building_passage)$\"][\"highway\"](around:20,${Overpass.pts(chunk)});out tags geom;"
            val els = Overpass.run("TUNNEL", q) ?: continue
            ways.addAll(Overpass.ways(els))
        }
        if (ways.isEmpty()) return emptyList()
        val m = Overpass.matchRoute(pts, ways, 12.0)
        val out = ArrayList<Span>()
        var i = 0
        while (i < m.size) {
            if (m[i] == null) { i++; continue }
            var j = i
            while (j + 1 < m.size && m[j + 1] != null) j++
            val from = eng.alongOfIndex(i)
            val to = eng.alongOfIndex(j + 1)
            if (to - from >= 25.0) out.add(Span(from, to))
            i = j + 1
        }
        return out
    }

    /** Mapbox: the traffic signals of the road the route really uses. */
    fun signalPoints(route: Routing.RouteInfo): List<Point> {
        val out = ArrayList<Point>()
        for (st in route.steps) for (x in st.intersections) if (x.signal && !(x.lon == 0.0 && x.lat == 0.0)) out.add(Point.fromLngLat(x.lon, x.lat))
        return out
    }
}
