package com.nova.navigation

import android.content.Context
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Build 66: counts what the live supervisor corrected during a trip (no popups; one SUPERVISOR log line each). */
object Supervisor {
    private val counts = LinkedHashMap<String, Int>()
    @Volatile private var lastAt = HashMap<String, Long>()

    fun reset() { synchronized(counts) { counts.clear(); lastAt = HashMap() } }

    /** [minGapMs] stops the same correction from being written many times a second. */
    fun note(type: String, detail: String, minGapMs: Long = 0L) {
        val now = System.currentTimeMillis()
        synchronized(counts) {
            if (minGapMs > 0 && now - (lastAt[type] ?: 0L) < minGapMs) return
            lastAt[type] = now
            counts[type] = (counts[type] ?: 0) + 1
        }
        NovaLog.info("SUPERVISOR", "$type: $detail")
    }

    fun total(): Int = synchronized(counts) { counts.values.sum() }

    /** "7 (GPS jump ignored x4, false off-route held x3)" or "0". */
    fun summary(): String = synchronized(counts) {
        if (counts.isEmpty()) "0" else counts.values.sum().toString() + " (" + counts.entries.joinToString(", ") { "${it.key} x${it.value}" } + ")"
    }
}

/** Build 66: the AI trip reviewer. Sends only Nova's own log lines and rule numbers; proposes number / on-off changes only. */
object TripReview {
    private fun logFile(c: Context, id: Long) = File(File(c.filesDir, "trip_logs").also { it.mkdirs() }, "$id.txt")

