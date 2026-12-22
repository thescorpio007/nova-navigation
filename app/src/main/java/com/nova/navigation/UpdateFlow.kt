package com.nova.navigation

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import kotlin.concurrent.thread

/** Update dialogs. The install only starts after a tap on "Install"; Cancel is the default. */
object UpdateFlow {
    /** Build 70: a build downloaded and checked in the background, waiting for the person to tap Install. */
    @Volatile private var readyBuild = 0
    @Volatile private var readyFile: java.io.File? = null
    @Volatile private var autoBusy = false

    fun onWifi(c: android.content.Context): Boolean = try {
        val cm = c.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    } catch (_: Throwable) { false }

    /** Hourly: on Wi-Fi download the newer build and check it; then only the Install question is left. Never on mobile data. */
    fun auto(a: Activity) {
        if (autoBusy) return
        autoBusy = true
        thread {
            try {
                val info = Updater.check(a) ?: return@thread
                if (readyBuild == info.build && readyFile?.exists() == true) { a.runOnUiThread { askInstall(a, info, readyFile!!) }; return@thread }
                if (!onWifi(a)) {
                    NovaLog.info("UPDATE", "Build ${info.build} found; waiting for Wi-Fi (no mobile data is used)")
                    a.runOnUiThread { if (!a.isFinishing) T.toast(a, "Update waiting for Wi-Fi: build ${info.build}", Toast.LENGTH_SHORT).show() }
                    return@thread
                }
                NovaLog.info("UPDATE", "Wi-Fi: downloading build ${info.build} in the background")
                val f = Updater.download(a, info)
                if (f == null) { NovaLog.warn("UPDATE", "Automatic download failed: ${Updater.lastError}"); return@thread }
                readyBuild = info.build; readyFile = f
                NovaLog.info("UPDATE", "Build ${info.build} downloaded and the checksum matched; waiting for Install")
                a.runOnUiThread { askInstall(a, info, f) }
            } catch (e: Throwable) {
                NovaLog.warn("UPDATE", "Automatic update failed: ${e.message}")
            } finally { autoBusy = false }
        }
    }

    private fun askInstall(a: Activity, info: Updater.Info, f: java.io.File) {
        if (a.isFinishing) return
        if (!a.packageManager.canRequestPackageInstalls()) {
            T.toast(a, "Allow Nova Navigation to install apps, then check for updates again.", Toast.LENGTH_LONG).show()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            return
        }
        TBuilder(a)
            .setTitle("Install build ${info.build}?")
            .setMessage("It was downloaded on Wi-Fi and its checksum verified.")
            .setNegativeButton("Cancel") { _, _ -> UpdateWatcher.snooze(a) }
            .setPositiveButton("Install") { _, _ -> Updater.install(a, f) }
            .show()
    }

    fun run(a: Activity, manual: Boolean) {
        if (!manual && System.currentTimeMillis() < Prefs.updateSnoozeUntil(a)) return
        if (!manual && Prefs.autoWifiUpdate(a)) { auto(a); return }
        thread {
            val info = Updater.check(a)
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                if (info == null) {
                    if (manual) T.toast(a, "Up to date (build ${BuildInfo.label(a)})", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                TBuilder(a)
                    .setTitle("Update available: build ${info.build}")
                    .setMessage("Download and install now? You are on build ${BuildInfo.label(a)}.")
                    .setNegativeButton(if (manual) "Cancel" else "Later") { _, _ -> if (!manual) UpdateWatcher.snooze(a) }
                    .setPositiveButton(if (manual) "Install" else "Download") { _, _ -> download(a, info) }
                    .show()
            }
        }
    }

    private fun download(a: Activity, info: Updater.Info) {
        T.toast(a, "Downloading…", Toast.LENGTH_SHORT).show()
        thread {
            val f = Updater.download(a, info)
            a.runOnUiThread {
                if (f == null) {
                    T.toast(a, T.t("Download failed") + ": " + Updater.lastError, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                if (!a.packageManager.canRequestPackageInstalls()) {
                    T.toast(a, "Allow Nova Navigation to install apps, then check for updates again.", Toast.LENGTH_LONG).show()
                    a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
                    return@runOnUiThread
                }
                TBuilder(a)
                    .setTitle("Install build ${info.build}?")
                    .setMessage("The file was downloaded and its checksum verified.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Install") { _, _ -> Updater.install(a, f) }
                    .show()
            }
        }
    }
}
