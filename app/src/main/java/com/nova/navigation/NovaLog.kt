package com.nova.navigation

import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Issue and history record, kept on the phone (survives app restarts).
 * Every error, crash and key event is written here with the build number,
 * and the Log screen can share it so the problem can be diagnosed.
 */
object NovaLog {
    private const val FILE = "nova-events.log"
    private const val CRASH_FLAG = "last_crash"
    private const val MAX_BYTES = 512 * 1024

    private lateinit var app: Context

    fun init(context: Context) {
        app = context.applicationContext
        LinkLog.init(app)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                // build 213: a worker thread of a side feature (Ask AI, link, transfers ...) may fail without closing Nova
                if (Recovery.swallow(app, t, e)) { write("ERROR", "thread=${t.name} stopped, Nova keeps running", e); return@setDefaultUncaughtExceptionHandler }
            } catch (_: Throwable) {}
            try {
                write("CRASH", "thread=${t.name}", e)
                val glFail = t.name.contains("MapboxRender") && (e.message ?: "").contains("OpenGL ES")
                if (glFail) GlCheck.noteCrash(app) else BootGuard.markCrash(app)
                try {
                    val head = "Nova Navigation crash\n" + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "\nbuild " + BuildInfo.label(app) +
                        " · Android " + Build.VERSION.RELEASE + " · " + Build.MANUFACTURER + " " + Build.MODEL + "\nthread " + t.name + "\n\n" + e.stackTraceToString() +
                        "\n\n--- last log lines ---\n" + read().lines().takeLast(80).joinToString("\n")
                    DownloadStore.write(app, "Logs", "NovaNavigation-last-crash.txt", head.toByteArray())
                    // Build 106: kept for the connector; uploaded the next time Settings 9.0 is on
                    try { File(app.filesDir, "crash-pending.txt").writeText(head) } catch (_: Throwable) {}
                } catch (_: Throwable) {}
                app.getSharedPreferences("nova_nav", Context.MODE_PRIVATE)
                    .edit().putString(CRASH_FLAG, e.javaClass.simpleName + ": " + (e.message ?: "")).commit()
                try { Recovery.afterCrash(app, t, e) } catch (_: Throwable) {}
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
        info("START", "build ${BuildInfo.label(app)} · Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL}")
    }

    fun info(tag: String, msg: String) = write("INFO", "$tag: $msg", null)
    fun warn(tag: String, msg: String) = write("WARN", "$tag: $msg", null)
    fun error(tag: String, msg: String, e: Throwable? = null) = write("ERROR", "$tag: $msg", e)

    /** Returns and clears a note about a crash that happened in the previous run, if any. */
    fun takeLastCrash(): String? {
        val sp = app.getSharedPreferences("nova_nav", Context.MODE_PRIVATE)
        val v = sp.getString(CRASH_FLAG, null)
        if (v != null) sp.edit().remove(CRASH_FLAG).apply()
        return v
    }

    /** Build 106: a crash note waiting for the connector (null when none). */
    fun pendingCrash(): String? = try { File(app.filesDir, "crash-pending.txt").takeIf { it.exists() }?.readText() } catch (_: Throwable) { null }
    fun clearPendingCrash() { try { File(app.filesDir, "crash-pending.txt").delete() } catch (_: Throwable) {} }

    fun read(): String = try { file().readText() } catch (_: Exception) { "" }

    fun clear() { try { file().delete() } catch (_: Exception) {} }

    private fun file() = File(app.filesDir, FILE)

    @Synchronized
    private fun write(level: String, msg: String, e: Throwable?) {
        try {
            val f = file()
            if (f.exists() && f.length() > MAX_BYTES) {
                // keep the newest half
                val keep = f.readText().takeLast(MAX_BYTES / 2)
                f.writeText(keep)
            }
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val sb = StringBuilder("$ts [$level] $msg\n")
            if (e != null) sb.append(android.util.Log.getStackTraceString(e)).append('\n')
            f.appendText(sb.toString())
            LinkLog.fromNovaLog(level, msg)
        } catch (_: Throwable) {
            // logging must never crash the app
        }
    }
}
