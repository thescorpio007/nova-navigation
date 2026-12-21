package com.nova.navigation

import android.app.Application

class NovaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        try { Prefs.firstRunDefaults(this) } catch (_: Throwable) {}
        NovaLog.init(this)
        T.init(this)
        UpdateWatcher.start(this)
    }
}
