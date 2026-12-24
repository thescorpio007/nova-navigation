package com.nova.navigation

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor

/** Build 115: the virtual network of "whole-phone internet through Nova". Started from the Internet sharing page. */
class NovaVpn : VpnService() {
    companion object {
        @Volatile var instance: NovaVpn? = null
        @Volatile var error = ""
        fun running(): Boolean = instance != null && VpnRelay.active()
        fun stop() { instance?.shutdown() }
    }

    private var tun: ParcelFileDescriptor? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { shutdown(); return START_NOT_STICKY }
        if (instance != null) return START_NOT_STICKY
        error = ""
        try {
            val b = Builder().setSession("Nova internet").addAddress("10.77.0.2", 32).addRoute("0.0.0.0", 0).addDnsServer("8.8.8.8").setMtu(1400)
            try { b.addDisallowedApplication(packageName) } catch (_: Throwable) {}
            val t = b.establish()
            if (t == null) { error = "Android did not allow the virtual network (permission missing)"; stopSelf(); return START_NOT_STICKY }
            tun = t
            instance = this
            VpnRelay.attach(this, t)
        } catch (e: Throwable) {
            error = "Could not start: ${e.javaClass.simpleName} ${e.message}"
            NovaLog.warn("VPN", error)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    fun shutdown() {
        try { VpnRelay.detach() } catch (_: Throwable) {}
        try { tun?.close() } catch (_: Throwable) {}
        tun = null
        instance = null
        stopSelf()
    }

    override fun onRevoke() { shutdown() }
    override fun onDestroy() { if (instance === this) shutdown(); super.onDestroy() }
}
