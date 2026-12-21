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

    /** A row with three columns: label, this phone, the other phone (Car link). */
    private fun line3(left: String, mine: String, mineSub: String, other: String, otherSub: String, bold: Boolean = false, color: Int = p.text): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(5), 0, dp(5))
            addView(NTextView(context).apply { text = left; textSize = 14f; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD) },
                LinearLayout.LayoutParams(0, -2, 1f))
            for ((t, sub) in listOf(mine to mineSub, other to otherSub)) {
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.END
                    addView(NTextView(context).apply { text = t; textSize = 14f; setTextColor(color); gravity = Gravity.END; if (bold) setTypeface(typeface, Typeface.BOLD) })
                    if (sub.isNotEmpty()) addView(NTextView(context).apply { text = sub; textSize = 11f; setTextColor(p.sub); gravity = Gravity.END })
                }, LinearLayout.LayoutParams(dp(104), -2))
            }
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
            val rem = CarLink.remote
            val two = Prefs.carLinkOn(this) && CarLink.remoteFresh()
            if (!two) {
                c1.addView(line("Satellite system", "Seen / used", true, p.sub))
                for (sys in s.systems) {
                    val sig = if (sys.cn0Used > 0) String.format(Locale.US, "  ·  %.0f dB-Hz", sys.avgCn0) else ""
                    c1.addView(line(LocationHub.sysName(sys.type), String.format(Locale.US, "%d / %d%s", sys.seen, sys.used, sig)))
                }
                c1.addView(line("Total", String.format(Locale.US, "%d / %d", s.seen, s.used), true))
            } else {
                val rs = rem.sys
                c1.addView(line3("Satellite system", T.t("This phone"), T.t("Seen / used"), rem.name.ifEmpty { CarLink.connectedNames().firstOrNull() ?: "" }, T.t("Seen / used"), true, p.sub))
                val types = (s.systems.map { it.type } + (rs?.map { it.type } ?: emptyList())).distinct().sorted()
                for (t in types) {
                    val m = s.systems.firstOrNull { it.type == t }
                    val o = rs?.firstOrNull { it.type == t }
                    fun cell(x: LocationHub.Sys?) = if (x == null) "–" else String.format(Locale.US, "%d / %d", x.seen, x.used)
                    fun sub(x: LocationHub.Sys?) = if (x != null && x.cn0Used > 0) String.format(Locale.US, "%.0f dB-Hz", x.avgCn0) else ""
                    c1.addView(line3(LocationHub.sysName(t), cell(m), sub(m), if (rs == null) "–" else cell(o), sub(o)))
                }
                c1.addView(line3("Total", String.format(Locale.US, "%d / %d", s.seen, s.used), "", if (rs == null) "${rem.used}" else String.format(Locale.US, "%d / %d", rem.seen, rem.used), "", true))
                if (rs == null) c1.addView(NTextView(this).apply { text = "The other phone runs an older Nova: it sends only the number of satellites it uses. Install the newest build on it."; textSize = 12f; setTextColor(p.sub) })
            }
        }
        add(c1)

        val c2 = card()
        if (l != null) {
            val age = LocationHub.ageS()
            val rem = CarLink.remote
            val two = Prefs.carLinkOn(this) && CarLink.remoteFresh()
            val avg = if (s == null) 0f else s.systems.filter { it.cn0Used > 0 }.let { l2 -> if (l2.isEmpty()) 0f else l2.map { it.avgCn0 }.average().toFloat() }
            val ravg = rem.sys?.filter { it.cn0Used > 0 }?.let { l2 -> if (l2.isEmpty()) 0f else l2.map { it.avgCn0 }.average().toFloat() } ?: 0f
            val myAcc = if (l.hasAccuracy()) String.format(Locale.US, "±%.0f m", l.accuracy) else "–"
            val mySpd = Units.speed(if (l.hasSpeed()) l.speed.toDouble() else 0.0)
            if (!two) {
                c2.addView(line("Accuracy", myAcc))
                c2.addView(line("Speed", mySpd))
                c2.addView(line("Position source", T.t(LocationHub.lastSource)))
                if (Prefs.carLinkOn(this)) c2.addView(line("Car link", if (CarLink.connectedNames().isEmpty()) T.t("Not connected") else CarLink.connectedNames().joinToString(", ")))
                c2.addView(line("Last position", String.format(Locale.US, "%.0f s", age)))
                if (avg > 0f) c2.addView(line("Average signal strength", String.format(Locale.US, "%.0f dB-Hz", avg)))
            } else {
                c2.addView(line3("", T.t("This phone"), "", rem.name.ifEmpty { CarLink.connectedNames().firstOrNull() ?: "" }, "", true, p.sub))
                c2.addView(line3("Accuracy", myAcc, "", if (rem.acc >= 0f) String.format(Locale.US, "±%.0f m", rem.acc) else "–", ""))
                c2.addView(line3("Speed", mySpd, "", if (rem.spd >= 0f) Units.speed(rem.spd.toDouble()) else "–", ""))
                c2.addView(line3("Position source", T.t(LocationHub.lastSource), "", if (rem.src.isNotEmpty()) T.t(rem.src) else "–", ""))
                c2.addView(line3("Last position", String.format(Locale.US, "%.0f s", age), "", if (rem.age >= 0) String.format(Locale.US, "%.0f s", rem.age) else "–", ""))
                if (avg > 0f || ravg > 0f) c2.addView(line3("Average signal strength", if (avg > 0f) String.format(Locale.US, "%.0f dB-Hz", avg) else "–", "", if (ravg > 0f) String.format(Locale.US, "%.0f dB-Hz", ravg) else "–", ""))
                c2.addView(line3("Car link delay", "–", "", if (rem.delayMs >= 0) "${rem.delayMs} ms" else "–", ""))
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
