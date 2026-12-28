package com.nova.navigation

import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject

/** Search and routes with Mapbox. Other providers arrive in stage 5. */
object Routing {
    class Place(val name: String, val detail: String, val point: Point)

    class Voice(val distanceAlong: Double, val text: String)

    class Lane(val directions: List<String>, val active: Boolean, val activeDir: String = "")

    /** Lanes along a stretch of the route (TomTom): from the first point to the last point of the stretch. */
    class LaneSec(val start: Point, val end: Point, val lanes: List<Lane>)

    class Banner(
        val distanceAlong: Double,
        val text: String,
        val type: String,
        val modifier: String,
        val lanes: List<Lane>
    )

    class Intersection(val bearings: List<Int>, val entry: List<Boolean>, val inIdx: Int, val outIdx: Int, val lon: Double = 0.0, val lat: Double = 0.0,
                       /** Build 84: Mapbox says this intersection has a traffic signal, or that the road leaving it is a tunnel. */
                       val signal: Boolean = false, val tunnel: Boolean = false)

    class Step(
        val distance: Double,
        val name: String,
        val type: String,
        val modifier: String,
        val exit: Int,
        val bearingBefore: Int,
        val bearingAfter: Int,
        val drivingSide: String,
        val voice: List<Voice>,
        val banners: List<Banner>,
        val intersections: List<Intersection>,
        val ref: String = "",
        val toll: Boolean = false,
        val duration: Double = 0.0,
        /** The provider says part of this step is in a tunnel (Mapbox intersection class). */
        val tunnel: Boolean = false
    ) {
        val isRoundabout get() = type == "roundabout" || type == "rotary"
    }

    class Incident(val type: String, val description: String, val startIdx: Int)

    class RouteInfo(
        val points: List<Point>,
        val distanceM: Double,
        val durationS: Double,
        val typicalS: Double?,
        val steps: List<Step>,
        /** Speed limit per route segment in km/h; -1 when unknown. */
        var maxSpeed: DoubleArray = DoubleArray(0),
        /** Traffic per route segment: low, moderate, heavy, severe or unknown. */
        val congestion: List<String> = emptyList(),
        val incidents: List<Incident> = emptyList(),
        /** Lane sections along the route when the provider gives them (TomTom). */
        val laneSecs: List<LaneSec> = emptyList()
    ) {
        val hasToll: Boolean get() = steps.any { it.toll }

        /** Average speed over the whole route in m/s. */
        val avgMps: Double get() = if (durationS > 0) distanceM / durationS else 0.0

        /** Share of the road length with a speed limit of 100 km/h or more; -1 when the limits are mostly unknown. */
        val highwayShare: Double by lazy {
            val n = minOf(maxSpeed.size, points.size - 1)
            var known = 0.0; var hw = 0.0
            for (i in 0 until n) {
                if (maxSpeed[i] <= 0) continue
                val len = approxM(points[i], points[i + 1])
                known += len
                if (maxSpeed[i] >= 100) hw += len
            }
            if (known < distanceM * 0.5 || known <= 0) -1.0 else hw / known
        }

        /** Rough seconds lost to slow traffic, estimated from the congestion colours; -1 when the provider gives none. */
        val trafficLossS: Double by lazy {
            val n = minOf(congestion.size, points.size - 1)
            var known = 0.0; var f = 0.0
            for (i in 0 until n) {
                val w = when (congestion[i]) { "low" -> 0.0; "moderate" -> 0.25; "heavy" -> 0.6; "severe" -> 0.8; else -> -1.0 }
                if (w < 0) continue
                val len = approxM(points[i], points[i + 1])
                known += len; f += len * w
            }
            if (known < distanceM * 0.5 || known <= 0) -1.0 else durationS * (f / known)
        }

        /** Name shown on the map and the card ("Fastest", "No toll", ...) and the change against the fastest route. */
        var tag: String = ""
        /** The provider's own JSON of this route (Mapbox only); lets another device draw the very same route. */
        var raw: String? = null
        var delta: String = ""
        /** Which provider made this route (Mapbox, TomTom, Google, OpenStreetMap keys); set by Providers. */
        var provider: String = ""
        /** Build 84: tunnel stretches from the provider as route point index ranges (TomTom sectionType=tunnel): [from, to]. */
        var tunnelIdx: List<IntArray> = emptyList()

        /** Main roads of the route, longest first: "E10 - Sh Zayed Bin Sultan St; E11 - Sh Zayed Rd". */
        val via: String
            get() {
                val named = steps.filter { it.name.isNotEmpty() || it.ref.isNotEmpty() }
                    .groupBy { "${it.ref}|${it.name}" }
                    .map { (_, v) -> v.first() to v.sumOf { it.distance } }
                    .sortedByDescending { it.second }
                    .take(2)
                    .map { it.first }
                return named.joinToString("; ") { st ->
                    if (st.ref.isNotEmpty() && st.name.isNotEmpty() && st.ref != st.name) "${st.ref} - ${st.name}"
                    else st.ref.ifEmpty { st.name }
                }
            }
    }

