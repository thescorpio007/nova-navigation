package com.nova.navigation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/** Build 92: starts Nova when the device starts, only when Settings 12.7 is on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent?) {
        val act = i?.action ?: return
        if (act != Intent.ACTION_BOOT_COMPLETED && !act.endsWith("QUICKBOOT_POWERON")) return
        val app = c.applicationContext
        try {
            if (!Prefs.autoBoot(app)) return
            NovaLog.info("BOOT", "The device started: Nova starts by itself (Settings 12.7)")
            Prefs.setShutOff(app, false)
            try { UpdateWatcher.start(app) } catch (_: Throwable) {}
            try { if (Prefs.carLinkOn(app)) CarLink.start(app) } catch (e: Throwable) { NovaLog.warn("BOOT", "Car link not started: ${e.message}") }
            if (Prefs.autoBootOpen(app)) {
                if (!android.provider.Settings.canDrawOverlays(app)) {
                    NovaLog.warn("BOOT", "The map was not opened: Display over other apps is not allowed (Settings 12.1)")
                    return
                }
                val pr = goAsync()
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        NovaLog.info("BOOT", "The map was opened")
                    } catch (e: Throwable) { NovaLog.warn("BOOT", "The map could not be opened: ${e.message}") }
                    try { pr.finish() } catch (_: Throwable) {}
                }, 4000)
            }
        } catch (e: Throwable) { NovaLog.warn("BOOT", "Start at boot failed: ${e.message}") }
    }
}
