package com.nova.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Build 139: after you leave Nova, a small notification keeps the satellites open for the time in Settings 10.4,
 * so the GPS is still locked when you come back. It holds its own use of the location engine and lets go when the time ends.
 */
class KeepGpsService : Service() {
    private var held = false
    private val h = Handler(Looper.getMainLooper())
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val min = intent?.getIntExtra("min", 5) ?: 5
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("keepgps", "GPS kept ready", NotificationManager.IMPORTANCE_LOW))
            val pi = android.app.PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK), android.app.PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, "keepgps")
                .setSmallIcon(applicationInfo.icon)
                .setContentTitle(T.t("Nova keeps the GPS ready"))
                .setContentText(T.t("Tap to return. It stops by itself."))
                .setContentIntent(pi)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(80, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(80, n)
        } catch (e: Throwable) {
            NovaLog.warn("GPS", "Keep-GPS notification not started: ${e.javaClass.simpleName} ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!held) { LocationHub.start(applicationContext); held = true }
        h.removeCallbacksAndMessages(null)
        if (min > 0) h.postDelayed({
            NovaLog.info("GPS", "GPS stopped after the wait time away from Nova ($min min)")
            stopSelf()
        }, min * 60_000L)
        NovaLog.info("GPS", "GPS kept ready in the background (${if (min > 0) "$min min" else "until you return"})")
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        if (held) { held = false; try { LocationHub.stop() } catch (_: Throwable) {} }
        super.onDestroy()
    }

    companion object {
        fun start(c: Context, min: Int) {
            try {
                val i = Intent(c, KeepGpsService::class.java).putExtra("min", min)
                androidx.core.content.ContextCompat.startForegroundService(c, i)
            } catch (e: Throwable) { NovaLog.warn("GPS", "Keep-GPS service not started: ${e.javaClass.simpleName} ${e.message}") }
        }
        fun stop(c: Context) { try { c.stopService(Intent(c, KeepGpsService::class.java)) } catch (_: Throwable) {} }
    }
}
