package com.nova.navigation

import android.hardware.Sensor
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.Locale

/** Sensors window (build 79): every sensor this phone has, live values, update rate and what Nova uses it for. Opened from GPS status. */
class SensorsActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private var running = false
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            try { render() } catch (_: Throwable) {}
            h.postDelayed(this, 500)
        }
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        val rootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.card); setPadding(dp(8), dp(14), dp(8), dp(14))
        }
        bar.addView(NTextView(this).apply {
            text = "←"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() }
        })
        bar.addView(NTextView(this).apply { text = "Sensors"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
        rootCol.addView(bar)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
        val sv = ScrollView(this)
        sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        rootCol.addView(NTextView(this).apply {
            text = BuildInfo.footer(context); textSize = 12f; gravity = Gravity.CENTER; setTextColor(p.sub)
            setPadding(0, dp(8), 0, dp(8))
        })
        setContentView(rootCol)
    }

    override fun onStart() {
        super.onStart()
        PhoneSensors.start(this)
        CarLink.wantSensors = true
        running = true
        h.post(tick)
    }

    override fun onStop() {
        super.onStop()
        running = false
        h.removeCallbacks(tick)
        CarLink.wantSensors = false
        PhoneSensors.stop()
    }

    private fun render() {
        content.removeAllViews()
        content.addView(NTextView(this).apply {
            text = "Live readings from this phone's own sensors. Nova only reads them here; what it uses is stated under each one."
            textSize = 13f; setTextColor(p.sub); setPadding(dp(4), dp(2), dp(4), dp(6))
        })
        // Nova's own readings (build 81): compass heading tied to the car, barometer trend, turn rate
        run {
            val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
            c.addView(NTextView(this).apply { text = "What Nova works out"; textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
            fun ln(l: String, r: String) = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(3), 0, dp(3))
                addView(NTextView(context).apply { text = l; textSize = 13f; setTextColor(p.sub) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(NTextView(context).apply { text = r; textSize = 13f; setTextColor(p.text); gravity = Gravity.END }, LinearLayout.LayoutParams(0, -2, 1.3f))
            }
            if (!SensorFusion.running) {
                c.addView(NTextView(this).apply { text = "These start when a trip runs with Settings 10.3 on."; textSize = 13f; setTextColor(p.sub) })
            } else {
                val h = SensorFusion.ownHeading
                c.addView(ln("Compass heading (car)", if (h.isNaN()) "–" else String.format(Locale.US, "%.0f°", h) + " · " + T.t(if (SensorFusion.ownTrusted) "trusted" else "not trusted yet")))
                c.addView(ln("Magnetic field", String.format(Locale.US, "%.0f µT", SensorFusion.fieldUt)))
                c.addView(ln("Barometer trend", T.t(SensorFusion.baroState) + String.format(Locale.US, " (%+.1f m / 20 s)", SensorFusion.baroDeltaM)))
                c.addView(ln("Turn rate", String.format(Locale.US, "%.1f °/s", SensorAssist.yawRate)))
                SensorFusion.baroAgree()?.let { ag -> c.addView(ln(SensorFusion.remoteName, T.t(if (ag) "barometer agrees" else "barometer differs"))) }
            }
            content.addView(c)
        }
        val list = PhoneSensors.all()
        if (list.isEmpty()) {
            content.addView(NTextView(this).apply { text = "No sensors found on this phone."; textSize = 16f; setTextColor(p.text); setPadding(dp(8), dp(8), dp(8), dp(8)) })
        }
        for (i in list) {
            val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
            val used = PhoneSensors.isUsed(this, i.type)
            c.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(NTextView(context).apply { text = i.name; textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(NTextView(context).apply {
                    text = if (used) "Used" else "Not used yet"; textSize = 12f; setTypeface(typeface, Typeface.BOLD)
                    setTextColor(if (used) 0xFF2E9E4F.toInt() else p.sub)
                })
            })
            c.addView(NTextView(this).apply { text = PhoneSensors.text(i); textSize = 15f; setTextColor(p.text); setPadding(0, dp(4), 0, 0) })
            val rate = if (i.hz > 0) String.format(Locale.US, "%.0f Hz", i.hz) else "–"
            c.addView(NTextView(this).apply { text = T.t("Update rate") + ": " + rate; textSize = 12f; setTextColor(p.sub) })
            c.addView(NTextView(this).apply { text = PhoneSensors.use(this@SensorsActivity, i.type); textSize = 12f; setTextColor(p.sub) })
            content.addView(c)
        }
        // other phones on the Car link
        if (Prefs.carLinkOn(this)) {
            for (r in CarLink.columns(this)) {
                val linked = CarLink.isLinked(r)
                val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
                c.addView(NTextView(this).apply { text = r.name.ifEmpty { "?" }; textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
                val fresh = r.senAt != 0L && SystemClock.elapsedRealtime() - r.senAt < 5000
                when {
                    !linked -> c.addView(NTextView(this).apply { text = "Not linked"; textSize = 14f; setTextColor(p.sub) })
                    !r.newVersion -> c.addView(NTextView(this).apply { text = "This phone has an older Nova build. Install build 79 on it to see its sensors here."; textSize = 13f; setTextColor(p.sub) })
                    !fresh -> c.addView(NTextView(this).apply { text = "Waiting for its sensor readings…"; textSize = 14f; setTextColor(p.sub) })
                    else -> {
                        for ((k, n) in listOf("g" to "Gyroscope", "a" to "Accelerometer", "m" to "Compass (magnetic field)", "p" to "Barometer")) {
                            c.addView(LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(3), 0, dp(3))
                                addView(NTextView(context).apply { text = n; textSize = 13f; setTextColor(p.sub) }, LinearLayout.LayoutParams(0, -2, 0.8f))
                                addView(NTextView(context).apply { text = r.sen[k] ?: "–"; textSize = 13f; setTextColor(p.text); gravity = Gravity.END }, LinearLayout.LayoutParams(0, -2, 1.4f))
                            })
                        }
                    }
                }
                content.addView(c)
            }
        }
    }
}
