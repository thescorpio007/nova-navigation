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

/**
 * Manoeuvre arrow, one grid for the banner and the lane icons: a stem from the bottom, a rounded bend,
 * a straight run at the exact angle and a triangle head. Same stroke and head size for every type.
 */
class ArrowView(c: Context) : View(c) {
    var type = ""
    var modifier = ""
    /** Roundabout icon: the exact exit angle in degrees from straight ahead (+ right); null = from the modifier. */
    var exitAngle: Float? = null
    /** build 66: 1 = normal; the banner arrow uses 1.8 (about twice as thick, bigger head). */
    var weight = 1f
        set(v) { field = v; invalidate() }
    var color = 0xFFFFFFFF.toInt()
        set(v) { field = v; invalidate() }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT       // build 69: crisp, sharp-edged arrows
        strokeJoin = Paint.Join.MITER
        strokeMiter = 6f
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

    private fun isLeft(m: String) = m.contains("left")

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w, h)
        val ox = (w - s) / 2
        val oy = (h - s) / 2
        cv.save()
        cv.translate(ox, oy)
        line.strokeWidth = s * 0.115f * weight
        line.color = color
        fillP.color = color
        when {
            type == "arrive" -> arrive(cv, s)
            type == "roundabout" || type == "rotary" || type == "roundabout turn" -> roundabout(cv, s)
            modifier == "uturn" -> uturn(cv, s)
            type == "fork" || type == "off ramp" || modifier == "slight left" || modifier == "slight right" -> fork(cv, s)
            type == "merge" || type == "on ramp" -> bend(cv, s, if (modifier.isEmpty() || modifier == "straight") 0f else if (isLeft(modifier)) -28f else 28f)
            else -> bend(cv, s, angle(modifier))
        }
        cv.restore()
    }

    private fun arrive(cv: Canvas, s: Float) {
        val x = s * 0.34f
        cv.drawLine(x, s * 0.12f, x, s * 0.9f, line)
        val p = Path().apply { moveTo(x, s * 0.14f); lineTo(s * 0.8f, s * 0.3f); lineTo(x, s * 0.5f); close() }
        cv.drawPath(p, fillP)
    }

    /** Build 71: one solid shape, thick stem, sharp corner, big flat-based head (like a road sign). */
    private fun bend(cv: Canvas, s: Float, ang: Float) {
        val cx = s / 2
        val w = line.strokeWidth
        val hl = w * 1.6f           // head length
        val hh = w * 1.35f          // head half width
        val rad = Math.toRadians(ang.toDouble())
        val dx = sin(rad).toFloat()
        val dy = -cos(rad).toFloat()
        val bottom = s * 0.96f
        val p = Path()
        if (ang == 0f) {
            val tipY = s * 0.03f
            p.moveTo(cx - w / 2, bottom); p.lineTo(cx - w / 2, tipY + hl); p.lineTo(cx - hh, tipY + hl)
            p.lineTo(cx, tipY); p.lineTo(cx + hh, tipY + hl); p.lineTo(cx + w / 2, tipY + hl); p.lineTo(cx + w / 2, bottom); p.close()
            cv.drawPath(p, fillP)
            return
        }
        val corner = s * 0.56f
        val tipLen = s * 0.42f
        val tx = cx + dx * tipLen
        val ty = corner + dy * tipLen
        // centre line: (cx,bottom) -> (cx,corner) -> tip; stroke it with a sharp miter, then add the head
        val body = Path().apply {
            moveTo(cx, bottom); lineTo(cx, corner)
            lineTo(tx - dx * (hl - 1f), ty - dy * (hl - 1f))
        }
        cv.drawPath(body, line)
        cv.save()
        cv.translate(tx, ty)
        cv.rotate(ang)
        val hp = Path().apply { moveTo(0f, 0f); lineTo(-hh, hl); lineTo(hh, hl); close() }
        cv.drawPath(hp, fillP)
        cv.restore()
    }

    private fun fork(cv: Canvas, s: Float) {
        val cx = s / 2
        val k = s * 0.17f
        val left = isLeft(modifier)
        val sign = if (left) -1f else 1f
        val fx = cx
        val fy = s * 0.6f
        val a = 28f
        val rad = Math.toRadians(a.toDouble())
        val len = s * 0.46f
        val ex = fx + sign * sin(rad).toFloat() * len
        val ey = fy - cos(rad).toFloat() * len
        val dim = color and 0x00FFFFFF or 0x38000000
        line.color = dim; fillP.color = dim
        val fullW = line.strokeWidth
        line.strokeWidth = fullW * 0.38f
        val ox = if (type == "off ramp") fx else fx - sign * sin(rad).toFloat() * len
        val oy = if (type == "off ramp") s * 0.1f else ey
        val lx = if (type == "off ramp") ox else ox + sign * sin(rad).toFloat() * k * 1.1f
        cv.drawLine(fx, fy, lx, oy + (if (type == "off ramp") 1f else cos(rad).toFloat()) * k * 1.1f, line)
        head(cv, ox, oy, if (type == "off ramp") 0f else -sign * a, k * 0.5f)
        line.strokeWidth = fullW
        line.color = color; fillP.color = color
        cv.drawLine(cx, s * 0.94f, fx, fy, line)
        cv.drawLine(fx, fy, ex - sign * sin(rad).toFloat() * k * 1.1f, ey + cos(rad).toFloat() * k * 1.1f, line)
        head(cv, ex, ey, sign * a, k)
    }

    private fun uturn(cv: Canvas, s: Float) {
        val r = s * 0.2f
        val cx = s / 2
        val k = s * 0.19f
        val p = Path().apply {
            moveTo(cx + r, s * 0.94f); lineTo(cx + r, s * 0.4f)
            arcTo(RectF(cx - r, s * 0.4f - r, cx + r, s * 0.4f + r), 0f, -180f)
            lineTo(cx - r, s * 0.6f)
        }
        cv.drawPath(p, line)
        head(cv, cx - r, s * 0.6f + k * 1.4f, 180f, k)
    }

    /** Build 72: ring, stem from the bottom and one bold exit arrow at the real angle (solid, sharp). */
    private fun roundabout(cv: Canvas, s: Float) {
        val cx = s / 2
        val oy = s * 0.5f
        val r = s * 0.16f
        val sw = line.strokeWidth * 0.8f
        val hl = sw * 1.7f
        val hh = sw * 1.45f
        val saved = line.strokeWidth
        line.strokeWidth = sw
        cv.drawCircle(cx, oy, r, line)
        cv.drawLine(cx, s * 0.97f, cx, oy + r, line)
        val ang = exitAngle ?: (angle(modifier) * 0.6f)
        val rad = Math.toRadians(ang.toDouble())
        val dx = sin(rad).toFloat()
        val dy = -cos(rad).toFloat()
        val reach = r + s * 0.28f
        val tx = cx + dx * reach
        val ty = oy + dy * reach
        cv.drawLine(cx + dx * r, oy + dy * r, tx - dx * (hl - 1f), ty - dy * (hl - 1f), line)
        line.strokeWidth = saved
        cv.save()
        cv.translate(tx, ty)
        cv.rotate(ang)
        val hp = Path().apply { moveTo(0f, 0f); lineTo(-hh, hl); lineTo(hh, hl); close() }
        cv.drawPath(hp, fillP)
        cv.restore()
    }

    /** Triangle head with its tip at (x, y) pointing in direction deg (0 up, 90 right); k is the half width. */
    private fun head(cv: Canvas, x: Float, y: Float, deg: Float, k: Float) {
        cv.save()
        cv.translate(x, y)
        cv.rotate(deg)
        val kk = k * 1.15f * (1f + (weight - 1f) * 0.45f)
        val p = Path().apply { moveTo(0f, 0f); lineTo(-kk, kk * 1.3f); lineTo(kk, kk * 1.3f); close() }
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

/** Blue circle with a bold black return arrow filling about half of it (build 69). */
class ReturnArrowView(c: Context) : View(c) {
    var fillColor = 0xFF2EC4F1.toInt()
    var ink = 0xFF0B0B0B.toInt()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val s = min(w, h)
        p.color = fillColor
        cv.drawCircle(w / 2, h / 2, s / 2, p)
        p.color = ink
        // arrow about 50% of the circle: shaft goes left to right, turns up at the right end, head points left
        val a = s * 0.5f
        val x0 = w / 2 - a / 2
        val y0 = h / 2 - a / 2
        fun X(v: Float) = x0 + v * a
        fun Y(v: Float) = y0 + v * a
        val path = Path().apply {
            moveTo(X(0.78f), Y(0.02f)); lineTo(X(0.98f), Y(0.02f)); lineTo(X(0.98f), Y(0.70f))
            lineTo(X(0.36f), Y(0.70f)); lineTo(X(0.36f), Y(0.92f)); lineTo(X(0.0f), Y(0.60f))
            lineTo(X(0.36f), Y(0.28f)); lineTo(X(0.36f), Y(0.48f)); lineTo(X(0.78f), Y(0.48f)); close()
        }
        cv.drawPath(path, p)
    }
}

