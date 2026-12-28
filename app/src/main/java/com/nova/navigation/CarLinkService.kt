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
    @Volatile private var running = false
    private var lastSig = ""

    private fun build(): Notification {
        val pi = android.app.PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), android.app.PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, "carlink").setSmallIcon(applicationInfo.icon).setContentIntent(pi).setOngoing(true).setOnlyAlertOnce(true)
        val bn = try { NetShare.banner(this) } catch (_: Throwable) { null }
        if (bn == null) {
            b.setContentTitle(T.t("Nova Car link is running")).setContentText(T.t("Sharing the position with the other phone in the car"))
        } else {
            b.setContentTitle(bn.title).setContentText(bn.collapsed)
            val st = Notification.InboxStyle().setBigContentTitle(bn.title)
            bn.lines.forEach { st.addLine(it) }
            b.setStyle(st)
        }
        return b.build()
    }

    override fun onDestroy() { running = false; super.onDestroy() }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("carlink", "Car link", NotificationManager.IMPORTANCE_LOW))
            val n = build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(77, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(77, n)
            if (!running) {
                running = true
                Thread {
                    while (running) {
                        try { Thread.sleep(2000) } catch (_: Throwable) {}
                        try {
                            val bn = NetShare.banner(this)
                            val sig = if (bn == null) "" else bn.title + "|" + bn.collapsed + "|" + bn.lines.joinToString("|")
                            if (sig != lastSig) { lastSig = sig; nm.notify(77, build()) }
                        } catch (_: Throwable) {}
                    }
                }.apply { name = "nova-carlink-notif"; isDaemon = true }.start()
            }
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Notification not started: ${e.javaClass.simpleName} ${e.message}")
            stopSelf()
        }
        return START_NOT_STICKY
    }
}
