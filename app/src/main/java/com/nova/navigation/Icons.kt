package com.nova.navigation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Own drawn icons (no images): manoeuvre arrow, re-centre target, compass. */

/** Turn arrow: a stem coming from the bottom that bends towards the manoeuvre. */
class ArrowView(c: Context) : View(c) {
    var type = ""
    var modifier = ""
    var color = 0xFFFFFFFF.toInt()
        set(v) { field = v; invalidate() }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    fun set(t: String, m: String) { type = t; modifier = m; invalidate() }

    private fun angle(m: String): Float = when (m) {
        "left" -> -90f
        "right" -> 90f
        "slight left" -> -45f
        "slight right" -> 45f
        "sharp left" -> -135f
        "sharp right" -> 135f
        else -> 0f
    }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w, h)
        val sw = s * 0.13f
        line.strokeWidth = sw
        line.color = color
        fillP.color = color
        val cx = w / 2
        if (type == "arrive") {
            // a flag
            cv.drawLine(cx - s * 0.2f, h * 0.15f, cx - s * 0.2f, h * 0.9f, line)
            val p = Path().apply {
                moveTo(cx - s * 0.2f, h * 0.18f); lineTo(cx + s * 0.3f, h * 0.3f); lineTo(cx - s * 0.2f, h * 0.45f); close()
            }
            cv.drawPath(p, fillP)
            return
        }
        if (type == "roundabout" || type == "rotary" || type == "roundabout turn") {
            val r = s * 0.22f
            val oy = h * 0.4f
            cv.drawCircle(cx, oy, r, line)
            cv.drawLine(cx, h * 0.95f, cx, oy + r, line)
            val a = Math.toRadians(angle(modifier).toDouble() * 0.6)
            val ex = cx + (r * 1.9f) * sin(a).toFloat()
            val ey = oy - (r * 1.9f) * cos(a).toFloat()
            cv.drawLine(cx + r * sin(a).toFloat(), oy - r * cos(a).toFloat(), ex, ey, line)
            head(cv, ex, ey, Math.toDegrees(a).toFloat(), s)
            return
        }
        if (modifier == "uturn") {
            val r = s * 0.2f
            val p = Path().apply {
                moveTo(cx + r, h * 0.92f); lineTo(cx + r, h * 0.4f)
                arcTo(RectF(cx - r, h * 0.4f - r, cx + r, h * 0.4f + r), 0f, -180f)
                lineTo(cx - r, h * 0.62f)
            }
            cv.drawPath(p, line)
            head(cv, cx - r, h * 0.66f, 180f, s)
            return
        }
        val ang = angle(modifier)
        val sy = h * 0.92f
        val my = if (ang == 0f) h * 0.2f else h * 0.55f
        val len = s * 0.4f
        val rad = Math.toRadians(ang.toDouble())
        val ex = cx + len * sin(rad).toFloat()
        val ey = if (ang == 0f) my else my - len * cos(rad).toFloat()
        val p = Path().apply { moveTo(cx, sy); lineTo(cx, my); if (ang != 0f) lineTo(ex, ey) }
        cv.drawPath(p, line)
        head(cv, ex, ey, ang, s)
    }

    /** Arrow head at (x, y) pointing in direction deg (0 = up, 90 = right). */
    private fun head(cv: Canvas, x: Float, y: Float, deg: Float, s: Float) {
        cv.save()
        cv.translate(x, y)
        cv.rotate(deg)
        val k = s * 0.2f
        val p = Path().apply { moveTo(0f, -k * 0.9f); lineTo(-k, k * 0.5f); lineTo(k, k * 0.5f); close() }
        cv.drawPath(p, fillP)
        cv.restore()
    }
}

/** White round button with a target cross (re-centre). */
class TargetView(c: Context) : View(c) {
    var ring = 0xFFFFFFFF.toInt()
    var ink = 0xFF202124.toInt()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w, h)
        bg.color = ring
        cv.drawCircle(w / 2, h / 2, s / 2, bg)
        bar.color = ink
        bar.strokeWidth = s * 0.1f
        val a = s * 0.12f
        val b = s * 0.32f
        val cx = w / 2
        val cy = h / 2
        cv.drawLine(cx, cy - b, cx, cy - a, bar)
        cv.drawLine(cx, cy + a, cx, cy + b, bar)
        cv.drawLine(cx - b, cy, cx - a, cy, bar)
        cv.drawLine(cx + a, cy, cx + b, cy, bar)
    }
}

/** Compass button: shows N when the map is North-up, a needle that turns with the map otherwise. */
class CompassView(c: Context) : View(c) {
    var bearing = 0f
        set(v) { field = v; invalidate() }
    var northUp = false
        set(v) { field = v; invalidate() }
    var bgColor = 0xFF202124.toInt()
    var ink = 0xFFFFFFFF.toInt()
    var accent = 0xFF2EC4F1.toInt()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w, h)
        p.style = Paint.Style.FILL
        p.color = bgColor
        cv.drawCircle(w / 2, h / 2, s / 2, p)
        if (northUp) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = s * 0.06f
            p.color = accent
            cv.drawCircle(w / 2, h / 2, s / 2 - s * 0.05f, p)
        }
        cv.save()
        cv.rotate(-bearing, w / 2, h / 2)
        p.style = Paint.Style.FILL
        val k = s * 0.26f
        val north = Path().apply { moveTo(w / 2, h / 2 - k * 1.5f); lineTo(w / 2 - k * 0.6f, h / 2); lineTo(w / 2 + k * 0.6f, h / 2); close() }
        val south = Path().apply { moveTo(w / 2, h / 2 + k * 1.5f); lineTo(w / 2 - k * 0.6f, h / 2); lineTo(w / 2 + k * 0.6f, h / 2); close() }
        p.color = 0xFFE5484D.toInt()
        cv.drawPath(north, p)
        p.color = ink
        cv.drawPath(south, p)
        cv.restore()
        if (northUp) {
            p.color = accent
            p.textSize = s * 0.2f
            p.textAlign = Paint.Align.CENTER
            p.isFakeBoldText = true
            cv.drawText("N", w / 2, h - s * 0.1f, p)
        }
    }
}