    class Failure(val message: String)

    fun distM(a: Point, b: Point): Double = approxM(a, b)

    private fun approxM(a: Point, b: Point): Double {
        val dx = (a.longitude() - b.longitude()) * 111320.0 * Math.cos(Math.toRadians(a.latitude()))
        val dy = (a.latitude() - b.latitude()) * 110540.0
        return Math.sqrt(dx * dx + dy * dy)
    }

    /** Share of the points of [a] that lie within 150 m of a vertex of [b]. */
    private fun shareNear(a: List<Point>, b: List<Point>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val step = Math.max(1, a.size / 50)
        var n = 0; var near = 0
        var i = 0
        while (i < a.size) {
            n++
            val p = a[i]
            for (q in b) if (approxM(p, q) < 150.0) { near++; break }
            i += step
        }
        return near.toDouble() / n
    }

    /** True when two routes follow almost the same roads. */
    fun similar(a: RouteInfo, b: RouteInfo): Boolean = shareNear(a.points, b.points) >= 0.85 && shareNear(b.points, a.points) >= 0.85

    /** Distance in metres from a point to the route line. */
    fun distToRouteM(r: RouteInfo, p: Point): Double {
        var best = Double.MAX_VALUE
        val pts = r.points
        val cosL = Math.cos(Math.toRadians(p.latitude()))
        for (i in 0 until pts.size - 1) {
            val ax = (pts[i].longitude() - p.longitude()) * 111320.0 * cosL
            val ay = (pts[i].latitude() - p.latitude()) * 110540.0
            val bx = (pts[i + 1].longitude() - p.longitude()) * 111320.0 * cosL
            val by = (pts[i + 1].latitude() - p.latitude()) * 110540.0
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val cx = ax + t * dx; val cy = ay + t * dy
            val d = Math.sqrt(cx * cx + cy * cy)
            if (d < best) best = d
        }
        return best
    }

    /** Name of the place at a point (used by "Choose on map"). Null when offline or unknown. */
    fun reverse(token: String, p: Point, lang: String): Place? {
        if (token.isBlank()) return null
        val url = "https://api.mapbox.com/search/geocode/v6/reverse?longitude=${p.longitude()}&latitude=${p.latitude()}&limit=1&language=$lang&access_token=$token"
        val r = Net.getJson("SEARCH", url)
        val f = r.json?.optJSONArray("features")?.optJSONObject(0) ?: return null
        val pr = f.optJSONObject("properties") ?: return null
        val name = pr.optString("name", "")
        if (name.isEmpty()) return null
        return Place(name, pr.optString("place_formatted", pr.optString("full_address", "")), p)
    }

