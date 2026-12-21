package com.nova.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.location.Location
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.Locale

/** GPS status: every satellite system, signal strength, accuracy, speed and which source gives the position. */
class GpsActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private val statusL: () -> Unit = { render() }
    private val locL: (Location, String) -> Unit = { _, _ -> render() }
    private var on = false

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        val rootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.card)
            setPadding(dp(8), dp(14), dp(8), dp(14))
        }
        bar.addView(NTextView(this).apply {
            text = "←"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() }
        })
        bar.addView(NTextView(this).apply { text = "GPS status"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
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
        render()
    }

    override fun onStart() {
        super.onStart()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) { render(); return }
        if (!on) {
            on = true
            LocationHub.start(this)
            LocationHub.addStatusListener(statusL)
            LocationHub.addListener(locL)
        }
        render()
    }

    override fun onStop() {
        super.onStop()
        if (on) {
            on = false
            LocationHub.removeStatusListener(statusL)
            LocationHub.removeListener(locL)
            LocationHub.stop()
        }
    }

    private fun line(left: String, right: String, bold: Boolean = false, color: Int = p.text): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(5), 0, dp(5))
            addView(NTextView(context).apply { text = left; textSize = 15f; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD) },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(NTextView(context).apply { text = right; textSize = 15f; setTextColor(color); gravity = Gravity.END; if (bold) setTypeface(typeface, Typeface.BOLD) },
                LinearLayout.LayoutParams(-2, -2))
        }

    private fun card(): LinearLayout = Ui.card(this, p).apply {
        (layoutParams as? LinearLayout.LayoutParams)?.setMargins(0, dp(6), 0, dp(6))
        setPadding(dp(16), dp(10), dp(16), dp(10))
    }

    private fun add(c: LinearLayout) {
        content.addView(c, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(6)) })
    }

    private fun render() {
        content.removeAllViews()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            content.addView(NTextView(this).apply {
                text = "Location permission is off.\nOpen the map screen once and allow Location."; textSize = 16f; setTextColor(p.text)
            })
            return
        }
        val s = LocationHub.status
        val l = LocationHub.lastLoc
        val c1 = card()
        if (s == null) {
            c1.addView(NTextView(this).apply { text = "Searching for satellites…"; textSize = 16f; setTextColor(p.text) })
            c1.addView(NTextView(this).apply { text = "Go outside or near a window."; textSize = 14f; setTextColor(p.sub) })
        } else {
            c1.addView(line("Satellite system", "Seen / used", true, p.sub))
            for (sys in s.systems) {
                val sig = if (sys.cn0Used > 0) String.format(Locale.US, "  ·  %.0f dB-Hz", sys.avgCn0) else ""
                c1.addView(line(LocationHub.sysName(sys.type), String.format(Locale.US, "%d / %d%s", sys.seen, sys.used, sig)))
            }
            c1.addView(line("Total", String.format(Locale.US, "%d / %d", s.seen, s.used), true))
        }
        add(c1)

        val c2 = card()
        if (l != null) {
            val age = LocationHub.ageS()
            c2.addView(line("Accuracy", if (l.hasAccuracy()) String.format(Locale.US, "±%.0f m", l.accuracy) else "–"))
            c2.addView(line("Speed", Units.speed(if (l.hasSpeed()) l.speed.toDouble() else 0.0)))
            c2.addView(line("Position source", T.t(LocationHub.lastSource)))
            if (Prefs.carLinkOn(this)) c2.addView(line("Car link", if (CarLink.connectedNames().isEmpty()) T.t("Not connected") else CarLink.connectedNames().joinToString(", ")))
            c2.addView(line("Last position", String.format(Locale.US, "%.0f s", age)))
            if (s != null) {
                val avg = s.systems.filter { it.cn0Used > 0 }.let { l2 -> if (l2.isEmpty()) 0f else l2.map { it.avgCn0 }.average().toFloat() }
                if (avg > 0f) c2.addView(line("Average signal strength", String.format(Locale.US, "%.0f dB-Hz", avg)))
            }
        } else {
            c2.addView(NTextView(this).apply { text = "No position yet."; textSize = 16f; setTextColor(p.text) })
        }
        add(c2)

        val q = LocationHub.quality()
        val used = s?.used ?: 0
        val (msg, col) = when {
            l == null -> "⚠ No position yet." to 0xFFE53935.toInt()
            q == 0 -> "⚠ Position lost. Move away from buildings." to 0xFFE53935.toInt()
            used < 4 -> "⚠ Weak signal: fewer than 4 satellites used." to 0xFFFFA000.toInt()
            l.hasAccuracy() && l.accuracy > 20f -> "⚠ Low accuracy. Move away from buildings." to 0xFFFFA000.toInt()
            else -> "✓ Good signal." to 0xFF2E9E4F.toInt()
        }
        content.addView(NTextView(this).apply { text = msg; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(col); setPadding(dp(4), dp(6), dp(4), dp(6)) })
        content.addView(NTextView(this).apply {
            text = "Nova listens to GPS, GLONASS, Galileo and BeiDou together through your phone's chip, and also to the network and Android's combined position when the chip is quiet. It cannot add systems the chip does not have."
            textSize = 13f; setTextColor(p.sub)
        })
    }
}
