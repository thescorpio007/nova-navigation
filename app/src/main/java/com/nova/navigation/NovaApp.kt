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
        try { registerActivityLifecycleCallbacks(QuietKeyboard) } catch (_: Throwable) {}
        try { registerActivityLifecycleCallbacks(Stall.Guard) } catch (_: Throwable) {}
        try { BootGuard.check(this) } catch (_: Throwable) {}
        try { Prefs.sanitize(this) } catch (_: Throwable) {}
        try { Prefs.firstRunDefaults(this) } catch (_: Throwable) {}
        try { Prefs.defaultsV100(this) } catch (_: Throwable) {}
        try { Prefs.defaultsV105(this) } catch (_: Throwable) {}
        NovaLog.init(this)
        try { Recovery.init(this); Recovery.start(this) } catch (_: Throwable) {}
        T.init(this)
        try { Thread { DownloadStore.ensureFolders(applicationContext) }.start() } catch (_: Throwable) {}
        // after Shut off the hourly search stays off until Nova is opened again (a light daily job runs instead)
        if (!Prefs.shutOff(this)) UpdateWatcher.start(this)
        try { KeyGuard.start(this) } catch (_: Throwable) {}
        try { NetShare.startKeepAlive(this) } catch (_: Throwable) {}
        try { VoiceGuide.probe(this) } catch (_: Throwable) {}
        try { SettingsDump.start(this) } catch (_: Throwable) {}
        try { LinkStats.start(this) } catch (_: Throwable) {}
        try { Stall.start(this) } catch (_: Throwable) {}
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


/**
 * Build 156: the keyboard never opens by itself in any Nova screen. It opens only when the person taps inside a text field.
 * Each screen starts with the keyboard hidden and no text field holding the cursor.
 */
object QuietKeyboard : android.app.Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {
        try {
            val w = a.window
            val adjust = w.attributes.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
            w.setSoftInputMode(adjust or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        } catch (_: Throwable) {}
    }
    override fun onActivityResumed(a: android.app.Activity) {
        val d = a.window?.decorView ?: return
        val quiet = Runnable {
            try {
                if (a.isFinishing) return@Runnable
                val f = a.currentFocus
                if (f is android.widget.EditText) {
                    f.clearFocus()
                    d.isFocusableInTouchMode = true
                    d.requestFocus()
                    (a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(f.windowToken, 0)
                }
            } catch (_: Throwable) {}
        }
        d.postDelayed(quiet, 150)
        d.postDelayed(quiet, 700)
    }
    override fun onActivityStarted(a: android.app.Activity) {}
    override fun onActivityPaused(a: android.app.Activity) {}
    override fun onActivityStopped(a: android.app.Activity) {}
    override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
    override fun onActivityDestroyed(a: android.app.Activity) {}
}
