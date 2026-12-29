package com.nova.navigation

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Build 66: the "Brain". The supervisor's rules are data: a name, an on/off switch, a number, a default and the
 * allowed range, plus a history of every change (what, when, who, why). The supervisor reads its numbers from here.
 * Changes come only from the person (Settings 22) or from an AI proposal that the person approved; nothing changes by itself.
 */
object Brain {
    class Rule(
        val id: String, val name: String, val desc: String,
        val defOn: Boolean, val defNum: Double, val min: Double, val max: Double, val unit: String, val hasNum: Boolean
    )

    val RULES = listOf(
        Rule("false_offroute", "Hold a false off-route", "A single bad fix or a short wander does not start a new route. Leaving the route must last this long before Nova recalculates.", true, 4.0, 0.0, 15.0, "seconds", true),
        Rule("gps_jump", "Ignore GPS jumps", "A position that jumps further than this (the basic limit; it grows with speed and accuracy) is ignored and counted as a correction.", true, 80.0, 40.0, 300.0, "metres", true),
        Rule("lanes_fix", "Fix contradicting lanes", "If the painted lane arrows do not lead to the manoeuvre, Nova shows the likely lanes instead and says so.", true, 0.0, 0.0, 0.0, "", false),
        Rule("resync", "Re-sync banner, Then row and voice", "If the banner has not been refreshed for this long while driving, it is rebuilt from the route position.", true, 3.0, 2.0, 10.0, "seconds", true),
        Rule("follow_repair", "Repair map following", "If the map is not following the car (the car is further than this from the screen centre while following), it is recentred.", true, 150.0, 60.0, 600.0, "metres", true),
        Rule("tunnel_speed", "Tunnel mode: speed to start", "GPS silent while moving faster than this on the route starts tunnel mode (Settings 6.18 must be on).", true, 20.0, 8.0, 60.0, "km/h", true),
        Rule("tunnel_max", "Tunnel mode: longest estimate", "Longest time Nova keeps the car on the route without GPS.", true, 10.0, 2.0, 20.0, "minutes", true),
        Rule("off_routes", "Offline: number of routes", "With no internet Nova makes up to this many different routes from the saved map: fastest, main roads, without motorways, shortest and another road.", true, 5.0, 1.0, 5.0, "routes", true),
        Rule("off_speed", "Offline: driving speed", "Typical speeds Nova uses for each road class with no internet, as a percentage (100 = motorway 105, main road 65, street 30 km/h). Lower it if the time estimates are too short.", true, 100.0, 50.0, 125.0, "percent", true),
        Rule("off_junction", "Offline: junction time", "Time added at every junction where roads meet, outside motorways, when Nova makes a route with no internet.", true, 4.0, 0.0, 30.0, "seconds", true)
    )

    fun rule(id: String): Rule = RULES.first { it.id == id }

    private fun file(c: Context) = File(c.filesDir, "brain.json")

    @Volatile private var cache: JSONObject? = null
    private fun load(c: Context): JSONObject = cache ?: (try { JSONObject(file(c).readText()) } catch (_: Throwable) { JSONObject() }).also { cache = it }

    private fun save(c: Context, o: JSONObject) {
        cache = o
        try { file(c).writeText(o.toString()) } catch (e: Throwable) { NovaLog.warn("BRAIN", "Could not save the Brain: ${e.message}") }
        try { exportFile(c, o) } catch (_: Throwable) {}
    }

    fun on(c: Context, id: String): Boolean = load(c).optJSONObject("rules")?.optJSONObject(id)?.let { if (it.has("on")) it.getBoolean("on") else null } ?: rule(id).defOn
    fun num(c: Context, id: String): Double = load(c).optJSONObject("rules")?.optJSONObject(id)?.let { if (it.has("num")) it.getDouble("num") else null } ?: rule(id).defNum

    class Change(val at: Long, val id: String, val what: String, val who: String, val why: String)

    fun history(c: Context): List<Change> {
        val a = load(c).optJSONArray("history") ?: return emptyList()
        return (0 until a.length()).map { val o = a.getJSONObject(it); Change(o.optLong("at"), o.optString("id"), o.optString("what"), o.optString("who"), o.optString("why")) }
    }

