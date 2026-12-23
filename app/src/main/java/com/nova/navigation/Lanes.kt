package com.nova.navigation

import android.os.SystemClock
import com.mapbox.geojson.Point
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max

/**
 * Lane information for the lane row under the banner. Sources, best first:
 * Mapbox (banner lanes just before a manoeuvre), TomTom (lane sections along the route),
 * OpenStreetMap tags (lanes, turn:lanes) read through Overpass, and a marked estimate from the road class or speed limit.
 */
object Lanes {
    class Info(val lanes: List<Routing.Lane>, val source: String, val estimated: Boolean, val inferred: Boolean = false, val inferFam: String = "", val inferN: Int = 0)

    /** TomTom direction names to Nova's direction names. */
    fun dir(s: String): String = when (s.uppercase().replace(' ', '_')) {
        "STRAIGHT", "THROUGH" -> "straight"
        "SLIGHT_LEFT" -> "slight left"
        "LEFT" -> "left"
        "SHARP_LEFT" -> "sharp left"
        "SLIGHT_RIGHT" -> "slight right"
        "RIGHT" -> "right"
        "SHARP_RIGHT" -> "sharp right"
        "U_TURN", "UTURN", "UTURN_LEFT", "UTURN_RIGHT" -> "uturn"
        else -> "straight"
    }

    /** left, right or straight: the family of a direction. */
    fun family(d: String): String = when {
        d.contains("left") -> "left"
        d.contains("right") -> "right"
        d == "uturn" -> "left"
        else -> "straight"
    }

    // ------------------------------------------------------------------ OpenStreetMap (Overpass)

    class Osm(val highway: String, val count: Int?, val turn: List<List<String>>?, val atMs: Long)

    private val cache = HashMap<String, Osm?>()
    private val tried = HashMap<String, Long>()
    private var busy = false
    private var mirror = 0

    private fun key(p: Point) = "${Math.round(p.latitude() * 2000)}/${Math.round(p.longitude() * 2000)}"

    /** What is known about the road at this point (null if nothing yet); starts a lookup when the area is new. */
    fun osmAt(p: Point, heading: Double): Osm? {
        val k = key(p) + "/" + ((heading + 45) / 90).toInt() % 4
        if (cache.containsKey(k)) return cache[k]
        val now = SystemClock.elapsedRealtime()
        if (!busy && now - (tried[k] ?: -999999L) > 60_000L) {
            tried[k] = now
            busy = true
            thread {
                try { cache[k] = fetch(p, heading) } catch (e: Throwable) { NovaLog.warn("LANES", "OSM lane lookup failed: ${e.message}") }
                finally { busy = false }
            }
        }
        return null
    }

    private fun fetch(p: Point, heading: Double): Osm? {
        val q = "[out:json][timeout:15];way(around:25,${p.latitude()},${p.longitude()})[\"highway\"];out tags geom;"
        var els: org.json.JSONArray? = null
        // build 73: three mirrors are asked at the same time and the first usable answer wins (one slow server no longer blocks the lane row)
        val m = PoiMap.MIRRORS
        val start = mirror % m.size
        val pool = java.util.concurrent.Executors.newFixedThreadPool(3)
        try {
            val tasks = (0 until minOf(3, m.size)).map { i ->
                java.util.concurrent.Callable<Pair<Int, org.json.JSONArray>> {
                    val idx = (start + i) % m.size
                    val r = Net.getJsonOnce("LANES", m[idx] + Net.enc(q))
                    val a = r.json?.optJSONArray("elements") ?: throw IllegalStateException("no data from server $idx (HTTP ${r.code})")
                    Pair(idx, a)
                }
            }
            val got = pool.invokeAny(tasks, 25, java.util.concurrent.TimeUnit.SECONDS)
            els = got.second; mirror = got.first
        } catch (e: Throwable) {
            NovaLog.warn("LANES", "OSM lane lookup: no mirror answered (${e.message?.take(80)})")
        } finally { pool.shutdownNow() }
        if (els == null) return null
        val ok = setOf("motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link", "secondary", "secondary_link",
            "tertiary", "tertiary_link", "unclassified", "residential", "living_street", "service")
        var best: org.json.JSONObject? = null
        var bestD = 1e9
        var bestBearing = heading
        for (i in 0 until els.length()) {
            val e = els.getJSONObject(i)
            val tags = e.optJSONObject("tags") ?: continue
            if (tags.optString("highway") !in ok) continue
            val g = e.optJSONArray("geometry") ?: continue
            for (k in 0 until g.length() - 1) {
                val a = Point.fromLngLat(g.getJSONObject(k).getDouble("lon"), g.getJSONObject(k).getDouble("lat"))
                val b = Point.fromLngLat(g.getJSONObject(k + 1).getDouble("lon"), g.getJSONObject(k + 1).getDouble("lat"))
                val d = segDist(p, a, b)
                if (d < bestD) { bestD = d; best = e; bestBearing = NavEngine.bearing(a, b) }
            }
        }
        val tags = best?.optJSONObject("tags") ?: return null
        val diff = abs(((bestBearing - heading) % 360 + 540) % 360 - 180)
        var fwd = diff < 90
        val hw = tags.optString("highway")
        val ow = tags.optString("oneway")
        val oneWay = ow == "yes" || ow == "1" || ow == "true" || ow == "-1" || tags.optString("junction") == "roundabout" ||
            ((hw == "motorway" || hw == "motorway_link") && ow != "no")
        if (ow == "-1") fwd = !fwd
        val total = tags.optString("lanes").toIntOrNull()
        val side = if (fwd) "forward" else "backward"
        val sideCount = tags.optString("lanes:$side").toIntOrNull()
        val count = when {
            sideCount != null -> sideCount
            oneWay -> total
            total != null -> max(1, total / 2)
            else -> null
        }
        val turnRaw = when {
            oneWay -> tags.optString("turn:lanes").ifEmpty { tags.optString("turn:lanes:forward") }
            else -> tags.optString("turn:lanes:$side")
        }
        var turn: List<List<String>>? = null
        if (turnRaw.isNotEmpty()) {
            val parsed = turnRaw.split("|").map { lane ->
                lane.split(";").map { v ->
                    when (v.trim()) {
                        "left" -> "left"; "slight_left" -> "slight left"; "sharp_left" -> "sharp left"
                        "right" -> "right"; "slight_right" -> "slight right"; "sharp_right" -> "sharp right"
                        "reverse" -> "uturn"
                        else -> "straight"
                    }
                }.distinct()
            }
            if (count == null || parsed.size == count) turn = parsed
        }
        NovaLog.info("LANES", "OSM road $hw: lanes ${count ?: "unknown"}${if (turn != null) ", turn lanes known" else ""}")
        return Osm(hw, turn?.size ?: count, turn, SystemClock.elapsedRealtime())
    }

