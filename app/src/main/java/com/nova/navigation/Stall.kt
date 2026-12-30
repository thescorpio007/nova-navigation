package com.nova.navigation

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView
import kotlin.concurrent.thread

/**
 * Build 203: the stall watchdog and tap protection.
 * A helper thread asks the screen thread every half second to answer. When it does not answer for 2 seconds (0.7 s while the
 * stress test of Settings 22.5 is on), the log gets one line with the feature that holds the screen thread, the code lines it is in,
 * and the last taps. The same line is repeated at 5 and 10 seconds and when the screen answers again.
 * Taps that were queued while the screen was stuck are thinned out (one per 0.6 s), so a storm of taps does not run all at once afterwards.
 */
object Stall {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var postedAt = 0L
    @Volatile private var started = false
    @Volatile private var level = 0
    @Volatile private var lastFeature = ""
    private val crumbs = java.util.ArrayDeque<String>()
    private val counts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val features = listOf(
        "Keys" to "Keys", "KeyGuard" to "Key tests", "KeyTest" to "Key tests", "CarLink" to "Car link", "NetShare" to "Internet sharing", "NetSource" to "Internet source",
        "NearbyNova" to "Nearby devices", "NearbySend" to "Nearby send", "FileTransfer" to "File transfer", "MapShare" to "Map sharing",
        "PoiStore" to "Map items", "PoiMap" to "Map items", "NovaTiles" to "Nova maps", "NovaAuto" to "Automatic maps", "OfflineMaps" to "Offline maps", "PendingDl" to "Downloads",
        "RoutePack" to "Routing packs", "Providers" to "Routes", "Routing" to "Routes", "Overview" to "Route screen", "NavSession" to "Navigation",
        "SettingsActivity" to "Settings screen", "MainActivity" to "Main map", "LocationHub" to "Position", "Prefs" to "Saved settings",
        "SavedRoutes" to "Saved routes", "Trips" to "Trips", "Ai" to "Ask AI", "LinkStats" to "Link record", "NovaLog" to "Log"
    )

    /** Build 213: how long the screen thread has not answered (0 when it answers). */
    fun stuckMs(): Long { val p = postedAt; return if (p == 0L) 0L else (SystemClock.uptimeMillis() - p).coerceAtLeast(0L) }

    fun crumb(s: String) { synchronized(crumbs) { crumbs.addLast(s); while (crumbs.size > 8) crumbs.removeFirst() } }
    private fun crumbText() = synchronized(crumbs) { crumbs.joinToString(" | ") }
    fun summary(): String = counts.entries.sortedByDescending { it.value }.joinToString(", ") { it.key + " " + it.value }

    fun start(c: Context) {
        if (started) return
        started = true
        val app = c.applicationContext
        thread(name = "nova-stall", isDaemon = true) {
            var open = 0L
            while (true) {
                try { Thread.sleep(500) } catch (_: Throwable) { }
                try {
                    val now = SystemClock.uptimeMillis()
                    if (postedAt == 0L) { postedAt = now; main.post { postedAt = 0L } ; continue }
                    val lim = if (Prefs.stressTest(app)) 700L else 2000L
                    val st = now - postedAt
                    if (UpdateWatcher.foreground == null && st < 6000L) continue   // nobody is looking: a stall is only logged when it is long
                    if (st >= lim) {
                        val lv = if (st >= 10_000L) 3 else if (st >= 5_000L) 2 else 1
                        if (lv > level) {
                            level = lv; open = postedAt
                            val th = Looper.getMainLooper().thread
                            val fr = th.stackTrace.toList()
                            val nova = fr.filter { it.className.startsWith("com.nova.navigation") }
                            val top = fr.firstOrNull()
                            val f = nova.firstNotNullOfOrNull { e -> features.firstOrNull { e.className.substringAfterLast('.').startsWith(it.first) }?.second } ?: "unknown"
                            lastFeature = f
                            if (lv == 1) counts[f] = (counts[f] ?: 0) + 1
                            NovaLog.warn("STALL", "Screen stuck ${st / 1000.0} s · feature: $f · in " + nova.take(5).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber } +
                                (if (top != null) " · waiting in ${top.className.substringAfterLast('.')}.${top.methodName}" else "") + " · last taps: " + crumbText())
                        }
                    } else if (level != 0) {
                        NovaLog.info("STALL", "Screen answers again after about ${(now - open) / 1000.0} s (feature: $lastFeature)")
                        level = 0
                    }
                } catch (_: Throwable) { }
            }
        }
    }

    // ---------------------------------------------------------------- taps

    private var lastAllowed = 0L
    private var dropping = false
    private var dropped = 0
    private var lastDropLog = 0L

    fun touch(a: Activity, e: MotionEvent): Boolean {
        try {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                val now = SystemClock.uptimeMillis()
                val age = now - e.eventTime
                dropping = false
                if (age > 400L && now - lastAllowed < 600L) { dropping = true; dropped++
                    if (now - lastDropLog > 5000L) { lastDropLog = now; NovaLog.info("TAP", "$dropped tap(s) queued while the screen was stuck were not run (the last one was ${age} ms old)"); dropped = 0 } }
                else lastAllowed = now
                if (!dropping) crumb(a.javaClass.simpleName.removeSuffix("Activity") + ": " + describe(a, e.rawX.toInt(), e.rawY.toInt()))
            }
            if (dropping) { if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) dropping = false; return true }
        } catch (_: Throwable) { }
        return false
    }

    private fun describe(a: Activity, x: Int, y: Int): String {
        val v = hit(a.window.decorView, x, y) ?: return "$x,$y"
        val t = text(v)
        return if (t.isNotEmpty()) t.take(40) else v.javaClass.simpleName
    }

    private fun hit(v: View, x: Int, y: Int): View? {
        if (v.visibility != View.VISIBLE) return null
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        if (x < loc[0] || y < loc[1] || x > loc[0] + v.width || y > loc[1] + v.height) return null
        if (v is ViewGroup) { for (i in v.childCount - 1 downTo 0) { hit(v.getChildAt(i), x, y)?.let { return it } }; return if (v.isClickable) v else null }
        return v
    }

    private fun text(v: View): String {
        if (v is TextView) return v.text?.toString()?.replace('\n', ' ') ?: ""
        if (v is ViewGroup) for (i in 0 until v.childCount) { val t = text(v.getChildAt(i)); if (t.isNotEmpty()) return t }
        return ""
    }

    private class Cb(val d: Window.Callback, val a: Activity) : Window.Callback by d {
        override fun dispatchTouchEvent(e: MotionEvent): Boolean = if (touch(a, e)) true else d.dispatchTouchEvent(e)
    }

    object Guard : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {
            try { val w = a.window; val cb = w.callback; if (cb != null && cb !is Cb) w.callback = Cb(cb, a) } catch (_: Throwable) {}
        }
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }
}
