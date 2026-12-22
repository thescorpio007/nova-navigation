package com.nova.navigation

import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Build 66: the real roads that join a roundabout, measured from OpenStreetMap (Overpass).
 * Each arm is the absolute bearing (degrees, 0 = north) leaving the ring. Small side roads (service, paths, tracks)
 * are skipped. A one-way road that only leads INTO the ring is not an exit, so it is kept out of [exits].
 */
object RoundOsm {
    class Arm(val bearing: Double, val exitOk: Boolean, val entryOk: Boolean, val hw: String)
    class Result(val lat: Double, val lon: Double, val ringM: Double, val arms: List<Arm>)

    private val cache = HashMap<String, Result?>()
    private val skip = setOf("service", "footway", "path", "cycleway", "track", "pedestrian", "steps", "bridleway", "corridor", "proposed", "construction", "raceway")

    private fun key(lat: Double, lon: Double) = "%.4f,%.4f".format(java.util.Locale.US, lat, lon)

    fun cached(lat: Double, lon: Double): Boolean = synchronized(cache) { cache.containsKey(key(lat, lon)) }
    fun get(lat: Double, lon: Double): Result? = synchronized(cache) { cache[key(lat, lon)] }

    /** Blocking: call off the main thread. Returns null when OpenStreetMap has no roundabout there or no server answered. */
    fun fetch(lat: Double, lon: Double): Result? {
        val k = key(lat, lon)
        synchronized(cache) { if (cache.containsKey(k)) return cache[k] }
        // the node set of the ring ways is needed to find where each road joins: ask for ring and arms in one reply
        val q2 = "[out:json][timeout:20];way(around:45,$lat,$lon)[junction~\"roundabout|circular\"]->.r;node(w.r)->.rn;" +
            "way(bn.rn)[highway]->.a;(.r;.a;);out geom;"
        var els: org.json.JSONArray? = null
        for (n in PoiMap.MIRRORS.indices) {
            val r = Net.getJsonOnce("ROUNDABOUT", PoiMap.MIRRORS[n] + Net.enc(q2))
            val a = r.json?.optJSONArray("elements")
            if (a != null) { els = a; break }
            NovaLog.warn("ROUNDABOUT", "OSM roundabout lookup: server ${n + 1} gave ${r.code} ${r.error ?: ""}")
        }
        if (els == null) return null     // not cached: try again later
        val res = parse(els)
        synchronized(cache) { cache[k] = res }
        return res
    }

    private fun parse(els: org.json.JSONArray): Result? {
        val ringNodes = HashMap<Long, DoubleArray>()
        val rings = ArrayList<JSONObject>()
        val roads = ArrayList<JSONObject>()
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            if (e.optString("type") != "way") continue
            val t = e.optJSONObject("tags") ?: continue
            if (t.optString("junction") == "roundabout" || t.optString("junction") == "circular") rings.add(e) else if (t.has("highway")) roads.add(e)
        }
        if (rings.isEmpty()) return null
        var sx = 0.0; var sy = 0.0; var n = 0
        for (w in rings) {
            val nodes = w.optJSONArray("nodes") ?: continue
            val geo = w.optJSONArray("geometry") ?: continue
            for (j in 0 until minOf(nodes.length(), geo.length())) {
                val g = geo.optJSONObject(j) ?: continue
                ringNodes[nodes.getLong(j)] = doubleArrayOf(g.getDouble("lat"), g.getDouble("lon"))
                sy += g.getDouble("lat"); sx += g.getDouble("lon"); n++
            }
        }
        if (n < 3) return null
        val clat = sy / n; val clon = sx / n
        val kx = 111320.0 * cos(Math.toRadians(clat))
        var rs = 0.0
        for (p in ringNodes.values) { val dx = (p[1] - clon) * kx; val dy = (p[0] - clat) * 110540.0; rs += sqrt(dx * dx + dy * dy) }
        val ringM = rs / ringNodes.size
        val arms = ArrayList<Arm>()
        for (w in roads) {
            val t = w.optJSONObject("tags") ?: continue
            val hw = t.optString("highway")
            if (hw in skip) continue
            if (t.optString("area") == "yes") continue
            val nodes = w.optJSONArray("nodes") ?: continue
            val geo = w.optJSONArray("geometry") ?: continue
            val m = minOf(nodes.length(), geo.length())
            val oneway = t.optString("oneway").let { it == "yes" || it == "true" || it == "1" }
            val rev = t.optString("oneway") == "-1"
            for (j in 0 until m) {
                val ring = ringNodes[nodes.getLong(j)] ?: continue
                // walk away from the ring along the way, in both directions it can leave
                for (dir in intArrayOf(-1, 1)) {
                    var q = j + dir
                    var acc = 0.0
                    var prev = ring
                    var tgt: DoubleArray? = null
                    while (q in 0 until m && acc < 30.0) {
                        val g = geo.optJSONObject(q) ?: break
                        val pt = doubleArrayOf(g.getDouble("lat"), g.getDouble("lon"))
                        if (ringNodes.containsKey(nodes.getLong(q))) break      // runs along the ring: not an arm
                        acc += dist(prev, pt)
                        prev = pt; tgt = pt
                        q += dir
                    }
                    if (tgt == null) continue
                    // way direction "dir": +1 means the way runs from the ring outwards (exit), -1 means towards the ring
                    val outwardsAllowed = !oneway && !rev || (oneway && dir == 1) || (rev && dir == -1)
                    val inwardsAllowed = !oneway && !rev || (oneway && dir == -1) || (rev && dir == 1)
                    arms.add(Arm(bearing(ring, tgt), outwardsAllowed, inwardsAllowed, hw))
                }
            }
        }
        // merge arms of the same road found twice (two ways meeting at the same node): within 12 degrees
        val merged = ArrayList<Arm>()
        for (a in arms.sortedBy { it.bearing }) {
            val same = merged.firstOrNull { Math.abs(angDiff(it.bearing, a.bearing)) < 12.0 }
            if (same == null) merged.add(a)
            else if (a.exitOk && !same.exitOk) { merged.remove(same); merged.add(Arm(a.bearing, true, a.entryOk || same.entryOk, a.hw)) }
        }
        return Result(clat, clon, ringM, merged)
    }

    fun angDiff(a: Double, b: Double): Double {
        var d = (a - b) % 360.0
        if (d > 180) d -= 360.0
        if (d <= -180) d += 360.0
        return d
    }

    private fun dist(a: DoubleArray, b: DoubleArray): Double {
        val kx = 111320.0 * cos(Math.toRadians(a[0]))
        val dx = (b[1] - a[1]) * kx; val dy = (b[0] - a[0]) * 110540.0
        return sqrt(dx * dx + dy * dy)
    }

    /** Bearing of the road leaving the ring at [a] towards [b]. For a road that joins the ring the bearing points away from the ring. */
    private fun bearing(a: DoubleArray, b: DoubleArray): Double {
        val kx = cos(Math.toRadians(a[0]))
        val dx = (b[1] - a[1]) * kx; val dy = b[0] - a[0]
        var d = Math.toDegrees(atan2(dx, dy))
        if (d < 0) d += 360.0
        return d
    }
}
