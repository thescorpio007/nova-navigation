package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import org.json.JSONObject
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Voice trip planner. A spoken request such as "pass by home, then a petrol station, then the office" becomes
 * an ordered list of stops. Petrol stations come from OpenStreetMap (map items data); every candidate's detour is measured
 * with a real route and the best 3 are offered. Nothing starts by itself: the plan is shown first, because speech can be misheard.
 * No live fuel prices, opening hours or queues.
 */
object TripPlanner {
    class Option(val station: PoiMap.Item, val extraS: Double, val extraM: Double, val relative: Boolean)

    /** Ready to show: a plan with the stops and the final place, and (for petrol) 3 options to choose from. */
    class Plan(
        val summary: String,
        val before: List<Routing.Place>,   // stops before the petrol station (or all stops when there is no petrol)
        val after: List<Routing.Place>,    // stops after it, last one is the destination (empty when the station is the destination)
        val options: List<Option>,
        val finalPlace: Routing.Place?     // destination when there is no petrol
    )

    private val petrolWords = Regex("(petrol|gas station|gasoline|fuel|filling station|بنزين|محطة وقود|محطة بنزين|essence|carburant|station[- ]service)", RegexOption.IGNORE_CASE)
    private val multiWords = Regex("\\b(then|via|pass|passing|on the way|before|after|stop at|stop by|puis|ensuite|en route|passer)\\b|ثم|مرور|في الطريق", RegexOption.IGNORE_CASE)

    fun looksLikePlan(text: String) = petrolWords.containsMatchIn(text) || multiWords.containsMatchIn(text)

    /** Order of tokens: "home", "work", "petrol" or a place name. The last one is the destination. */
    fun parse(c: Context, text: String): List<String>? {
        val hasAi = Prefs.aiKeys(c, Prefs.aiProvider(c)).isNotEmpty()
        if (hasAi) {
            val q = "Turn this spoken driving request into JSON only, no other words: {\"route\":[\"...\"]}. \"route\" lists the places in the order to drive, " +
                "the last one is the final destination. Use \"home\" for the user's home, \"work\" for their work, \"petrol\" for a petrol station, " +
                "otherwise the place name as spoken. Request: \"$text\""
            val out = Ai.ask(c, q, Prefs.aiProvider(c), "Reply with JSON only. This overrides the length rules.")
            val ans = out.answer
            if (ans != null) {
                try {
                    val j = JSONObject(ans.substring(ans.indexOf('{'), ans.lastIndexOf('}') + 1))
                    val a = j.getJSONArray("route")
                    val l = (0 until a.length()).map { a.getString(it).trim() }.filter { it.isNotEmpty() }
                    if (l.isNotEmpty()) return l
                } catch (e: Throwable) { NovaLog.warn("PLAN", "Could not read the assistant's plan: ${e.message}") }
            } else NovaLog.warn("PLAN", "Assistant gave no plan: ${out.error}")
        }
        return if (petrolWords.containsMatchIn(text)) listOf("petrol") else null
    }

    private fun resolve(c: Context, token: String, near: Point?, lang: String): Pair<Routing.Place?, String?> {
        val t = token.lowercase()
        if (t == "home") return (Saved.home(c)?.place()) to "Home is not set yet. Set it in the menu first."
        if (t == "work") return (Saved.work(c)?.place()) to "Work is not set yet. Set it in the menu first."
        val (list, fail) = Providers.search(c, token, near, lang)
        val p = list?.firstOrNull()
        return p to (if (p == null) "No place found for \"$token\"." + (fail?.let { " " + it.message } ?: "") else null)
    }

    /** Blocking. Returns the plan or an error message. */
    fun build(c: Context, tokens: List<String>, here: Point): Pair<Plan?, String?> {
        val lang = Prefs.voiceLangSpoken(c)
        val slot = tokens.indexOfFirst { it == "petrol" }
        val named = ArrayList<Pair<String, Routing.Place?>>()
        var prev = here
        for ((i, tk) in tokens.withIndex()) {
            if (i == slot) { named.add(tk to null); continue }
            val (p, err) = resolve(c, tk, prev, lang)
            if (p == null) return null to err
            named.add(tk to p); prev = p.point
        }
        val label = named.joinToString(" → ") { (tk, p) -> if (tk == "petrol") "⛽" else p!!.name }
        if (slot < 0) {
            val places = named.map { it.second!! }
            return Plan(label, places.dropLast(1), emptyList(), emptyList(), places.last()) to null
        }
        val before = named.take(slot).map { it.second!! }
        val after = named.drop(slot + 1).map { it.second!! }
        val a = before.lastOrNull()?.point ?: here
        val b = after.firstOrNull()?.point
        // candidate stations
        val pad = 0.06
        val south: Double; val north: Double; val west: Double; val east: Double
        if (b != null) {
            south = minOf(a.latitude(), b.latitude()) - pad; north = maxOf(a.latitude(), b.latitude()) + pad
            west = minOf(a.longitude(), b.longitude()) - pad; east = maxOf(a.longitude(), b.longitude()) + pad
        } else { south = a.latitude() - 0.09; north = a.latitude() + 0.09; west = a.longitude() - 0.09; east = a.longitude() + 0.09 }
        val st = PoiMap.fuelIn(south, west, north, east) ?: return null to "Petrol stations could not be loaded now (map data server busy). Try again in a moment."
        if (st.isEmpty()) return null to "No petrol station found in this area in the map data."
        fun pt(s: PoiMap.Item) = Point.fromLngLat(s.lon, s.lat)
        val cands = st.sortedBy { s ->
            if (b != null) Providers.kmBetween(a, pt(s)) + Providers.kmBetween(pt(s), b) - Providers.kmBetween(a, b) else Providers.kmBetween(a, pt(s))
        }.take(6)
        val base = if (b != null) Providers.routes(c, a, b, lang, null, emptyList()).first?.minByOrNull { it.durationS } else null
        if (b != null && base == null) return null to "Could not measure the route. Check the internet and try again."
        val res = arrayOfNulls<Option>(cands.size)
        val ts = cands.mapIndexed { i, s ->
            thread {
                try {
                    val r = if (b != null) Providers.routes(c, a, b, lang, null, listOf(pt(s))).first?.minByOrNull { it.durationS }
                            else Providers.routes(c, a, pt(s), lang, null, emptyList()).first?.minByOrNull { it.durationS }
                    if (r != null) res[i] = if (b != null) Option(s, r.durationS - base!!.durationS, r.distanceM - base.distanceM, false)
                                           else Option(s, r.durationS, r.distanceM, true)
                } catch (e: Throwable) { NovaLog.warn("PLAN", "Candidate failed: ${e.message}") }
            }
        }
        ts.forEach { it.join(30000) }
        val opts = res.filterNotNull().sortedBy { it.extraS }.take(3)
        if (opts.isEmpty()) return null to "Could not measure the detours. Try again."
        NovaLog.info("PLAN", "Plan $label: " + opts.joinToString { "${it.station.name} ${Math.round(it.extraS / 60)} min ${"%.1f".format(java.util.Locale.US, it.extraM / 1000)} km" })
        return Plan(label, before, after, opts, null) to null
    }

    fun optionText(o: Option): String {
        val name = o.station.name.ifBlank { "Petrol station" }
        val m = Math.round(o.extraS / 60.0).coerceAtLeast(if (o.relative) 1 else 0)
        val km = "%.1f".format(java.util.Locale.US, abs(o.extraM) / 1000.0)
        return if (o.relative) "⛽ $name\n$m min · $km km"
        else "⛽ $name\n+$m min · +$km km"
    }
}
