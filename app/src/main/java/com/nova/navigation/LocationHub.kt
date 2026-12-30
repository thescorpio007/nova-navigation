package com.nova.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.mapbox.geojson.Point
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One place for the position. It listens to the GPS chip, Android's fused provider and the network provider at the same
 * time and passes on the best fix: the GPS chip when it is fresh, another source only when GPS has gone quiet.
 * Jumps that no vehicle could make are ignored (and recorded). Also keeps the satellite status for the badge and the GPS page,
 * and records every loss of position in Issues & history.
 */
object LocationHub {
    class Sys(val type: Int, var seen: Int = 0, var used: Int = 0, var cn0Sum: Float = 0f, var cn0Used: Int = 0) {
        val avgCn0: Float get() = if (cn0Used > 0) cn0Sum / cn0Used else 0f
    }

    class Status(val systems: List<Sys>, val seen: Int, val used: Int)

    private val handler = Handler(Looper.getMainLooper())
    private var refs = 0
    private var lm: LocationManager? = null
    private val listeners = CopyOnWriteArrayList<(Location, String) -> Unit>()
    private val statusListeners = CopyOnWriteArrayList<() -> Unit>()

    var status: Status? = null
        private set
    var lastLoc: Location? = null
        private set
    var lastSource: String = ""
        private set
    var lastAcceptedAt = 0L
        private set
    /** True while a trip is running: then every gap in the position is recorded. */
    var tracking = false
    /** True during a simulation: only the fixes the simulation sends are used, never the phone's own. */
    @Volatile var simActive = false
        private set
    /** How many jumps the filter has ignored since the app started (used by the simulation report). */
    @Volatile var jumpsIgnored = 0
        private set
    /** build 66: the basic jump limit in metres; set from the Brain rule "gps_jump" (0 = the rule is off). */
    @Volatile var jumpBaseM = 80.0

    // ---- build 130: protection against GPS interference (jamming and spoofing)
    @Volatile var guardOn = true
    /** True while the satellite positions look false (repeated impossible jumps, or far from the network position). */
    @Volatile var disturbed = false
        private set
    private var disturbedAt = 0L
    private var dRefused = 0
    private var dStreak = 0
    private var jumpLogN = 0
    private var lastNet: Location? = null
    private var lastNetAt = 0L
    private val jumpTimes = ArrayDeque<Long>()

    // ---- speed (build 65): GPS speed first, then movement between fixes, then the other phone. The chip shows how old it is.
    /** The best speed in metres per second, and where it came from ("GPS", "Fused", "Move", "Phone 2", "Sim"). */
    @Volatile var speedMs = 0.0
        private set
    @Volatile var speedSrc = ""
        private set
    /** Accuracy of the speed in m/s, or -1 when the source gave none. */
    @Volatile var speedAcc = -1f
        private set
    @Volatile private var speedAt = 0L
    private var spPrev: Location? = null
    private var lastSpeedLog = 0L

    fun speedAgeS(): Double = if (speedAt == 0L) 9999.0 else (SystemClock.elapsedRealtime() - speedAt) / 1000.0

    /** 2 = live, 1 = estimated (the last value, up to 5 s more), 0 = none (the chip shows a dash). */
    fun speedState(): Int {
        val a = speedAgeS()
        return if (a <= 2.5) 2 else if (a <= 7.5) 1 else 0
    }

