package com.nova.navigation

import com.mapbox.geojson.Point
import org.json.JSONArray
import kotlin.math.max
import kotlin.math.min

/**
 * Looks ahead on the route (about 30 minutes of driving) for stopped or heavy traffic, accidents and closures.
 * Sources: the traffic colours and incidents Mapbox put on the route, and TomTom incidents when a TomTom key is set.
 * Pure data work: no screens here. Never throws.
 */
object EarlyWarning {
    /** type: jam, jam_severe, accident, closure. startAlongM is metres along the route. delayS is a rough guess of the time lost. */
    class Problem(val type: String, val startAlongM: Double, val delayS: Double, val source: String, val lenM: Double = 0.0) {
        /** Same problem again (same kind, about the same place), so it is not announced twice. */
        val signature: String get() = "$type:${(startAlongM / 1000.0).toInt()}"
    }

    const val MIN_AHEAD_M = 400.0

    fun lookAheadM(speedMps: Double): Double = (max(speedMps, 14.0) * 1800.0).coerceIn(3000.0, 80000.0)

    fun scan(eng: NavEngine, speedMps: Double, tomtomKey: String): Problem? {
        return try {
            val along = eng.along
            val end = min(eng.totalM, along + lookAheadM(speedMps))
            if (end - along < 1000.0) return null
            val found = ArrayList<Problem>()
            found.addAll(fromRoute(eng, along, end))
            if (tomtomKey.isNotBlank()) found.addAll(fromTomTom(eng, along, end, tomtomKey))
            found.filter { it.startAlongM >= along + MIN_AHEAD_M }.minByOrNull { it.startAlongM }
        } catch (e: Throwable) {
            NovaLog.warn("EARLY", "Scan failed: ${e.javaClass.simpleName} ${e.message}")
            null
        }
    }

    private fun fromRoute(eng: NavEngine, along: Double, end: Double): List<Problem> {
        val out = ArrayList<Problem>()
        val r = eng.route
        val cg = r.congestion
        var runStart = -1.0
        var runLen = 0.0
        var severe = false
        fun finish() {
            if (runStart >= 0 && ((severe && runLen >= 200.0) || runLen >= 600.0)) {
                val vJam = if (severe) 5.0 else 15.0
                val delay = runLen / 1000.0 * (1.0 / vJam - 1.0 / 60.0) * 3600.0
                out.add(Problem(if (severe) "jam_severe" else "jam", runStart, delay, "traffic", runLen))
            }
            runStart = -1.0; runLen = 0.0; severe = false
        }
        for (i in cg.indices) {
            val a = eng.alongOfIndex(i)
            val b = eng.alongOfIndex(i + 1)
            if (b <= along || a >= end) { if (a >= end) { finish(); break }; continue }
            val lv = cg[i]
            if (lv == "heavy" || lv == "severe") {
                if (runStart < 0) runStart = max(a, along)
                runLen += b - max(a, along)
                if (lv == "severe") severe = true
            } else finish()
        }
        finish()
        for (inc in r.incidents) {
            if (inc.startIdx < 0) continue
            val a = eng.alongOfIndex(inc.startIdx)
            if (a < along || a > end) continue
            val t = inc.type.lowercase()
            when {
                t.contains("accident") -> out.add(Problem("accident", a, 600.0, "traffic"))
                t.contains("closure") || t.contains("closed") -> out.add(Problem("closure", a, 900.0, "traffic"))
            }
        }
        return out
    }

    private fun fromTomTom(eng: NavEngine, along: Double, end: Double, key: String): List<Problem> {
        val out = ArrayList<Problem>()
        var s = along
        var guard = 0
        while (s < end && guard++ < 5) {
            val e = min(end, s + 20000.0)
            var minLon = 999.0; var minLat = 999.0; var maxLon = -999.0; var maxLat = -999.0
            var d = s
            while (d <= e) {
                val p = eng.pointAt(d)
                minLon = min(minLon, p.longitude()); maxLon = max(maxLon, p.longitude())
                minLat = min(minLat, p.latitude()); maxLat = max(maxLat, p.latitude())
                d += 500.0
            }
            val pad = 0.004
            val fields = "{incidents{type,geometry{type,coordinates},properties{iconCategory,magnitudeOfDelay,delay,length}}}"
            val url = "https://api.tomtom.com/traffic/services/5/incidentDetails?key=$key" +
                "&bbox=${minLon - pad},${minLat - pad},${maxLon + pad},${maxLat + pad}" +
                "&fields=${Net.enc(fields)}&language=en-GB&timeValidityFilter=present"
            val r = Net.getJson("EARLY", url)
            val arr = r.json?.optJSONArray("incidents")
            if (r.code in 200..299 && arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val pr = o.optJSONObject("properties") ?: continue
                    val cat = pr.optInt("iconCategory", 0)
                    val mag = pr.optInt("magnitudeOfDelay", 0)
                    val delay = pr.optDouble("delay", 0.0)
                    val type = when {
                        cat == 8 -> "closure"
                        cat == 1 && (mag >= 2 || delay >= 300) -> "accident"
                        cat == 6 && (mag >= 3 || delay >= 300) -> "jam"
                        else -> continue
                    }
                    val a = alongOfGeometry(eng, o.optJSONObject("geometry")?.opt("coordinates")) ?: continue
                    if (a < along || a > end) continue
                    out.add(Problem(type, a, if (delay > 0) delay else if (type == "closure") 900.0 else 480.0, "tomtom", pr.optDouble("length", 0.0)))
                }
            } else if (r.code !in 200..299) NovaLog.warn("EARLY", "TomTom incidents HTTP ${r.code}")
            s = e
        }
        return out
    }

    /** Where on the route an incident lies (the first of its points that is on the route), or null when it is on another road. */
    private fun alongOfGeometry(eng: NavEngine, coords: Any?): Double? {
        val pts = ArrayList<Point>()
        try {
            val a = coords as? JSONArray ?: return null
            if (a.length() == 2 && a.opt(0) is Number) pts.add(Point.fromLngLat(a.getDouble(0), a.getDouble(1)))
            else for (i in 0 until a.length()) {
                val c = a.optJSONArray(i) ?: continue
                pts.add(Point.fromLngLat(c.getDouble(0), c.getDouble(1)))
            }
        } catch (_: Throwable) { return null }
        return pts.mapNotNull { eng.alongOf(it, 40.0) }.minOrNull()
    }
}
