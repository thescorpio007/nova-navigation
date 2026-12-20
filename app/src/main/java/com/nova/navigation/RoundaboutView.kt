package com.nova.navigation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Roundabout diagram: you enter from the bottom, every exit you pass is numbered,
 * the exit you must take is drawn in blue, the others in grey.
 * Angles are the real road angles when Mapbox gives them; otherwise they are spread evenly and marked "approx".
 */
class RoundaboutView(ctx: Context) : View(ctx) {
    class Arm(val angle: Double, val number: Int, val chosen: Boolean)

    private var arms: List<Arm> = emptyList()
    private var title = ""
    private var approx = false
    var compact = false

    /** Colours for the banner use: ink for the road and ring, sub for the other exits, accent for your exit. */
    fun style(ink: Int, sub: Int, accent: Int) {
        ring.color = ink; dark.color = ink; grey.color = sub; blue.color = accent
        fillBlue.color = accent; fillGrey.color = sub
        txt.color = Color.BLACK
        invalidate()
    }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#555555") }
    private val grey = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#A0A0A0"); strokeCap = Paint.Cap.ROUND }
    private val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#0A84FF"); strokeCap = Paint.Cap.ROUND }
    private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#222222"); strokeCap = Paint.Cap.ROUND }
    private val fillBlue = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#0A84FF") }
    private val fillGrey = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#A0A0A0") }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 40f; isFakeBoldText = true }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = 28f }

    fun show(step: Routing.Step) {
        val (a, ap) = computeArms(step)
        arms = a
        approx = ap
        title = if (step.exit < 1) "Roundabout" else "Take exit ${step.exit}"
        invalidate()
    }

    private fun max1(x: Int) = if (x < 1) 1 else x

    private fun rel(bearing: Double, before: Double): Double {
        var d = (bearing - before) % 360.0
        if (d > 180) d -= 360.0
        if (d <= -180) d += 360.0
        return d
    }

    private fun computeArms(step: Routing.Step): Pair<List<Arm>, Boolean> {
        val before = step.bearingBefore.toDouble()
        val n = max1(step.exit)
        val chosenAngle = rel(step.bearingAfter.toDouble(), before)
        val found = ArrayList<Double>()
        val inter = step.intersections
        for (k in 1 until inter.size - 1) {
            val x = inter[k]
            for (j in x.bearings.indices) {
                if (j == x.inIdx || j == x.outIdx) continue
                if (j < x.entry.size && x.entry[j]) found.add(rel(x.bearings[j].toDouble(), before))
            }
        }
        val out = ArrayList<Arm>()
        return if (found.size == n - 1) {
            found.forEachIndexed { i, a -> out.add(Arm(a, i + 1, false)) }
            out.add(Arm(chosenAngle, n, true))
            out to false
        } else {
            // Data does not match the exit count: spread the earlier exits evenly along the circle.
            // Traffic circulates counter-clockwise from the entry at the bottom (right-hand traffic).
            val phi = ((180.0 - chosenAngle) + 360.0) % 360.0
            val total = if (phi < 1.0) 360.0 else phi
            for (e in 1 until n) {
                val p = total * e / n
                out.add(Arm(180.0 - p, e, false))
            }
            out.add(Arm(chosenAngle, n, true))
            out to true
        }
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w, h)
        val cx = w / 2
        val cy = h * (if (compact) 0.54f else 0.46f)
        val r = s * (if (compact) 0.15f else 0.17f)
        ring.strokeWidth = s * 0.035f
        grey.strokeWidth = s * 0.045f
        blue.strokeWidth = s * 0.06f
        dark.strokeWidth = s * 0.06f
        txt.textSize = s * 0.075f

        if (!compact) {
            c.drawText(title, 16f, 44f, head)
            if (approx) c.drawText("exit angles approximate", 16f, 80f, small)
        }

        // entry road from the bottom
        c.drawLine(cx, h - 8f, cx, cy + r, dark)
        val ap = Path().apply {
            moveTo(cx, cy + r + s * 0.04f)
            lineTo(cx - s * 0.05f, cy + r + s * 0.12f)
            lineTo(cx + s * 0.05f, cy + r + s * 0.12f)
            close()
        }
        c.drawPath(ap, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dark.color })

        c.drawCircle(cx, cy, r, ring)

        val len = s * (if (compact) 0.22f else 0.30f)
        for (a in arms.sortedBy { if (it.chosen) 1 else 0 }) {
            val rad = Math.toRadians(a.angle)
            val sx = cx + (r * sin(rad)).toFloat()
            val sy = cy - (r * cos(rad)).toFloat()
            val ex = cx + ((r + len) * sin(rad)).toFloat()
            val ey = cy - ((r + len) * cos(rad)).toFloat()
            c.drawLine(sx, sy, ex, ey, if (a.chosen) blue else grey)
            val lx = cx + ((r + len + s * (if (compact) 0.05f else 0.06f)) * sin(rad)).toFloat()
            val ly = cy - ((r + len + s * (if (compact) 0.05f else 0.06f)) * cos(rad)).toFloat()
            c.drawCircle(lx, ly, s * (if (compact) 0.075f else 0.065f), if (a.chosen) fillBlue else fillGrey)
            c.drawText(a.number.toString(), lx, ly + txt.textSize * 0.35f, txt)
        }
    }
}
