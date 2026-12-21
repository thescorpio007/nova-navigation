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

/** A small "Nova is running" notification that keeps the Car link alive when Nova is in the background. */
class CarLinkService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("carlink", "Car link", NotificationManager.IMPORTANCE_LOW))
            val pi = android.app.PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, "carlink")
                .setSmallIcon(applicationInfo.icon)
                .setContentTitle(T.t("Nova Car link is running"))
                .setContentText(T.t("Sharing the position with the other phone in the car"))
                .setContentIntent(pi)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(77, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(77, n)
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Notification not started: ${e.javaClass.simpleName} ${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }
}
