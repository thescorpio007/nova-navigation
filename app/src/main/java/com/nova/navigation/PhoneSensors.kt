package com.nova.navigation

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import java.util.Locale
import kotlin.math.sqrt

/**
 * Live look at the phone's own sensors, for the GPS status page and the Sensors window (build 79).
 * It only reads: it never changes what Nova uses. Its own listeners are removed when the screen closes.
 */
object PhoneSensors : SensorEventListener {
    class Info(val type: Int, val name: String, val sensor: Sensor) {
        @Volatile var values = FloatArray(0)
        @Volatile var count = 0
        @Volatile var sinceNs = 0L
        @Volatile var hz = 0.0
        @Volatile var lastNs = 0L
    }

    private var sm: SensorManager? = null
    private val list = ArrayList<Info>()
    private var users = 0

    /** Sensors shown with a fixed name; anything else the phone has is added after them. */
    private val known = linkedMapOf(
        Sensor.TYPE_GYROSCOPE to "Gyroscope",
        Sensor.TYPE_ACCELEROMETER to "Accelerometer",
        Sensor.TYPE_LINEAR_ACCELERATION to "Linear acceleration",
        Sensor.TYPE_MAGNETIC_FIELD to "Compass (magnetic field)",
        Sensor.TYPE_ROTATION_VECTOR to "Rotation vector",
        Sensor.TYPE_PRESSURE to "Barometer"
    )

    @Synchronized fun start(c: Context) {
        users++
        if (users > 1) return
        try {
            val m = c.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            sm = m
            list.clear()
            for ((t, n) in known) m.getDefaultSensor(t)?.let { list.add(Info(t, n, it)) }
            for (s in m.getSensorList(Sensor.TYPE_ALL)) {
                if (s.type in known.keys || s.isWakeUpSensor) continue
                if (list.any { it.type == s.type }) continue
                val nice = when (s.type) {
                    Sensor.TYPE_LIGHT -> "Light"
                    Sensor.TYPE_PROXIMITY -> "Proximity"
                    Sensor.TYPE_GRAVITY -> "Gravity"
                    Sensor.TYPE_AMBIENT_TEMPERATURE -> "Temperature"
                    Sensor.TYPE_RELATIVE_HUMIDITY -> "Humidity"
                    Sensor.TYPE_GAME_ROTATION_VECTOR -> "Game rotation vector"
                    Sensor.TYPE_STEP_COUNTER -> "Step counter"
                    else -> null
                } ?: continue
                list.add(Info(s.type, nice, s))
            }
            for (i in list) m.registerListener(this, i.sensor, SensorManager.SENSOR_DELAY_UI)
        } catch (e: Throwable) {
            NovaLog.warn("SENSORS", "Sensor list not started: ${e.message}")
        }
    }

    @Synchronized fun stop() {
        if (users > 0) users--
        if (users > 0) return
        try { sm?.unregisterListener(this) } catch (_: Throwable) {}
        for (i in list) { i.count = 0; i.sinceNs = 0L; i.hz = 0.0; i.lastNs = 0L }
    }

    fun all(): List<Info> = list.toList()
    fun get(type: Int): Info? = list.firstOrNull { it.type == type }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    override fun onSensorChanged(e: SensorEvent) {
        val i = list.firstOrNull { it.sensor === e.sensor } ?: return
        i.values = e.values.copyOf()
        if (i.sinceNs == 0L) i.sinceNs = e.timestamp
        i.count++
        val dt = (e.timestamp - i.sinceNs) / 1e9
        if (dt >= 2.0) { i.hz = i.count / dt; i.count = 0; i.sinceNs = e.timestamp }
        i.lastNs = e.timestamp
    }

    private fun f(v: Float, d: Int = 2) = String.format(Locale.US, "%.${d}f", v)

