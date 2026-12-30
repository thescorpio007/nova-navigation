package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Build 211: a short sheet of live facts that Nova fetches itself and gives to the assistant, so it answers from facts and not from memory.
 * Weather: Open-Meteo (no key). Traffic and accidents: TomTom (the key already saved in Settings 17). Prayer times: calculated in Nova.
 * Every fact carries its source and its time. A fact that could not be fetched is written as "not available". Nothing here is a guess.
 */
object LiveFacts {
    private class Cached(val atMs: Long, val text: String?)
    private val cache = HashMap<String, Cached>()

    private fun cached(key: String, maxAgeMs: Long = 5 * 60_000L, make: () -> String?): String? {
        val now = System.currentTimeMillis()
        synchronized(cache) { cache[key]?.let { if (now - it.atMs < maxAgeMs) return it.text } }
        val v = make()
        synchronized(cache) { cache[key] = Cached(now, v) }
        return v
    }

    private fun hm(ms: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

    private fun wmo(code: Int): String = when (code) {
        0 -> "clear"; 1, 2 -> "mostly clear"; 3 -> "cloudy"; 45, 48 -> "fog"
        51, 53, 55, 56, 57 -> "drizzle"; 61, 63, 65, 66, 67, 80, 81, 82 -> "rain"
        71, 73, 75, 77, 85, 86 -> "snow"; 95, 96, 99 -> "thunderstorm"; else -> "weather code $code"
    }

    fun weather(lat: Double, lon: Double): String? = cached("w%.2f,%.2f".format(Locale.US, lat, lon)) {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f".format(Locale.US, lat, lon) +
            "&current=temperature_2m,weather_code,wind_speed_10m,visibility&timezone=auto"
        val r = Net.getJson("LIVE", url)
        val cur = r.json?.optJSONObject("current")
        if (r.code !in 200..299 || cur == null) null
        else {
            val vis = cur.optDouble("visibility", -1.0)
            "%.0f°C, %s, wind %.0f km/h".format(Locale.US, cur.optDouble("temperature_2m"), wmo(cur.optInt("weather_code", -1)), cur.optDouble("wind_speed_10m")) +
                (if (vis in 0.0..2000.0) ", visibility %.0f m".format(Locale.US, vis) else "")
        }
    }

    /** Speed now against the free-flow speed on the road at this point (TomTom). */
    fun flow(c: Context, lat: Double, lon: Double): String? = cached("f%.3f,%.3f".format(Locale.US, lat, lon)) {
        if (Prefs.tomtomKey(c).isEmpty()) null
        else Keys.withKeys(c, Prefs.TOMTOM) { k ->
            val url = "https://api.tomtom.com/traffic/services/4/flowSegmentData/absolute/10/json?point=%.5f,%.5f&key=%s".format(Locale.US, lat, lon, k)
            val r = Net.getJson("LIVE", url)
            val d = r.json?.optJSONObject("flowSegmentData")
            if (r.code in 200..299 && d != null) {
                val cur = d.optDouble("currentSpeed"); val free = d.optDouble("freeFlowSpeed")
                val ct = d.optDouble("currentTravelTime"); val ft = d.optDouble("freeFlowTravelTime")
                val line = if (free > 0 && cur >= 0) "traffic here %.0f km/h, free flow %.0f km/h".format(Locale.US, cur, free) +
                    (if (ct > ft + 30) ", about %.0f min slower".format(Locale.US, (ct - ft) / 60.0) else ", no big delay") else null
                line to null
            } else null to Routing.Failure("HTTP ${r.code}")
        }.first
    }

    /** Accidents, closures and heavy jams near a point (TomTom incidents, small box). */
    fun incidents(c: Context, lat: Double, lon: Double, pad: Double = 0.12): String? = cached("i%.2f,%.2f,%.2f".format(Locale.US, lat, lon, pad)) {
        if (Prefs.tomtomKey(c).isEmpty()) null
        else Keys.withKeys(c, Prefs.TOMTOM) { k ->
            val fields = "{incidents{properties{iconCategory,magnitudeOfDelay,delay,from,to,roadNumbers}}}"
            val url = "https://api.tomtom.com/traffic/services/5/incidentDetails?key=$k" +
                "&bbox=${lon - pad},${lat - pad},${lon + pad},${lat + pad}&fields=${Net.enc(fields)}&language=en-GB&timeValidityFilter=present"
            val r = Net.getJson("LIVE", url)
            val arr = r.json?.optJSONArray("incidents")
            if (r.code in 200..299 && arr != null) {
                var acc = 0; var clo = 0; var jam = 0
                val roads = LinkedHashSet<String>()
                for (i in 0 until arr.length()) {
                    val pr = arr.optJSONObject(i)?.optJSONObject("properties") ?: continue
                    val cat = pr.optInt("iconCategory", 0); val mag = pr.optInt("magnitudeOfDelay", 0)
                    val hit = when { cat == 8 -> { clo++; true }; cat == 1 -> { acc++; true }; cat == 6 && mag >= 3 -> { jam++; true }; else -> false }
                    if (hit) pr.optJSONArray("roadNumbers")?.let { ra -> if (ra.length() > 0 && roads.size < 4) roads.add(ra.optString(0)) }
                }
                val s = if (acc + clo + jam == 0) "no accident, closure or heavy jam reported within about ${(pad * 111).toInt()} km"
                else "reported within about ${(pad * 111).toInt()} km: $acc accident(s), $clo closure(s), $jam heavy jam(s)" + (if (roads.isNotEmpty()) " (roads " + roads.joinToString(", ") + ")" else "")
                s to null
            } else null to Routing.Failure("HTTP ${r.code}")
        }.first
    }

    /** One line for the trip plan card: weather at the destination and the delay the route provider reports. */
    fun tripLine(c: Context, r: Routing.RouteInfo, dest: Routing.Place): String? {
        val parts = ArrayList<String>()
        weather(dest.point.latitude(), dest.point.longitude())?.let { parts.add(T.t("Weather at the destination") + ": " + it + " (Open-Meteo, " + hm(System.currentTimeMillis()) + ")") }
        val typ = r.typicalS
        if (typ != null && typ > 0) {
            val d = Math.round((r.durationS - typ) / 60.0).toInt()
            parts.add(T.t("Traffic on the route") + ": " + (if (d >= 3) "+$d " + T.t("min") + " " + T.t("slower than usual") else T.t("no big delay")) + " (" + T.t("route provider") + ")")
        }
        return if (parts.isEmpty()) null else parts.joinToString("\n")
    }

    private val wantWords = Regex("(traffic|jam|accident|crash|closure|closed road|delay|congestion|weather|rain|fog|storm|wind|hot|temperature|dust|visibility|prayer time|adhan|azan|prayer|صلاة|أذان|اذان|زحمة|ازدحام|حادث|طقس|مطر|ضباب|حرارة|trafic|embouteillage|accident|météo|pluie|brouillard|prière)", RegexOption.IGNORE_CASE)

    fun wants(q: String) = wantWords.containsMatchIn(q)

    /** The sheet for a question: facts about where the person is now (and the route destination when a trip is planned). Blocking. */
    fun sheet(c: Context): String? {
        val loc = LocationHub.lastLoc ?: return null
        val lat = loc.latitude; val lon = loc.longitude
        val now = System.currentTimeMillis()
        val sb = StringBuilder()
        sb.append("LIVE FACTS (fetched by Nova at ").append(hm(now)).append("; answer ONLY from these for live questions and name the source; if a fact is missing say it is not available):\n")
        sb.append("- Weather now at the current position: ").append(weather(lat, lon)?.plus(" (source Open-Meteo)") ?: "not available").append("\n")
        sb.append("- Traffic: ").append(flow(c, lat, lon)?.plus(" (source TomTom)") ?: "not available").append("\n")
        sb.append("- Incidents: ").append(incidents(c, lat, lon)?.plus(" (source TomTom)") ?: "not available").append("\n")
        val pr = PrayerTimes.day(lat, lon, now)
        if (pr.isNotEmpty()) sb.append("- Prayer times today, calculated by Nova (UAE angles, a few minutes may differ from the official table): ")
            .append(pr.joinToString(", ") { it.name + " " + hm(it.atMs) }).append("\n")
        TripPlan.last?.let { p ->
            weather(p.dest.point.latitude(), p.dest.point.longitude())?.let { sb.append("- Weather at the planned destination ${p.dest.name}: $it (source Open-Meteo)\n") }
        }
        return sb.toString()
    }
}