    private fun updateSpeed(l: Location, src: String, now: Long) {
        var v = -1.0
        var s = ""
        var a = -1f
        val prev = spPrev
        val ownLive = (speedSrc == "GPS" || speedSrc == "Fused") && speedAgeS() < 3.0
        if (src == "Car link") {
            if (!ownLive && l.hasSpeed()) { v = l.speed.toDouble(); s = "Phone 2"; if (Build.VERSION.SDK_INT >= 26 && l.hasSpeedAccuracy()) a = l.speedAccuracyMetersPerSecond }
        } else if (l.hasSpeed() && src != "Network") {
            v = l.speed.toDouble()
            s = if (src == "Sim") "Sim" else if (src == "Fused") "Fused" else "GPS"
            if (Build.VERSION.SDK_INT >= 26 && l.hasSpeedAccuracy()) a = l.speedAccuracyMetersPerSecond
        }
        if (v < 0.0 && prev != null) {
            val dt = (l.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
            if (dt in 0.4..6.0) {
                val d = dist(prev, l)
                val acc = if (l.hasAccuracy()) l.accuracy else 15f
                v = if (d < max(2.0, acc * 0.5)) 0.0 else d / dt
                s = "Move"
                a = (acc * 1.4 / dt).toFloat()
            }
        }
        if (v >= 0.0) {
            if (s != speedSrc && now - lastSpeedLog > 5000) {
                lastSpeedLog = now
                NovaLog.info("SPEED", "Speed source now $s (was ${if (speedSrc.isEmpty()) "none" else speedSrc}): ${"%.0f".format(v * 3.6)} km/h, accuracy ${if (a >= 0f) "%.1f".format(a * 3.6) + " km/h" else "unknown"}")
            }
            speedMs = v; speedSrc = s; speedAcc = a; speedAt = now
        }
        spPrev = l
    }

    private var lastGpsAt = 0L
    private var lastOwn: Location? = null
    private var lastOwnAt = 0L
    private var rejects = 0
    private var lossStart = 0L
    private var lossFrom: Location? = null
    private var lossUsed = 0

    private val gpsL = object : LocationListener {
        override fun onLocationChanged(l: android.location.Location) { onLoc(l, "GPS") }
        override fun onProviderEnabled(provider: String) { providerOn(provider) }
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    }
    private val netL = object : LocationListener {
        override fun onLocationChanged(l: android.location.Location) { onLoc(l, "Network") }
        override fun onProviderEnabled(provider: String) { providerOn(provider) }
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    }
    private val fusedL = object : LocationListener {
        override fun onLocationChanged(l: android.location.Location) { onLoc(l, "Fused") }
        override fun onProviderEnabled(provider: String) { providerOn(provider) }
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    }
    private val gnss by lazy { object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) { readStatus(s) }
    } }   // lazy: Android 5 has no GnssStatus (build 216)

    private var provTxt = "?"
    private var appCtx: Context? = null
    private var regAt = 0L
    private var lastAnyAt = 0L
    private var lastRereg = 0L
    private var reregN = 0

    /** Build 135: a provider came on (Location switched on): register everything again. */
    private fun providerOn(p: String) {
        val c = appCtx ?: return
        if (refs <= 0 || !Prefs.watchdog(c)) return
        handler.post { reregister(c, "provider $p switched on") }
    }

    /** Build 136: only the Wi-Fi / mobile and fused listeners, so the satellite search is not restarted. */
    private fun reregisterNet(c: Context, why: String) {
        val now = SystemClock.elapsedRealtime()
        lastRereg = now
        reregN++
        NovaLog.info("GPS", "Location watchdog: registering the Wi-Fi / mobile listeners again ($why, try $reregN)")
        val m = lm ?: return
        try { m.removeUpdates(netL) } catch (_: Throwable) {}
        try { m.removeUpdates(fusedL) } catch (_: Throwable) {}
        try { if (m.allProviders.contains(LocationManager.NETWORK_PROVIDER)) m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 0f, netL, Looper.getMainLooper()) } catch (_: Throwable) {}
        try { if (Build.VERSION.SDK_INT >= 31 && m.allProviders.contains(LocationManager.FUSED_PROVIDER)) m.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 1000L, 0f, fusedL, Looper.getMainLooper()) } catch (_: Throwable) {}
        lastKnownNow(m)
    }

    /** Build 136: the newest position Android already knows, under 10 minutes old, shown at once as an approximate dot. */
    @SuppressLint("MissingPermission")
    private fun lastKnownNow(m: LocationManager) {
        try {
            var best: Location? = null
            for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused", LocationManager.PASSIVE_PROVIDER)) {
                val l = try { if (m.allProviders.contains(p)) m.getLastKnownLocation(p) else null } catch (_: Throwable) { null } ?: continue
                val ageS = (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1e9
                // right after start a position up to 10 minutes old is fine; later only 2 minutes
                if (ageS > (if (SystemClock.elapsedRealtime() - regAt < 15000) 600 else 120) || ageS < 0) continue
                if (!l.hasAccuracy() || l.accuracy > 1500f) continue
                if (best == null || l.elapsedRealtimeNanos > best.elapsedRealtimeNanos) best = l
            }
            val b = best ?: return
            if (lastLoc != null && ageS() < 30) return
            NovaLog.info("GPS", "Last known position used at once: ±${b.accuracy.toInt()} m, ${((SystemClock.elapsedRealtimeNanos() - b.elapsedRealtimeNanos) / 1e9).toInt()} s old, provider ${b.provider}")
            onLoc(b, "Last known")
        } catch (_: Throwable) {}
    }

    private fun reregister(c: Context, why: String) {
        val now = SystemClock.elapsedRealtime()
        lastRereg = now
        reregN++
        NovaLog.info("GPS", "Location watchdog: registering all the location listeners again ($why, try $reregN)")
        val m = lm
        if (m != null) {
            try { m.removeUpdates(gpsL) } catch (_: Throwable) {}
            try { m.removeUpdates(netL) } catch (_: Throwable) {}
            try { m.removeUpdates(fusedL) } catch (_: Throwable) {}
            try { m.unregisterGnssStatusCallback(gnss) } catch (_: Throwable) {}
        }
        handler.removeCallbacks(tick)
        lm = null
        lastAnyAt = now
        register(c)
    }

    private fun watchdogTick(now: Long) {
        val c = appCtx ?: return
        if (!Prefs.watchdog(c) || simActive) return
        val m = lm ?: return
        val anyOn = try { m.isProviderEnabled(LocationManager.GPS_PROVIDER) || m.isProviderEnabled(LocationManager.NETWORK_PROVIDER) } catch (_: Throwable) { false }
        if (!anyOn) return
        val wait = Prefs.watchWait(c) * 1000L
        val retry = Prefs.watchRetry(c) * 1000L
        if (now - lastAnyAt > wait && now - lastRereg > retry) {
            val why = "no position from any source for ${(now - lastAnyAt) / 1000} s"
            // first the Wi-Fi / mobile listeners only; every second try all of them
            if (reregN % 2 == 0) handler.post { reregisterNet(c, why) } else handler.post { reregister(c, why) }
        }
    }
    private fun silentS(now: Long): Long = if (lastGpsAt == 0L) -1L else (now - lastGpsAt) / 1000
    private fun providerText(): String {
        val m = lm ?: return "?"
        fun on(p: String) = try { if (m.allProviders.contains(p) && m.isProviderEnabled(p)) "1" else "0" } catch (_: Throwable) { "?" }
        return "gps" + on(LocationManager.GPS_PROVIDER) + " net" + on(LocationManager.NETWORK_PROVIDER) + " fused" + on("fused")
    }
    private var whyRefused = ""
    // Build 137: the satellite fixes agreeing with each other
    private var gpsRaw: Location? = null
    private var gpsRun = 0
    private var staleLogAt = 0L
    private fun trackGps(l: Location, acc: Float) {
        val p = gpsRaw
        if (p != null) {
            val dt = ((l.elapsedRealtimeNanos - p.elapsedRealtimeNanos) / 1e9).coerceIn(0.2, 30.0)
            val ok = dist(p, l) <= maxOf(80.0, 90.0 * dt) + 3.0 * acc
            if (ok) gpsRun++ else gpsRun = 0
        }
        gpsRaw = l
    }
    private fun gpsSelfConsistent(): Boolean = gpsRun >= 5 && (status?.used ?: 0) >= 8
    private fun rec(l: Location, src: String, verdict: String, reason: String) {
        try { PositionLog.add(l, src, verdict, reason, status?.used ?: 0, status?.seen ?: 0, guardOn && disturbed, silentS(SystemClock.elapsedRealtime())) } catch (_: Throwable) {}
    }

    private val tick = object : Runnable {
        override fun run() {
            if (refs <= 0) return
            val now = SystemClock.elapsedRealtime()
            if (tracking && lossStart == 0L && lastAcceptedAt != 0L && now - lastAcceptedAt > 5000) {
                lossStart = lastAcceptedAt
                lossFrom = lastLoc
                lossUsed = status?.used ?: 0
            }
            statusListeners.forEach { try { it() } catch (_: Throwable) {} }
            try {
                provTxt = providerText()
                watchdogTick(now)
                PositionLog.providers = provTxt
                PositionLog.tick(status?.used ?: 0, status?.seen ?: 0, silentS(now))
            } catch (_: Throwable) {}
            handler.postDelayed(this, 1000)
        }
    }

    fun addListener(l: (Location, String) -> Unit) { listeners.add(l) }
    fun removeListener(l: (Location, String) -> Unit) { listeners.remove(l) }
    fun addStatusListener(l: () -> Unit) { statusListeners.add(l) }
    fun removeStatusListener(l: () -> Unit) { statusListeners.remove(l) }

    fun sysName(t: Int) = when (t) {
        GnssStatus.CONSTELLATION_GPS -> "GPS (USA)"
        GnssStatus.CONSTELLATION_GLONASS -> "GLONASS (Russia)"
        GnssStatus.CONSTELLATION_GALILEO -> "Galileo (Europe)"
        GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou (China)"
        GnssStatus.CONSTELLATION_QZSS -> "QZSS (Japan)"
        GnssStatus.CONSTELLATION_IRNSS -> "NavIC (India)"
        GnssStatus.CONSTELLATION_SBAS -> "SBAS (corrections)"
        else -> "Other"
    }

    /** Age in seconds of the last accepted fix, or a large number when there is none. */
    fun ageS(): Double = if (lastAcceptedAt == 0L) 9999.0 else (SystemClock.elapsedRealtime() - lastAcceptedAt) / 1000.0

    /** Build 132: true while the position comes from Wi-Fi / mobile network (satellites missing or disturbed). */
    fun approximate(): Boolean = lastLoc != null && ageS() < 15 && (lastSource == "Network" || lastSource == "Fused" || lastSource == "Last known") && (lastGpsAt == 0L || SystemClock.elapsedRealtime() - lastGpsAt > 8000 || disturbed)

    /** 2 = good (green), 1 = weak (amber), 0 = none (red). */
    fun quality(): Int {
        val l = lastLoc ?: return 0
        val age = ageS()
        val used = status?.used ?: 0
        if (age > 10) return 0
        if (lastSource == "Last known") return 1
        if (guardOn && disturbed) return 1
        if (used >= 4 && l.hasAccuracy() && l.accuracy <= 20f && age < 5) return 2
        if (used < 4 && lastSource == "GPS" && age < 5 && used > 0) return 1
        if (age < 10 && (!l.hasAccuracy() || l.accuracy > 20f || used < 4)) return 1
        return if (age < 5) 2 else 1
    }

    @SuppressLint("MissingPermission")
    fun start(c: Context) {
        refs++
        phoneFirst = Prefs.phonePosFirst(c)
        guardOn = Prefs.gpsGuard(c)
        if (!guardOn) disturbed = false
        register(c)
    }

    /** Call again after the location permission was granted. */
    @SuppressLint("MissingPermission")
    fun register(c: Context) {
        if (refs <= 0 || lm != null) return
        if (androidx.core.content.ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            androidx.core.content.ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) { return }
        val m = c.applicationContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm = m
        appCtx = c.applicationContext
        regAt = SystemClock.elapsedRealtime()
        lastAnyAt = SystemClock.elapsedRealtime()
        PositionLog.attach(c)
        try { m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gpsL, Looper.getMainLooper()) }
        catch (e: Throwable) { NovaLog.warn("GPS", "GPS provider not started: ${e.message}") }
        try {
            if (m.allProviders.contains(LocationManager.NETWORK_PROVIDER))
                m.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 0f, netL, Looper.getMainLooper())
        } catch (e: Throwable) { NovaLog.warn("GPS", "Network provider not started: ${e.message}") }
        try {
            if (Build.VERSION.SDK_INT >= 31 && m.allProviders.contains(LocationManager.FUSED_PROVIDER))
                m.requestLocationUpdates(LocationManager.FUSED_PROVIDER, 1000L, 0f, fusedL, Looper.getMainLooper())
        } catch (e: Throwable) { NovaLog.warn("GPS", "Fused provider not started: ${e.message}") }
        try { if (Build.VERSION.SDK_INT >= 24) m.registerGnssStatusCallback(gnss, handler) }
        catch (e: Throwable) { NovaLog.warn("GPS", "Satellite status not started: ${e.message}") }
        handler.postDelayed(tick, 1000)
        lastKnownNow(m)
    }

    /** Shut off: stops location whatever the number of screens that asked for it. */
    fun stopAll() { if (refs > 0) { refs = 1; stop() } }

    @Volatile var phoneFirst = false
    private var lastRemoteAt = 0L
    /** Car link health (build 81): fixes from the other phone that were refused as implausible. */
    @Volatile var remoteRejected = 0L

    fun stop() {
        if (refs <= 0) return
        refs--
        if (refs > 0) return
        handler.removeCallbacks(tick)
        val m = lm ?: return
        try { m.removeUpdates(gpsL) } catch (_: Throwable) {}
        try { m.removeUpdates(netL) } catch (_: Throwable) {}
        try { m.removeUpdates(fusedL) } catch (_: Throwable) {}
        try { m.unregisterGnssStatusCallback(gnss) } catch (_: Throwable) {}
        try { PositionLog.flushAndCopy() } catch (_: Throwable) {}
        handler.removeCallbacks(tick)
        lm = null
    }

    private fun readStatus(s: GnssStatus) {
        val map = LinkedHashMap<Int, Sys>()
        var used = 0
        for (i in 0 until s.satelliteCount) {
            val t = s.getConstellationType(i)
            val sys = map.getOrPut(t) { Sys(t) }
            sys.seen++
            if (s.usedInFix(i)) {
                sys.used++
                used++
                val c = s.getCn0DbHz(i)
                if (c > 0f) { sys.cn0Sum += c; sys.cn0Used++ }
            }
        }
        status = Status(map.toSortedMap().values.toList(), s.satelliteCount, used)
    }

    /** A position from another phone in the car (Car link). The better one wins; two that agree are averaged by their accuracy. */
    fun onRemote(r: Location, name: String) {
        if (simActive) return
        handler.post {
            val now = SystemClock.elapsedRealtime()
            val accR = if (r.hasAccuracy()) r.accuracy else 50f
            if (accR > 40f) return@post
            // build 81: a phone cannot honestly claim better than 2 m, and no car goes 250 km/h: such a line is refused
            if (accR < 2f || (r.hasSpeed() && r.speed > 70f)) {
                remoteRejected++
                if (remoteRejected % 10L == 1L) NovaLog.warn("GPS", "Car link: fix from $name refused (accuracy ${"%.1f".format(accR)} m, speed ${"%.0f".format(if (r.hasSpeed()) r.speed.toDouble() else 0.0)} m/s)")
                return@post
            }
            lastRemoteAt = now
            if (phoneFirst) { commit(r, "Car link", accR); return@post }
            val own = lastOwn
            val ownFresh = own != null && now - lastOwnAt < 2500
            if (!ownFresh) { commit(r, "Car link", accR); return@post }
            val accO = if (own!!.hasAccuracy()) own.accuracy else 50f
            val d = dist(own, r)
            if (d < accO + accR) {
                val wo = 1.0 / (accO * accO); val wr = 1.0 / (accR * accR)
                val f = Location("carlink")
                f.latitude = (own.latitude * wo + r.latitude * wr) / (wo + wr)
                f.longitude = (own.longitude * wo + r.longitude * wr) / (wo + wr)
                f.accuracy = min(accO, accR)          // build 81: both phones share the same sky, so the average is not more accurate than the better one
                f.speed = if (accR < accO && r.hasSpeed()) r.speed else own.speed
                if (own.hasBearing() && own.speed > 2f) f.bearing = own.bearing else if (r.hasBearing()) f.bearing = r.bearing
                f.time = r.time
                f.elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                commit(f, "Car link", f.accuracy)
            } else if (d > 500.0) {
                remoteRejected++
                if (remoteRejected % 10L == 1L) NovaLog.warn("GPS", "Car link: fix from $name is ${d.toInt()} m from our own position: refused")
            } else if (accR < accO * 0.6f) {
                NovaLog.info("GPS", "Car link: $name has a clearly better fix (${accR.toInt()} m against ${accO.toInt()} m), using it")
                commit(r, "Car link", accR)
            }
        }
    }

    private fun dist(a: Location, b: Location): Double =
        NavEngine.dist(Point.fromLngLat(a.longitude, a.latitude), Point.fromLngLat(b.longitude, b.latitude))

    /** Simulation: forget the last position (so a rewind is not taken for a jump) and use only simulated fixes. */
    fun simBegin() {
        simActive = true
        disturbed = false; dRefused = 0; dStreak = 0; jumpTimes.clear()
        lastLoc = null; lastOwn = null; lastAcceptedAt = 0L; lastOwnAt = 0L
        rejects = 0; lossStart = 0L; lossFrom = null
        spPrev = null; speedAt = 0L; speedSrc = ""; speedMs = 0.0
    }

    fun simEnd() {
        simActive = false
        lastLoc = null; lastOwn = null; lastAcceptedAt = 0L; lossStart = 0L; lossFrom = null; rejects = 0
        spPrev = null; speedAt = 0L; speedSrc = ""; speedMs = 0.0
    }

    /** A simulated fix goes through the same filter, loss record and listeners as a real one. */
    fun simFeed(l: Location) {
        if (!simActive) return
        commit(l, "Sim", if (l.hasAccuracy()) l.accuracy else 5f)
    }

    /** Build 130: is this satellite position believable? False when it is far from the network position or from where we were. */
    private fun guardCheck(l: Location, src: String, now: Long, acc: Float): Boolean {
        val prev = lastLoc
        val net = lastNet
        var why: String? = null
        var immediate = false
        if (gpsSelfConsistent() && acc <= 25f) {
            // the satellite fixes agree with each other and many satellites are used: a far-away network position is the stale one
            if (disturbed || (net != null && dist(l, net) > 2000.0)) {
                if (now - staleLogAt > 20000) { staleLogAt = now; NovaLog.info("GPS", "Satellite fixes agree with each other (${gpsRun} in a row, ${status?.used ?: 0} satellites used): the network position looks stale, GPS is trusted") }
                if (disturbed) { disturbed = false; dRefused = 0; dStreak = 0; jumpTimes.clear(); NovaLog.info("GPS", "GPS is normal again: satellite fixes agree with each other") }
            }
            return true
        }
        if (net != null && now - lastNetAt < 20000) {
            val dn = dist(l, net)
            val lim = max(2000.0, (if (net.hasAccuracy()) net.accuracy.toDouble() else 100.0) * 3.0 + acc)
            if (dn > lim) {
                val sameAsBefore = prev != null && ageS() < 5 && dist(prev, l) <= max(150.0, (if (prev.hasSpeed()) prev.speed.toDouble() else 0.0) * 4.0 + 60.0)
                if (!sameAsBefore) { why = "${dn.toInt()} m from the network position"; immediate = true }
            }
        }
        val prevRough = prev != null && prev.hasAccuracy() && prev.accuracy > 100f && acc < prev.accuracy / 2f
        if (why == null && prev != null && disturbed && !prevRough) {
            val dt = max((now - lastAcceptedAt) / 1000.0, 1.0)
            val d = dist(prev, l)
            if (d > 1500.0 + 40.0 * min(dt, 900.0)) why = "${d.toInt()} m from the last good position in ${dt.toInt()} s"
        }
        if (why == null) return true
        whyRefused = why
        noteJump(now, why, immediate, src, acc)
        return false
    }

    private fun noteJump(now: Long, why: String, immediate: Boolean, src: String, acc: Float) {
        if (!guardOn) return
        dRefused++; dStreak = 0
        jumpTimes.addLast(now)
        while (jumpTimes.isNotEmpty() && now - jumpTimes.first() > 60000L) jumpTimes.removeFirst()
        if (!disturbed && (immediate || jumpTimes.size >= 3)) {
            disturbed = true; disturbedAt = now; dRefused = 1
            NovaLog.warn("GPS", "GPS looks disturbed ($why, source $src, claimed accuracy ${acc.toInt()} m). Nova ignores these positions and uses the network location or the other phone.")
        } else if (disturbed && dRefused % 25 == 0) {
            NovaLog.warn("GPS", "GPS still disturbed: $dRefused positions refused so far ($why)")
        }
    }

    private fun onLoc(l: Location, src: String) {
        if (simActive) return
        val now = SystemClock.elapsedRealtime()
        if (reregN > 0 && now - lastAnyAt > 5000) { NovaLog.info("GPS", "Positions arrive again ($src) after the watchdog's ${reregN} tries"); reregN = 0 }
        lastAnyAt = now
        val acc = if (l.hasAccuracy()) l.accuracy else 50f
        if (src == "Network" && acc <= 300f) { lastNet = l; lastNetAt = now }
        if (src == "GPS" && !(guardOn && disturbed)) lastGpsAt = now
        // Build 132: no satellite fix for 8 s (or GPS disturbed): the Wi-Fi / mobile position is the main source, like Google Maps
        val gpsGone = lastGpsAt == 0L || now - lastGpsAt > 8000 || (guardOn && disturbed)
        val approx = gpsGone && src != "GPS"
        val loose = approx
        if (approx && acc > 1500f) { rec(l, src, "refused", "accuracy over 1500 m"); return }
        if (!approx && acc > 60f) { rec(l, src, "refused", "accuracy over 60 m"); return }
        if (phoneFirst && now - lastRemoteAt < 3000) { rec(l, src, "refused", "other phone first"); return }      // the phone's position comes first while it arrives
        if (src != "GPS") {
            if (now - lastGpsAt < 3000) { rec(l, src, "refused", "satellite fix is fresh"); return }      // the GPS chip is fresh: it wins
            if (!loose && acc > 40f) { rec(l, src, "refused", "accuracy over 40 m while satellites work"); return }
        }
        if (src == "GPS") trackGps(l, acc)
        if (guardOn && (src == "GPS" || src == "Fused") && !guardCheck(l, src, now, acc)) { rec(l, src, "refused", "guard: $whyRefused"); return }
        commit(l, src, acc)
    }

    private fun commit(l: Location, src: String, acc: Float) {
        val now = SystemClock.elapsedRealtime()
        val prev = lastLoc
        if (prev != null) {
            val dt = (l.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9
            if (dt < -0.5) { rec(l, src, "refused", "older than the last position"); return }                   // older than what we already have
            val d = dist(prev, l)
            val sp = max(if (prev.hasSpeed()) prev.speed.toDouble() else 0.0, 8.0)
            val limit = max(if (jumpBaseM > 0) jumpBaseM else 1e9, (sp * 1.6 + 15.0) * max(dt, 1.0)) + acc * 2.0
            // Build 134: a much better fix always replaces a rough one (first satellite fix after a Wi-Fi / mobile position)
            val goodSat = (src == "GPS" || src == "Fused") && acc <= 25f && (lastSource == "Network" || lastSource == "Last known")
            val prevRough = goodSat || (prev.hasAccuracy() && prev.accuracy > 100f && acc < prev.accuracy / 2f)
            if (prevRough && d > limit) NovaLog.info("GPS", "A better position (±${acc.toInt()} m, $src) replaces the network one (±${if (prev.hasAccuracy()) prev.accuracy.toInt() else -1} m, ${d.toInt()} m away)")
            if (!prevRough && dt < 10.0 && d > limit + (if (prev.hasAccuracy()) prev.accuracy.toDouble() else 0.0) && rejects < 3) {
                rejects++
                jumpsIgnored++
                if (jumpLogN++ < 5 || jumpLogN % 20 == 0) NovaLog.warn("GPS", "Jump ignored: ${d.toInt()} m in ${"%.1f".format(dt)} s, accuracy ${acc.toInt()} m, source $src")
                if (src == "GPS" || src == "Fused") noteJump(now, "jump of ${d.toInt()} m in ${"%.1f".format(dt)} s", false, src, acc)
                rec(l, src, "refused", "jump ${d.toInt()} m in ${"%.1f".format(dt)} s")
                return
            }
        }
        rejects = 0
        if (lossStart != 0L) {
            val secs = (now - lossStart) / 1000
            val f = lossFrom
            NovaLog.warn("GPS", "Position was lost for $secs s near " +
                (if (f != null) "${"%.5f".format(f.latitude)}, ${"%.5f".format(f.longitude)}" else "unknown") +
                " (last accuracy ${f?.accuracy?.toInt() ?: -1} m, satellites used $lossUsed). Back with source $src, accuracy ${acc.toInt()} m, satellites used ${status?.used ?: 0}.")
            lossStart = 0L
            lossFrom = null
        }
        rec(l, src, "accepted", "")
        lastLoc = l
        lastSource = src
        lastAcceptedAt = now
        if (src == "GPS") lastGpsAt = now
        if (disturbed && (src == "GPS" || src == "Fused")) {
            dStreak++
            if (dStreak >= 20) {
                disturbed = false
                NovaLog.info("GPS", "GPS is normal again after ${(now - disturbedAt) / 1000} s ($dRefused positions were refused)")
                dRefused = 0; dStreak = 0; jumpTimes.clear()
            }
        }
        try { SensorFusion.learn(l) } catch (_: Throwable) {}
        if (src != "Last known") try { updateSpeed(l, src, now) } catch (e: Throwable) { NovaLog.warn("SPEED", "Speed update failed: ${e.message}") }
        if (src != "Car link" && src != "Sim" && src != "Last known") { lastOwn = l; lastOwnAt = now; CarLink.send(l, status?.used ?: 0) }
        listeners.forEach { try { it(l, src) } catch (e: Throwable) { NovaLog.error("GPS", "Listener failed", e) } }
    }
}

