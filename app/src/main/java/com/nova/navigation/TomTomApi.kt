package com.nova.navigation

import com.mapbox.geojson.Point
import org.json.JSONObject

/** TomTom Search and Routing. Gives live traffic; speed limits are not requested. */
object TomTomApi {
    private fun tl(lang: String) = when (lang) { "ar" -> "ar"; "fr" -> "fr-FR"; else -> "en-GB" }

    fun search(key: String, q: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
        var url = "https://api.tomtom.com/search/2/search/${Net.enc(q)}.json?key=$key&limit=15&language=${tl(lang)}"
        if (near != null) url += "&lat=${near.latitude()}&lon=${near.longitude()}"
        CountryGuard.tl.get()?.let { url += "&countrySet=$it" }
        val r = Net.getJson("SEARCH", url)
        if (r.json == null || r.code !in 200..299) return null to Routing.Failure(Providers.httpMessage("TomTom", r.code))
        val out = ArrayList<Routing.Place>()
        val a = r.json.optJSONArray("results")
        if (a != null) for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val pos = o.optJSONObject("position") ?: continue
            val addr = o.optJSONObject("address")?.optString("freeformAddress", "") ?: ""
            val poi = o.optJSONObject("poi")?.optString("name", "") ?: ""
            val name = if (poi.isNotEmpty()) poi else addr.substringBefore(",")
            if (name.isEmpty()) continue
            out.add(Routing.Place(name, if (poi.isNotEmpty()) addr else addr.substringAfter(",", "").trim(),
                Point.fromLngLat(pos.getDouble("lon"), pos.getDouble("lat"))))
        }
        return out to null
    }

    fun routes(key: String, from: Point, to: Point, lang: String, avoid: Avoid? = null, via: List<Point> = emptyList()): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val url = "https://api.tomtom.com/routing/1/calculateRoute/" +
            (listOf(from) + via + listOf(to)).joinToString(":") { "${it.latitude()},${it.longitude()}" } + "/json" +
            "?key=$key&traffic=true&maxAlternatives=${if (via.isEmpty()) 2 else 0}&routeType=fastest&travelMode=car&instructionsType=coded" +
            "&language=${tl(lang)}&sectionType=traffic&sectionType=lanes&sectionType=tunnel&computeTravelTimeFor=all"
        var u = url
        if (avoid != null) {
            if (avoid.toll) u += "&avoid=tollRoads"
            if (avoid.ferry) u += "&avoid=ferries"
            if (avoid.motorway) u += "&avoid=motorways"
            if (avoid.unpaved) u += "&avoid=unpavedRoads"
        }
        val r = Net.getJson("ROUTE", u)
        if (r.json == null || r.code !in 200..299) return null to Routing.Failure(Providers.httpMessage("TomTom", r.code))
        val arr = r.json.optJSONArray("routes") ?: return null to Routing.Failure("No route returned.")
        val out = ArrayList<Routing.RouteInfo>()
        for (i in 0 until arr.length()) {
            try { parse(arr.getJSONObject(i), lang)?.let { out.add(it) } }
            catch (e: Throwable) { NovaLog.error("ROUTE", "Could not read TomTom route $i", e) }
        }
        return out to null
    }

    private fun parse(o: JSONObject, lang: String): Routing.RouteInfo? {
        val pts = ArrayList<Point>()
        val legs = o.optJSONArray("legs") ?: return null
        for (l in 0 until legs.length()) {
            val p = legs.getJSONObject(l).optJSONArray("points") ?: continue
            for (k in 0 until p.length()) {
                if (l > 0 && k == 0) continue
                val q = p.getJSONObject(k)
                pts.add(Point.fromLngLat(q.getDouble("longitude"), q.getDouble("latitude")))
            }
        }
        if (pts.size < 2) return null
        val sum = o.optJSONObject("summary") ?: JSONObject()
        val total = sum.optDouble("lengthInMeters")
        val typical = when {
            sum.has("historicTrafficTravelTimeInSeconds") -> sum.optDouble("historicTrafficTravelTimeInSeconds")
            sum.has("noTrafficTravelTimeInSeconds") -> sum.optDouble("noTrafficTravelTimeInSeconds")
            else -> null
        }

        // traffic per segment
        val cg = MutableList(pts.size - 1) { "low" }
        o.optJSONArray("sections")?.let { a ->
            for (i in 0 until a.length()) {
                val s = a.getJSONObject(i)
                if (s.optString("sectionType") != "TRAFFIC") continue
                val level = when (s.optString("simpleCategory")) {
                    "ROAD_CLOSURE" -> "severe"
                    "JAM" -> if (s.optInt("magnitudeOfDelay") >= 3) "heavy" else "moderate"
                    else -> null
                } ?: continue
                val from = s.optInt("startPointIndex").coerceIn(0, cg.size)
                val to = s.optInt("endPointIndex").coerceIn(0, cg.size)
                for (k in from until to) cg[k] = level
            }
        }

        // lanes along the route (sectionType=lanes): left to right, with the direction(s) of each lane and the one to follow
        val laneSecs = ArrayList<Routing.LaneSec>()
        o.optJSONArray("sections")?.let { a ->
            for (i in 0 until a.length()) {
                try {
                    val sec = a.getJSONObject(i)
                    if (!sec.optString("sectionType").equals("LANES", true)) continue
                    val la = sec.optJSONArray("lanes") ?: continue
                    val list = ArrayList<Routing.Lane>()
                    for (k in 0 until la.length()) {
                        val ln = la.getJSONObject(k)
                        val ds = ln.optJSONArray("directions")
                        val dirs = ArrayList<String>()
                        if (ds != null) for (q in 0 until ds.length()) dirs.add(Lanes.dir(ds.optString(q)))
                        val follow = ln.optString("follow", "")
                        list.add(Routing.Lane(dirs.ifEmpty { listOf("straight") }, follow.isNotEmpty(), if (follow.isNotEmpty()) Lanes.dir(follow) else ""))
                    }
                    if (list.isEmpty()) continue
                    val sp = sec.optInt("startPointIndex").coerceIn(0, pts.size - 1)
                    val ep = sec.optInt("endPointIndex").coerceIn(0, pts.size - 1)
                    laneSecs.add(Routing.LaneSec(pts[sp], pts[ep], list))
                } catch (_: Throwable) {}
            }
        }
        NovaLog.info("ROUTE", "TomTom lane sections: ${laneSecs.size}")
        // build 84: tunnel stretches (sectionType=tunnel) as point index ranges
        val tunIdx = ArrayList<IntArray>()
        o.optJSONArray("sections")?.let { a ->
            for (i in 0 until a.length()) {
                val sec = a.optJSONObject(i) ?: continue
                if (!sec.optString("sectionType").equals("TUNNEL", true)) continue
                tunIdx.add(intArrayOf(sec.optInt("startPointIndex").coerceIn(0, pts.size - 1), sec.optInt("endPointIndex").coerceIn(0, pts.size - 1)))
            }
        }
        if (tunIdx.isNotEmpty()) NovaLog.info("ROUTE", "TomTom tunnel sections: ${tunIdx.size}")

        // steps from the coded instructions
        class Ins(val offset: Double, val idx: Int, val street: String, val maneuver: String, val exit: Int, val side: String, val ref: String = "")
        val ins = ArrayList<Ins>()
        o.optJSONObject("guidance")?.optJSONArray("instructions")?.let { a ->
            for (i in 0 until a.length()) {
                val x = a.getJSONObject(i)
                ins.add(Ins(x.optDouble("routeOffsetInMeters"), x.optInt("pointIndex"), x.optString("street", ""),
                    x.optString("maneuver", ""), x.optInt("roundaboutExitNumber", 0), x.optString("drivingSide", "RIGHT"),
                    x.optJSONArray("roadNumbers")?.optString(0, "").orEmpty()))
            }
        }
        val steps = ArrayList<Routing.Step>()
        if (ins.isEmpty()) {
            steps.add(Routing.Step(total, "", "depart", "", 0, 0, 0, "right", emptyList(), emptyList(), emptyList()))
        } else {
            for (i in ins.indices) {
                val x = ins[i]
                val end = if (i + 1 < ins.size) ins[i + 1].offset else total
                val (type, mod) = mapManeuver(x.maneuver)
                val pi = x.idx.coerceIn(0, pts.size - 1)
                val before = NavEngine.bearing(pts[maxOf(0, pi - 1)], pts[pi]).toInt()
                val after = NavEngine.bearing(pts[pi], pts[minOf(pts.size - 1, pi + 1)]).toInt()
                steps.add(Routing.Step(maxOf(0.0, end - x.offset), x.street, type, mod, x.exit, before, after,
                    x.side.lowercase(), emptyList(), emptyList(), emptyList(), x.ref))
            }
        }
        return Routing.RouteInfo(pts, total, sum.optDouble("travelTimeInSeconds"), typical, Instr.fill(steps, lang), DoubleArray(0), cg, emptyList(), laneSecs).also { it.tunnelIdx = tunIdx }
    }

    private fun mapManeuver(m: String): Pair<String, String> = when {
        m.startsWith("ARRIVE") -> "arrive" to ""
        m.startsWith("DEPART") -> "depart" to ""
        m.contains("ROUNDABOUT") -> "roundabout" to (if (m.contains("LEFT")) "left" else "right")
        m.contains("UTURN") || m.contains("U_TURN") -> "turn" to "uturn"
        m.contains("SHARP_LEFT") -> "turn" to "sharp left"
        m.contains("SHARP_RIGHT") -> "turn" to "sharp right"
        m.contains("BEAR_LEFT") || m.contains("KEEP_LEFT") -> "turn" to "slight left"
        m.contains("BEAR_RIGHT") || m.contains("KEEP_RIGHT") -> "turn" to "slight right"
        m.contains("LEFT") -> "turn" to "left"
        m.contains("RIGHT") -> "turn" to "right"
        else -> "continue" to "straight"
    }
}