    /** Returns places, or a Failure with a plain sentence for the user. */
    fun search(token: String, query: String, near: Point?, lang: String): Pair<List<Place>?, Failure?> {
        var url = "https://api.mapbox.com/search/geocode/v6/forward?q=${Net.enc(query)}&limit=10&language=$lang"
        if (near != null) url += "&proximity=${near.longitude()},${near.latitude()}"
        CountryGuard.tl.get()?.let { url += "&country=${it.lowercase()}" }
        url += "&access_token=$token"
        val r = Net.getJson("SEARCH", url)
        if (r.json == null || r.code !in 200..299) {
            return null to Failure(
                when {
                    r.code == 401 -> "Mapbox refused the token. Check it in Settings › 17.2."
                    r.code == -1 -> "No internet connection. Try again."
                    else -> "Search is not available now (HTTP ${r.code})."
                }
            )
        }
        val out = ArrayList<Place>()
        val feats = r.json.optJSONArray("features")
        if (feats != null) for (i in 0 until feats.length()) {
            val f = feats.getJSONObject(i)
            val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            val p = f.optJSONObject("properties") ?: continue
            val name = p.optString("name", "")
            val detail = p.optString("place_formatted", p.optString("full_address", ""))
            if (name.isNotEmpty()) out.add(Place(name, detail, Point.fromLngLat(c.getDouble(0), c.getDouble(1))))
        }
        return out to null
    }

    fun routes(token: String, from: Point, to: Point, lang: String, avoid: Avoid? = null, departAt: String? = null, profile: String = "driving-traffic", via: List<Point> = emptyList()): Pair<List<RouteInfo>?, Failure?> {
        val coords = (listOf(from) + via + listOf(to)).joinToString(";") { "${it.longitude()},${it.latitude()}" }
        val ex = ArrayList<String>()
        if (avoid != null) {
            if (avoid.toll) ex.add("toll")
            if (avoid.ferry) ex.add("ferry")
            if (avoid.motorway) ex.add("motorway")
            if (avoid.unpaved) ex.add("unpaved")
        }
        val url = "https://api.mapbox.com/directions/v5/mapbox/$profile/$coords?" +
            (if (ex.isEmpty()) "" else "exclude=${ex.joinToString(",")}&") +
            (if (departAt.isNullOrEmpty() || profile != "driving-traffic") "" else "depart_at=$departAt&") +
            "alternatives=${via.isEmpty()}&geometries=geojson&overview=full&steps=true&banner_instructions=true" +
            "&voice_instructions=true&voice_units=metric&roundabout_exits=true&annotations=maxspeed,congestion&language=$lang&access_token=$token"
        val r = Net.getJson("ROUTE", url)
        if (r.json == null) {
            return null to Failure(if (r.code == -1) "No internet connection. Try again." else "Routing is not available now (HTTP ${r.code}).")
        }
        if (r.code == 401) return null to Failure("Mapbox refused the token. Check it in Settings › 17.2.")
        val code = r.json.optString("code")
        if (code != "Ok") {
            NovaLog.warn("ROUTE", "Directions code=$code ${r.json.optString("message")}")
            return null to Failure(if (code == "NoRoute") "No driving route was found to this place." else "Routing failed ($code).")
        }
        val arr = r.json.optJSONArray("routes") ?: return null to Failure("No route returned.")
        val out = ArrayList<RouteInfo>()
        for (i in 0 until arr.length()) {
            try {
                parseRoute(arr.getJSONObject(i), true)?.let { out.add(it) }
            } catch (e: Throwable) {
                NovaLog.error("ROUTE", "Could not read route $i", e)
            }
        }
        return out to null
    }

