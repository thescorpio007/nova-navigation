package com.nova.navigation

import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject

/** Google Places (New) search and the Routes API. Needs Places API and Routes API enabled for the key. */
object GoogleApi {
    private fun headers(key: String, mask: String) = mapOf("X-Goog-Api-Key" to key, "X-Goog-FieldMask" to mask)

    fun search(key: String, q: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
        val only = CountryGuard.tl.get()
        val body = JSONObject().put("textQuery", q).put("languageCode", lang).put("pageSize", 15)
        if (only != null) body.put("regionCode", only)
        if (near != null) {
            body.put("locationBias", JSONObject().put("circle", JSONObject()
                .put("center", JSONObject().put("latitude", near.latitude()).put("longitude", near.longitude()))
                .put("radius", 50000.0)))
        }
        val r = Net.postJson("SEARCH", "https://places.googleapis.com/v1/places:searchText",
            headers(key, "places.displayName,places.formattedAddress,places.location,places.addressComponents"), body.toString())
        if (r.json == null || r.code !in 200..299) return null to Routing.Failure(Providers.httpMessage("Google", r.code))
        val out = ArrayList<Routing.Place>()
        val a = r.json.optJSONArray("places")
        if (a != null) for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val loc = o.optJSONObject("location") ?: continue
            val name = o.optJSONObject("displayName")?.optString("text", "") ?: ""
            if (name.isEmpty()) continue
            if (only != null) {
                val comps = o.optJSONArray("addressComponents")
                var cc = ""
                if (comps != null) for (k in 0 until comps.length()) {
                    val cmp = comps.getJSONObject(k); val ty = cmp.optJSONArray("types")
                    if (ty != null && (0 until ty.length()).any { ty.getString(it) == "country" }) cc = cmp.optString("shortText", "")
                }
                if (cc.isNotEmpty() && !cc.equals(only, true)) continue
            }
            out.add(Routing.Place(name, o.optString("formattedAddress", ""), Point.fromLngLat(loc.getDouble("longitude"), loc.getDouble("latitude"))))
        }
        return out to null
    }

    private fun ll(p: Point) = JSONObject().put("location", JSONObject().put("latLng",
        JSONObject().put("latitude", p.latitude()).put("longitude", p.longitude())))

    fun routes(key: String, from: Point, to: Point, lang: String, avoid: Avoid? = null, via: List<Point> = emptyList()): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val body = JSONObject()
            .put("origin", ll(from)).put("destination", ll(to))
            .put("travelMode", "DRIVE").put("routingPreference", "TRAFFIC_AWARE")
            .put("computeAlternativeRoutes", via.isEmpty()).put("languageCode", lang).put("units", "METRIC")
            .put("extraComputations", JSONArray().put("TRAFFIC_ON_POLYLINE"))
        if (via.isNotEmpty()) body.put("intermediates", JSONArray().apply { via.forEach { put(ll(it)) } })
        if (avoid != null && (avoid.toll || avoid.ferry || avoid.motorway)) {
            body.put("routeModifiers", JSONObject().put("avoidTolls", avoid.toll).put("avoidHighways", avoid.motorway).put("avoidFerries", avoid.ferry))
        }
        val mask = "routes.duration,routes.staticDuration,routes.distanceMeters,routes.polyline.encodedPolyline," +
            "routes.legs.steps.distanceMeters,routes.legs.steps.navigationInstruction," +
            "routes.legs.steps.startLocation,routes.legs.steps.endLocation,routes.travelAdvisory.speedReadingIntervals"
        val r = Net.postJson("ROUTE", "https://routes.googleapis.com/directions/v2:computeRoutes", headers(key, mask), body.toString())
        if (r.json == null || r.code !in 200..299) return null to Routing.Failure(Providers.httpMessage("Google", r.code))
        val arr = r.json.optJSONArray("routes") ?: return null to Routing.Failure("No driving route was found to this place.")
        val out = ArrayList<Routing.RouteInfo>()
        for (i in 0 until arr.length()) {
            try { parse(arr.getJSONObject(i), lang)?.let { out.add(it) } }
            catch (e: Throwable) { NovaLog.error("ROUTE", "Could not read Google route $i", e) }
        }
        return out to null
    }

    private fun secs(s: String): Double = s.trimEnd('s').toDoubleOrNull() ?: 0.0

    private fun parse(o: JSONObject, lang: String): Routing.RouteInfo? {
        val pts = decode(o.optJSONObject("polyline")?.optString("encodedPolyline", "") ?: "")
        if (pts.size < 2) return null
        val cg = MutableList(pts.size - 1) { "low" }
        o.optJSONObject("travelAdvisory")?.optJSONArray("speedReadingIntervals")?.let { a ->
            for (i in 0 until a.length()) {
                val x = a.getJSONObject(i)
                val level = when (x.optString("speed")) { "SLOW" -> "moderate"; "TRAFFIC_JAM" -> "heavy"; else -> null } ?: continue
                val s = x.optInt("startPolylinePointIndex", 0).coerceIn(0, cg.size)
                val e = x.optInt("endPolylinePointIndex", 0).coerceIn(0, cg.size)
                for (k in s until e) cg[k] = level
            }
        }
        val steps = ArrayList<Routing.Step>()
        val texts = ArrayList<String>()
        var prevBearing = 0
        val gs = JSONArray().also { all ->
            o.optJSONArray("legs")?.let { ls -> for (li in 0 until ls.length()) ls.getJSONObject(li).optJSONArray("steps")?.let { st -> for (k in 0 until st.length()) all.put(st.get(k)) } }
        }
        if (gs != null) for (i in 0 until gs.length()) {
            val s = gs.getJSONObject(i)
            val ni = s.optJSONObject("navigationInstruction")
            val man = ni?.optString("maneuver", "") ?: ""
            val text = ni?.optString("instructions", "") ?: ""
            val (type, mod) = if (i == 0 && man.isEmpty()) "depart" to "" else mapManeuver(man)
            val a = s.optJSONObject("startLocation")?.optJSONObject("latLng")
            val b = s.optJSONObject("endLocation")?.optJSONObject("latLng")
            val after = if (a != null && b != null)
                NavEngine.bearing(Point.fromLngLat(a.getDouble("longitude"), a.getDouble("latitude")),
                    Point.fromLngLat(b.getDouble("longitude"), b.getDouble("latitude"))).toInt() else prevBearing
            val exit = if (type == "roundabout") Regex("[0-9]+").find(text)?.value?.toIntOrNull() ?: 0 else 0
            steps.add(Routing.Step(s.optDouble("distanceMeters"), "", type, mod, exit, prevBearing, after, "right",
                emptyList(), emptyList(), emptyList()))
            texts.add(text)
            prevBearing = after
        }
        steps.add(Routing.Step(0.0, "", "arrive", "", 0, prevBearing, prevBearing, "right", emptyList(), emptyList(), emptyList()))
        texts.add("")
        val dist = o.optDouble("distanceMeters")
        return Routing.RouteInfo(pts, dist, secs(o.optString("duration")), o.optString("staticDuration").takeIf { it.isNotEmpty() }?.let { secs(it) },
            Instr.fill(steps, lang, texts), DoubleArray(0), cg)
    }

    private fun mapManeuver(m: String): Pair<String, String> = when {
        m.startsWith("ROUNDABOUT") -> "roundabout" to (if (m.endsWith("LEFT")) "left" else "right")
        m.startsWith("UTURN") -> "turn" to "uturn"
        m == "TURN_SHARP_LEFT" -> "turn" to "sharp left"
        m == "TURN_SHARP_RIGHT" -> "turn" to "sharp right"
        m == "TURN_SLIGHT_LEFT" || m == "FORK_LEFT" || m == "KEEP_LEFT" -> "turn" to "slight left"
        m == "TURN_SLIGHT_RIGHT" || m == "FORK_RIGHT" || m == "KEEP_RIGHT" -> "turn" to "slight right"
        m == "RAMP_LEFT" -> "on ramp" to "left"
        m == "RAMP_RIGHT" -> "on ramp" to "right"
        m == "TURN_LEFT" -> "turn" to "left"
        m == "TURN_RIGHT" -> "turn" to "right"
        else -> "continue" to "straight"
    }

    /** Standard encoded polyline, 5 decimals. */
    private fun decode(s: String): List<Point> {
        val out = ArrayList<Point>()
        var i = 0
        var lat = 0
        var lng = 0
        while (i < s.length) {
            for (axis in 0..1) {
                var shift = 0
                var result = 0
                var b: Int
                do {
                    b = s[i++].code - 63
                    result = result or ((b and 0x1f) shl shift)
                    shift += 5
                } while (b >= 0x20 && i < s.length)
                val d = if (result and 1 != 0) (result shr 1).inv() else result shr 1
                if (axis == 0) lat += d else lng += d
            }
            out.add(Point.fromLngLat(lng / 1e5, lat / 1e5))
        }
        return out
    }
}
