package com.nova.navigation

import com.mapbox.geojson.Point
import org.json.JSONObject

/** OpenStreetMap: Photon search and the public OSRM router. No key. No live traffic, no speed limits. */
object OsmApi {
    fun search(q: String, near: Point?, lang: String): Pair<List<Routing.Place>?, Routing.Failure?> {
        var url = "https://photon.komoot.io/api/?q=${Net.enc(q)}&limit=15"
        if (lang == "en" || lang == "fr") url += "&lang=$lang"
        if (near != null) url += "&lat=${near.latitude()}&lon=${near.longitude()}"
        val r = Net.getJson("SEARCH", url)
        if (r.json == null || r.code !in 200..299) return null to Routing.Failure(Providers.httpMessage("OpenStreetMap", r.code))
        val out = ArrayList<Routing.Place>()
        val feats = r.json.optJSONArray("features")
        if (feats != null) for (i in 0 until feats.length()) {
            val f = feats.getJSONObject(i)
            val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
            val p = f.optJSONObject("properties") ?: continue
            val name = p.optString("name", p.optString("street", ""))
            if (name.isEmpty()) continue
            val only = CountryGuard.tl.get()
            if (only != null && p.optString("countrycode", "").let { it.isNotEmpty() && !it.equals(only, true) }) continue
            val detail = listOf("street", "city", "state", "country").map { p.optString(it, "") }
                .filter { it.isNotEmpty() && it != name }.joinToString(", ")
            out.add(Routing.Place(name, detail, Point.fromLngLat(c.getDouble(0), c.getDouble(1))))
        }
        return out to null
    }

    fun routes(from: Point, to: Point, lang: String, avoid: Avoid? = null, via: List<Point> = emptyList()): Pair<List<Routing.RouteInfo>?, Routing.Failure?> {
        val coords = (listOf(from) + via + listOf(to)).joinToString(";") { "${it.longitude()},${it.latitude()}" }
        val url = "https://router.project-osrm.org/route/v1/driving/$coords" +
            "?alternatives=${via.isEmpty()}&geometries=geojson&overview=full&steps=true"
        val ex = ArrayList<String>()
        if (avoid != null) {
            if (avoid.toll) ex.add("toll")
            if (avoid.motorway) ex.add("motorway")
            if (avoid.ferry) ex.add("ferry")
        }
        // the public OSRM server refuses the exclude option (HTTP 400), so it is not sent at all
        if (ex.isNotEmpty()) NovaLog.info("ROUTE", "OpenStreetMap cannot avoid ${ex.joinToString(", ")}; routing without it")
        val r = Net.getJson("ROUTE", url)
        val rj = r.json ?: return null to Routing.Failure(Providers.httpMessage("OpenStreetMap", r.code))
        if (rj.optString("code") != "Ok") {
            return null to Routing.Failure(if (rj.optString("code") == "NoRoute") "No driving route was found to this place." else "OpenStreetMap routing failed.")
        }
        val arr = rj.optJSONArray("routes") ?: return null to Routing.Failure("No route returned.")
        val out = ArrayList<Routing.RouteInfo>()
        for (i in 0 until arr.length()) {
            try {
                val o: JSONObject = arr.getJSONObject(i)
                val cs = o.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
                val pts = ArrayList<Point>(cs.length())
                for (k in 0 until cs.length()) {
                    val c = cs.getJSONArray(k)
                    pts.add(Point.fromLngLat(c.getDouble(0), c.getDouble(1)))
                }
                val steps = Instr.fill(Routing.parseSteps(o), lang)
                out.add(Routing.RouteInfo(pts, o.optDouble("distance"), o.optDouble("duration"), null, steps))
            } catch (e: Throwable) {
                NovaLog.error("ROUTE", "Could not read OpenStreetMap route $i", e)
            }
        }
        return out to null
    }
}