    /** One route object of a Mapbox directions answer. keepRaw keeps its text so it can be sent to another device. */
    fun parseRoute(o: JSONObject, keepRaw: Boolean = false): RouteInfo? {
        val cs = o.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return null
        val pts = ArrayList<Point>(cs.length())
        for (k in 0 until cs.length()) {
            val c = cs.getJSONArray(k)
            pts.add(Point.fromLngLat(c.getDouble(0), c.getDouble(1)))
        }
        val typical = if (o.has("duration_typical")) o.optDouble("duration_typical") else null
        val (ms, cg, inc) = parseAnno(o)
        val r = RouteInfo(pts, o.optDouble("distance"), o.optDouble("duration"), typical, parseSteps(o), ms, cg, inc)
        if (keepRaw) r.raw = o.toString()
        return r
    }

    /**
     * Real roundabout geometry from Mapbox for a short piece of any route (used when another provider
     * gives no road angles): the first roundabout step found between the two points, or null.
     */
    fun roundaboutGeometry(token: String, a: Point, b: Point): Step? {
        if (token.isEmpty()) return null
        return try {
            val url = "https://api.mapbox.com/directions/v5/mapbox/driving/" +
                "${a.longitude()},${a.latitude()};${b.longitude()},${b.latitude()}?" +
                "geometries=geojson&overview=false&steps=true&roundabout_exits=true&access_token=$token"
            val r = Net.getJson("ROUNDABOUT", url)
            val route = r.json?.optJSONArray("routes")?.optJSONObject(0) ?: return null
            parseSteps(route).firstOrNull { it.isRoundabout && it.intersections.size >= 2 }
        } catch (e: Throwable) {
            NovaLog.warn("ROUNDABOUT", "Geometry lookup failed: ${e.message}")
            null
        }
    }

    /**
     * Junction roads along a stretch of any provider's route, from Mapbox map matching (the provider's own
     * steps carry none). Returns every intersection seen on the stretch, or null when the lookup failed.
     */
    fun junctionsAlong(token: String, pts: List<Point>): List<Intersection>? {
        if (token.isEmpty() || pts.size < 2) return null
        return try {
            val coords = pts.joinToString(";") { "%.6f,%.6f".format(java.util.Locale.US, it.longitude(), it.latitude()) }
            val radii = pts.joinToString(";") { "30" }
            val url = "https://api.mapbox.com/matching/v5/mapbox/driving/$coords?geometries=geojson&overview=false&steps=true&tidy=true&radiuses=$radii&access_token=$token"
            val r = Net.getJson("JUNCTION", url)
            val m = r.json?.optJSONArray("matchings") ?: return null
            val out = ArrayList<Intersection>()
            for (i in 0 until m.length()) parseSteps(m.getJSONObject(i)).forEach { out.addAll(it.intersections) }
            out
        } catch (e: Throwable) {
            NovaLog.warn("JUNCTION", "Junction lookup failed: ${e.message}")
            null
        }
    }