    /** Saves the log lines written since the trip began (newest 60 KB). */
    fun saveLog(c: Context, id: Long, startedAtMs: Long) {
        try {
            val from = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(startedAtMs))
            val lines = NovaLog.read().lineSequence().filter { it.length > 19 && it.substring(0, 19) >= from }.toList()
            val text = lines.joinToString("\n").takeLast(60_000)
            logFile(c, id).writeText(text)
            // keep the logs of the last 30 trips only
            val all = File(c.filesDir, "trip_logs").listFiles()?.sortedByDescending { it.lastModified() } ?: return
            all.drop(30).forEach { it.delete() }
        } catch (e: Throwable) { NovaLog.warn("REVIEW", "Could not keep the trip log: ${e.message}") }
    }

    fun deleteLog(c: Context, id: Long) { try { logFile(c, id).delete() } catch (_: Throwable) {} }
    fun deleteAll(c: Context) { try { File(c.filesDir, "trip_logs").deleteRecursively() } catch (_: Throwable) {} }

    private fun prompt(c: Context, t: Trips.Trip, log: String): String {
        val rules = Brain.RULES.joinToString("\n") { r ->
            "- id ${r.id}: ${r.name}. Now ${Brain.valueText(c, r)}. Allowed " + (if (r.hasNum) "${Brain.fmt(r.min)} to ${Brain.fmt(r.max)} ${r.unit}" else "on or off only") + ". ${r.desc}"
        }
        val keep = Regex("(SUPERVISOR|TUNNEL|SPEED|POS|ARROW|LANES|JUNCTION|ROUNDABOUT|GAP|NAV|OFFLINE|WARN|ERROR|BRAIN)")
        val lines = log.lineSequence().filter { keep.containsMatchIn(it) }.map { it.take(170) }.toList().takeLast(150)
        return "You review one drive made with the navigation app Nova Navigation. Below are the supervisor rules (with their current values and allowed ranges) and Nova's own log lines for the drive. " +
            "Trip: ${Trips.km(t.distanceM)}, ${Units.hm(t.durationS)}, ${t.reroutes} reroutes, ${t.overspeed} over-speed alerts, ${if (t.arrived) "arrived" else "ended early"}, supervisor corrections: ${t.corrections.ifEmpty { "none recorded" }}.\n" +
            "RULES:\n$rules\nLOG:\n${lines.joinToString("\n")}\n" +
            "Task: say in two short sentences how the drive went, then propose at most 3 changes, ONLY to the rules above, ONLY inside the allowed ranges, ONLY when the log shows a real reason. " +
            "If nothing should change, propose none. Reply with ONLY this JSON and nothing else: " +
            "{\"summary\":\"...\",\"proposals\":[{\"id\":\"rule id\",\"on\":true,\"num\":5,\"why\":\"short reason from the log\"}]} (leave out on or num when unchanged)."
    }

    class Proposal(val id: String, val on: Boolean?, val num: Double?, val why: String)

    fun parse(text: String): Pair<String, List<Proposal>>? = try {
        val s = text.indexOf('{'); val e = text.lastIndexOf('}')
        val o = JSONObject(text.substring(s, e + 1))
        val arr = o.optJSONArray("proposals")
        val out = ArrayList<Proposal>()
        if (arr != null) for (i in 0 until minOf(3, arr.length())) {
            val p = arr.getJSONObject(i)
            val r = Brain.RULES.firstOrNull { it.id == p.optString("id") } ?: continue
            val on = if (p.has("on")) p.optBoolean("on") else null
            val num = if (p.has("num") && r.hasNum) p.optDouble("num") else null
            if (num != null && (num.isNaN() || num < r.min || num > r.max)) continue
            if (on == null && num == null) continue
            out.add(Proposal(r.id, on, num, p.optString("why").take(200)))
        }
        o.optString("summary") to out
    } catch (_: Throwable) { null }

    /** Runs the review: asks the AI (Settings 14 provider), then shows the summary and each proposal with Apply / Cancel (Cancel default). */
    fun start(act: AppCompatActivity, t: Trips.Trip) {
        val c: Context = act
        val f = logFile(c, t.id)
        val log = try { if (f.exists()) f.readText() else "" } catch (_: Throwable) { "" }
        if (log.isBlank()) { T.toast(act, "No log was kept for this trip, so it cannot be reviewed.", android.widget.Toast.LENGTH_LONG).show(); return }
        TBuilder(act).setTitle("Review this trip?")
            .setMessage("Nova sends the assistant only its own log lines for this trip and the rule numbers (no keys, no saved places). It can only propose number or on/off changes; nothing changes unless you approve each one.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Review") { _, _ ->
                T.toast(act, "Reviewing the trip…", android.widget.Toast.LENGTH_LONG).show()
                thread {
                    val out = try { Ai.ask(c, prompt(c, t, log), Prefs.aiProvider(c), "For this task ignore the three-sentence limit and the no-lists rule: reply with only the JSON object described.") } catch (e: Throwable) { Ai.Outcome(null, e.message ?: "failed") }
                    act.runOnUiThread { result(act, t, out) }
                }
            }.show()
    }

    private fun result(act: AppCompatActivity, t: Trips.Trip, out: Ai.Outcome) {
        if (out.answer == null) {
            NovaLog.warn("REVIEW", "AI review failed: ${out.error}")
            TBuilder(act).setTitle("Review failed").setMessage(out.error ?: "No answer.").setNegativeButton("Close", null).show(); return
        }
        val parsed = parse(out.answer)
        if (parsed == null) {
            NovaLog.warn("REVIEW", "AI review gave text that is not usable")
            TBuilder(act).setTitle("Review").setMessage("The assistant did not answer in the expected form, so nothing is proposed. It said:\n\n" + out.answer.take(600)).setNegativeButton("Close", null).show(); return
        }
        NovaLog.info("REVIEW", "AI review done: ${parsed.second.size} proposal(s)")
        val (summary, list) = parsed
        TBuilder(act).setTitle("Trip review")
            .setMessage(summary.ifBlank { "Done." } + "\n\n" + (if (list.isEmpty()) "No change is proposed." else "${list.size} change(s) proposed. You approve each one next."))
            .setNegativeButton("Close", null)
            .setPositiveButton(if (list.isEmpty()) "OK" else "Next") { _, _ -> if (list.isNotEmpty()) ask(act, list, 0) }
            .show()
    }

    private fun ask(act: AppCompatActivity, list: List<Proposal>, i: Int) {
        if (i >= list.size) return
        val p = list[i]
        val r = Brain.rule(p.id)
        val now = Brain.valueText(act, r)
        val parts = ArrayList<String>()
        if (p.on != null) parts.add(if (p.on) "On" else "Off")
        if (p.num != null) parts.add("${Brain.fmt(p.num)} ${r.unit}")
        TBuilder(act).setTitle("Change ${i + 1} of ${list.size}: ${r.name}")
            .setMessage("Now: $now\nProposed: ${parts.joinToString(" · ")}\nWhy: ${p.why}")
            .setNegativeButton("Cancel") { _, _ -> ask(act, list, i + 1) }
            .setPositiveButton("Apply") { _, _ ->
                val err = Brain.change(act, p.id, p.on, p.num, "AI proposal (you approved)", p.why)
                T.toast(act, err ?: "Applied. You can undo it in Settings 22.", android.widget.Toast.LENGTH_LONG).show()
                ask(act, list, i + 1)
            }.show()
    }
}
