package com.nova.navigation

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Trip history and reports (stage 6). Simulated drives are recorded too, marked as simulations. */
object Trips {
    class Trip(
        val id: Long, val sim: Boolean, val from: String, val to: String, val startedAt: Long,
        val durationS: Double, val distanceM: Double, val maxKmh: Double, val avgKmh: Double,
        val overspeed: Int, val cameras: Int, val reroutes: Int, val arrived: Boolean,
        val plannedS: Double, val plannedM: Double,
        /** build 66: what the live supervisor corrected, e.g. "3 (GPS jump ignored x2, ...)"; empty on older trips */
        val corrections: String = ""
    )

    private fun file(c: Context) = File(c.filesDir, "trips.json")

    fun list(c: Context): List<Trip> {
        val out = ArrayList<Trip>()
        try {
            val f = file(c)
            if (!f.exists()) return out
            val a = JSONArray(f.readText())
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Trip(
                    o.getLong("id"), o.optBoolean("sim"), o.optString("from"), o.optString("to"), o.optLong("at"),
                    o.optDouble("dur"), o.optDouble("dist"), o.optDouble("max"), o.optDouble("avg"),
                    o.optInt("over"), o.optInt("cams"), o.optInt("rer"), o.optBoolean("arr"),
                    o.optDouble("pS"), o.optDouble("pM"), o.optString("fx")
                ))
            }
        } catch (e: Throwable) {
            NovaLog.warn("TRIPS", "Could not read the trip history: ${e.message}")
        }
        return out.sortedByDescending { it.startedAt }
    }

    private fun write(c: Context, l: List<Trip>) {
        val a = JSONArray()
        l.forEach {
            a.put(JSONObject().put("id", it.id).put("sim", it.sim).put("from", it.from).put("to", it.to).put("at", it.startedAt)
                .put("dur", it.durationS).put("dist", it.distanceM).put("max", it.maxKmh).put("avg", it.avgKmh)
                .put("over", it.overspeed).put("cams", it.cameras).put("rer", it.reroutes).put("arr", it.arrived)
                .put("pS", it.plannedS).put("pM", it.plannedM).put("fx", it.corrections))
        }
        try { file(c).writeText(a.toString()) } catch (e: Throwable) { NovaLog.warn("TRIPS", "Could not save the trip history: ${e.message}") }
    }

    fun add(c: Context, t: Trip) {
        write(c, (list(c) + t).sortedByDescending { it.startedAt }.take(100000))
        NovaLog.info("TRIPS", "Trip saved${if (t.sim) " (simulation)" else ""}: ${Units.distance(t.distanceM)}")
    }

    fun remove(c: Context, id: Long) { write(c, list(c).filter { it.id != id }); TripReview.deleteLog(c, id) }

    fun clear(c: Context) { try { file(c).delete() } catch (_: Throwable) {}; TripReview.deleteAll(c) }

    private fun date(t: Long) = SimpleDateFormat("EEE d MMM yyyy HH:mm", Locale.US).format(Date(t))

    fun km(m: Double) = String.format(Locale.US, "%.1f km", m / 1000.0)

    fun summary(l: List<Trip>): String {
        if (l.isEmpty()) return "No trips yet."
        val d = l.sumOf { it.distanceM }
        val s = l.sumOf { it.durationS }
        val avg = if (s > 0) d / s * 3.6 else 0.0
        return "${l.size} trips · ${km(d)} · ${Units.hm(s)} · average ${String.format(Locale.US, "%.0f", avg)} km/h"
    }

    fun detail(t: Trip): String = buildString {
        append(date(t.startedAt)).append(if (t.sim) "  (simulation)" else "").append('\n')
        append(t.from).append("  →  ").append(t.to).append("\n\n")
        append("Distance: ").append(km(t.distanceM)).append('\n')
        append("Time: ").append(Units.hm(t.durationS)).append('\n')
        append("Average speed: ").append(String.format(Locale.US, "%.0f km/h", t.avgKmh)).append('\n')
        append("Top speed: ").append(String.format(Locale.US, "%.0f km/h", t.maxKmh)).append('\n')
        append("Over-speed alerts: ").append(t.overspeed).append('\n')
        append("Speed cameras passed: ").append(t.cameras).append('\n')
        append("Route recalculations: ").append(t.reroutes).append('\n')
        if (t.corrections.isNotEmpty()) append("Supervisor corrections: ").append(t.corrections).append('\n')
        append("Planned: ").append(km(t.plannedM)).append(", ").append(Units.hm(t.plannedS)).append('\n')
        append("Finished: ").append(if (t.arrived) "arrived" else "ended before arrival")
    }

    /** Markdown report. Simulated drives are listed but left out of the totals unless the setting says so. */
    fun report(c: Context): String {
        val all = list(c)
        val real = if (Prefs.simInTotals(c)) all else all.filter { !it.sim }
        val now = System.currentTimeMillis()
        fun since(days: Int) = real.filter { now - it.startedAt <= days * 86_400_000L }
        return buildString {
            append("# Nova Navigation trip report\n\n")
            append("Created ${date(now)} · build ${BuildInfo.label(c)}\n\n")
            append("## Totals\n")
            append("- Last 7 days: ${summary(since(7))}\n")
            append("- Last 30 days: ${summary(since(30))}\n")
            append("- All trips: ${summary(real)}\n")
            if (!Prefs.simInTotals(c)) append("- Simulated drives are not counted in the totals.\n")
            append("\n## Trips\n")
            if (all.isEmpty()) append("None yet.\n")
            all.forEach { t ->
                append("\n### ${date(t.startedAt)}${if (t.sim) " 🎬 simulation" else ""}\n")
                append("${t.from} → ${t.to}\n")
                append("- ${km(t.distanceM)} in ${Units.hm(t.durationS)}, average ${String.format(Locale.US, "%.0f", t.avgKmh)} km/h, top ${String.format(Locale.US, "%.0f", t.maxKmh)} km/h\n")
                append("- Over-speed alerts ${t.overspeed}, cameras passed ${t.cameras}, recalculations ${t.reroutes}, ${if (t.arrived) "arrived" else "ended early"}\n")
                if (t.corrections.isNotEmpty()) append("- Supervisor corrections: ${t.corrections}\n")
            }
        }
    }

    fun csv(c: Context): String = buildString {
        append("date,simulation,from,to,km,minutes,avg_kmh,max_kmh,overspeed,cameras,reroutes,arrived\n")
        list(c).forEach { t ->
            fun q(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
            append("${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(t.startedAt))},${t.sim},${q(t.from)},${q(t.to)},")
            append(String.format(Locale.US, "%.2f,%.1f,%.0f,%.0f,", t.distanceM / 1000.0, t.durationS / 60.0, t.avgKmh, t.maxKmh))
            append("${t.overspeed},${t.cameras},${t.reroutes},${t.arrived}\n")
        }
    }
}
