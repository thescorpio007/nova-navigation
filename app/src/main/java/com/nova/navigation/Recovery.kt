package com.nova.navigation

import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import kotlin.concurrent.thread

/**
 * Build 213: recovery from crashes and freezes.
 *  - a crash relaunches Nova by itself after about 1 s (not after 3 crashes in 2 minutes: Safe mode instead);
 *  - a trip that was being driven resumes by itself for up to 60 minutes;
 *  - a side feature (Ask AI, link, transfers ...) that crashes twice in 10 minutes is switched off (Feature.crash) while the map goes on;
 *  - a worker thread of such a feature that fails does not take the whole app down;
 *  - a light watchdog restarts Nova when the screen is frozen for too long during navigation, and the car link when its loops stopped.
 */
object Recovery {
    private fun sp(c: Context) = c.applicationContext.getSharedPreferences("nova_recovery", Context.MODE_PRIVATE)
    private val ui = Handler(Looper.getMainLooper())

    // ---------------------------------------------------------------- switches (Settings 22.6 to 22.9)
    fun watchOn(c: Context) = sp(c).getBoolean("watch_on", true)
    fun setWatchOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("watch_on", v).apply()
    fun restartOn(c: Context) = sp(c).getBoolean("restart_on", true)
    fun setRestartOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("restart_on", v).apply()
    fun resumeOn(c: Context) = sp(c).getBoolean("resume_on", true)
    fun setResumeOn(c: Context, v: Boolean) = sp(c).edit().putBoolean("resume_on", v).apply()
    fun freezeS(c: Context) = sp(c).getInt("freeze_s", 12).coerceIn(8, 30)
    fun setFreezeS(c: Context, v: Int) = sp(c).edit().putInt("freeze_s", v.coerceIn(8, 30)).apply()
    fun safe(c: Context) = sp(c).getBoolean("safe", false)
    fun leaveSafe(c: Context) { sp(c).edit().putBoolean("safe", false).putString("crashes", "").commit(); event(c, "Safe mode left by the user") }

    /** True while a trip is being driven (set by TripResume.save / clear). */
    @Volatile var navActive = false
    /** Name of the screen in front (class name without "Activity"). */
    @Volatile var topName = ""
    /** This process started after a crash or a restart by the watchdog, less than 10 minutes ago. */
    @Volatile var recovered = false
    @Volatile var restartMs = 0L
    @Volatile var wasNav = false
    @Volatile private var started = false
    @Volatile private var shown = false
    @Volatile var costUs = 0L

    // ---------------------------------------------------------------- events (last 10, Settings 22.10)
    fun event(c: Context, text: String) {
        NovaLog.warn("WATCH", text)
        try {
            val s = sp(c)
            val a = try { JSONArray(s.getString("events", "[]")) } catch (_: Throwable) { JSONArray() }
            val keep = JSONArray()
            val from = maxOf(0, a.length() - 9)
            for (i in from until a.length()) keep.put(a.get(i))
            keep.put(java.text.SimpleDateFormat("d MMM HH:mm:ss", java.util.Locale.US).format(java.util.Date()) + "  " + text)
            s.edit().putString("events", keep.toString()).commit()
        } catch (_: Throwable) {}
    }

    fun events(c: Context): List<String> = try {
        val a = JSONArray(sp(c).getString("events", "[]")); (a.length() - 1 downTo 0).map { a.getString(it) }
    } catch (_: Throwable) { emptyList() }

    /** Restarts inside the last [ms] (kind "restart" lines only). */
    private fun restartsSince(c: Context, ms: Long): Int {
        val now = System.currentTimeMillis()
        return (sp(c).getString("rs", "") ?: "").split(",").mapNotNull { it.toLongOrNull() }.count { now - it < ms }
    }
    private fun noteRestart(c: Context) {
        val now = System.currentTimeMillis()
        val l = (sp(c).getString("rs", "") ?: "").split(",").mapNotNull { it.toLongOrNull() }.filter { now - it < 3_600_000L } + now
        sp(c).edit().putString("rs", l.joinToString(",")).commit()
    }

    // ---------------------------------------------------------------- start of every process
    fun init(c: Context) {
        val s = sp(c)
        val at = s.getLong("last_crash_at", 0L)
        val now = System.currentTimeMillis()
        if (at != 0L && now - at < 600_000L) {
            recovered = true
            restartMs = now - at
            wasNav = s.getBoolean("was_nav", false)
        }
        if (at != 0L) s.edit().remove("last_crash_at").remove("was_nav").apply()
    }

