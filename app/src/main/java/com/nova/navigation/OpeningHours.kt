package com.nova.navigation

import java.util.Calendar

/**
 * Build 209: a small reader for the OpenStreetMap opening_hours tag. It understands "24/7", day ranges and time ranges such as
 * "Mo-Fr 08:00-17:00; Sa 09:00-13:00; Su off". Anything it does not understand gives null (shown as "hours not known").
 */
object OpeningHours {
    private val days = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

    private fun dayIdx(s: String): Int = days.indexOf(s.trim().take(2))

    private fun dayMatches(spec: String, dow: Int): Boolean? {
        if (spec.isBlank()) return true
        var any = false
        for (part in spec.split(",")) {
            val p = part.trim()
            if (p.isEmpty()) continue
            if (p.contains("-")) {
                val a = dayIdx(p.substringBefore("-")); val b = dayIdx(p.substringAfter("-"))
                if (a < 0 || b < 0) return null
                val ok = if (a <= b) dow in a..b else (dow >= a || dow <= b)
                if (ok) any = true
            } else {
                val a = dayIdx(p)
                if (a < 0) return null
                if (a == dow) any = true
            }
        }
        return any
    }

    private fun mins(s: String): Int? {
        val m = Regex("^(\\d{1,2}):(\\d{2})$").find(s.trim()) ?: return null
        return m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
    }

    /** true = open, false = closed, null = not known or not understood. */
    fun openAt(raw: String?, atMs: Long): Boolean? {
        val t = raw?.trim() ?: return null
        if (t.isEmpty()) return null
        if (t == "24/7") return true
        val cal = Calendar.getInstance(); cal.timeInMillis = atMs
        val dow = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7 // Monday = 0
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        var result: Boolean? = null
        for (rule0 in t.split(";")) {
            val rule = rule0.trim()
            if (rule.isEmpty()) continue
            if (rule.contains("PH") || rule.contains("SH") || rule.contains("sunrise") || rule.contains("sunset") || rule.contains("week") || rule.contains("[")) return null
            val m = Regex("^([A-Za-z,\\-]*)\\s*(.*)$").find(rule) ?: return null
            val dspec = m.groupValues[1]
            val tspec = m.groupValues[2].trim()
            val dm = dayMatches(dspec, dow) ?: return null
            if (!dm) continue
            if (tspec.equals("off", true) || tspec.equals("closed", true)) { result = false; continue }
            if (tspec.isEmpty() || tspec == "24/7") { result = true; continue }
            var open = false
            for (rng in tspec.split(",")) {
                val a = mins(rng.substringBefore("-")) ?: return null
                val b0 = mins(rng.substringAfter("-", "")) ?: return null
                val b = if (b0 <= a) b0 + 1440 else b0
                if (now in a until b || now + 1440 in a until b) open = true
            }
            result = open
        }
        return result
    }
}
