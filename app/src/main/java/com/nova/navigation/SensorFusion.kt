package com.nova.navigation

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.os.SystemClock
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Build 81: compass heading and barometer trend, tied to the car.
 * Heading: the rotation-vector sensor (gyroscope + accelerometer + magnetometer) gives the phone's direction against north; the car's forward axis in the
 * phone's frame is the one SensorAssist learns from GPS speed changes. A small offset against the GPS bearing is learned while driving fast (also removes
 * magnetic declination). It is trusted only when all of these hold: the forward axis is learned, the offset is learned and steady, the heading is steady,
 * the magnetic field is normal (25 to 65 microtesla). The other linked phone's heading is used only when this one is not trusted; if both are trusted and
 * differ by more than 30 degrees neither is used. Barometer: pressure change over 20 s turned into a climbing / descending / level state (log only).
 */
object SensorFusion : SensorEventListener {
    private var sm: SensorManager? = null
    private var ctx: Context? = null
    private var users = 0
    @Volatile var running = false
        private set

    private val rot = FloatArray(9)
    private var rotAt = 0L
    @Volatile private var headingRaw = Double.NaN
    private val hist = ArrayDeque<Pair<Long, Double>>()
    @Volatile var fieldUt = 0.0
        private set
    private var offX = 0.0
    private var offY = 0.0
    private var offN = 0
    private var resid = 90.0
    @Volatile var lastSpeed = 0.0
        private set
    @Volatile var ownTrusted = false
        private set
    @Volatile var ownHeading = Double.NaN
        private set

    // barometer
    private val bsamples = ArrayDeque<Pair<Long, Double>>()
    @Volatile var pressure = Double.NaN
        private set
    @Volatile var baroState = "level"
        private set
    @Volatile var baroDeltaM = 0.0
        private set
    private var baroEvalAt = 0L

    // the other phone
    @Volatile var remoteName = ""
        private set
    @Volatile var remoteHeading = Double.NaN
        private set
    @Volatile var remoteOk = false
        private set
    @Volatile var remoteAt = 0L
        private set
    @Volatile var remoteTrend = ""
        private set
    @Volatile var remoteYaw = Double.NaN
        private set
    @Volatile var remotePressure = Double.NaN
        private set
    private var lastLogAt = 0L

