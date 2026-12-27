package com.nova.navigation

import android.content.Context
import com.mapbox.geojson.Point
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Four ready questions for the assistant, each built from Nova's own facts (numbers only):
 * route second opinion, what is ahead, health check, drive debrief.
 * Only position, route and provider numbers are sent; never keys, backups or saved places. Advice only.
 */
object AiSupport {
    const val SECOND = "second"
    const val AHEAD = "ahead"
    const val HEALTH = "health"
    const val DEBRIEF = "debrief"

    private const val RULE = "Use only the facts given. Say plainly when a fact is missing. Give a verdict and one recommended action, in at most four short sentences, no lists."

    private fun min(s: Double) = "${Math.round(s / 60.0)} min"
    private fun km(m: Double) = "%.1f km".format(Locale.US, m / 1000.0)

    private fun here(): Point? = LocationHub.lastLoc?.let { Point.fromLngLat(it.longitude, it.latitude) }

    /** The facts for a task, or a message that says why there are none. Runs network calls: call from a thread. */
    class Prepared(val question: String?, val problem: String?)

    fun prepare(c: Context, task: String): Prepared = try {
        when (task) {
            SECOND -> second(c)
            AHEAD -> ahead()
            HEALTH -> health(c)
            DEBRIEF -> debrief(c)
            else -> Prepared(null, "Unknown request.")
        }
    } catch (e: Throwable) {
        NovaLog.error("AI", "Could not prepare $task", e)
        Prepared(null, "Could not collect the facts: ${e.message ?: e.javaClass.simpleName}")
    }

    private fun second(c: Context): Prepared {
        val from = here() ?: return Prepared(null, "No GPS position yet, so no route can be compared.")
        val live = Ai.Context.dest?.invoke()
        val to: Point; val name: String
        if (live != null) { to = live.first; name = live.second }
        else {
            val last = Recents.entries(c).maxByOrNull { it.ts } ?: return Prepared(null, "No destination yet. Start a trip or search a place first.")
            to = Point.fromLngLat(last.lon, last.lat); name = last.name
        }
        val provs = Providers.available(c)
        val lang = Prefs.guideLang(c)
        val res = arrayOfNulls<List<Routing.RouteInfo>>(provs.size)
        val ts = provs.mapIndexed { i, p -> thread { res[i] = Providers.routesBy(c, p, from, to, lang) } }
        ts.forEach { it.join(25000) }
        val lines = ArrayList<String>()
        provs.forEachIndexed { i, p ->
            val best = res[i]?.minByOrNull { it.durationS }
            lines.add(if (best == null) "${Providers.name(p)}: no answer"
            else "${Providers.name(p)}: ${min(best.durationS)}, ${km(best.distanceM)}" + (best.typicalS?.let { ", usual ${min(it)}" } ?: ""))
        }
        val ok = res.count { !it.isNullOrEmpty() }
        if (ok == 0) return Prepared(null, "No provider answered. Check the internet and your keys in Settings 12.")
        val own = if (live != null) Ai.Context.aheadFacts?.invoke()?.let { "\nNova's own estimate for the route being driven: $it" }.orEmpty() else ""
        return Prepared("Destination: $name. Routes from the current position, from each provider:\n" + lines.joinToString("\n") + own +
            "\nAre the providers consistent, which is fastest, and should the driver change anything? $RULE", null)
    }

    private fun ahead(): Prepared {
        val f = Ai.Context.aheadFacts?.invoke() ?: return Prepared(null, "Not navigating now. Start a trip first and ask again.")
        return Prepared("What is on the road ahead? Facts: $f\nSummarise what to expect and whether a jam, incident or closure matters. $RULE", null)
    }

    private fun recent(n: Int, vararg levels: String): List<String> {
        val ls = NovaLog.read().lineSequence().filter { l -> levels.any { l.contains("[$it]") } }.toList()
        return ls.takeLast(n).map { it.take(200) }
    }

    /** Warnings and errors since the app last started (the current run); older runs are only counted. */
    private fun thisRun(n: Int): Pair<List<String>, Int> {
        val all = NovaLog.read().lineSequence().toList()
        val start = all.indexOfLast { it.contains("[INFO] START:") }.coerceAtLeast(0)
        val bad = { l: String -> l.contains("[WARN]") || l.contains("[ERROR]") }
        val now = all.drop(start).filter(bad).takeLast(n).map { it.take(200) }
        return now to all.take(start).count(bad)
    }

    private fun health(c: Context): Prepared {
        val keys = listOf("mapbox", "tomtom", "google").joinToString("; ") { id ->
            val st = Prefs.keyStatus(c, id)
            "$id key: " + (if (st == null) "not tested" else if (st.first) "working" else "failing (${st.third})")
        }
        val gps = "GPS: source ${LocationHub.lastSource.ifEmpty { "none" }}, quality ${LocationHub.quality()} of 2, last fix ${LocationHub.ageS().toInt()} s ago"
        val order = "Routing order now: " + Providers.available(c).joinToString(", ") { Providers.name(it) }
        val ai = listOf("gemini", "groq", "mistral").joinToString("; ") { p ->
            val k = Prefs.aiKeys(c, p)
            "$p: ${k.size} key(s), ${k.count { it.refused }} refused"
        }
        val (lines, older) = thisRun(10)
        return Prepared("Nova health check. $gps. $order. $keys. Assistant keys: $ai.\nWarnings and errors in the current run of Nova (since it started):\n" +
            (if (lines.isEmpty()) "none" else lines.joinToString("\n")) +
            "\nEarlier runs had $older warnings or errors; they are old and ignored." +
            "\nA FILES line means a copy in the Download folder could not be saved: that is minor, not a storage-space or permission emergency. " +
            "A warning that a provider refused an option and was retried without it is harmless when the route was found afterwards. " +
            "A 402 from an assistant means that assistant needs a paid plan: not a Nova fault. " +
            "Call something serious only if routing, the position or every assistant key really fails. If the current run shows nothing serious, say Nova looks healthy. " +
            "Is Nova healthy? Name the most important problem, if any, and what the user should do. $RULE", null)
    }

    private fun debrief(c: Context): Prepared {
        val t = Trips.list(c).filter { !it.sim }.maxByOrNull { it.startedAt }
            ?: return Prepared(null, "No real drive recorded yet. Simulated drives are not debriefed.")
        val lines = recent(6, "WARN", "ERROR")
        val plan = if (t.plannedS > 0) "planned ${min(t.plannedS)} and ${km(t.plannedM)}, " else ""
        return Prepared("Last drive to ${t.to}: ${plan}driven ${min(t.durationS)} and ${km(t.distanceM)}, average ${t.avgKmh.toInt()} km/h, max ${t.maxKmh.toInt()} km/h, " +
            "over-speed events ${t.overspeed}, cameras passed ${t.cameras}, reroutes ${t.reroutes}, ${if (t.arrived) "arrived" else "not arrived"}.\n" +
            "Warnings and errors in Nova's log: " + (if (lines.isEmpty()) "none" else "\n" + lines.joinToString("\n")) +
            "\nGive a short debrief: how the drive went compared with the plan, and one thing to improve. $RULE", null)
    }

    fun ask(c: Context, task: String, provider: String): Ai.Outcome {
        val p = prepare(c, task)
        if (p.question == null) return Ai.Outcome(p.problem, null)
        return Ai.ask(c, p.question, provider)
    }
}
