package com.nova.navigation

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import java.util.Locale

/** Small satellite status badge: green = good, amber = weak, red = no position. Tap for details. */
class SatBadge(private val c: Context, private val pal: Theme.Pal) {
    private val icon = NTextView(c).apply { text = "🛰"; textSize = 15f; gravity = Gravity.CENTER }
    private val count = NTextView(c).apply { textSize = 13f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD) }
    private val acc = NTextView(c).apply { textSize = 10f; gravity = Gravity.CENTER; setTextColor(pal.sub) }
    val view = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        elevation = Ui.dp(c, 4).toFloat()
        addView(icon, LinearLayout.LayoutParams(-2, -2))
        addView(count, LinearLayout.LayoutParams(-2, -2))
        addView(acc, LinearLayout.LayoutParams(-2, -2))
        setOnClickListener { details() }
    }
    private val l: () -> Unit = { update() }
    private var on = false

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
        val col = when (q) { 2 -> 0xFF2E9E4F.toInt(); 1 -> 0xFFFFA000.toInt(); else -> 0xFFE53935.toInt() }
        view.background = Ui.round(pal.card, Ui.dp(c, 26).toFloat(), col, Ui.dp(c, 3))
        count.setTextColor(col)
        count.text = used.toString()
        val loc = LocationHub.lastLoc
        acc.text = if (q > 0 && loc != null && loc.hasAccuracy()) String.format(Locale.US, "±%.0f m", loc.accuracy) else "–"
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

    fun visible(v: Boolean) { view.visibility = if (v) View.VISIBLE else View.GONE }
}
