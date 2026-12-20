package com.nova.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** GPS status: satellites per system (GPS, GLONASS, Galileo, BeiDou...), accuracy and speed. */
class GpsActivity : AppCompatActivity() {
    private lateinit var tv: TextView
    private lateinit var lm: LocationManager
    private var status: GnssStatus? = null
    private var loc: Location? = null

    private val cb = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) { status = s; render() }
    }
    private val listener = LocationListener { l -> loc = l; render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "GPS status"
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 96, 40, 32)
        }
        tv = TextView(this).apply { textSize = 16f; typeface = android.graphics.Typeface.MONOSPACE }
        val sv = ScrollView(this)
        sv.addView(tv)
        col.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(TextView(this).apply {
            text = BuildInfo.footer(context)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 0)
        })
        setContentView(col)
        render()
    }

    @SuppressLint("MissingPermission")
    override fun onStart() {
        super.onStart()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            render(); return
        }
        try {
            lm.registerGnssStatusCallback(cb, android.os.Handler(android.os.Looper.getMainLooper()))
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener)
        } catch (e: Throwable) {
            NovaLog.error("GPS", "Could not start GPS status", e)
        }
    }

    override fun onStop() {
        super.onStop()
        try {
            lm.unregisterGnssStatusCallback(cb)
            lm.removeUpdates(listener)
        } catch (_: Throwable) {}
    }

    private fun name(t: Int) = when (t) {
        GnssStatus.CONSTELLATION_GPS -> "GPS (USA)"
        GnssStatus.CONSTELLATION_GLONASS -> "GLONASS (Russia)"
        GnssStatus.CONSTELLATION_GALILEO -> "Galileo (Europe)"
        GnssStatus.CONSTELLATION_BEIDOU -> "BeiDou (China)"
        GnssStatus.CONSTELLATION_QZSS -> "QZSS (Japan)"
        GnssStatus.CONSTELLATION_IRNSS -> "NavIC (India)"
        GnssStatus.CONSTELLATION_SBAS -> "SBAS (corrections)"
        else -> "Other"
    }

    private fun render() {
        val sb = StringBuilder()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            tv.text = "Location permission is off.\nOpen the map screen once and allow Location."
            return
        }
        val s = status
        if (s == null) {
            sb.appendLine("Searching for satellites…")
            sb.appendLine("Go outside or near a window.")
        } else {
            val seen = HashMap<Int, Int>()
            val used = HashMap<Int, Int>()
            for (i in 0 until s.satelliteCount) {
                val t = s.getConstellationType(i)
                seen[t] = (seen[t] ?: 0) + 1
                if (s.usedInFix(i)) used[t] = (used[t] ?: 0) + 1
            }
            sb.appendLine("Satellites   seen / used")
            sb.appendLine("-------------------------")
            for ((t, n) in seen.toSortedMap()) sb.appendLine(String.format("%-18s %2d / %2d", name(t), n, used[t] ?: 0))
            sb.appendLine("-------------------------")
            sb.appendLine(String.format("%-18s %2d / %2d", "Total", s.satelliteCount, used.values.sum()))
            sb.appendLine()
        }
        val l = loc
        if (l != null) {
            sb.appendLine("Accuracy : ±${"%.0f".format(l.accuracy)} m")
            sb.appendLine("Speed    : ${Units.speed(l.speed.toDouble())}")
            sb.appendLine()
            val total = used(s)
            sb.appendLine(
                when {
                    total < 4 -> "⚠ Weak signal: fewer than 4 satellites used."
                    l.accuracy > 20 -> "⚠ Low accuracy. Move away from buildings."
                    else -> "✓ Good signal."
                }
            )
        }
        sb.appendLine()
        sb.appendLine("Android uses every satellite system your phone's chip supports. Nova cannot add systems the chip does not have.")
        tv.text = sb.toString()
    }

    private fun used(s: GnssStatus?): Int {
        if (s == null) return 0
        var n = 0
        for (i in 0 until s.satelliteCount) if (s.usedInFix(i)) n++
        return n
    }
}
