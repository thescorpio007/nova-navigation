package com.nova.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.Sensor
import android.location.Location
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private var senBox: LinearLayout? = null
    private val sh = Handler(Looper.getMainLooper())
    private var senRun = false
    private val senTick = object : Runnable {
        override fun run() {
            if (!senRun) return
            try { fillSensors() } catch (_: Throwable) {}
            sh.postDelayed(this, 500)
        }
    }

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
        bar.addView(NTextView(this).apply {
            text = "🧭"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(p.text)
            setPadding(dp(14), 0, dp(14), 0); setOnClickListener { openSensors() }
        })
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

    private fun openSensors() { startActivity(Intent(this, SensorsActivity::class.java)) }

    private fun fillSensors() {
        val b = senBox ?: return
        b.removeAllViews()
        b.addView(NTextView(this).apply { text = "Phone sensors"; textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD); setPadding(0, 0, 0, dp(4)) })
        val rows = listOf("Gyroscope" to Sensor.TYPE_GYROSCOPE, "Accelerometer" to Sensor.TYPE_ACCELEROMETER,
            "Compass" to Sensor.TYPE_MAGNETIC_FIELD, "Barometer" to Sensor.TYPE_PRESSURE)
        for ((n, t) in rows) {
            val i = PhoneSensors.get(t)
            val used = i != null && PhoneSensors.isUsed(this, t)
            b.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(4), 0, dp(4))
                addView(NTextView(context).apply { text = n; textSize = 14f; setTextColor(p.text) }, LinearLayout.LayoutParams(0, -2, 0.9f))
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.END
                    addView(NTextView(context).apply { text = if (i == null) T.t("Not on this phone") else PhoneSensors.text(i); textSize = 13f; setTextColor(p.text); gravity = Gravity.END })
                    if (i != null) addView(NTextView(context).apply {
                        text = if (used) "Used" else "Not used yet"; textSize = 11f; gravity = Gravity.END
                        setTextColor(if (used) 0xFF2E9E4F.toInt() else p.sub)
                    })
                }, LinearLayout.LayoutParams(0, -2, 1.5f))
            })
        }
        if (Prefs.carLinkOn(this)) for (r in CarLink.columns(this)) if (CarLink.isLinked(r)) {
            b.addView(NTextView(this).apply {
                text = if (!r.newVersion) r.name + ": " + T.t("older build, sensors are not sent")
                else r.name + ": " + T.t("sensors are shown in the Sensors window")
                textSize = 12f; setTextColor(p.sub); setPadding(0, dp(4), 0, 0)
            })
        }
        b.addView(NTextView(this).apply {
            text = "Open all sensors ▸"; textSize = 15f; setTextColor(0xFF1E88E5.toInt()); setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(4)); setOnClickListener { openSensors() }
        })
    }

    override fun onStart() {
        super.onStart()
        PhoneSensors.start(this); senRun = true; sh.post(senTick)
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
        senRun = false; sh.removeCallbacks(senTick); PhoneSensors.stop()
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

    /** Build 82: long press on another phone's column header offers Unlink and delete. */
    private fun hdrLongs(cols: List<CarLink.Remote>): List<(() -> Unit)?> =
        listOf<(() -> Unit)?>(null) + cols.map { r -> { LinkedPhones.askUnlink(this, r.key, r.name) { render() } } }

    /** A row with a label and one column per phone: (text, small line, dimmed). */
    private fun lineN(left: String, cells: List<Triple<String, String, Boolean>>, bold: Boolean = false, color: Int = p.text, longs: List<(() -> Unit)?>? = null): LinearLayout {
        val ts = when { cells.size <= 2 -> 14f; cells.size == 3 -> 13f; else -> 12f }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(5), 0, dp(5))
            addView(NTextView(context).apply { text = left; textSize = ts; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1.1f))
            for ((ci, cell) in cells.withIndex()) {
                val (t, sub, dim) = cell
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.END
                    longs?.getOrNull(ci)?.let { f -> setOnLongClickListener { f(); true } }
                    val col = if (dim) p.sub else color
                    addView(NTextView(context).apply { text = t; textSize = ts; setTextColor(col); gravity = Gravity.END; if (bold) setTypeface(typeface, Typeface.BOLD) })
                    if (sub.isNotEmpty()) addView(NTextView(context).apply { text = sub; textSize = 11f; setTextColor(p.sub); gravity = Gravity.END })
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }
    }

    private fun agoText(r: CarLink.Remote): String {
        if (r.at == 0L) return "–"
        val sec = ((android.os.SystemClock.elapsedRealtime() - r.at) / 1000).toInt()
        return if (sec < 60) String.format(Locale.US, T.t("%d s ago"), sec) else String.format(Locale.US, T.t("%d min ago"), sec / 60)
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
            c1.addView(NTextView(this).apply { text = "Nova also uses Wi-Fi and the mobile network when satellites are missing."; textSize = 14f; setTextColor(p.sub) })
        } else {
            val cols = if (Prefs.carLinkOn(this)) CarLink.columns(this) else emptyList()
            val live = cols.map { CarLink.isLinked(it) }
            if (cols.isEmpty()) {
                c1.addView(line("Satellite system", "Seen / used", true, p.sub))
                for (sys in s.systems) {
                    val sig = if (sys.cn0Used > 0) String.format(Locale.US, "  ·  %.0f dB-Hz", sys.avgCn0) else ""
                    c1.addView(line(LocationHub.sysName(sys.type), String.format(Locale.US, "%d / %d%s", sys.seen, sys.used, sig)))
                }
                c1.addView(line("Total", String.format(Locale.US, "%d / %d", s.seen, s.used), true))
            } else {
                val hdr = listOf(Triple(T.t("This phone"), T.t("Seen / used"), false)) + cols.mapIndexed { i, r -> Triple(r.name.ifEmpty { "?" }, T.t("Seen / used"), !live[i]) }
                c1.addView(lineN("Satellite system", hdr, true, p.sub, hdrLongs(cols)))
                val types = (s.systems.map { it.type } + cols.flatMap { r -> r.sys?.map { it.type } ?: emptyList() }).distinct().sorted()
                for (t in types) {
                    val m = s.systems.firstOrNull { it.type == t }
                    fun cell(x: LocationHub.Sys?) = if (x == null) "–" else String.format(Locale.US, "%d / %d", x.seen, x.used)
                    fun sub(x: LocationHub.Sys?) = if (x != null && x.cn0Used > 0) String.format(Locale.US, "%.0f dB-Hz", x.avgCn0) else ""
                    val cells = mutableListOf(Triple(cell(m), sub(m), false))
                    cols.forEachIndexed { i, r ->
                        val o = if (live[i]) r.sys?.firstOrNull { it.type == t } else null
                        cells.add(Triple(if (live[i] && r.sys != null) cell(o) else "–", sub(o), !live[i]))
                    }
                    c1.addView(lineN(LocationHub.sysName(t), cells))
                }
                val tot = mutableListOf(Triple(String.format(Locale.US, "%d / %d", s.seen, s.used), "", false))
                cols.forEachIndexed { i, r ->
                    tot.add(Triple(if (!live[i]) "–" else if (r.sys == null) "${r.used}" else String.format(Locale.US, "%d / %d", r.seen, r.used), "", !live[i]))
                }
                c1.addView(lineN("Total", tot, true))
                if (cols.indices.any { live[it] && cols[it].sys == null }) c1.addView(NTextView(this).apply { text = "The other phone runs an older Nova: it sends only the number of satellites it uses. Install the newest build on it."; textSize = 12f; setTextColor(p.sub) })
            }
        }
        add(c1)

        val c2 = card()
        if (l != null) {
            val age = LocationHub.ageS()
            val cols = if (Prefs.carLinkOn(this)) CarLink.columns(this) else emptyList()
            val live = cols.map { CarLink.isLinked(it) }
            val avg = if (s == null) 0f else s.systems.filter { it.cn0Used > 0 }.let { l2 -> if (l2.isEmpty()) 0f else l2.map { it.avgCn0 }.average().toFloat() }
            val myAcc = if (l.hasAccuracy()) String.format(Locale.US, "±%.0f m", l.accuracy) else "–"
            val mySpd = Units.speed(if (l.hasSpeed()) l.speed.toDouble() else 0.0)
            if (cols.isEmpty()) {
                c2.addView(line("Accuracy", myAcc))
                c2.addView(line("Speed", mySpd))
                c2.addView(line("Position source", T.t(LocationHub.lastSource)))
                if (Prefs.carLinkOn(this)) c2.addView(line("Car link", if (CarLink.connectedNames().isEmpty()) T.t("Not connected") else CarLink.connectedNames().joinToString(", ")))
                c2.addView(line("Last position", String.format(Locale.US, "%.0f s", age)))
                if (avg > 0f) c2.addView(line("Average signal strength", String.format(Locale.US, "%.0f dB-Hz", avg)))
            } else {
                fun row(label: String, mine: String, f: (CarLink.Remote) -> String, always: Boolean = false) {
                    val cells = mutableListOf(Triple(mine, "", false))
                    cols.forEachIndexed { i, r -> cells.add(Triple(if (live[i] || always) f(r) else "–", "", !live[i])) }
                    c2.addView(lineN(label, cells))
                }
                c2.addView(lineN("", listOf(Triple(T.t("This phone"), "", false)) + cols.mapIndexed { i, r -> Triple(r.name.ifEmpty { "?" }, "", !live[i]) }, true, p.sub, hdrLongs(cols)))
                c2.addView(lineN("Link", listOf(Triple("–", "", false)) + cols.mapIndexed { i, _ -> Triple(if (live[i]) T.t("Linked") else T.t("Not linked"), "", !live[i]) }))
                row("Accuracy", myAcc, { r -> if (r.acc >= 0f) String.format(Locale.US, "±%.0f m", r.acc) else "–" })
                row("Speed", mySpd, { r -> if (r.spd >= 0f) Units.speed(r.spd.toDouble()) else "–" })
                row("Position source", T.t(LocationHub.lastSource), { r -> if (r.src.isNotEmpty()) T.t(r.src) else "–" })
                row("Last position", String.format(Locale.US, "%.0f s", age), { r -> if (CarLink.isLinked(r) && r.age >= 0) String.format(Locale.US, "%.0f s", r.age) else agoText(r) }, true)
                row("Average signal strength", if (avg > 0f) String.format(Locale.US, "%.0f dB-Hz", avg) else "–", { r ->
                    val a = r.sys?.filter { it.cn0Used > 0 }?.let { l2 -> if (l2.isEmpty()) 0f else l2.map { it.avgCn0 }.average().toFloat() } ?: 0f
                    if (a > 0f) String.format(Locale.US, "%.0f dB-Hz", a) else "–" })
                row("Car link delay", "–", { r -> if (r.delayMs >= 0) "${r.delayMs} ms" else "–" })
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
        if (Prefs.carLinkOn(this)) {
            val hc = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
            hc.addView(NTextView(this).apply { text = "Car link health"; textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD); setPadding(0, 0, 0, dp(4)) })
            val infos = CarLink.linkInfos()
            if (infos.isEmpty()) hc.addView(line("Link", T.t("Not connected")))
            for (li in infos) hc.addView(line(li.name, T.t(if (li.encrypted) "Encrypted code link" else "Paired link, not encrypted by Nova"), false, if (li.encrypted) 0xFF2E9E4F.toInt() else 0xFFFFA000.toInt()).also { v ->
                v.setOnLongClickListener { LinkedPhones.askUnlink(this, li.addr.ifEmpty { li.name }, li.name) { render() }; true } })
            if (infos.isNotEmpty()) hc.addView(NTextView(this).apply { text = "Long press a phone to unlink and delete it."; textSize = 12f; setTextColor(p.sub); setPadding(0, dp(4), 0, 0) })
            val dl = CarLink.remote.delayMs
            hc.addView(line("Delay", if (infos.isNotEmpty() && dl >= 0) "$dl ms" else "–"))
            hc.addView(line("Fixes refused as implausible", LocationHub.remoteRejected.toString()))
            content.addView(hc)
        }
        val sb = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
        senBox = sb
        content.addView(sb)
        try { fillSensors() } catch (_: Throwable) {}
        content.addView(NTextView(this).apply {
            text = "Nova listens to GPS, GLONASS, Galileo and BeiDou together through your phone's chip, and also to the network and Android's combined position when the chip is quiet. It cannot add systems the chip does not have."
            textSize = 13f; setTextColor(p.sub)
        })
    }
}
