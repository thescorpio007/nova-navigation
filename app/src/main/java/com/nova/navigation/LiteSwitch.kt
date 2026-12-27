package com.nova.navigation

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

/**
 * Build 144: the normal app carries Nova Lite inside it (assets/NovaLite.apk, put there by the build). When the chip cannot give
 * OpenGL ES 3.0 the map screen offers "Switch to Nova Lite": the inside copy is unpacked and the Android install screen opens.
 * Same package and same signature, so the data, keys, family room and settings stay. Nova Lite itself carries no copy.
 */
object LiteSwitch {
    private const val ASSET = "NovaLite.apk"
    @Volatile private var asked = false

    fun available(a: Activity): Boolean = !NovaFlavor.LITE && try { a.assets.open(ASSET).use { true } } catch (_: Throwable) { false }

    /** Asks once per start on a device that cannot draw the normal map. */
    fun askOnce(a: Activity) {
        if (asked) return
        asked = true
        offer(a)
    }

    fun offer(a: Activity) {
        if (a.isFinishing) return
        TBuilder(a)
            .setTitle("Switch to Nova Lite?")
            .setMessage("This device cannot draw the normal map because its chip has no OpenGL ES 3.0. Nova Lite is inside this app: it draws a simpler map and keeps all your data, keys, family room and settings. Android will ask you to install it once.")
            .setNegativeButton("Cancel") { _, _ -> }
            .setPositiveButton("Switch") { _, _ -> start(a) }
            .show()
    }

    private fun start(a: Activity) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            T.toast(a, "Allow Nova Navigation to install apps, then tap Switch to Nova Lite again.", Toast.LENGTH_LONG).show()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            return
        }
        thread {
            try {
                val dir = File(a.getExternalFilesDir(null), "updates")
                dir.mkdirs()
                val f = File(dir, "NovaLite.apk")
                a.assets.open(ASSET).use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                NovaLog.info("LITE", "Nova Lite unpacked (${f.length()} bytes); opening the install screen")
                a.runOnUiThread { try { Updater.install(a, f) } catch (e: Throwable) { fail(a, e) } }
            } catch (e: Throwable) {
                a.runOnUiThread { fail(a, e) }
            }
        }
    }

    private fun fail(a: Activity, e: Throwable) {
        NovaLog.error("LITE", "Nova Lite could not be prepared", e)
        T.toast(a, "Nova Lite could not be prepared. Details are in Issues & history.", Toast.LENGTH_LONG).show()
    }

    /** Build 148: a question that offers the other app (normal app: Nova Lite; Nova Lite: the normal Nova). */
    fun otherDialog(a: Activity) {
        if (NovaFlavor.LITE) {
            TBuilder(a)
                .setTitle("Switch back to the normal Nova?")
                .setMessage("The normal Nova draws the full map with 3D and vector traffic, but needs a chip with OpenGL ES 3.0 and a download of about 80 MB. All your data, keys, family room and settings stay. Android will ask you to install it.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Download") { _, _ -> getOther(a, false) }
                .show()
        } else offer(a, true)
    }

    private fun offer(a: Activity, fromSettings: Boolean) {
        if (a.isFinishing) return
        TBuilder(a)
            .setTitle("Switch to Nova Lite?")
            .setMessage("Nova Lite draws a simpler, lighter map and keeps all your data, keys, family room and settings. Android will ask you to install it once. You can switch back later from Settings 23.4.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Switch") { _, _ -> start(a) }
            .show()
    }

    /** Downloads the other app from GitHub (the normal Nova from Nova Lite, or Nova Lite from a normal app) and opens the install screen. */
    fun getOther(a: Activity, lite: Boolean) {
        T.toast(a, "Downloading… please wait", Toast.LENGTH_LONG).show()
        thread {
            try {
                val info = Updater.check(a, lite, true)
                if (info == null) { a.runOnUiThread { T.toast(a, "No download found. Check the internet and try again.", Toast.LENGTH_LONG).show() }; return@thread }
                val f = Updater.download(a, info)
                if (f == null) { a.runOnUiThread { T.toast(a, T.t("Download failed") + ": " + Updater.lastError, Toast.LENGTH_LONG).show() }; return@thread }
                a.runOnUiThread {
                    if (!a.packageManager.canRequestPackageInstalls()) {
                        T.toast(a, "Allow Nova Navigation to install apps, then try again.", Toast.LENGTH_LONG).show()
                        a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
                    } else try { Updater.install(a, f) } catch (e: Throwable) { fail(a, e) }
                }
            } catch (e: Throwable) { a.runOnUiThread { fail(a, e) } }
        }
    }
}
