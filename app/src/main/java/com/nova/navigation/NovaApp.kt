package com.nova.navigation

import android.app.Application

class NovaApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NovaLog.init(this)
        T.init(this)
    }
}
