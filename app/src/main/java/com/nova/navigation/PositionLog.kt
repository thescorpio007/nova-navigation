package com.nova.navigation

import android.content.Context
import android.location.Location
import android.os.SystemClock
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Build 133: every position that reaches Nova from any source (satellite, Wi-Fi/mobile, fused, Car link), accepted or refused,
 * one CSV line each. Kept in a private file and copied to Download/NovaNavigation/Position every 5 minutes and when Nova stops.
 * It never leaves the phone by itself: Settings 21.14 sends it to the relay on request.
 */
object PositionLog {
    private const val HEADER = "time,uptime_s,source,lat,lon,accuracy_m,speed_ms,bearing,fix_age_s,sat_used,sat_seen,verdict,reason,gps_disturbed,gps_silent_s,providers\n"
    private const val KEEP_DAYS = 14
    private val lock = Any()
    private var app: Context? = null
    private var dayName = ""
    private var out: java.io.Writer? = null
    private var lastCopy = 0L
    @Volatile var providers = "?"
    // 20 s summary
    private class Cnt { var rec = 0; var ok = 0; var no = 0; var lastAcc = -1f; var lastAge = -1.0 }
    private val cnt = HashMap<String, Cnt>()
    private var lastSummary = 0L

    private fun dir(c: Context) = File(c.filesDir, "poslog").apply { mkdirs() }
    private fun day() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    fun fileName(d: String = day()) = "NovaPosition-$d.csv"
    fun file(c: Context): File = File(dir(c), fileName())

    fun attach(c: Context) { app = c.applicationContext }

    private fun open(c: Context) {
        val d = day()
        if (out != null && d == dayName) return
        try { out?.close() } catch (_: Throwable) {}
        dayName = d
        val f = File(dir(c), fileName(d))
        val fresh = !f.exists() || f.length() == 0L
        out = java.io.BufferedWriter(java.io.FileWriter(f, true), 16384)
        if (fresh) out!!.write(HEADER)
        cleanOld(c)
    }

    private fun cleanOld(c: Context) {
        try {
            val limit = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
            dir(c).listFiles()?.forEach { if (it.lastModified() < limit) it.delete() }
        } catch (_: Throwable) {}
    }

    fun add(l: Location, src: String, verdict: String, reason: String, used: Int, seen: Int, disturbed: Boolean, silentS: Long) {
        val c = app ?: return
        if (!Prefs.posLog(c)) return
        try {
            val now = SystemClock.elapsedRealtime()
            val age = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1e9
            synchronized(lock) {
                val k = cnt.getOrPut(src) { Cnt() }
                k.rec++; if (verdict == "accepted") k.ok++ else k.no++
                k.lastAcc = if (l.hasAccuracy()) l.accuracy else -1f; k.lastAge = age
                open(c)
                val t = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
                out!!.write(String.format(Locale.US, "%s,%d,%s,%.6f,%.6f,%s,%s,%s,%.1f,%d,%d,%s,%s,%s,%d,%s\n",
                    t, now / 1000, src, l.latitude, l.longitude,
                    if (l.hasAccuracy()) String.format(Locale.US, "%.0f", l.accuracy) else "",
                    if (l.hasSpeed()) String.format(Locale.US, "%.1f", l.speed) else "",
                    if (l.hasBearing()) String.format(Locale.US, "%.0f", l.bearing) else "",
                    age, used, seen, verdict, reason.replace(',', ';'), if (disturbed) "1" else "0", silentS, providers))
            }
            summary(now, used, seen, silentS)
            if (now - lastCopy > 300_000) { lastCopy = now; copyOut(c) }
        } catch (_: Throwable) {}
    }

    /** Every 20 s one line in the Nova log with what each source delivered. */
    private fun summary(now: Long, used: Int, seen: Int, silentS: Long) {
        if (now - lastSummary < 20_000) return
        lastSummary = now
        val sb = StringBuilder("Position sources in the last 20 s: ")
        synchronized(lock) {
            if (cnt.isEmpty()) sb.append("none received") else cnt.entries.sortedBy { it.key }.forEach { (k, v) ->
                sb.append("$k ${v.rec} in (${v.ok} used, ${v.no} refused, last ±${v.lastAcc.toInt()} m, ${"%.0f".format(Locale.US, v.lastAge)} s old); ")
            }
            cnt.clear()
        }
        sb.append("satellites used $used of $seen seen; no satellite fix for $silentS s; providers $providers")
        NovaLog.info("GPS", sb.toString())
    }

    /** Called every second by the location engine so the summary also appears when nothing arrives. */
    fun tick(used: Int, seen: Int, silentS: Long) {
        val c = app ?: return
        if (!Prefs.posLog(c)) return
        summary(SystemClock.elapsedRealtime(), used, seen, silentS)
    }

    fun flushAndCopy() { app?.let { copyOut(it) } }

    fun flush() { try { synchronized(lock) { out?.flush() } } catch (_: Throwable) {} }

    /** Copies today's file (and keeps older ones that are already there) to Download/NovaNavigation/Position. */
    fun copyOut(c: Context) {
        Thread {
            try {
                flush()
                val f = file(c)
                if (f.exists() && f.length() > 0) DownloadStore.copyFile(c, "Position", f.name, f, "text/csv")
            } catch (e: Throwable) { NovaLog.warn("FILES", "Position log not copied: ${e.message}") }
        }.start()
    }

    fun sizeText(c: Context): String {
        val files = dir(c).listFiles()?.filter { it.name.endsWith(".csv") } ?: emptyList()
        val kb = files.sumOf { it.length() } / 1024
        return "${files.size} files, ${if (kb > 2048) "${kb / 1024} MB" else "$kb KB"}"
    }

    /** The last part of today's file with the header, for the relay (GitHub allows large files; 1.5 MB is plenty). */
    fun tailForRelay(c: Context): String? {
        flush()
        val f = file(c)
        if (!f.exists()) return null
        val max = 1_500_000L
        return try {
            if (f.length() <= max) f.readText() else {
                val raf = java.io.RandomAccessFile(f, "r")
                raf.seek(f.length() - max)
                val b = ByteArray(max.toInt()); raf.readFully(b); raf.close()
                val s = String(b)
                HEADER + s.substring(s.indexOf('\n') + 1)
            }
        } catch (_: Throwable) { null }
    }
}
