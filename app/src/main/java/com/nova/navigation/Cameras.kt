package com.nova.navigation

import com.mapbox.geojson.Point

/**
 * Speed cameras along the route, from OpenStreetMap (Overpass). Coverage depends on what mappers added,
 * so some cameras will be missing. Never throws: on any problem it returns what it has and logs.
 */
object Cameras {
    fun fetch(route: List<Point>): List<Point> {
        val out = ArrayList<Point>()
        try {
            val samples = ArrayList<Point>()
            var acc = 0.0
            var last: Point? = null
            for (p in route) {
                if (last == null || acc >= 400.0) { samples.add(p); acc = 0.0 }
                if (last != null) acc += NavEngine.dist(last, p)
                last = p
                if (samples.size >= 300) break
            }
            val seen = HashSet<String>()
            for (chunk in samples.chunked(50)) {
                val pts = chunk.joinToString(",") { "${it.latitude()},${it.longitude()}" }
                val q = "[out:json][timeout:20];(node[\"highway\"=\"speed_camera\"](around:25,$pts);" +
                    "node[\"enforcement\"=\"maxspeed\"](around:25,$pts););out;"
                val r = Net.getJson("CAMERAS", "https://overpass-api.de/api/interpreter?data=" + Net.enc(q))
                val els = r.json?.optJSONArray("elements")
                if (els == null) {
                    NovaLog.warn("CAMERAS", "Camera data not available (HTTP ${r.code})")
                    continue
                }
                for (i in 0 until els.length()) {
                    val e = els.getJSONObject(i)
                    if (!e.has("lat") || !e.has("lon")) continue
                    val key = "${e.getDouble("lat")},${e.getDouble("lon")}"
                    if (seen.add(key)) out.add(Point.fromLngLat(e.getDouble("lon"), e.getDouble("lat")))
                }
            }
        } catch (t: Throwable) {
            NovaLog.error("CAMERAS", "Camera lookup failed", t)
        }
        NovaLog.info("CAMERAS", "Cameras found near the route: ${out.size}")
        return out
    }
}
