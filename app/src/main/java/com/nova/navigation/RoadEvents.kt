package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONArray
import kotlin.math.max
import kotlin.math.min

/**
 * Road events (build 79): jams and slow traffic from every provider that has data, as one list.
 * TomTom: traffic incidents (needs a TomTom key). Mapbox and Google: the traffic colours of the route being driven
 * (Google only gives slow / jam levels, no incident list). No Waze data. Pure data work; never throws.
 */
object RoadEvents {
    /** The route being driven, set by NavSession; null when no trip runs. */
    @Volatile var engine: NavEngine? = null

    const val TOMTOM = "TomTom"
    const val MAPBOX = "Mapbox"
    const val GOOGLE = "Google"
    val sourcesAll = listOf(TOMTOM, MAPBOX, GOOGLE)
    val typesAll = listOf("jam", "slow", "accident", "closed", "works")
    fun typeTitle(t: String) = when (t) { "jam" -> "Jams"; "accident" -> "Accidents"; "closed" -> "Closures"; "works" -> "Roadworks"; else -> "Slow traffic" }
    fun typeEmoji(t: String) = when (t) { "jam" -> "🔴"; "accident" -> "💥"; "closed" -> "⛔"; "works" -> "🚧"; else -> "🟠" }

    class Event(val type: String, val lat: Double, val lon: Double, val road: String, var delayS: Double, var lengthM: Double,
                var severity: Int, val sources: LinkedHashSet<String>) {
        /** Metres ahead on the route being driven; null when the event is off the route. */
        var aheadM: Double? = null
        var distM: Double = 0.0
    }

    class Result(val events: List<Event>, val notes: List<String>, val at: Long = System.currentTimeMillis())

    @Volatile var last: Result? = null

    private fun dist(a: Point, lat: Double, lon: Double): Double = Routing.distM(a, Point.fromLngLat(lon, lat))

    /** Blocking: call from a thread. All sources, then merged or not as set by the person. */
    fun collect(c: Context, me: Point?): Result {
        val notes = ArrayList<String>()
        val all = ArrayList<Event>()
        val eng = engine
        try {
            val key = Prefs.tomtomKey(c)
            if (key.isBlank()) notes.add("TomTom: no key set")
            else {
                val l = try { fromTomTom(key, eng, me) } catch (e: Throwable) { NovaLog.warn("EVENTS", "TomTom failed: ${e.message}"); null }
                if (l == null) notes.add("TomTom: not available now") else { all.addAll(l); notes.add("TomTom: ${l.size}") }
            }
        } catch (_: Throwable) {}
        if (eng == null) {
            notes.add("Mapbox: shown while a trip runs")
            notes.add("Google: shown while a trip runs")
        } else {
            val prov = eng.route.provider
            val l = try { fromRoute(eng) } catch (e: Throwable) { NovaLog.warn("EVENTS", "Route traffic failed: ${e.message}"); emptyList() }
            val name = when (prov) { Prefs.GOOGLE -> GOOGLE; Prefs.MAPBOX -> MAPBOX; else -> "" }
            if (name.isEmpty()) notes.add("Route traffic: this route has no traffic colours")
            else {
                l.forEach { it.sources.add(name) }
                all.addAll(l); notes.add("$name: ${l.size}")
                notes.add((if (name == MAPBOX) GOOGLE else MAPBOX) + ": only when the trip route comes from it")
            }
        }
        if (me != null) for (e in all) e.distM = dist(me, e.lat, e.lon)
        val out = if (Prefs.reMerge(c)) merge(all) else all
        out.sortWith(compareBy<Event> { if (it.aheadM == null) 1 else 0 }.thenBy { it.aheadM ?: it.distM })
        val r = Result(out, notes)
        last = r
        return r
    }

    /** Same kind within about 150 m of each other's start: one row with both sources. */
    private fun merge(l: List<Event>): ArrayList<Event> {
        val out = ArrayList<Event>()
        for (e in l) {
            val m = out.firstOrNull { it.type == e.type && Routing.distM(Point.fromLngLat(it.lon, it.lat), Point.fromLngLat(e.lon, e.lat)) < 150.0 }
            if (m == null) out.add(e) else {
                m.sources.addAll(e.sources)
                m.delayS = max(m.delayS, e.delayS); m.lengthM = max(m.lengthM, e.lengthM); m.severity = max(m.severity, e.severity)
                if (m.aheadM == null) m.aheadM = e.aheadM
            }
        }
        return out
    }

    private fun roadAt(eng: NavEngine, along: Double): String {
        var acc = 0.0
        for (s in eng.route.steps) {
            acc += s.distance
            if (acc >= along) return listOf(s.ref, s.name).filter { it.isNotEmpty() }.distinct().joinToString(" - ")
        }
        return ""
    }

