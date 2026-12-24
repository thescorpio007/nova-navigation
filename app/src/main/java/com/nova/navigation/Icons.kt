package com.nova.navigation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Own drawn icons (no images): manoeuvre arrow, re-centre target, compass. */

/** Build 78: thin red outline helper. Red band of radius d around everything that [draw] paints (interior cleared). */
object Outline {
    const val RED = 0xFFFF1A1A.toInt()
    const val BLACK = 0xFF000000.toInt()

    fun ring(w: Int, h: Int, d: Float, draw: (Canvas) -> Unit): Bitmap {
        val m = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(m))
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val oc = Canvas(out)
        val tint = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = PorterDuffColorFilter(BLACK, PorterDuff.Mode.SRC_IN) }
        val n = 24
        for (i in 0 until n) {
            val a = 2.0 * Math.PI * i / n
            oc.drawBitmap(m, (d * cos(a)).toFloat(), (d * sin(a)).toFloat(), tint)
        }
        val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
        oc.drawBitmap(m, 0f, 0f, clear)
        m.recycle()
        return out
    }
}

/**
 * Manoeuvre arrow, one grid for the banner and the lane icons: a stem from the bottom, a bend,
 * a straight run at the exact angle and a triangle head. Build 78: stretched turn arrows, curved fork / slight /
 * off-ramp arrows, roundabout icon with the exit arrow growing out of the ring, chequered race flag for arrival,
 * and an optional thin red outline.
 */