/**
 * Phone motion sensors as a help while the position is lost. From the gyroscope and the direction of gravity it keeps
 * the total turn since the last good fix (clockwise degrees). It does not depend on how the phone is mounted.
 */
object SensorAssist : SensorEventListener {
    private var sm: SensorManager? = null
    private val g = FloatArray(3)
    private var haveG = false
    private var lastNs = 0L
    @Volatile var turnedDeg = 0.0
        private set
    /** Turn rate about the vertical, clockwise degrees per second (build 81); any phone position. */
    @Volatile var yawRate = 0.0
        private set
    /** The car's forward axis in the phone's frame when it has been learned well enough, else null (build 81). */
    fun forward(): DoubleArray? = if (drOk) fwd.copyOf() else null
    var running = false
        private set

    fun start(c: Context) {
        if (running) return
        try {
            val m = c.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val gyro = m.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
            val grav = m.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: m.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            sm = m
            m.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
            m.registerListener(this, grav, SensorManager.SENSOR_DELAY_GAME)
            m.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            running = true
            lastNs = 0L
            haveG = false
            NovaLog.info("GPS", "Motion sensors on")
        } catch (e: Throwable) {
            NovaLog.warn("GPS", "Motion sensors not started: ${e.message}")
        }
    }

    fun stop() {
        try { sm?.unregisterListener(this) } catch (_: Throwable) {}
        running = false
    }

