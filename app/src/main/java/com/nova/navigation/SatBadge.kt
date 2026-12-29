package com.nova.navigation

import android.widget.Toast
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import java.util.Locale

/**
 * Satellite status button: a round button with a satellite and the number of satellites used inside a ring
 * (green = good, amber = weak, red = no position), the accuracy in small text underneath, and a small dot
 * for the source in use. Tap for details.
 */
class SatBadge(private val c: Context, private val pal: Theme.Pal, private val compact: Boolean = false) {
    private val icon = NTextView(c).apply { text = "🛰"; textSize = 17f; gravity = Gravity.CENTER; includeFontPadding = false }
    private val count = NTextView(c).apply { textSize = 15f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD); includeFontPadding = false }
    private val acc = NTextView(c).apply { textSize = 11f; gravity = Gravity.CENTER; setTextColor(pal.sub); setTypeface(typeface, Typeface.BOLD); includeFontPadding = false }
    private val dot = View(c)
    private val circle = FrameLayout(c).apply { elevation = Ui.dp(c, 4).toFloat() }
    val view = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val l: () -> Unit = { update() }
    private var on = false
    private var sizePx = Ui.dp(c, 50)

    init {
        val d = Ui.dp(c, 50)
        val inner = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        inner.addView(icon, LinearLayout.LayoutParams(-2, -2))
        inner.addView(count, LinearLayout.LayoutParams(-2, -2))
        if (compact) { icon.textSize = 13f; count.textSize = 14f; acc.textSize = 9f; inner.addView(acc, LinearLayout.LayoutParams(-2, -2)) }
        circle.addView(inner, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        circle.addView(dot, FrameLayout.LayoutParams(Ui.dp(c, 12), Ui.dp(c, 12), Gravity.TOP or Gravity.END).apply { setMargins(0, Ui.dp(c, 2), Ui.dp(c, 2), 0) })
        view.addView(circle, LinearLayout.LayoutParams(d, d))
        if (!compact) view.addView(acc, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(c, 2) })
        view.setOnClickListener { details() }
    }

    private var wasDist = false
    private var wasApprox = false

    fun attach() {
        if (on) return
        on = true
        LocationHub.addStatusListener(l)
        update()
    }

    fun detach() {
        if (!on) return
        on = false
        LocationHub.removeStatusListener(l)
    }

    fun update() {
        val q = LocationHub.quality()
        val used = LocationHub.status?.used ?: 0
        val dist = LocationHub.guardOn && LocationHub.disturbed
        if (dist && !wasDist) { try { T.toast(c, "GPS looks disturbed. Nova ignores impossible positions and uses the network location or the other phone.", Toast.LENGTH_LONG).show() } catch (_: Throwable) {} }
        wasDist = dist
        val ap = LocationHub.approximate()
        if (ap && !wasApprox) { try { T.toast(c, "No satellites. Showing the approximate position from Wi-Fi and the mobile network.", Toast.LENGTH_LONG).show() } catch (_: Throwable) {} }
        wasApprox = ap
        val col = if (dist) 0xFFE53935.toInt() else when (q) { 2 -> 0xFF2E9E4F.toInt(); 1 -> 0xFFFFA000.toInt(); else -> 0xFFE53935.toInt() }
        circle.background = Ui.round(pal.card, sizePx / 2f, col, Ui.dp(c, if (compact) 3 else 4))
        count.setTextColor(col)
        count.text = used.toString()
        val loc = LocationHub.lastLoc
        acc.text = if (dist) "⚠ GPS" else if (ap && loc != null && loc.hasAccuracy()) String.format(Locale.US, "≈ ±%.0f m", loc.accuracy) else if (q > 0 && loc != null && loc.hasAccuracy()) String.format(Locale.US, "±%.0f m", loc.accuracy) else "–"
        val src = when (LocationHub.lastSource) { "GPS" -> 0xFF1E88E5.toInt(); "Network" -> 0xFF8E44AD.toInt(); "Fused" -> 0xFF00897B.toInt(); "Car link" -> 0xFFFF6F00.toInt(); else -> Color.TRANSPARENT }
        dot.background = if (src == Color.TRANSPARENT) null else Ui.round(src, Ui.dp(c, 6).toFloat(), Color.WHITE, Ui.dp(c, 1))
    }

    private fun details() {
        val s = LocationHub.status
        val sb = StringBuilder()
        if (s == null) sb.append(T.t("Searching for satellites…"))
        else {
            for (sys in s.systems) sb.append(T.t(LocationHub.sysName(sys.type))).append(":  ").append(sys.used).append(" / ").append(sys.seen).append('\n')
            sb.append(T.t("Total")).append(":  ").append(s.used).append(" / ").append(s.seen)
        }
        val loc = LocationHub.lastLoc
        if (loc != null && loc.hasAccuracy()) sb.append("\n").append(T.t("Accuracy")).append(": ±").append(loc.accuracy.toInt()).append(" m")
        if (loc != null) sb.append("\n").append(T.t("Position source")).append(": ").append(T.t(LocationHub.lastSource))
        TBuilder(c).setTitle("Satellites (used / seen)").setMessage(sb.toString())
            .setNegativeButton("Close", null)
            .setPositiveButton("GPS status") { _, _ -> c.startActivity(android.content.Intent(c, GpsActivity::class.java)) }
            .show()
    }

    /** Build 190: the column engine sets the size; the texts follow. */
    fun setSize(px: Int) {
        if (px == sizePx) return
        sizePx = px
        val lp = circle.layoutParams as LinearLayout.LayoutParams
        lp.width = px; lp.height = px; circle.layoutParams = lp
        val k = px / Ui.dp(c, 50).toFloat()
        icon.textSize = (if (compact) 13f else 17f) * k
        count.textSize = (if (compact) 14f else 15f) * k
        acc.textSize = (if (compact) 9f else 11f) * k
        update()
    }

    fun visible(v: Boolean) { view.visibility = if (v) View.VISIBLE else View.GONE }
}