    private fun segDist(p: Point, a: Point, b: Point): Double {
        val lat0 = Math.toRadians(p.latitude())
        val kx = 111320.0 * Math.cos(lat0)
        val ky = 110540.0
        val ax = (a.longitude() - p.longitude()) * kx; val ay = (a.latitude() - p.latitude()) * ky
        val bx = (b.longitude() - p.longitude()) * kx; val by = (b.latitude() - p.latitude()) * ky
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 <= 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
        val cx = ax + t * dx; val cy = ay + t * dy
        return Math.sqrt(cx * cx + cy * cy)
    }

    /** Guess for roads without lane data (build 75): always 2 to 4 lanes, never a single arrow on a big road. */
    fun estimateCount(hw: String?, limitKmh: Double, speedKmh: Double = 0.0): Int = when (hw) {
        "motorway", "trunk" -> 4
        "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link" -> 2
        "primary", "secondary" -> 3
        "tertiary", "unclassified", "residential", "living_street", "service" -> 2
        else -> when {
            limitKmh >= 100 || speedKmh >= 85 -> 4
            limitKmh >= 60 || speedKmh >= 50 -> 3
            else -> 2
        }
    }

    /**
     * The lane count is known but no lane says where it goes: the lanes on the side of the manoeuvre are the likely ones
     * (right lane for a right turn, left for a left turn; two lanes for an exit or fork on a road with 4 or more lanes).
     * Returns null when the manoeuvre goes straight or when the data already marks lanes.
     */
    fun infer(info: Info, modifier: String, type: String): Info? {
        val lanes = info.lanes
        if (info.estimated || lanes.size < 2 || lanes.any { it.active }) return null
        if (lanes.any { l -> l.directions.any { family(it) != "straight" } }) return null   // real arrows exist: not a guess
        val fam = family(modifier)
        if (fam == "straight" || type == "continue" || type == "new name" || type == "depart" || type == "arrive") return null
        val exitLike = type == "off ramp" || type == "fork" || type == "ramp"
        val take = if (exitLike && lanes.size >= 4) 2 else 1
        val n = lanes.size
        val out = lanes.mapIndexed { i, l ->
            val on = if (fam == "right") i >= n - take else i < take
            if (on) Routing.Lane(l.directions, true, modifier) else l
        }
        return Info(out, info.source, false, true, fam, take)
    }

    // ------------------------------------------------------------------ advice

    /** Numbers (1-based, left to right) of the lanes to stay in; empty when no lane is marked or all lanes lead on. */
    fun stayIn(lanes: List<Routing.Lane>): List<Int> {
        val a = lanes.withIndex().filter { it.value.active }.map { it.index + 1 }
        return if (a.isEmpty() || a.size == lanes.size) emptyList() else a
    }

    fun advice(lang: String, a: List<Int>, m: Int): String {
        if (a.isEmpty()) return ""
        val contiguous = a.last() - a.first() == a.size - 1
        val first = a.first(); val last = a.last()
        return if (a.size == 1) {
            when {
                first == m -> VoiceGuide.laneText(lang, "right", first, last, m)
                first == 1 -> VoiceGuide.laneText(lang, "left", first, last, m)
                else -> VoiceGuide.laneText(lang, "one", first, last, m)
            }
        } else if (contiguous) VoiceGuide.laneText(lang, "range", first, last, m)
        else VoiceGuide.laneText(lang, "list", first, last, m).replace("%s", a.joinToString(", "))
    }
}