    /** A short line with the live numbers, in the units people know; "–" until the first reading. */
    fun text(i: Info?): String {
        val v = i?.values ?: return "–"
        if (v.isEmpty()) return "–"
        return when (i.type) {
            Sensor.TYPE_GYROSCOPE -> "x ${f(Math.toDegrees(v[0].toDouble()).toFloat(), 1)}  y ${f(Math.toDegrees(v[1].toDouble()).toFloat(), 1)}  z ${f(Math.toDegrees(v[2].toDouble()).toFloat(), 1)} °/s"
            Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_GRAVITY -> "x ${f(v[0])}  y ${f(v[1])}  z ${f(v[2])} m/s²"
            Sensor.TYPE_MAGNETIC_FIELD -> "${f(sqrt((v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toDouble()).toFloat(), 0)} µT"
            Sensor.TYPE_PRESSURE -> "${f(v[0], 1)} hPa"
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR -> "x ${f(v[0])}  y ${f(v[1])}  z ${f(v[2])}"
            Sensor.TYPE_LIGHT -> "${f(v[0], 0)} lx"
            Sensor.TYPE_AMBIENT_TEMPERATURE -> "${f(v[0], 1)} °C"
            Sensor.TYPE_RELATIVE_HUMIDITY -> "${f(v[0], 0)} %"
            else -> v.take(3).joinToString("  ") { f(it) }
        }
    }

    /** What Nova does with this sensor today (the truth of the code, not a plan). */
    fun use(c: Context, type: Int): String {
        val on = Prefs.motionAssist(c) && SensorAssist.running
        return when (type) {
            Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_LINEAR_ACCELERATION ->
                if (on) "Used: speed in tunnels" else "Used in tunnels while driving (Settings 7.3)"
            Sensor.TYPE_GYROSCOPE ->
                if (on) "Used: turn count while GPS is lost" else "Used while driving (Settings 7.3)"
            Sensor.TYPE_LIGHT ->
                if (Prefs.fuseLight(c) && SensorFusion.running) "Used: tunnel entrance and exit hint (with GPS silence)" else "Used while driving (Settings 13.13)"
            else -> "Not used yet"
        }
    }

    fun isUsed(c: Context, type: Int): Boolean = !use(c, type).startsWith("Not")

    /** Compact string for the Car link line: type letter and values, e.g. "g:0.1,0.0,0.2;p:1004.3". */
    fun carText(): String {
        val sb = StringBuilder()
        fun put(k: String, t: Int, n: Int) {
            val v = get(t)?.values ?: return
            if (v.size < n) return
            if (sb.isNotEmpty()) sb.append(';')
            sb.append(k).append(':').append((0 until n).joinToString(",") { String.format(Locale.US, "%.2f", v[it]) })
        }
        put("g", Sensor.TYPE_GYROSCOPE, 3); put("a", Sensor.TYPE_ACCELEROMETER, 3)
        put("m", Sensor.TYPE_MAGNETIC_FIELD, 3); put("p", Sensor.TYPE_PRESSURE, 1)
        return sb.toString()
    }

    /** Reads a carText() string back into a one-line text per sensor key. */
    fun fromCar(s: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (part in s.split(';')) {
            val k = part.substringBefore(':', ""); val v = part.substringAfter(':', "")
            val n = v.split(',').mapNotNull { it.toFloatOrNull() }
            if (k.isEmpty() || n.isEmpty()) continue
            out[k] = when (k) {
                "g" -> if (n.size >= 3) "x ${f(Math.toDegrees(n[0].toDouble()).toFloat(), 1)}  y ${f(Math.toDegrees(n[1].toDouble()).toFloat(), 1)}  z ${f(Math.toDegrees(n[2].toDouble()).toFloat(), 1)} °/s" else "–"
                "a" -> if (n.size >= 3) "x ${f(n[0])}  y ${f(n[1])}  z ${f(n[2])} m/s²" else "–"
                "m" -> if (n.size >= 3) "${f(sqrt((n[0] * n[0] + n[1] * n[1] + n[2] * n[2]).toDouble()).toFloat(), 0)} µT" else "–"
                "p" -> "${f(n[0], 1)} hPa"
                else -> "–"
            }
        }
        return out
    }
}