    @Synchronized fun start(c: Context) {
        users++
        if (users > 1) return
        try {
            ctx = c.applicationContext
            val m = c.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            sm = m
            m.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
            m.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
            m.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
            m.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { m.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
            running = true
        } catch (e: Throwable) { NovaLog.warn("SENSORS", "Sensor fusion not started: ${e.message}") }
    }

    @Synchronized fun stop() {
        if (users > 0) users--
        if (users > 0) return
        try { sm?.unregisterListener(this) } catch (_: Throwable) {}
        running = false
        hist.clear(); bsamples.clear(); ownTrusted = false; ownHeading = Double.NaN; headingRaw = Double.NaN
        lightBase = -1.0; lightDark = false; lightLowSince = 0L; lightHighSince = 0L; lightDropAt = 0L; lightRiseAt = 0L; lux = Double.NaN
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    private fun wrap(d: Double): Double = ((d + 540.0) % 360.0) - 180.0

    override fun onSensorChanged(e: SensorEvent) {
        val now = SystemClock.elapsedRealtime()
        when (e.sensor.type) {
            Sensor.TYPE_MAGNETIC_FIELD -> fieldUt = sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble())
            Sensor.TYPE_ROTATION_VECTOR -> {
                try { SensorManager.getRotationMatrixFromVector(rot, e.values) } catch (_: Throwable) { return }
                rotAt = now
                val f = SensorAssist.forward() ?: run { headingRaw = Double.NaN; ownTrusted = false; return }
                val n = sqrt(f[0] * f[0] + f[1] * f[1] + f[2] * f[2])
                if (n < 1e-6) return
                val fx = f[0] / n; val fy = f[1] / n; val fz = f[2] / n
                val wx = rot[0] * fx + rot[1] * fy + rot[2] * fz      // east
                val wy = rot[3] * fx + rot[4] * fy + rot[5] * fz      // north
                if (hypot(wx, wy) < 0.3) { headingRaw = Double.NaN; ownTrusted = false; return }
                headingRaw = (Math.toDegrees(atan2(wx, wy)) + 360.0) % 360.0
                hist.addLast(now to headingRaw)
                while (hist.isNotEmpty() && now - hist.first.first > 2000) hist.removeFirst()
                evaluate(now)
            }
            Sensor.TYPE_LIGHT -> {
                lux = max(0.1, e.values[0].toDouble())
                lightEval(now)
            }
            Sensor.TYPE_PRESSURE -> {
                pressure = e.values[0].toDouble()
                bsamples.addLast(now to pressure)
                while (bsamples.isNotEmpty() && now - bsamples.first.first > 60_000) bsamples.removeFirst()
                if (now - baroEvalAt > 1000) { baroEvalAt = now; evalBaro(now) }
            }
        }
    }

    // ---- build 91: light sensor. A sudden fall of the light to a small part of its recent level, held about 1.5 s, is a possible tunnel entrance;
    // a sudden rise afterwards is a possible exit. It is only supporting evidence: NavSession acts on it together with GPS silence.
    @Volatile var lux = Double.NaN
        private set
    private var lightBase = -1.0
    private var lightAt = 0L
    private var lightDark = false
    private var lightLowSince = 0L
    private var lightHighSince = 0L
    private var lightDarkLevel = 0.0
    @Volatile var lightDropAt = 0L
        private set
    @Volatile var lightRiseAt = 0L
        private set

    @Synchronized private fun lightEval(now: Long) {
        val v = lux
        if (v.isNaN()) return
        if (lightBase < 0) { lightBase = v; lightAt = now; return }
        val dt = max(0.0, (now - lightAt) / 1000.0)
        lightAt = now
        if (!lightDark) {
            lightBase += (1.0 - exp(-dt / 20.0)) * (v - lightBase)
            if (lightBase >= 150.0 && v < lightBase * 0.12) {
                if (lightLowSince == 0L) lightLowSince = now
                else if (now - lightLowSince >= 1500L) {
                    lightDark = true; lightDropAt = now; lightDarkLevel = v; lightHighSince = 0L
                    NovaLog.info("LIGHT", "Sudden drop: ${"%.0f".format(Locale.US, lightBase)} lx to ${"%.0f".format(Locale.US, v)} lx (possible tunnel entrance; used only together with GPS silence)")
                }
            } else lightLowSince = 0L
        } else {
            if (v > max(lightDarkLevel * 6.0, lightBase * 0.4)) {
                if (lightHighSince == 0L) lightHighSince = now
                else if (now - lightHighSince >= 1000L) {
                    lightDark = false; lightRiseAt = now; lightLowSince = 0L; lightBase = v
                    NovaLog.info("LIGHT", "Sudden rise to ${"%.0f".format(Locale.US, v)} lx (possible tunnel exit)")
                }
            } else lightHighSince = 0L
            if (now - lightDropAt > 600_000L) { lightDark = false; lightBase = v; lightLowSince = 0L }
        }
    }

    /** True when the light fell suddenly within the last [ms] (a possible tunnel entrance). */
    fun lightDropRecent(ms: Long): Boolean {
        if (!running) return false
        val now = SystemClock.elapsedRealtime()
        lightEval(now)
        return lightDropAt != 0L && now - lightDropAt <= ms
    }

    fun lightRiseRecent(ms: Long): Boolean {
        if (!running) return false
        val now = SystemClock.elapsedRealtime()
        lightEval(now)
        return lightRiseAt != 0L && now - lightRiseAt <= ms
    }

    private fun stdDeg(): Double {
        if (hist.size < 5) return 99.0
        var sx = 0.0; var sy = 0.0
        for (h in hist) { sx += cos(Math.toRadians(h.second)); sy += sin(Math.toRadians(h.second)) }
        val r = hypot(sx, sy) / hist.size
        return if (r >= 0.9999) 0.0 else Math.toDegrees(sqrt(-2.0 * ln(r)))
    }

    private fun evaluate(now: Long) {
        val off = Math.toDegrees(atan2(offY, offX))
        ownHeading = if (headingRaw.isNaN()) Double.NaN else (headingRaw + off + 720.0) % 360.0
        ownTrusted = !headingRaw.isNaN() && offN >= 10 && resid < 20.0 && stdDeg() < 12.0 && fieldUt in 25.0..65.0 && now - rotAt < 1500
    }

    /** Called with every accepted fix: while driving fast the compass is compared with the GPS bearing and the offset is learned. */
    fun learn(l: Location) {
        if (!running) return
        lastSpeed = if (l.hasSpeed()) l.speed.toDouble() else 0.0
        if (!l.hasBearing() || !l.hasSpeed() || l.speed < 8f || headingRaw.isNaN() || fieldUt !in 25.0..65.0) return
        if (stdDeg() > 12.0) return
        val err = wrap(l.bearing - headingRaw)
        val cur = if (offN == 0) err else Math.toDegrees(atan2(offY, offX))
        val r = abs(wrap(err - cur))
        if (offN >= 10 && r > 60.0) { resid = resid * 0.9 + r * 0.1; return }       // one bad bearing does not move the offset
        val k = if (offN < 10) 0.2 else 0.05
        offX = offX * (1 - k) + cos(Math.toRadians(err)) * k
        offY = offY * (1 - k) + sin(Math.toRadians(err)) * k
        if (offN == 0) { offX = cos(Math.toRadians(err)); offY = sin(Math.toRadians(err)) }
        offN++
        resid = if (offN <= 1) r else resid * 0.9 + r * 0.1
        evaluate(SystemClock.elapsedRealtime())
    }

    /** The compass heading to use when GPS gives none (slow, stopped, after a tunnel); null when nothing can be trusted. */
    fun heading(c: Context): Double? {
        if (!running || !Prefs.fuseHeading(c)) return null
        val now = SystemClock.elapsedRealtime()
        val remoteTrusted = remoteOk && !remoteHeading.isNaN() && now - remoteAt < 3000
        if (ownTrusted && !ownHeading.isNaN()) {
            if (remoteTrusted && abs(wrap(ownHeading - remoteHeading)) > 30.0) {
                log("HEADING disagree: this phone ${ownHeading.toInt()}°, $remoteName ${remoteHeading.toInt()}°: neither used")
                return null
            }
            log("HEADING used: this phone ${ownHeading.toInt()}°" + (if (remoteTrusted) ", $remoteName agrees" else ""))
            return ownHeading
        }
        if (remoteTrusted) { log("HEADING used: $remoteName ${remoteHeading.toInt()}° (this phone not trusted)"); return remoteHeading }
        return null
    }

    private fun log(s: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLogAt < 10_000) return
        lastLogAt = now
        NovaLog.info("HEADING", s + String.format(Locale.US, " (field %.0f µT, offset samples %d, residual %.0f°)", fieldUt, offN, resid))
    }

