package com.nova.navigation

import android.content.Context

/**
 * Build 202: keeps the automatic downloads from using the account keys again and again. Every automatic job has a key
 * (for example "nova:UAE" or "resume:poi|all"). One automatic try is allowed per gap (7 days for map updates, 6 hours for
 * resuming a half-finished download); after the allowed number of failures in a row it stops until the person taps the
 * update, or until a success is seen. The record is saved, so a restart of Nova does not reset it.
 */
object AutoGate {
    const val WEEK = 7L * 24 * 3600 * 1000
    const val SIX_H = 6L * 3600 * 1000
    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("auto_gate", Context.MODE_PRIVATE)

    /** [updated]: the date of the data now on the device; a newer date than the last try means a success happened (by the person or by Nova). */
    @Synchronized fun allowed(c: Context, key: String, gapMs: Long, maxFails: Int, updated: Long = 0L): Boolean {
        val s = sp(c)
        val last = s.getLong("t_$key", 0L)
        var fails = s.getInt("f_$key", 0)
        if (updated > last && fails != 0) { s.edit().putInt("f_$key", 0).apply(); fails = 0 }
        if (fails >= maxFails) return false
        return System.currentTimeMillis() - last >= gapMs
    }

    @Synchronized fun attempt(c: Context, key: String) { sp(c).edit().putLong("t_$key", System.currentTimeMillis()).apply() }

    @Synchronized fun result(c: Context, key: String, ok: Boolean) {
        val s = sp(c)
        s.edit().putInt("f_$key", if (ok) 0 else s.getInt("f_$key", 0) + 1).apply()
        if (!ok && s.getInt("f_$key", 0) >= 2) NovaLog.warn("AUTOGATE", "Automatic job $key failed ${s.getInt("f_$key", 0)} times: it waits until you update by hand")
    }

    /** The person tapped Update by hand: the automatic block is lifted. */
    @Synchronized fun manual(c: Context, key: String) { sp(c).edit().putInt("f_$key", 0).apply() }

    fun nextText(c: Context, key: String, gapMs: Long): String {
        val last = sp(c).getLong("t_$key", 0L)
        if (last == 0L) return ""
        return java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US).format(java.util.Date(last + gapMs))
    }
}
