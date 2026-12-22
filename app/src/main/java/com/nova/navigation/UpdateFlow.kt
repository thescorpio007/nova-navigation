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
    fun run(a: Activity, manual: Boolean) {
        if (!manual && System.currentTimeMillis() < Prefs.updateSnoozeUntil(a)) return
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
