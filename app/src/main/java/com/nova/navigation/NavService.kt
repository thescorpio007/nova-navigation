package com.nova.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** Build 70: a small "Nova is navigating" notification that keeps GPS, voice and rerouting alive while you use other apps. */
class NavService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("navrun", "Navigation", NotificationManager.IMPORTANCE_LOW))
            val pi = android.app.PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), android.app.PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, "navrun")
                .setSmallIcon(applicationInfo.icon)
                .setContentTitle(T.t("Nova Navigation is running"))
                .setContentText(T.t("Tap to return to the trip"))
                .setContentIntent(pi)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(79, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) else startForeground(79, n)
        } catch (e: Throwable) {
            NovaLog.warn("NAV", "Trip notification not started: ${e.javaClass.simpleName} ${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        fun start(c: Context) {
            try { androidx.core.content.ContextCompat.startForegroundService(c, Intent(c, NavService::class.java)) }
            catch (e: Throwable) { NovaLog.warn("NAV", "Trip service not started: ${e.javaClass.simpleName} ${e.message}") }
        }
        fun stop(c: Context) { try { c.stopService(Intent(c, NavService::class.java)) } catch (_: Throwable) {} }
    }
}
