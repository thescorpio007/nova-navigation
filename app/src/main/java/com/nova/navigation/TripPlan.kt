package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Build 209: "go to X, stop to pray and fill up with petrol" becomes ONE plan: the AI only reads the sentence (from, to, which kinds of
 * stop). The destination never counts as a stop. Nova plans the route and chooses every stop from its own map data (OpenStreetMap)
 * and its own calculated prayer times. No place name comes from the AI.
 */
object TripPlan {
    class Stop(
        val cat: PoiMap.Cat, val pick: AlongMap.Hit, val alts: List<AlongMap.Hit>, val note: String, val stayMin: Int, var chosenIdx: Int = -1
    ) { var current: AlongMap.Hit = pick }

    class Plan(
        val understood: String, val origin: Routing.Place?, val dest: Routing.Place, val route: Routing.RouteInfo,
        val stops: List<Stop>, val missing: List<String>, val extra: String?, val widthM: Int
    )

    class Result(val plan: Plan?, val error: String?, val allFailed: Boolean = false, val fallback: Boolean = false)

    @Volatile var last: Plan? = null

    fun wantsPlan(t: String) = RouteSearch.looksLike(t) && !RouteSearch.wantsList(t)

    private fun fail(e: String, all: Boolean = false) = Result(null, e, all)