    private fun evalBaro(now: Long) {
        val c = ctx ?: return
        if (!Prefs.fuseBaro(c)) return
        val recent = bsamples.filter { now - it.first <= 3000 }.map { it.second }
        val older = bsamples.filter { now - it.first in 15_000..25_000 }.map { it.second }
        if (recent.size < 2 || older.size < 2) return
        val dH = (older.average() - recent.average()) * 8.4          // about 8.4 m per hPa near sea level; positive = climbing
        baroDeltaM = dH
        val moving = lastSpeed > 5.0
        val st = when { !moving -> "level"; dH >= 3.0 -> "climbing"; dH <= -3.0 -> "descending"; else -> "level" }
        if (st != baroState) {
            baroState = st
            NovaLog.info("BARO", String.format(Locale.US, "%s: %+.1f m in 20 s at %.0f km/h, %.1f hPa", st, dH, lastSpeed * 3.6, recent.average()) +
                (if (remoteTrend.isNotEmpty() && SystemClock.elapsedRealtime() - remoteAt < 5000) ", $remoteName says $remoteTrend" else ""))
        }
    }

    /** A line from the other phone: its trusted heading, pressure, trend and turn rate. */
    fun setRemote(name: String, h: Double, ok: Boolean, p: Double, trend: String, yaw: Double) {
        remoteName = name; remoteHeading = h; remoteOk = ok; remotePressure = p; remoteTrend = trend; remoteYaw = yaw
        remoteAt = SystemClock.elapsedRealtime()
    }

    /** Agreement of the two phones about climbing or descending; null when there is nothing to compare. */
    fun baroAgree(): Boolean? {
        if (SystemClock.elapsedRealtime() - remoteAt > 5000 || remoteTrend.isEmpty() || !running) return null
        return remoteTrend == baroState
    }

    /** The values this phone sends over the Car link (empty object when nothing is running). */
    fun carJson(): org.json.JSONObject? {
        if (!running) return null
        val j = org.json.JSONObject()
        if (!ownHeading.isNaN()) j.put("h", ownHeading)
        j.put("ok", ownTrusted)
        if (!pressure.isNaN()) j.put("p", pressure)
        j.put("tr", baroState)
        j.put("yr", SensorAssist.yawRate)
        return j
    }
}
