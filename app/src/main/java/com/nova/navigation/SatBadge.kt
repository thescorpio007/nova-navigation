package com.nova.navigation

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
class SatBadge(private val c: Context, private val pal: Theme.Pal) {
    private val icon = NTextView(c).apply { text = "🛰"; textSize = 17f; gravity = Gravity.CENTER; includeFontPadding = false }
    private val count = NTextView(c).apply { textSize = 15f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD); includeFontPadding = false }
    private val acc = NTextView(c).apply { textSize = 11f; gravity = Gravity.CENTER; setTextColor(pal.sub); setTypeface(typeface, Typeface.BOLD); includeFontPadding = false }
    private val dot = View(c)
    private val circle = FrameLayout(c).apply { elevation = Ui.dp(c, 4).toFloat() }
    val view = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private var floatRoot: FrameLayout? = null
    private var dragging = false
    private var grabDX = 0f
    private var grabDY = 0f
    /** Called after the badge went back to its default place (the screen puts it where it belongs). */
    var onHome: (() -> Unit)? = null
    /** True while the badge is floating at a place the person chose. */
    /** The driving screen keeps the badge at its fixed place (build 65): no dragging there. */
    var locked = false
    val floating: Boolean get() = !locked && Prefs.badgePos(c).isNotEmpty()
    private val l: () -> Unit = { update() }
    private var on = false

    init {
        val d = Ui.dp(c, 50)
        val inner = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        inner.addView(icon, LinearLayout.LayoutParams(-2, -2))
        inner.addView(count, LinearLayout.LayoutParams(-2, -2))
        circle.addView(inner, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        circle.addView(dot, FrameLayout.LayoutParams(Ui.dp(c, 12), Ui.dp(c, 12), Gravity.TOP or Gravity.END).apply { setMargins(0, Ui.dp(c, 2), Ui.dp(c, 2), 0) })
        view.addView(circle, LinearLayout.LayoutParams(d, d))
        view.addView(acc, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(c, 2) })
        val gd = android.view.GestureDetector(c, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: android.view.MotionEvent) = true
            override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean { details(); return true }
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean { if (!locked) resetHome(); return true }
            override fun onLongPress(e: android.view.MotionEvent) {
                if (locked || floatRoot == null) return
                dragging = true
                grabDX = e.rawX - view.getLocationOnScreenX()
                grabDY = e.rawY - view.getLocationOnScreenY()
                view.parent?.requestDisallowInterceptTouchEvent(true)
                view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                view.animate().scaleX(1.12f).scaleY(1.12f).setDuration(120).start()
            }
        })
        view.setOnTouchListener { _, ev ->
            gd.onTouchEvent(ev)
            if (dragging) {
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_MOVE -> floatTo(ev.rawX - grabDX, ev.rawY - grabDY, false)
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        dragging = false
                        view.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                        floatTo(ev.rawX - grabDX, ev.rawY - grabDY, true)
                    }
                }
            }
            true
        }
    }

    private fun View.getLocationOnScreenX(): Float { val a = IntArray(2); getLocationOnScreen(a); return a[0].toFloat() }
    private fun View.getLocationOnScreenY(): Float { val a = IntArray(2); getLocationOnScreen(a); return a[1].toFloat() }

    /** Lets the badge float over this screen. A saved place is applied now. */
    fun enableFloat(root: FrameLayout) {
        floatRoot = root
        root.post { restore() }
    }

    fun restore() {
        val r = floatRoot ?: return
        val s = Prefs.badgePos(c)
        if (s.isEmpty() || r.width <= 0) return
        val p = s.split(",")
        val fx = p.getOrNull(0)?.toFloatOrNull() ?: return
        val fy = p.getOrNull(1)?.toFloatOrNull() ?: return
        floatTo(fx * r.width + rootX(r), fy * r.height + rootY(r), false)
    }

    private fun rootX(r: View) = r.getLocationOnScreenX()
    private fun rootY(r: View) = r.getLocationOnScreenY()

    /** Moves the badge to a screen position (top-left corner); keeps it fully on screen; saves it when asked. */
    private fun floatTo(sx: Float, sy: Float, save: Boolean) {
        val r = floatRoot ?: return
        if (r.width <= 0 || r.height <= 0) return
        val w = Ui.dp(c, 50)
        val h = Ui.dp(c, 62)
        if (view.parent !== r) {
            (view.parent as? android.view.ViewGroup)?.removeView(view)
            r.addView(view, FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.START))
            view.elevation = Ui.dp(c, 8).toFloat()
        }
        val lp = view.layoutParams as FrameLayout.LayoutParams
        val x = (sx - rootX(r)).coerceIn(0f, (r.width - w).toFloat())
        val y = (sy - rootY(r)).coerceIn(0f, (r.height - h).toFloat())
        lp.gravity = Gravity.TOP or Gravity.START
        lp.width = w; lp.height = h
        lp.leftMargin = x.toInt(); lp.topMargin = y.toInt(); lp.rightMargin = 0; lp.bottomMargin = 0
        view.layoutParams = lp
        view.bringToFront()
        if (save) {
            Prefs.setBadgePos(c, String.format(Locale.US, "%.4f,%.4f", x / r.width, y / r.height))
            NovaLog.info("GPS", "Satellite badge moved to ${(x / r.width * 100).toInt()}% / ${(y / r.height * 100).toInt()}% of the screen")
        }
    }

    /** Double tap: back to the default place. */
    fun resetHome() {
        if (Prefs.badgePos(c).isEmpty()) return
        Prefs.setBadgePos(c, "")
        NovaLog.info("GPS", "Satellite badge back to its default place")
        onHome?.invoke()
    }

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
        circle.background = Ui.round(pal.card, Ui.dp(c, 25).toFloat(), col, Ui.dp(c, 4))
        count.setTextColor(col)
        count.text = used.toString()
        val loc = LocationHub.lastLoc
        acc.text = if (q > 0 && loc != null && loc.hasAccuracy()) String.format(Locale.US, "±%.0f m", loc.accuracy) else "–"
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

    fun visible(v: Boolean) { view.visibility = if (v) View.VISIBLE else View.GONE }
}
