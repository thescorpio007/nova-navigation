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
    @Volatile private var readyNoticed = 0

    /** Build 197: both apps look every 15 minutes, and at once when internet or Wi-Fi appears. */
    val interval: Long get() = 15 * 60_000L

    private val tick = object : Runnable {
        override fun run() {
            try { check() } catch (e: Throwable) { NovaLog.warn("UPDATE", "Update check failed: ${e.message}") }
            handler.postDelayed(this, interval)
        }
    }

    fun start(c: Context) {
        if (app != null) return
        app = c.applicationContext
        handler.postDelayed(tick, 20_000L)
        watchNetwork(c)
    }

    private var lastKick = 0L
    /** Build 154 (Lite): the moment any internet appears a check runs at once (at most one every 30 s). */
    private fun watchNetwork(c: Context) {
        try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            Compat.watchNet(cm, object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: android.net.Network) {
                    val now = System.currentTimeMillis()
                    if (now - lastKick < 30_000L) return
                    lastKick = now
                    NovaLog.info("UPDATE", "Internet found: checking for a new build now")
                    handler.postDelayed({ try { checkNow() } catch (_: Throwable) {} }, 3000)
                }
            })
        } catch (e: Throwable) { NovaLog.warn("UPDATE", "Network watch not started: ${e.message}") }
    }

    /** A check that ignores the 15-minute spacing (still respects Later = one day). */
    fun checkNow() {
        val c = app ?: return
        if (System.currentTimeMillis() < Prefs.updateSnoozeUntil(c)) return
        val act = foreground
        if (act != null && !act.isFinishing) { UpdateFlow.run(act, manual = false); return }
        thread { notifyNew(c) }
    }

    /** True when an hourly check is due and the person has not tapped Later in the last day. */
    fun due(c: Context): Boolean {
        val now = System.currentTimeMillis()
        return now >= Prefs.updateSnoozeUntil(c) && now - Prefs.lastUpdateCheck(c) > interval - 60_000L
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
            val ready = try { UpdateFlow.prefetch(c, info) } catch (_: Throwable) { false }
            if (Prefs.lastNotifiedBuild(c) == info.build && !ready) return
            if (Prefs.lastNotifiedBuild(c) == info.build && Prefs.lastNotifiedBuild(c) == readyNoticed) return
            if (ready) readyNoticed = info.build
            if (Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(c, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                NovaLog.info("UPDATE", "Build ${info.build} found; notifications are not allowed (Settings 15), shown when Nova opens")
                return
            }
            try {
                if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
                val i = Intent(c, MainActivity::class.java).putExtra("update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val pi = PendingIntent.getActivity(c, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val n = Compat.nb(c, "updates").setSmallIcon(c.applicationInfo.icon)
                    .setContentTitle(T.t("Update available") + ": build " + info.build)
                    .setContentText(if (ready) T.t("Downloaded. Tap to open Nova and install it") else T.t("Tap to open Nova and install it"))
                    .setContentIntent(pi).setAutoCancel(true).build()
                nm.notify(78, n)
                Prefs.setLastNotifiedBuild(c, info.build)
                NovaLog.info("UPDATE", "Notification sent for build ${info.build}")
            } catch (e: Throwable) { NovaLog.warn("UPDATE", "Notification failed: ${e.message}") }
    }

    fun notifyLocal(c: Context, build: Int) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("updates", "Updates", NotificationManager.IMPORTANCE_DEFAULT))
        val i = Intent(c, MainActivity::class.java).putExtra("update", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(c, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(78, Compat.nb(c, "updates").setSmallIcon(c.applicationInfo.icon)
            .setContentTitle(T.t("Update available") + ": build " + build).setContentText(T.t("Tap to open Nova and install it")).setContentIntent(pi).setAutoCancel(true).build())
    }

    fun stopAll() { handler.removeCallbacks(tick); app = null }
}