    fun start(c: Context) {
        if (started) return
        started = true
        val app = c.applicationContext
        try { (app as Application).registerActivityLifecycleCallbacks(Callbacks) } catch (_: Throwable) {}
        startWatch(app)
    }

    // ---------------------------------------------------------------- crash handling (called from NovaLog)
    private val core = listOf("MainActivity", "NavSession", "NavEngine", "LocationHub", "Prefs", "Providers", "Routing", "NovaRouter", "RoutePack", "Overview",
        "Icons", "NovaLog", "NovaApp", "Recovery", "Stall", "Supervisor", "SettingsActivity", "Theme", "MainDot", "VoiceGuide", "TripResume", "BootGuard")
    private val byClass = listOf(
        "AskActivity" to "Ask AI", "Ai" to "Ask AI", "TripPlan" to "Ask AI", "LiveFacts" to "Ask AI", "PrayerTimes" to "Ask AI", "OpeningHours" to "Ask AI",
        "WebReader" to "Web reader", "CarLink" to "Car link", "RouteShare" to "Car link", "TripShare" to "Car link", "FileTransfer" to "File transfer",
        "TransferActivity" to "File transfer", "NetShare" to "Internet sharing", "MapShare" to "Map sharing", "NearbyNova" to "Nearby devices",
        "NearbySend" to "Nearby devices", "AlongMap" to "Along-route search", "RouteSearch" to "Along-route search", "MapItemsPanel" to "Map items",
        "PoiStore" to "Map items", "PoiMap" to "Map items", "TripsActivity" to "Trips", "SavedRoutesActivity" to "Saved routes",
        "RoadEventsActivity" to "Road events", "DownloadsActivity" to "Downloads screen", "AllDownloadsActivity" to "Downloads screen",
        "NovaMapsActivity" to "Offline maps screen", "GuideActivity" to "Guides", "SensorsActivity" to "Sensors screen", "GpsActivity" to "GPS screen",
        "LinkedPhonesActivity" to "Linked devices screen", "NetShareActivity" to "Internet sharing", "MapsTripsActivity" to "Maps and trips screen"
    )
    private val activityFeature = mapOf(
        "AskActivity" to "Ask AI", "TransferActivity" to "File transfer", "TripsActivity" to "Trips", "SavedRoutesActivity" to "Saved routes",
        "RoadEventsActivity" to "Road events", "DownloadsActivity" to "Downloads screen", "AllDownloadsActivity" to "Downloads screen",
        "NovaMapsActivity" to "Offline maps screen", "GuideActivity" to "Guides", "SensorsActivity" to "Sensors screen", "GpsActivity" to "GPS screen",
        "LinkedPhonesActivity" to "Linked devices screen", "NetShareActivity" to "Internet sharing", "MapsTripsActivity" to "Maps and trips screen"
    )
    /** Features whose worker threads may die without taking Nova down. */
    private val swallowable = setOf("Ask AI", "Web reader", "Car link", "File transfer", "Internet sharing", "Map sharing", "Nearby devices", "Along-route search", "Map items")

    fun attribute(t: Thread, e: Throwable): String? {
        var cause: Throwable? = e
        var depth = 0
        while (cause != null && depth < 6) {
            for (f in cause.stackTrace) {
                if (!f.className.startsWith("com.nova.navigation")) continue
                val n = f.className.substringAfterLast('.').substringBefore('$')
                if (core.any { n.startsWith(it) }) return null
                byClass.firstOrNull { n.startsWith(it.first) }?.let { return it.second }
            }
            cause = cause.cause; depth++
        }
        if (t === Looper.getMainLooper().thread) return activityFeature[topName + "Activity"]
        return null
    }

    /** A worker thread of a side feature failed: log it, count it, and let Nova go on. */
    fun swallow(c: Context, t: Thread, e: Throwable): Boolean {
        if (t === Looper.getMainLooper().thread) return false
        if (t.name.contains("Mapbox") || t.name.contains("Render") || t.name.contains("GL")) return false
        val f = attribute(t, e) ?: return false
        if (f !in swallowable) return false
        Feature.crash(c, f, e.javaClass.simpleName)
        event(c, "$f: a background job stopped by an error (${e.javaClass.simpleName}). Nova keeps running." + (if (Feature.paused(c, f)) " $f is switched off." else ""))
        if (Feature.paused(c, f)) ui.post { try { showPausedCard(f) } catch (_: Throwable) {} }
        return true
    }