    /** Changes a rule. [who] is "You" or "AI proposal (you approved)". Returns an error text, or null when done. */
    fun change(c: Context, id: String, newOn: Boolean?, newNum: Double?, who: String, why: String): String? {
        val r = RULES.firstOrNull { it.id == id } ?: return "Unknown rule."
        if (newNum != null) {
            if (!r.hasNum) return "This rule has no number."
            if (newNum < r.min || newNum > r.max) return "The number must be between ${fmt(r.min)} and ${fmt(r.max)} ${r.unit}."
        }
        val o = load(c)
        val rules = o.optJSONObject("rules") ?: JSONObject().also { o.put("rules", it) }
        val ro = rules.optJSONObject(id) ?: JSONObject().also { rules.put(id, it) }
        val oldOn = on(c, id); val oldNum = num(c, id)
        val parts = ArrayList<String>()
        if (newOn != null && newOn != oldOn) { ro.put("on", newOn); parts.add("${if (oldOn) "on" else "off"} → ${if (newOn) "on" else "off"}") }
        if (newNum != null && newNum != oldNum) { ro.put("num", newNum); parts.add("${fmt(oldNum)} → ${fmt(newNum)} ${r.unit}") }
        if (parts.isEmpty()) return null
        val h = o.optJSONArray("history") ?: JSONArray().also { o.put("history", it) }
        val what = parts.joinToString(", ")
        h.put(JSONObject().put("at", System.currentTimeMillis()).put("id", id).put("what", what).put("who", who).put("why", why)
            .put("oldOn", oldOn).put("oldNum", oldNum))
        // keep the last 200 changes
        while (h.length() > 200) h.remove(0)
        save(c, o)
        NovaLog.info("BRAIN", "${r.name}: $what (by $who; $why)")
        return null
    }

    /** Undoes the newest change. Returns a text for the toast, or null when there is nothing to undo. */
    fun revertLast(c: Context): String? {
        val o = load(c)
        val h = o.optJSONArray("history") ?: return null
        if (h.length() == 0) return null
        val last = h.getJSONObject(h.length() - 1)
        val id = last.optString("id")
        val r = RULES.firstOrNull { it.id == id }
        h.remove(h.length() - 1)
        if (r != null) {
            val rules = o.optJSONObject("rules") ?: JSONObject().also { o.put("rules", it) }
            val ro = rules.optJSONObject(id) ?: JSONObject().also { rules.put(id, it) }
            ro.put("on", last.optBoolean("oldOn", r.defOn))
            if (r.hasNum) ro.put("num", last.optDouble("oldNum", r.defNum))
        }
        save(c, o)
        NovaLog.info("BRAIN", "Last change undone: ${r?.name ?: id}")
        return r?.name ?: id
    }

    fun resetAll(c: Context) {
        val o = JSONObject()
        val h = JSONArray()
        h.put(JSONObject().put("at", System.currentTimeMillis()).put("id", "*").put("what", "all rules back to the defaults").put("who", "You").put("why", "Reset to defaults"))
        o.put("history", h)
        save(c, o)
        NovaLog.info("BRAIN", "All rules reset to the defaults")
    }

    fun fmt(d: Double): String = if (d == Math.floor(d)) d.toLong().toString() else String.format(Locale.US, "%.1f", d)

    fun valueText(c: Context, r: Rule): String =
        (if (on(c, r.id)) "On" else "Off") + (if (r.hasNum) " · ${fmt(num(c, r.id))} ${r.unit}" else "")

    // ---- backup and the file in Download/NovaNavigation/Brain
    fun export(c: Context): String = load(c).toString()
    fun import(c: Context, s: String) { try { val o = JSONObject(s); cache = o; file(c).writeText(o.toString()); exportFile(c, o) } catch (_: Throwable) {} }

    private fun exportFile(c: Context, o: JSONObject) {
        val sb = StringBuilder("Nova Navigation Brain · ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}\n\nRules\n")
        RULES.forEach { r -> sb.append("- ${r.name}: ${valueText(c, r)}  (default ${if (r.defOn) "On" else "Off"}${if (r.hasNum) " · ${fmt(r.defNum)}" else ""}, range ${fmt(r.min)}–${fmt(r.max)} ${r.unit})\n") }
        sb.append("\nHistory\n")
        history(c).reversed().forEach { h -> sb.append("- ${SimpleDateFormat("d MMM HH:mm", Locale.US).format(Date(h.at))} · ${h.id} · ${h.what} · ${h.who} · ${h.why}\n") }
        DownloadStore.write(c, "Brain", "brain.txt", sb.toString().toByteArray())
    }
}
