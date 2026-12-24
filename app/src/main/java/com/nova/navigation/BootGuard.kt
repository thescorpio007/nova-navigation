package com.nova.navigation

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * Build 88: crash-loop guard. When Nova crashes twice in a row within its first 20 seconds, the next start uses default
 * settings (provider keys are kept) and says so; the previous settings are saved and Settings 15.4 can put them back.
 */
object BootGuard {
    private fun bp(c: Context) = c.getSharedPreferences("nova_boot", Context.MODE_PRIVATE)

    fun check(c: Context) {
        val b = bp(c)
        val now = System.currentTimeMillis()
        val crashedBefore = b.getBoolean("pending", false) && b.getBoolean("crashed", false) && now - b.getLong("last", 0L) < 120_000L
        var n = if (crashedBefore) b.getInt("n", 0) + 1 else 0
        val e = b.edit()
        if (n >= 2) {
            try {
                Backup.snapshot(c)
                c.getSharedPreferences("nova_nav", Context.MODE_PRIVATE).edit().clear().commit()
                e.putBoolean("notice", true)
            } catch (_: Throwable) {}
            n = 0
        }
        e.putInt("n", n).putBoolean("pending", true).putBoolean("crashed", false).putLong("last", now).commit()
        Handler(Looper.getMainLooper()).postDelayed({ bp(c).edit().putBoolean("pending", false).putInt("n", 0).apply() }, 20_000L)
    }

    fun markCrash(c: Context) { try { bp(c).edit().putBoolean("crashed", true).commit() } catch (_: Throwable) {} }

    fun takeNotice(c: Context): Boolean {
        val b = bp(c)
        val v = b.getBoolean("notice", false)
        if (v) b.edit().putBoolean("notice", false).apply()
        return v
    }
}