/** Small traffic-light sign with a distance underneath (banner, build 70). */
class SignalSignView(c: Context) : View(c) {
    private var dist = ""
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF222222.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF8A8A8A.toInt() }
    private val lamp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textAlign = Paint.Align.CENTER; isFakeBoldText = true }

    fun setDistance(d: String) { if (d != dist) { dist = d; invalidate() } }

    override fun onDraw(cv: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val bw = w * 0.78f
        val bh = h * 0.66f
        val x0 = (w - bw) / 2
        edge.strokeWidth = w * 0.06f
        cv.drawRoundRect(RectF(x0, 0f, x0 + bw, bh), bw * 0.3f, bw * 0.3f, body)
        cv.drawRoundRect(RectF(x0, 0f, x0 + bw, bh), bw * 0.3f, bw * 0.3f, edge)
        val r = bw * 0.27f
        val cx = w / 2
        val colors = intArrayOf(0xFFE53935.toInt(), 0xFF6B5B1E.toInt(), 0xFF1E5B2E.toInt())
        for (i in 0..2) { lamp.color = colors[i]; cv.drawCircle(cx, bh * (0.2f + 0.3f * i), r, lamp) }
        txt.textSize = h * 0.15f
        cv.drawText(dist, cx, h * 0.93f, txt)
    }
}
