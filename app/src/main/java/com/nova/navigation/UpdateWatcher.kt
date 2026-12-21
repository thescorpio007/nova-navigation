package com.nova.navigation

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

/**
 * Looks for a new build every hour while Nova is running (also in the background while the Car link notification keeps it alive).
 * After "Later" the search pauses for one day. With Nova on screen the update popup shows; otherwise a notification.
 */
object UpdateWatcher {
    const val HOUR = 3_600_000L
    const val DAY = 24 * HOUR
    private val handler = Handler(Looper.getMainLooper())
    private var app: Context? = null
    @Volatile var foreground: Activity? = null

    private val tick = object : Runnable {
        override fun run() {
            try { check() } catch (e: Throwable) { NovaLog.warn("UPDATE", "Hourly check failed: ${e.message}") }
            handler.postDelayed(this, HOUR)
        }
    }

    fun start(c: Context) {
        if (app != null) return
        app = c.applicationContext
        handler.postDelayed(tick, 5 * 60_000L)
    }

    /** True when an hourly check is due and the person has not tapped Later in the last day. */
    fun due(c: Context): Boolean {
        val now = System.currentTimeMillis()
        return now >= Prefs.updateSnoozeUntil(c) && now - Prefs.lastUpdateCheck(c) > HOUR - 60_000L
    }

    fun snooze(c: Context) {
        Prefs.setUpdateSnoozeUntil(c, System.currentTimeMillis() + DAY)
        NovaLog.info("UPDATE", "Later: the update search resumes in one day")
        try { (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(78) } catch (_: Throwable) {}
    }

    private fun check() {
        val c = app ?: return
        if (!due(c)) return
        val act = foreground
        if (act != null && !act.isFinishing) { UpdateFlow.run(act, manual = false); return }
        thread { notifyNew(c) }
    }

    /** Looks for a newer build and posts the update notification once per build. Runs off the main thread. */
    fun notifyNew(c: Context) {
            val info = Updater.check(c)
            val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (info == null) { nm.cancel(78); return }
            if (Prefs.lastNotifiedBuild(c) == info.build) return
            if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                NovaLog.info("UPDATE", "Build ${info.build} found; notifications are not allowed (Settings 12), shown when Nova opens")
                return
            }
            try {
                if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
                val i = Intent(c, MainActivity::class.java).putExtra("update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val pi = PendingIntent.getActivity(c, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val n = Notification.Builder(c, "updates").setSmallIcon(c.applicationInfo.icon)
                    .setContentTitle(T.t("Update available") + ": build " + info.build)
                    .setContentText(T.t("Tap to open Nova and install it"))
                    .setContentIntent(pi).setAutoCancel(true).build()
                nm.notify(78, n)
                Prefs.setLastNotifiedBuild(c, info.build)
                NovaLog.info("UPDATE", "Notification sent for build ${info.build}")
            } catch (e: Throwable) { NovaLog.warn("UPDATE", "Notification failed: ${e.message}") }
    }

    fun stopAll() { handler.removeCallbacks(tick); app = null }
}