    /** Called with every good fix: the turn count starts again from zero. */
    fun reset() { turnedDeg = 0.0 }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ---- build 74: speed from the phone's own motion while GPS is silent (tunnel)
    private val fwd = DoubleArray(3)          // forward axis in the phone's frame (horizontal), learned while GPS is good
    private var fitN = 0
    private var fitErr = 1.0
    private val accSum = DoubleArray(3)
    private var accCnt = 0
    private var prevSp = -1.0
    private var prevSpNs = 0L
    private var lastLinNs = 0L
    @Volatile var estSpeed = 0.0
        private set
    @Volatile private var drOn = false
    private var drTopSpeed = 0.0

    /** True when the forward axis has been learned well enough to trust the motion speed. */
    val drOk: Boolean get() = running && fitN >= 8 && fitErr < 0.6

    fun fitInfo(): String = "forward axis fits: $fitN updates, error ${"%.2f".format(java.util.Locale.US, fitErr)}"

    /** Called with every good GPS fix (speed in m/s): the forward axis is learned from how GPS speed changes against the felt acceleration. */
    fun onGpsSpeed(v: Double, ns: Long) {
        if (drOn || !running) return
        if (prevSp >= 0 && accCnt > 0 && ns > prevSpNs) {
            val dt = (ns - prevSpNs) / 1e9
            if (dt in 0.4..2.5) {
                val aG = (v - prevSp) / dt
                val ax = accSum[0] / accCnt; val ay = accSum[1] / accCnt; val az = accSum[2] / accCnt
                val n2 = ax * ax + ay * ay + az * az
                if (kotlin.math.abs(aG) > 0.35 && n2 > 0.01) {
                    val pred = fwd[0] * ax + fwd[1] * ay + fwd[2] * az
                    val err = aG - pred
                    val mu = 0.5 / (n2 + 0.05)
                    fwd[0] += mu * err * ax; fwd[1] += mu * err * ay; fwd[2] += mu * err * az
                    fitErr = if (fitN == 0) 1.0 else fitErr * 0.8 + 0.2 * kotlin.math.min(1.0, kotlin.math.abs(err) / kotlin.math.abs(aG))
                    fitN++
                }
            }
        }
        prevSp = v; prevSpNs = ns
        accSum[0] = 0.0; accSum[1] = 0.0; accSum[2] = 0.0; accCnt = 0
    }

