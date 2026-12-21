package com.nova.navigation

import com.mapbox.geojson.Point

/**
 * Speed cameras along the route, from OpenStreetMap (Overpass). Coverage depends on what mappers added,
 * so some cameras will be missing. Never throws: on any problem it returns what it has and logs.
 */
object Cameras {
    private var mirror = 0
    private fun Uri(u: String) = u.substringAfter("//").substringBefore("/")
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
                var els: org.json.JSONArray? = null
                var lastCode = -1
                for (k in PoiMap.MIRRORS.indices) {
                    val base = PoiMap.MIRRORS[(mirror + k) % PoiMap.MIRRORS.size]
                    val r = Net.getJsonOnce("CAMERAS", base + Net.enc(q))
                    lastCode = r.code
                    val a = r.json?.optJSONArray("elements")
                    if (a != null) { els = a; mirror = (mirror + k) % PoiMap.MIRRORS.size; break }
                    NovaLog.warn("CAMERAS", "Server ${Uri(base)} gave HTTP ${r.code}; trying the next one")
                }
                if (els == null) {
                    NovaLog.warn("CAMERAS", "Camera data not available (HTTP $lastCode)")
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