    private fun fromRoute(eng: NavEngine): List<Event> {
        val out = ArrayList<Event>()
        val cg = eng.route.congestion
        val along = eng.along
        var level = ""; var a0 = 0.0; var a1 = 0.0
        fun finish() {
            if (level.isNotEmpty() && a1 > along && a1 - a0 >= 200.0) {
                val sev = when (level) { "moderate" -> 1; "heavy" -> 2; else -> 3 }
                val v = when (level) { "moderate" -> 30.0; "heavy" -> 15.0; else -> 5.0 }
                val len = a1 - a0
                val p = eng.pointAt(max(a0, along))
                val e = Event(if (sev == 1) "slow" else "jam", p.latitude(), p.longitude(), roadAt(eng, a0), len / 1000.0 * (1.0 / v - 1.0 / 60.0) * 3600.0, len, sev, LinkedHashSet())
                e.aheadM = max(0.0, a0 - along)
                out.add(e)
            }
            level = ""
        }
        for (i in cg.indices) {
            val lv = cg[i]
            val a = eng.alongOfIndex(i); val b = eng.alongOfIndex(i + 1)
            if (lv == "moderate" || lv == "heavy" || lv == "severe") {
                if (level != lv) { finish(); level = lv; a0 = a }
                a1 = b
            } else finish()
        }
        finish()
        return out
    }

    private fun fromTomTom(key: String, eng: NavEngine?, me: Point?): List<Event>? {
        val boxes = ArrayList<DoubleArray>()
        if (eng != null) {
            var s = eng.along
            val end = min(eng.totalM, eng.along + 60000.0)
            while (s < end && boxes.size < 3) {
                val e = min(end, s + 20000.0)
                var minLon = 999.0; var minLat = 999.0; var maxLon = -999.0; var maxLat = -999.0
                var d = s
                while (d <= e) {
                    val p = eng.pointAt(d)
                    minLon = min(minLon, p.longitude()); maxLon = max(maxLon, p.longitude())
                    minLat = min(minLat, p.latitude()); maxLat = max(maxLat, p.latitude())
                    d += 500.0
                }
                boxes.add(doubleArrayOf(minLon - 0.004, minLat - 0.004, maxLon + 0.004, maxLat + 0.004))
                s = e
            }
        } else if (me != null) {
            boxes.add(doubleArrayOf(me.longitude() - 0.15, me.latitude() - 0.15, me.longitude() + 0.15, me.latitude() + 0.15))
        } else return emptyList()
        val out = ArrayList<Event>()
        var okAny = false
        for (b in boxes) {
            val fields = "{incidents{type,geometry{type,coordinates},properties{iconCategory,magnitudeOfDelay,delay,length,from,to,roadNumbers}}}"
            val url = "https://api.tomtom.com/traffic/services/5/incidentDetails?key=$key" +
                "&bbox=${b[0]},${b[1]},${b[2]},${b[3]}&fields=${Net.enc(fields)}&language=en-GB&timeValidityFilter=present&categoryFilter=1,6,7,8,9"
            val r = Net.getJson("EVENTS", url)
            val arr = r.json?.optJSONArray("incidents")
            if (r.code !in 200..299) { NovaLog.warn("EVENTS", "TomTom HTTP ${r.code}"); continue }
            okAny = true
            if (arr == null) continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val pr = o.optJSONObject("properties") ?: continue
                val cat = pr.optInt("iconCategory", 0)
                if (cat !in intArrayOf(1, 6, 7, 8, 9)) continue
                val mag = pr.optInt("magnitudeOfDelay", 0)
                val delay = pr.optDouble("delay", 0.0)
                val len = pr.optDouble("length", 0.0)
                val first = firstPoint(o.optJSONObject("geometry")?.opt("coordinates")) ?: continue
                val jam = mag >= 3 || delay >= 300
                val road = (pr.optJSONArray("roadNumbers")?.let { a -> (0 until a.length()).joinToString(", ") { a.optString(it) } } ?: "")
                    .ifEmpty { listOf(pr.optString("from"), pr.optString("to")).filter { it.isNotEmpty() }.joinToString(" → ") }
                val kind = when (cat) { 1 -> "accident"; 7, 8 -> "closed"; 9 -> "works"; else -> if (jam) "jam" else "slow" }
                val e = Event(kind, first.latitude(), first.longitude(), road, delay, len, if (jam || cat == 8) 2 else 1, linkedSetOf(TOMTOM))
                if (eng != null) {
                    val a = eng.alongOf(first, 40.0)
                    if (a != null) { if (a < eng.along - 50.0) continue; e.aheadM = max(0.0, a - eng.along) }
                }
                out.add(e)
            }
        }
        return if (okAny) out else null
    }

    private fun firstPoint(coords: Any?): Point? {
        return try {
            val a = coords as? JSONArray ?: return null
            if (a.length() == 2 && a.opt(0) is Number) Point.fromLngLat(a.getDouble(0), a.getDouble(1))
            else a.optJSONArray(0)?.let { Point.fromLngLat(it.getDouble(0), it.getDouble(1)) }
        } catch (_: Throwable) { null }
    }

    /** The events that pass the filters (sources and types the person switched on). */
    fun filtered(c: Context, r: Result?): List<Event> =
        (r?.events ?: emptyList()).filter { e ->
            Prefs.reFilterOn(c, "t_" + e.type) && e.sources.any { Prefs.reFilterOn(c, "s_$it") }
        }
}
