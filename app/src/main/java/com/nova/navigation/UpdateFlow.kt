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

    /** Build 198: in the background (no screen open) the new build is downloaded at once on Wi-Fi (Lite: any internet). Blocking: call from a thread. */
    @Synchronized fun prefetch(c: android.content.Context, info: Updater.Info): Boolean {
        if (readyBuild == info.build && readyFile?.exists() == true) return true
        if (autoBusy) return false
        if (!NovaFlavor.LITE && !onWifi(c)) { NovaLog.info("UPDATE", "Build ${info.build} found in the background; waiting for Wi-Fi"); return false }
        autoBusy = true
        try {
            NovaLog.info("UPDATE", "Downloading build ${info.build} in the background" + (if (NovaFlavor.LITE) " (Lite: any internet)" else " (Wi-Fi)"))
            var f: java.io.File? = null
            for (attempt in 1..3) {
                f = Updater.download(c, info)
                if (f != null) break
                NovaLog.warn("UPDATE", "Background download attempt $attempt failed: ${Updater.lastError}")
                if (attempt < 3) Thread.sleep(5000L * attempt)
            }
            if (f == null) return false
            readyBuild = info.build; readyFile = f
            NovaLog.info("UPDATE", "Build ${info.build} downloaded and the checksum matched; waiting for Install")
            return true
        } catch (e: Throwable) { NovaLog.warn("UPDATE", "Background download failed: ${e.message}"); return false
        } finally { autoBusy = false }
    }
    /** Set by the main page: true while a trip is running (the install screen waits until it ends). */
    @Volatile var driving: () -> Boolean = { false }

    private var pill: android.widget.TextView? = null

    /** Build 124: a small pill above the bottom bar with only the percentage. */
    private fun showPill(a: Activity, text: String, green: Boolean) {
        a.runOnUiThread {
            try {
                val root = a.findViewById<android.view.ViewGroup>(android.R.id.content)
                val p = pill ?: android.widget.TextView(a).also { tv ->
                    tv.textSize = 16f; tv.setTypeface(tv.typeface, android.graphics.Typeface.BOLD)
                    tv.gravity = android.view.Gravity.CENTER
                    tv.setPadding(Ui.dp(a, 18), Ui.dp(a, 8), Ui.dp(a, 18), Ui.dp(a, 8))
                    tv.elevation = Ui.dp(a, 12).toFloat()
                    root.addView(tv, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = Ui.dp(a, 150) })
                    pill = tv
                }
                if (p.parent == null) root.addView(p, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL).apply { bottomMargin = Ui.dp(a, 150) })
                p.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = Ui.dp(a, 20).toFloat(); setColor(if (green) 0xFFEAF3DE.toInt() else 0xFFF1DDD6.toInt()) }
                p.setTextColor(if (green) 0xFF173404.toInt() else 0xFF4A1B0C.toInt())
                p.text = (if (green) "✓ " else "⬇ ") + text
                p.visibility = android.view.View.VISIBLE
            } catch (_: Throwable) {}
        }
    }
    private fun hidePill(a: Activity, afterMs: Long = 0) {
        a.runOnUiThread { try { val p = pill; if (p != null) p.postDelayed({ p.visibility = android.view.View.GONE; (p.parent as? android.view.ViewGroup)?.removeView(p); pill = null }, afterMs) } catch (_: Throwable) {} }
    }

    /** The checked file is ready: the Android install screen opens by itself (waits while a trip is running). */
    private fun installWhenFree(a: Activity, f: java.io.File) {
        thread {
            var waited = 0
            while (driving() && waited < 6 * 3600) { Thread.sleep(5000); waited += 5 }
            a.runOnUiThread {
                if (!a.packageManager.canRequestPackageInstalls()) {
                    T.toast(a, "Allow Nova Navigation to install apps, then check for updates again.", Toast.LENGTH_LONG).show()
                    a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
                } else { NovaLog.info("UPDATE", "Starting the install screen"); Updater.install(a, f) }
                hidePill(a, 1500)
            }
        }
    }

    fun onWifi(c: android.content.Context): Boolean = try {
        if (SimNet.noInternet || SimNet.noWifi) false else run {
        val cm = c.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
    } catch (_: Throwable) { false }

    /** Hourly: on Wi-Fi download the newer build and check it; then only the Install question is left. Never on mobile data. */
    fun auto(a: Activity) {
        if (autoBusy) return
        autoBusy = true
        thread {
            try {
                val info = Updater.check(a) ?: return@thread
                if (readyBuild == info.build && readyFile?.exists() == true) { a.runOnUiThread { askInstall(a, info, readyFile!!) }; return@thread }
                if (!NovaFlavor.LITE && !onWifi(a)) {
                    NovaLog.info("UPDATE", "Build ${info.build} found; waiting for Wi-Fi (no mobile data is used)")
                    a.runOnUiThread { if (!a.isFinishing) T.toast(a, "Update waiting for Wi-Fi: build ${info.build}", Toast.LENGTH_SHORT).show() }
                    return@thread
                }
                NovaLog.info("UPDATE", "Downloading build ${info.build} in the background" + (if (NovaFlavor.LITE) " (Lite: on any internet)" else " (Wi-Fi)"))
                var f: java.io.File? = null
                for (attempt in 1..(if (NovaFlavor.LITE) 4 else 1)) {
                    f = Updater.download(a, info)
                    if (f != null) break
                    NovaLog.warn("UPDATE", "Download attempt $attempt failed: ${Updater.lastError}")
                    if (attempt < 4 && NovaFlavor.LITE) Thread.sleep(5000L * attempt)
                }
                if (f == null) { NovaLog.warn("UPDATE", "Automatic download failed: ${Updater.lastError}"); a.runOnUiThread { if (!a.isFinishing) T.toast(a, T.t("Update download failed") + ": " + Updater.lastError.take(100), Toast.LENGTH_LONG).show() }; return@thread }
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
            .setMessage(if (NovaFlavor.LITE) "It was downloaded and its checksum verified." else "It was downloaded on Wi-Fi and its checksum verified.")
            .setNegativeButton("Cancel") { _, _ -> UpdateWatcher.snooze(a) }
            .setNeutralButton(if (NovaFlavor.LITE) "Normal Nova instead" else "Nova Lite instead") { _, _ -> LiteSwitch.getOther(a, !NovaFlavor.LITE) }
            .setPositiveButton("Install") { _, _ -> Updater.install(a, f) }
            .show()
    }

    /** Build 154: a verified Lite update that the owner's phone sent over the room link: the same Install question. */
    fun offerLocal(c: android.content.Context, build: Int, f: java.io.File, from: String) {
        readyBuild = build; readyFile = f
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val a = UpdateWatcher.foreground
            if (a != null && !a.isFinishing) {
                if (!a.packageManager.canRequestPackageInstalls()) {
                    T.toast(a, "Allow Nova Navigation to install apps, then tap Install.", Toast.LENGTH_LONG).show()
                    try { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))) } catch (_: Throwable) {}
                    return@post
                }
                TBuilder(a)
                    .setTitle("Install build $build?")
                    .setMessage("$from sent this update and Nova checked that it is Nova Lite, signed with the same key as this app.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Install") { _, _ -> Updater.install(a, f) }
                    .show()
            } else try { UpdateWatcher.notifyLocal(c, build) } catch (_: Throwable) {}
        }
    }

    fun run(a: Activity, manual: Boolean) {
        val rf = readyFile
        if (rf != null && rf.exists() && readyBuild > (BuildInfo.label(a).filter { it.isDigit() }.toIntOrNull() ?: 0) && readyBuild > 0) {
            askInstall(a, Updater.Info(readyBuild, "", "", ""), rf)
            if (!manual) return
        }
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
                    .setNeutralButton(if (NovaFlavor.LITE) "Normal Nova instead" else "Nova Lite instead") { _, _ -> LiteSwitch.getOther(a, !NovaFlavor.LITE) }
                    .setPositiveButton(if (manual) "Install" else "Download") { _, _ -> download(a, info) }
                    .show()
            }
        }
    }

    private fun download(a: Activity, info: Updater.Info) {
        showPill(a, "0 %", false)
        thread {
            val f = Updater.download(a, info) { p -> showPill(a, "$p %", false) }
            if (f == null) {
                showPill(a, T.t("Download failed"), false)
                hidePill(a, 4000)
                a.runOnUiThread { T.toast(a, T.t("Download failed") + ": " + Updater.lastError, Toast.LENGTH_LONG).show() }
                return@thread
            }
            showPill(a, "100 %", true)
            NovaLog.info("UPDATE", "Build ${info.build} downloaded and the checksum matched; the install screen opens by itself")
            installWhenFree(a, f)
        }
    }
}
