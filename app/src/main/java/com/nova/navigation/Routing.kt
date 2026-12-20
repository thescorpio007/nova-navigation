package com.nova.navigation

import com.mapbox.geojson.Point

/** Search and routes with Mapbox (stage 2). Other providers arrive in stage 5. */
object Routing {
    class Place(val name: String, val detail: String, val point: Point)

    class RouteInfo(val points: List<Point>, val distanceM: Double, val durationS: Double, val typicalS: Double?)

    class Failure(val message: String)

    /** Returns places, or a Failure with a plain sentence for the user. */
    fun search(token: String, query: String, near: Point?, lang: String): Pair<List<Place>?, Failure?> {
        var url = "https://api.mapbox.com/search/geocode/v6/forward?q=${Net.enc(query)}&limit=6&language=$lang"
        if (near != null) url += "&proximity=${near.longitude()},${near.latitude()}"
        url += "&access_token=$token"
        val r = Net.getJson("SEARCH", url)
        if (r.json == null || r.code !in 200..299) {
            return null to Failure(
                when {
                    r.code == 401 -> "Mapbox refused the token. Check it in Settings › 2.2."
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

    fun routes(token: String, from: Point, to: Point, lang: String): Pair<List<RouteInfo>?, Failure?> {
        val coords = "${from.longitude()},${from.latitude()};${to.longitude()},${to.latitude()}"
        val url = "https://api.mapbox.com/directions/v5/mapbox/driving-traffic/$coords" +
            "?alternatives=true&geometries=geojson&overview=full&language=$lang&access_token=$token"
        val r = Net.getJson("ROUTE", url)
        if (r.json == null) {
            return null to Failure(if (r.code == -1) "No internet connection. Try again." else "Routing is not available now (HTTP ${r.code}).")
        }
        if (r.code == 401) return null to Failure("Mapbox refused the token. Check it in Settings › 2.2.")
        val code = r.json.optString("code")
        if (code != "Ok") {
            NovaLog.warn("ROUTE", "Directions code=$code ${r.json.optString("message")}")
            return null to Failure(if (code == "NoRoute") "No driving route was found to this place." else "Routing failed ($code).")
        }
        val arr = r.json.optJSONArray("routes") ?: return null to Failure("No route returned.")
        val out = ArrayList<RouteInfo>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val cs = o.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            val pts = ArrayList<Point>(cs.length())
            for (k in 0 until cs.length()) {
                val c = cs.getJSONArray(k)
                pts.add(Point.fromLngLat(c.getDouble(0), c.getDouble(1)))
            }
            val typical = if (o.has("duration_typical")) o.optDouble("duration_typical") else null
            out.add(RouteInfo(pts, o.optDouble("distance"), o.optDouble("duration"), typical))
        }
        return out to null
    }
}
