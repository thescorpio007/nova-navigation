package com.nova.navigation

import android.content.Context

/**
 * Build 203: a background feature that fails again and again is paused by itself, so it cannot keep the others busy or use keys.
 * 3 failures in a row pause it for 1 hour, then 6 hours, then 24 hours. A success clears the count. The person sees the paused
 * features in Settings 22.4 and can resume them there. The screen, the map and the other features keep running.
 */
object Feature {
    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("feature_pause", Context.MODE_PRIVATE)
    private val steps = longArrayOf(3_600_000L, 6 * 3_600_000L, 24 * 3_600_000L)

    fun paused(c: Context, name: String): Boolean = sp(c).getLong("u_$name", 0L) > System.currentTimeMillis() || Recovery.safe(c)

    /** Build 213: a feature that closed the app (or its screen) twice in 10 minutes is switched off for 1 hour; the person gets a card. */
    @Synchronized fun crash(c: Context, name: String, why: String) {
        val s = sp(c)
        val now = System.currentTimeMillis()
        val n = if (now - s.getLong("cl_$name", 0L) < 600_000L) s.getInt("cn_$name", 0) + 1 else 1
        val e = s.edit().putLong("cl_$name", now).putInt("cn_$name", n)
        if (n >= 2) {
            e.putInt("cn_$name", 0).putLong("u_$name", now + 3_600_000L).putString("w_$name", "closed the app: $why").putString("card", name)
            NovaLog.warn("FEATURE", "$name closed Nova $n times in 10 minutes ($why): switched off for 1 hour. The rest of Nova keeps running. Switch it on again in Settings 22.4.")
        }
        e.commit()
    }

    /** The feature whose card must still be shown to the person (once). */
    fun takeCard(c: Context): String? { val s = sp(c); val n = s.getString("card", null); if (n != null) s.edit().remove("card").apply(); return n }

    fun resume(c: Context, name: String) { sp(c).edit().remove("u_$name").remove("f_$name").remove("p_$name").putInt("cn_$name", 0).apply() }

    @Synchronized fun ok(c: Context, name: String) {
        val s = sp(c)
        if (s.getInt("f_$name", 0) != 0 || s.getInt("p_$name", 0) != 0) s.edit().putInt("f_$name", 0).putInt("p_$name", 0).remove("u_$name").apply()
    }

    @Synchronized fun fail(c: Context, name: String, why: String) {
        val s = sp(c)
        val f = s.getInt("f_$name", 0) + 1
        if (f >= 3) {
            val p = s.getInt("p_$name", 0)
            val ms = steps[minOf(p, steps.size - 1)]
            s.edit().putInt("f_$name", 0).putInt("p_$name", p + 1).putLong("u_$name", System.currentTimeMillis() + ms).putString("w_$name", why.take(120)).apply()
            NovaLog.warn("FEATURE", "$name failed 3 times in a row ($why): paused for ${ms / 3_600_000L} h. The rest of Nova keeps running. Resume it in Settings 22.4.")
        } else s.edit().putInt("f_$name", f).apply()
    }

    /** Paused features now: name and the time they come back. */
    fun list(c: Context): List<Pair<String, Long>> {
        val now = System.currentTimeMillis()
        return sp(c).all.keys.filter { it.startsWith("u_") }.mapNotNull { k -> val u = sp(c).getLong(k, 0L); if (u > now) k.removePrefix("u_") to u else null }.sortedBy { it.first }
    }

    fun reason(c: Context, name: String): String = sp(c).getString("w_$name", "") ?: ""

    fun resumeAll(c: Context) { val e = sp(c).edit(); for (k in sp(c).all.keys) if (k.startsWith("u_") || k.startsWith("f_") || k.startsWith("p_")) e.remove(k); e.apply(); NovaLog.info("FEATURE", "All paused features resumed by hand") }
}