    /** After a crash that ends the process: count it, schedule the relaunch or Safe mode. */
    fun afterCrash(c: Context, t: Thread, e: Throwable) {
        val now = System.currentTimeMillis()
        val f = attribute(t, e)
        if (f != null) Feature.crash(c, f, e.javaClass.simpleName)
        val s = sp(c)
        val times = (s.getString("crashes", "") ?: "").split(",").mapNotNull { it.toLongOrNull() }.filter { now - it < 120_000L } + now
        s.edit().putString("crashes", times.joinToString(",")).putLong("last_crash_at", now).putBoolean("was_nav", navActive).commit()
        if (times.size >= 3) {
            s.edit().putBoolean("safe", true).commit()
            event(c, "3 crashes in 2 minutes: automatic restart paused, Safe mode at the next start")
            return
        }
        if (restartOn(c) && !Prefs.shutOff(c)) {
            scheduleRelaunch(c, 1000L)
            event(c, "Crash (${e.javaClass.simpleName}${if (f != null) " in $f" else ""}): Nova will restart in 1 s" + (if (navActive) " and resume the trip" else ""))
        }
    }

    fun scheduleRelaunch(c: Context, delayMs: Long) {
        try {
            val i = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra("nova_recovered", true)
            val pi = PendingIntent.getActivity(c, 7213, i, PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (android.os.Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC, System.currentTimeMillis() + delayMs, pi) else am.set(AlarmManager.RTC, System.currentTimeMillis() + delayMs, pi)
        } catch (_: Throwable) {}
    }

    /** The watchdog found the screen frozen: restart Nova (it resumes the trip by itself). */
    private fun restartFrozen(c: Context, seconds: Long) {
        val s = sp(c)
        s.edit().putLong("last_crash_at", System.currentTimeMillis()).putBoolean("was_nav", navActive).commit()
        try { c.getSharedPreferences("nova_nav", Context.MODE_PRIVATE).edit().putString("last_crash", "The screen was frozen for $seconds s").commit() } catch (_: Throwable) {}
        noteRestart(c)
        event(c, "Screen frozen for $seconds s during navigation: Nova restarts and resumes the trip")
        scheduleRelaunch(c, 1500L)
        try { Thread.sleep(300) } catch (_: Throwable) {}
        Process.killProcess(Process.myPid())
    }

    // ---------------------------------------------------------------- watchdog
    private fun busy(): Boolean = try { FileTransfer.busy.isNotEmpty() || NovaTiles.busy } catch (_: Throwable) { false }

    private fun startWatch(app: Context) {
        thread(name = "nova-watch", isDaemon = true) {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST) } catch (_: Throwable) {}
            var k = 0
            var lastLink = 0L
            var total = 0L
            var n = 0L
            while (true) {
                try { Thread.sleep(1000) } catch (_: Throwable) {}
                k++
                if (k < (if (navActive) 5 else 30)) continue
                k = 0
                try {
                    if (!watchOn(app)) continue
                    val t0 = System.nanoTime()
                    // 1. the screen thread answers? (the stall helper measures it every half second)
                    val st = Stall.stuckMs()
                    if (navActive && st >= freezeS(app) * 1000L && !busy()) {
                        if (restartsSince(app, 600_000L) >= 2) event(app, "Screen frozen for ${st / 1000} s, but Nova already restarted twice in 10 minutes: only logged")
                        else restartFrozen(app, st / 1000)
                    }
                    // 2. the car link: its loops write a heartbeat every 2 s
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (Prefs.carLinkOn(app) && !safe(app) && CarLink.heartbeatAge() > 30_000L && now - lastLink > 120_000L) {
                        lastLink = now
                        event(app, "Car link loops had stopped for ${CarLink.heartbeatAge() / 1000} s: only the car link was restarted")
                        ui.post { try { CarLink.start(app) } catch (_: Throwable) {} }
                    }
                    total += (System.nanoTime() - t0) / 1000; n++
                    costUs = total / n
                } catch (_: Throwable) {}
            }
        }
    }

    // ---------------------------------------------------------------- screens in front, paused features
    private object Callbacks : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(a: Activity, b: Bundle?) {
            try {
                val n = a.javaClass.simpleName
                val f = activityFeature[n] ?: return
                if (Feature.paused(a, f)) {
                    a.finish()
                    NovaLog.warn("FEATURE", "$f is switched off: its screen was not opened")
                    ui.postDelayed({ try { showPausedCard(f) } catch (_: Throwable) {} }, 500)
                }
            } catch (_: Throwable) {}
        }
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityResumed(a: Activity) { topName = a.javaClass.simpleName.removeSuffix("Activity") }
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }

    /** The card "X is switched off" with Try again, Send report and Leave off. */
    fun showPausedCard(feature: String) {
        val a = UpdateWatcher.foreground ?: return
        if (a.isFinishing || a.isDestroyed) return
        TBuilder(a).setTitle(T.t(feature) + " " + T.t("is switched off"))
            .setMessage(T.t(feature) + " " + T.t("closed unexpectedly 2 times in a row. To protect your navigation Nova switched it off. The map and navigation are not affected."))
            .setPositiveButton("Try again") { _, _ -> Feature.resume(a, feature); NovaLog.info("FEATURE", "$feature switched on again by the user") }
            .setNeutralButton("Send report") { _, _ ->
                thread { try { Relay.pushStatus(a.applicationContext) } catch (_: Throwable) {} }
                T.toast(a, "Report sent if the connector is on.", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Leave off", null)
            .show()
    }

    // ---------------------------------------------------------------- the small card on the map
    fun card(a: Activity, pal: Theme.Pal, title: String, msg: String, buttons: List<Pair<String, () -> Any?>>, autoMs: Long) {
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        val d = Ui.dp(a, 1)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(pal.card, 20f * d, pal.accent, 2 * d)
            setPadding(16 * d, 12 * d, 16 * d, 12 * d)
            elevation = 16f * d
        }
        box.addView(TextView(a).apply { text = T.t(title); textSize = 17f; setTextColor(pal.accent); setTypeface(typeface, android.graphics.Typeface.BOLD) })
        box.addView(TextView(a).apply { text = msg; textSize = 15f; setTextColor(pal.text); setPadding(0, 4 * d, 0, 4 * d) })
        if (buttons.isNotEmpty()) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            for ((label, act) in buttons) {
                row.addView(TextView(a).apply {
                    text = T.t(label); textSize = 15f; setTextColor(pal.text); gravity = Gravity.CENTER
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    background = Ui.round(pal.chip, 18f * d)
                    setPadding(18 * d, 8 * d, 18 * d, 8 * d)
                    setOnClickListener { try { (box.parent as? ViewGroup)?.removeView(box) } catch (_: Throwable) {}; try { act() } catch (_: Throwable) {} }
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = 10 * d; topMargin = 6 * d })
            }
            box.addView(row)
        }
        content.addView(box, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(12 * d, 0, 12 * d, 90 * d) })
        if (autoMs > 0) ui.postDelayed({ try { (box.parent as? ViewGroup)?.removeView(box) } catch (_: Throwable) {} }, autoMs)
    }

    /** Called by the main screen once it is built: shows the right card after a crash, a restart or Safe mode. */
    fun onMainReady(a: Activity, pal: Theme.Pal, crashText: String?, tripName: String?) {
        if (shown) return
        shown = true
        try {
            if (safe(a)) {
                card(a, pal, "Nova started in Safe mode",
                    T.t("Nova closed 3 times in 2 minutes. Automatic restart is paused. Only the map, search and navigation are on. Ask AI, the link, downloads and side screens are off."),
                    listOf("Start normally" to { leaveSafe(a); Feature.resumeAll(a); T.toast(a, "Normal mode. Restart Nova to switch everything on.", android.widget.Toast.LENGTH_LONG).show() },
                        "Send report" to { thread { try { Relay.pushStatus(a.applicationContext) } catch (_: Throwable) {} } }), 0L)
                return
            }
            val card = Feature.takeCard(a)
            if (crashText == null && !recovered) {
                if (card != null) showPausedCard(card)
                return
            }
            val sec = (restartMs / 1000).coerceAtLeast(1)
            if (tripName != null) {
                card(a, pal, "Nova recovered", T.t("Nova closed unexpectedly and restarted.") + " " + T.t("Navigation continues to") + " " + tripName + ". " + T.t("Restart took") + " " + sec + " s.",
                    listOf("OK" to {}), 6_000L)
            } else {
                card(a, pal, "Nova recovered", T.t("Nova closed unexpectedly and restarted.") + " " + T.t("Nothing was lost.") + " " + T.t("Restart took") + " " + sec + " s.",
                    listOf("OK" to {}, "Details" to { a.startActivity(Intent(a, LogActivity::class.java)) }), 0L)
            }
            if (card != null) ui.postDelayed({ try { showPausedCard(card) } catch (_: Throwable) {} }, 7_000L)
        } catch (_: Throwable) {}
    }
}