    /** GPS went quiet in a tunnel: from now on the speed comes from the phone's motion. */
    fun beginDeadReckon(v: Double) { estSpeed = v; drTopSpeed = max(v * 1.3, 8.0); lastLinNs = 0L; drOn = true }
    fun endDeadReckon() { drOn = false }

    private fun horizontal(e: SensorEvent, out: DoubleArray): Boolean {
        val n = sqrt((g[0] * g[0] + g[1] * g[1] + g[2] * g[2]).toDouble())
        if (!haveG || n < 1.0) return false
        val ux = g[0] / n; val uy = g[1] / n; val uz = g[2] / n
        val dot = e.values[0] * ux + e.values[1] * uy + e.values[2] * uz
        out[0] = e.values[0] - dot * ux; out[1] = e.values[1] - dot * uy; out[2] = e.values[2] - dot * uz
        return true
    }
    private val tmp = DoubleArray(3)

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (!horizontal(e, tmp)) return
                if (!drOn) { accSum[0] += tmp[0]; accSum[1] += tmp[1]; accSum[2] += tmp[2]; accCnt++ }
                else if (drOk) {
                    val dt = if (lastLinNs == 0L) 0.0 else (e.timestamp - lastLinNs) / 1e9
                    lastLinNs = e.timestamp
                    if (dt in 0.0..0.5) {
                        var a = fwd[0] * tmp[0] + fwd[1] * tmp[1] + fwd[2] * tmp[2]
                        if (kotlin.math.abs(a) < 0.15) a = 0.0           // dead band: sensor noise and road vibration
                        estSpeed = (estSpeed + a * dt).coerceIn(0.0, drTopSpeed)
                    }
                }
            }
        }
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY -> { g[0] = e.values[0]; g[1] = e.values[1]; g[2] = e.values[2]; haveG = true }
            Sensor.TYPE_ACCELEROMETER -> {
                g[0] = g[0] * 0.9f + e.values[0] * 0.1f; g[1] = g[1] * 0.9f + e.values[1] * 0.1f; g[2] = g[2] * 0.9f + e.values[2] * 0.1f
                haveG = true
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (!haveG) return
                val ns = e.timestamp
                if (lastNs != 0L) {
                    val dt = (ns - lastNs) / 1e9
                    val n = sqrt((g[0] * g[0] + g[1] * g[1] + g[2] * g[2]).toDouble())
                    if (n > 1.0 && dt in 0.0..0.5) {
                        val up = (e.values[0] * g[0] + e.values[1] * g[1] + e.values[2] * g[2]) / n   // rad/s about the vertical, counter-clockwise from above
                        turnedDeg += -Math.toDegrees(up) * dt                                         // clockwise bearing change
                        yawRate = -Math.toDegrees(up)
                    }
                }
                lastNs = ns
            }
        }
    }
}