class ArrowView(c: Context) : View(c) {
    var type = ""
    var modifier = ""
    /** Roundabout icon: the exact exit angle in degrees from straight ahead (+ right); null = from the modifier. */
    var exitAngle: Float? = null
    /** build 66: 1 = normal; the banner arrow uses 1.4 (build 78). */
    var weight = 1f
        set(v) { field = v; invalidate() }
    var color = 0xFFFFFFFF.toInt()
        set(v) { field = v; invalidate() }
    /** Build 78: thin red outline around the whole arrow (banner, Then pill, Next turns list). */
    var outline = false
        set(v) { field = v; ring = null; invalidate() }

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.BUTT       // build 69: crisp, sharp-edged arrows
        strokeJoin = Paint.Join.MITER
        strokeMiter = 6f
    }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var ring: Bitmap? = null
    private var ringKey = ""
    private var mask = false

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

    /** Slight / fork / off-ramp arrows get a thinner outline. */
    private val thin: Boolean get() = type == "fork" || type == "off ramp" || modifier == "slight left" || modifier == "slight right"

    override fun onDraw(cv: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (outline) {
            val key = "$w,$h,$type,$modifier,$exitAngle,$weight"
            if (ring == null || key != ringKey) {
                val s = min(w, h) * 0.94f
                val d = max(1f, s * (if (thin) 0.009f else 0.017f))
                ring = Outline.ring(w, h, d) { c2 -> mask = true; try { drawShape(c2, w.toFloat(), h.toFloat()) } finally { mask = false } }
                ringKey = key
            }
            ring?.let { cv.drawBitmap(it, 0f, 0f, null) }
        }
        mask = false
        drawShape(cv, w.toFloat(), h.toFloat())
    }

    private fun drawShape(cv: Canvas, w: Float, h: Float) {
        val s = min(w, h) * (if (outline) 0.94f else 1f)
        val ox = (w - s) / 2
        val oy = (h - s) / 2
        cv.save()
        cv.translate(ox, oy)
        val ink = if (mask) Color.BLACK else color
        line.strokeWidth = s * 0.115f * weight
        line.color = ink
        fillP.color = ink
        when {
            type == "arrive" -> arrive(cv, s)
            type == "roundabout" || type == "rotary" || type == "roundabout turn" -> roundabout(cv, s)
            modifier == "uturn" -> uturn(cv, s)
            type == "fork" || type == "off ramp" || modifier == "slight left" || modifier == "slight right" -> fork(cv, s)
            type == "merge" || type == "on ramp" -> if (modifier.isEmpty() || modifier == "straight") bend(cv, s, 0f) else ramp(cv, s)
            else -> bend(cv, s, angle(modifier))
        }
        cv.restore()
    }

    /** Build 78: chequered race flag on a pole, slightly waving. */
    private fun arrive(cv: Canvas, s: Float) {
        // build 101: destination on the left = the flag mirrored
        if (modifier.contains("left")) { cv.save(); cv.scale(-1f, 1f, s / 2f, 0f); arrive0(cv, s); cv.restore() } else arrive0(cv, s)
    }

    private fun arrive0(cv: Canvas, s: Float) {
        val px = s * 0.20f
        val pw = s * 0.07f
        val pole = Paint(line).apply { strokeWidth = pw }
        cv.drawLine(px, s * 0.06f, px, s * 0.95f, pole)
        val fx0 = px + pw / 2
        val fx1 = s * 0.90f
        val fy0 = s * 0.08f
        val fh = s * 0.50f
        val nc = 4
        val nr = 4
        val amp = s * 0.035f
        fun wy(x: Float) = amp * sin((x - fx0) / (fx1 - fx0) * 2f * Math.PI.toFloat())
        val lum = (Color.red(color) * 0.299f + Color.green(color) * 0.587f + Color.blue(color) * 0.114f) / 255f
        val alt = (if (lum > 0.5f) 0x0F0F0F else 0xF2F2F2) or (color.toLong() and 0xFF000000L).toInt()
        val p = Path()
        for (i in 0 until nc) for (j in 0 until nr) {
            val x0 = fx0 + (fx1 - fx0) * i / nc
            val x1 = fx0 + (fx1 - fx0) * (i + 1) / nc
            val y0 = fy0 + fh * j / nr
            val y1 = fy0 + fh * (j + 1) / nr
            fillP.color = if (mask) Color.BLACK else if ((i + j) % 2 == 0) color else alt
            p.reset()
            p.moveTo(x0, y0 + wy(x0)); p.lineTo(x1, y0 + wy(x1)); p.lineTo(x1, y1 + wy(x1)); p.lineTo(x0, y1 + wy(x0)); p.close()
            cv.drawPath(p, fillP)
        }
    }

    /** Straight (0) and merge / on-ramp (+-28) keep the solid shape of build 71; turns of 80 degrees or more are stretched (build 78). */
    private fun bend(cv: Canvas, s: Float, ang: Float) {
        val w = line.strokeWidth
        val hl = w * 1.6f           // head length
        val hh = w * 1.35f          // head half width
        val rad = Math.toRadians(ang.toDouble())
        val dx = sin(rad).toFloat()
        val dy = -cos(rad).toFloat()
        val bottom = s * 0.96f
        val p = Path()
        if (ang == 0f) {
            val cx = s / 2
            val tipY = s * 0.03f
            p.moveTo(cx - w / 2, bottom); p.lineTo(cx - w / 2, tipY + hl); p.lineTo(cx - hh, tipY + hl)
            p.lineTo(cx, tipY); p.lineTo(cx + hh, tipY + hl); p.lineTo(cx + w / 2, tipY + hl); p.lineTo(cx + w / 2, bottom); p.close()
            cv.drawPath(p, fillP)
            return
        }
        val cx: Float
        val corner: Float
        val run: Float
        if (abs(ang) < 80f) {
            cx = s / 2; corner = s * 0.56f; run = s * 0.42f
        } else {
            val sharp = abs(ang) > 100f
            cx = s * (if (ang > 0f) 0.30f else 0.70f)
            corner = s * (if (sharp) 0.26f else 0.58f)
            run = s * (if (sharp) 0.66f else 0.62f)
        }
        val tx = cx + dx * run
        val ty = corner + dy * run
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

    /** Build 78: the change of direction is a smooth curve; the other road is a faint curve (or straight for an off-ramp). */
    private fun fork(cv: Canvas, s: Float) {
        val cx = s / 2
        val sign = if (isLeft(modifier)) -1f else 1f
        val off = type == "off ramp"
        val a = Math.toRadians(28.0).toFloat()
        val full = line.strokeWidth
        val ink = if (mask) Color.BLACK else color
        val dim = if (mask) Color.BLACK else (color and 0x00FFFFFF) or 0x38000000
        val sy = s * 0.80f
        fun curve(side: Float, tipx: Float, tipy: Float, width: Float, col: Int, stem: Boolean) {
            val ux = side * sin(a)
            val uy = -cos(a)
            val hl = width * 1.6f
            val hh = width * 1.35f
            val hx = tipx - ux * hl
            val hy = tipy - uy * hl
            line.color = col; fillP.color = col; line.strokeWidth = width
            val p = Path()
            if (stem) { p.moveTo(cx, s * 0.94f); p.lineTo(cx, sy) } else p.moveTo(cx, sy)
            p.cubicTo(cx, s * 0.52f, hx - ux * s * 0.20f, hy - uy * s * 0.20f, hx + ux, hy + uy)
            cv.drawPath(p, line)
            cv.save(); cv.translate(tipx, tipy); cv.rotate(side * 28f)
            val hp = Path().apply { moveTo(0f, 0f); lineTo(-hh, hl); lineTo(hh, hl); close() }
            cv.drawPath(hp, fillP)
            cv.restore()
        }
        if (mask) {
            // build 101: the outline goes round the main arrow only, not round the small grey one
        } else if (off) {
            line.color = dim; fillP.color = dim; line.strokeWidth = full * 0.38f
            cv.drawLine(cx, s * 0.62f, cx, s * 0.20f, line)
            head(cv, cx, s * 0.06f, 0f, s * 0.085f)
        } else {
            curve(-sign, cx - sign * s * 0.25f, s * 0.16f, full * 0.38f, dim, false)
        }
        curve(sign, cx + sign * (if (off) s * 0.30f else s * 0.27f), s * (if (off) 0.24f else 0.09f), full, ink, true)
        line.strokeWidth = full
    }

    /** Build 84: merge and on-ramp arrows bend in one smooth curve, like the fork arrows (no sharp corner). */
    private fun ramp(cv: Canvas, s: Float) {
        val sign = if (isLeft(modifier)) -1f else 1f
        val a = Math.toRadians(28.0).toFloat()
        val w = line.strokeWidth
        val hl = w * 1.6f
        val hh = w * 1.35f
        val ux = sign * sin(a)
        val uy = -cos(a)
        val cx = s / 2
        val tipx = cx + sign * s * 0.24f
        val tipy = s * 0.10f
        val hx = tipx - ux * hl
        val hy = tipy - uy * hl
        val p = Path()
        p.moveTo(cx, s * 0.96f)
        p.cubicTo(cx, s * 0.52f, hx - ux * s * 0.20f, hy - uy * s * 0.20f, hx + ux, hy + uy)
        cv.drawPath(p, line)
        cv.save(); cv.translate(tipx, tipy); cv.rotate(sign * 28f)
        val hp = Path().apply { moveTo(0f, 0f); lineTo(-hh, hl); lineTo(hh, hl); close() }
        cv.drawPath(hp, fillP)
        cv.restore()
    }

    /** Build 84: U-turn with a rounder bend and the same solid head as the other arrows. */
    private fun uturn(cv: Canvas, s: Float) {
        val w = line.strokeWidth
        val hl = w * 1.6f
        val hh = w * 1.35f
        val r = s * 0.21f
        val cx = s / 2
        val top = s * 0.40f
        val endY = s * 0.56f
        val p = Path().apply {
            moveTo(cx + r, s * 0.96f); lineTo(cx + r, top)
            arcTo(RectF(cx - r, top - r, cx + r, top + r), 0f, -180f)
            lineTo(cx - r, endY)
        }
        cv.drawPath(p, line)
        val hp = Path().apply { moveTo(cx - r, endY + hl); lineTo(cx - r - hh, endY - 0.5f); lineTo(cx - r + hh, endY - 0.5f); close() }
        cv.drawPath(hp, fillP)
    }

    /** Build 78: ring, stem from the bottom and one bold exit arrow growing straight out of the ring edge. */
    private fun roundabout(cv: Canvas, s: Float) {
        val cx = s / 2
        val oy = s * 0.60f
        val r = s * 0.15f
        val sw = line.strokeWidth * 0.7f
        val hl = sw * 1.9f
        val hh = sw * 1.6f
        val saved = line.strokeWidth
        line.strokeWidth = sw
        cv.drawCircle(cx, oy, r, line)
        cv.drawLine(cx, s * 0.97f, cx, oy + r, line)
        val raw = exitAngle ?: (angle(modifier) * 0.6f)
        // build 101: four exits only (left, straight, right, U-turn)
        val ang = if (abs(raw) >= 170f) 180f else if (raw <= -68f) -90f else if (raw >= 68f) 90f else 0f
        val hp = Path().apply { moveTo(0f, 0f); lineTo(-hh, hl); lineTo(hh, hl); close() }
        if (abs(ang) >= 170f) {
            val ax = cx - r
            val ty = s * 0.95f
            cv.drawLine(ax, oy, ax, ty - (hl - 1f), line)
            cv.save(); cv.translate(ax, ty); cv.rotate(180f); cv.drawPath(hp, fillP); cv.restore()
            line.strokeWidth = saved
            return
        }
        val rad = Math.toRadians(ang.toDouble())
        val dx = sin(rad).toFloat()
        val dy = -cos(rad).toFloat()
        var reach = r + s * 0.40f
        if (dy > 0.01f) reach = min(reach, (s * 0.95f - oy) / dy)
        val tx = cx + dx * reach
        val ty = oy + dy * reach
        cv.drawLine(cx + dx * r, oy + dy * r, tx - dx * (hl - 1f), ty - dy * (hl - 1f), line)
        line.strokeWidth = saved
        cv.save()
        cv.translate(tx, ty)
        cv.rotate(ang)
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
        // build 78: thin red outline around both needles
        val rs = p.strokeWidth; val rj = p.strokeJoin
        p.style = Paint.Style.STROKE; p.strokeWidth = s * 0.04f; p.strokeJoin = Paint.Join.ROUND; p.color = Outline.BLACK
        cv.drawPath(north, p); cv.drawPath(south, p)
        p.style = Paint.Style.FILL; p.strokeWidth = rs; p.strokeJoin = rj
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
        // build 78: thin red outline around the arrow
        p.style = Paint.Style.STROKE; p.strokeWidth = s * 0.036f; p.strokeJoin = Paint.Join.ROUND; p.color = Outline.RED
        cv.drawPath(path, p)
        p.style = Paint.Style.FILL; p.color = ink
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