    private fun hm(ms: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

    fun plan(c: Context, text: String): Result {
        val keys = PoiMap.cats.joinToString("|") { it.key }
        val q = "Read this spoken trip request and reply with JSON only, no other words: " +
            "{\"from\":\"...\",\"to\":\"...\",\"stops\":[\"...\"],\"understood\":\"...\"}. " +
            "\"from\" is where the trip starts (empty when not said, meaning the current position). " +
            "\"to\" is the FINAL destination only. \"stops\" lists, in the order wanted, the extra stops to make on the way, each exactly one of: $keys " +
            "(mosque for praying, fuel for petrol). The destination itself is NEVER a stop. Do not invent places. " +
            "\"understood\" is one short sentence, in the language of the request, saying what you understood (final destination and which stops). Request: \"$text\""
        val o = Ai.askAuto(c, q, Prefs.aiProvider(c), "Reply with JSON only. This overrides the length rules.").out
        val ans = o.answer ?: return fail(o.error ?: "The assistant could not read the request.", o.allFailed)
        var from = ""; var to = ""; var understood = ""
        val kinds = ArrayList<String>()
        try {
            val j = JSONObject(ans.substring(ans.indexOf('{'), ans.lastIndexOf('}') + 1))
            from = j.optString("from").trim(); to = j.optString("to").trim(); understood = j.optString("understood").trim()
            val arr = j.optJSONArray("stops")
            if (arr != null) for (i in 0 until arr.length()) {
                val k = arr.optString(i).trim().lowercase()
                if (PoiMap.cats.any { it.key == k } && !kinds.contains(k)) kinds.add(k)
            }
        } catch (e: Throwable) { return Result(null, null, fallback = true) }
        if (to.isEmpty()) return fail("I could not find where the trip ends.")
        if (kinds.isEmpty()) return Result(null, null, fallback = true)
        val lang = Prefs.voiceLangSpoken(c)
        val here = LocationHub.lastLoc?.let { Point.fromLngLat(it.longitude, it.latitude) }
        fun look(name: String, near: Point?): Routing.Place? = Providers.search(c, name, near, lang).first?.firstOrNull()
        val here0 = from.isEmpty() || from.lowercase() in listOf("here", "my location", "current position", "my position")
        var origin: Routing.Place? = null
        val a: Point
        if (here0) { a = here ?: return fail("No position yet. Say where the trip starts.") }
        else { origin = look(from, here) ?: return fail("No place found for \"$from\"."); a = origin.point }
        val dest = look(to, a) ?: return fail("No place found for \"$to\".")
        val r = Providers.routes(c, a, dest.point, lang, null, emptyList()).first?.minByOrNull { it.durationS }
            ?: return fail("Could not plan the route now. Check the internet and try again.")
        val totalKm = r.distanceM / 1000.0
        val totalMin = Math.round(r.durationS / 60.0).toInt()
        val now = System.currentTimeMillis()
        val w = Prefs.routeSearchM(c)
        val stops = ArrayList<Stop>()
        val missing = ArrayList<String>()
        var minAlong = 0.0
        var plusMin = 0
        for (k in kinds) {
            val cat = PoiMap.cats.first { it.key == k }
            val cr = RouteSearch.corridor(c, cat, r, w)
            val all = cr.first
            if (all == null) {
                if (cr.second?.contains("busy") == true) return fail(cr.second ?: "The map data servers are busy.")
                missing.add(cat.title); continue
            }
            var cand = all.filter { it.alongKm >= minAlong + 2.0 && it.alongKm <= totalKm - 1.0 }
            if (cand.isEmpty()) cand = all.filter { it.alongKm >= minAlong }
            if (cand.isEmpty()) { missing.add(cat.title); continue }
            val remaining = maxOf(1.0, totalKm - minAlong)
            var target = 0.0
            var note: String
            val stay: Int
            var scoreByEta = false
            if (k == "mosque") {
                stay = 15
                val pr = PrayerTimes.between(a.latitude(), a.longitude(), now + plusMin * 60000L, now + (totalMin + plusMin) * 60000L)
                if (pr.isNotEmpty()) {
                    val p0 = pr.first()
                    val etaTarget = ((p0.atMs - now) / 60000L).toInt() - 5
                    target = maxOf(3, etaTarget - plusMin).toDouble()
                    scoreByEta = true
                    note = T.t("Calculated") + " " + T.t(p0.name) + " " + hm(p0.atMs) + " (" + T.t("a few minutes may differ") + ")"
                } else {
                    target = minOf(35.0, totalMin / 2.0)
                    scoreByEta = true
                    note = T.t("No prayer time falls on this trip. Placed about") + " " + target.toInt() + " " + T.t("min") + " " + T.t("into the trip")
                }
            } else {
                stay = 10
                note = ""
            }
            fun open(h: AlongMap.Hit): Boolean? = OpeningHours.openAt(h.hours, now + (h.etaMin + plusMin) * 60000L)
            fun score(h: AlongMap.Hit): Double {
                var s = h.offKm * 4.0
                s += if (scoreByEta) Math.abs((h.etaMin + plusMin) - target) / 3.0 else Math.abs(h.alongKm - (minAlong + remaining * 0.5)) / remaining * 6.0
                if (open(h) == false) s += 100.0
                return s
            }
            val ranked = cand.sortedBy { score(it) }
            val pick = ranked.first()
            val ho = open(pick)
            val hoNote = when {
                pick.hours == null -> T.t("hours not known")
                ho == true -> T.t("open at arrival (map data)")
                ho == false -> T.t("closed at arrival (map data)")
                else -> T.t("hours") + ": " + pick.hours
            }
            note = if (note.isEmpty()) hoNote else note + " · " + hoNote
            stops.add(Stop(cat, pick, ranked.drop(1).take(6).sortedBy { it.alongKm }, note, stay))
            minAlong = pick.alongKm
            plusMin += stay
        }
        if (stops.isEmpty()) return fail("No " + missing.joinToString(", ") { T.t(it).lowercase() } + " found along this route in the map data.")
        val extra = try { LiveFacts.tripLine(c, r, dest) } catch (e: Throwable) { null }
        val plan = Plan(understood, origin, dest, r, stops, missing, extra, w)
        last = plan
        return Result(plan, null)
    }

    /** The plan as places in route order, to be shown on the map or turned into a multi-stop route. */
    fun toFound(p: Plan): AlongMap.Found {
        val cat = p.stops.first().cat
        return AlongMap.Found(cat, p.route.points, p.stops.map { it.current }.sortedBy { it.alongKm }, p.origin, p.dest,
            p.route.distanceM / 1000.0, Math.round(p.route.durationS / 60.0).toInt(), p.widthM)
    }
}
