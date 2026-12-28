package com.nova.navigation

import android.content.Context
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Build 156: a summary of the trips and saved items with NO positions and NO place names: only dates, distances, times, speeds and counts.
 * It is written to Download/NovaNavigation/Reports and, with the connector on, pushed to the relay with the other reports.
 */
object SummaryFile {
    private fun cell(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

    fun csv(c: Context): String {
        val sb = StringBuilder()
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        sb.append("Nova Navigation summary,build ").append(BuildInfo.label(c)).append(if (NovaFlavor.LITE) " Lite" else "").append(",made ").append(f.format(Date())).append('\n')
        sb.append("No positions and no place names are in this file.\n\n")
        sb.append("Trips\ndate,kind,distance_km,time_min,planned_km,planned_min,avg_kmh,max_kmh,overspeed_alerts,cameras_passed,recalculations,arrived\n")
        val trips = try { Trips.list(c) } catch (_: Throwable) { emptyList() }
        for (t in trips.sortedBy { it.startedAt }) {
            sb.append(f.format(Date(t.startedAt))).append(',').append(if (t.sim) "simulation" else "real").append(',')
                .append("%.1f".format(Locale.US, t.distanceM / 1000.0)).append(',').append("%.0f".format(Locale.US, t.durationS / 60.0)).append(',')
                .append("%.1f".format(Locale.US, t.plannedM / 1000.0)).append(',').append("%.0f".format(Locale.US, t.plannedS / 60.0)).append(',')
                .append("%.0f".format(Locale.US, t.avgKmh)).append(',').append("%.0f".format(Locale.US, t.maxKmh)).append(',')
                .append(t.overspeed).append(',').append(t.cameras).append(',').append(t.reroutes).append(',').append(if (t.arrived) "yes" else "no").append('\n')
        }
        sb.append("\nTotals\n")
        val real = trips.filter { !it.sim }
        sb.append("real_trips,").append(real.size).append('\n')
        sb.append("simulations,").append(trips.size - real.size).append('\n')
        sb.append("real_km,").append("%.1f".format(Locale.US, real.sumOf { it.distanceM } / 1000.0)).append('\n')
        sb.append("real_hours,").append("%.1f".format(Locale.US, real.sumOf { it.durationS } / 3600.0)).append('\n')
        sb.append("\nSaved items (counts only)\n")
        val places = try { JSONArray(Prefs.savedJson(c)).length() } catch (_: Throwable) { 0 }
        val rs = try { SavedRoutes.list(c) } catch (_: Throwable) { emptyList() }
        sb.append("saved_places,").append(places).append('\n')
        sb.append("saved_routes_by_hand,").append(rs.count { it.kind == "mine" }).append('\n')
        sb.append("saved_routes_automatic,").append(rs.count { it.kind != "mine" }).append('\n')
        return sb.toString()
    }

    fun export(c: Context) {
        try { DownloadStore.write(c, "Reports", "summary.csv", csv(c).toByteArray(), "text/csv") } catch (e: Throwable) { NovaLog.warn("SUMMARY", "Summary not written: ${e.message}") }
    }
}
