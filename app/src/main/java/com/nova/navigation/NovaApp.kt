package com.nova.navigation

import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper

class NovaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        try { BootGuard.check(this) } catch (_: Throwable) {}
        try { Prefs.sanitize(this) } catch (_: Throwable) {}
        try { Prefs.firstRunDefaults(this) } catch (_: Throwable) {}
        try { Prefs.defaultsV100(this) } catch (_: Throwable) {}
        try { Prefs.defaultsV105(this) } catch (_: Throwable) {}
        NovaLog.init(this)
        T.init(this)
        try { Thread { DownloadStore.ensureFolders(applicationContext) }.start() } catch (_: Throwable) {}
        // after Shut off the hourly search stays off until Nova is opened again (a light daily job runs instead)
        if (!Prefs.shutOff(this)) UpdateWatcher.start(this)
        try { KeyGuard.start(this) } catch (_: Throwable) {}
        try { NetShare.startKeepAlive(this) } catch (_: Throwable) {}
        try { VoiceGuide.probe(this) } catch (_: Throwable) {}
        try { SettingsDump.start(this) } catch (_: Throwable) {}
    }

    companion object {
        @Volatile var instance: Application? = null

        /** Shut off: stops everything Nova runs and ends the process, so nothing uses the battery. */
        fun shutDown(a: Activity) {
            val c = a.applicationContext
            NovaLog.info("APP", "Shut off: closing everything")
            Prefs.setShutOff(c, true)
            try { CarLink.stop() } catch (_: Throwable) {}
            try { KeepGpsService.stop(c) } catch (_: Throwable) {}
            try { LocationHub.stopAll() } catch (_: Throwable) {}
            try { UpdateWatcher.stopAll() } catch (_: Throwable) {}
            try { (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll() } catch (_: Throwable) {}
            try { UpdateJob.schedule(c) } catch (_: Throwable) {}
            try { a.finishAndRemoveTask() } catch (_: Throwable) { a.finishAffinity() }
            Handler(Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 600)
        }
    }
}