    internal fun parseSteps(route: JSONObject): List<Step> {
        val out = ArrayList<Step>()
        val legs = route.optJSONArray("legs") ?: return out
        for (li in 0 until legs.length()) {
            val steps = legs.getJSONObject(li).optJSONArray("steps") ?: continue
            for (si in 0 until steps.length()) {
                val s = steps.getJSONObject(si)
                val m = s.optJSONObject("maneuver") ?: JSONObject()
                val voice = ArrayList<Voice>()
                s.optJSONArray("voiceInstructions")?.let { a ->
                    for (k in 0 until a.length()) {
                        val v = a.getJSONObject(k)
                        voice.add(Voice(v.optDouble("distanceAlongGeometry"), v.optString("announcement")))
                    }
                }
                val banners = ArrayList<Banner>()
                s.optJSONArray("bannerInstructions")?.let { a ->
                    for (k in 0 until a.length()) {
                        val b = a.getJSONObject(k)
                        val prim = b.optJSONObject("primary")
                        val lanes = ArrayList<Lane>()
                        b.optJSONObject("sub")?.optJSONArray("components")?.let { comps ->
                            for (c in 0 until comps.length()) {
                                val comp = comps.getJSONObject(c)
                                if (comp.optString("type") == "lane") {
                                    val d = ArrayList<String>()
                                    comp.optJSONArray("directions")?.let { da -> for (x in 0 until da.length()) d.add(da.getString(x)) }
                                    lanes.add(Lane(d, comp.optBoolean("active"), comp.optString("active_direction", "")))
                                }
                            }
                        }
                        banners.add(
                            Banner(
                                b.optDouble("distanceAlongGeometry"),
                                prim?.optString("text") ?: "",
                                prim?.optString("type") ?: "",
                                prim?.optString("modifier") ?: "",
                                lanes
                            )
                        )
                    }
                }
                val inter = ArrayList<Intersection>()
                var isToll = false
                var isTunnel = false
                s.optJSONArray("intersections")?.let { a ->
                    for (k in 0 until a.length()) {
                        val x = a.getJSONObject(k)
                        var itTunnel = false
                        x.optJSONArray("classes")?.let { cl -> for (q in 0 until cl.length()) { if (cl.optString(q) == "toll") isToll = true; if (cl.optString(q) == "tunnel") { isTunnel = true; itTunnel = true } } }
                        inter.add(
                            Intersection(
                                ints(x.optJSONArray("bearings")),
                                bools(x.optJSONArray("entry")),
                                if (x.has("in")) x.optInt("in") else -1,
                                if (x.has("out")) x.optInt("out") else -1,
                                x.optJSONArray("location")?.optDouble(0, 0.0) ?: 0.0,
                                x.optJSONArray("location")?.optDouble(1, 0.0) ?: 0.0,
                                x.optBoolean("traffic_signal", false), itTunnel
                            )
                        )
                    }
                }
                out.add(
                    Step(
                        s.optDouble("distance"),
                        s.optString("name"),
                        m.optString("type"),
                        m.optString("modifier"),
                        m.optInt("exit", 0),
                        m.optInt("bearing_before", 0),
                        m.optInt("bearing_after", 0),
                        s.optString("driving_side", "right"),
                        voice, banners, inter,
                        s.optString("ref"), isToll, s.optDouble("duration", 0.0), isTunnel
                    )
                )
            }
        }
        return out
    }

    private fun parseAnno(route: JSONObject): Triple<DoubleArray, List<String>, List<Incident>> {
        var ms = DoubleArray(0)
        val cg = ArrayList<String>()
        val inc = ArrayList<Incident>()
        try {
            val leg = route.optJSONArray("legs")?.optJSONObject(0)
            val an = leg?.optJSONObject("annotation")
            an?.optJSONArray("maxspeed")?.let { a ->
                ms = DoubleArray(a.length()) { i ->
                    val o = a.optJSONObject(i)
                    if (o == null || o.optBoolean("unknown") || o.optBoolean("none") || !o.has("speed")) -1.0
                    else if (o.optString("unit") == "mph") o.optDouble("speed") * 1.609344
                    else o.optDouble("speed")
                }
            }
            an?.optJSONArray("congestion")?.let { a -> for (i in 0 until a.length()) cg.add(a.optString(i)) }
            leg?.optJSONArray("incidents")?.let { a ->
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    inc.add(Incident(o.optString("type"), o.optString("description"), o.optInt("geometry_index_start", -1)))
                }
            }
        } catch (e: Throwable) {
            NovaLog.error("ROUTE", "Could not read speed limits or traffic", e)
        }
        return Triple(ms, cg, inc)
    }

    private fun ints(a: JSONArray?): List<Int> {
        val l = ArrayList<Int>()
        if (a != null) for (i in 0 until a.length()) l.add(a.optInt(i))
        return l
    }

    private fun bools(a: JSONArray?): List<Boolean> {
        val l = ArrayList<Boolean>()
        if (a != null) for (i in 0 until a.length()) l.add(a.optBoolean(i))
        return l
    }
}
