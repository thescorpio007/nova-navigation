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
    private var realArms: List<Arm> = emptyList()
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

    private var ringM = 22.0
    private var numApprox = false

    /** What was drawn, for the test log. */
    val chosenAngleDeg: Int get() = Math.round(realArms.firstOrNull { it.chosen }?.angle ?: 0.0).toInt()
    val realAngles: Boolean get() = !approx
    val ringMetres: Int get() = Math.round(ringM).toInt()
    val armCount: Int get() = arms.size
    val numbersApproximate: Boolean get() = numApprox

    /**
     * [entryBearing] and [exitBearing] come from the route line itself (a short stretch before and after the
     * roundabout). They make your exit exact whatever the provider sends.
     */
    /** Where the drawn arms came from: "osm", "provider" or "own exit only". For the test log. */
    var armSource = ""
        private set
    val armsText: String get() = realArms.sortedBy { it.number }.joinToString("; ") { r ->
        val d = arms.firstOrNull { it.number == r.number }
        "#${r.number} ${Math.round(r.angle)}°" + (if (d != null) " drawn ${Math.round(d.angle)}°" else "") + if (r.chosen) " (yours)" else ""
    }

    fun show(step: Routing.Step, entryBearing: Double? = null, exitBearing: Double? = null, osm: RoundOsm.Result? = null) {
        if (!(osm != null && computeFromOsm(step, entryBearing, exitBearing, osm))) computeArms(step, entryBearing, exitBearing)
        realArms = arms
        arms = snapArms(arms)
        title = if (step.exit < 1) "Roundabout" else "Take exit ${step.exit}"
        invalidate()
    }

    /**
     * Build 70: the entry road is at the bottom and every exit is drawn at an orthogonal slot (left 270, ahead 0,
     * right 90). Extra roads sit exactly in the middle of a gap (45 degrees), one per gap, up to 7 exits in all.
     * Your exit gets its slot first, then the roads closest to a slot.
     */
    private fun snapArms(src: List<Arm>): List<Arm> {
        if (src.isEmpty()) return src
        val ortho = doubleArrayOf(-90.0, 0.0, 90.0)
        val all = doubleArrayOf(-135.0, -90.0, -45.0, 0.0, 45.0, 90.0, 135.0)
        fun near(a: Double) = ortho.minByOrNull { Math.abs(it - a) }!!
        val order = src.sortedWith(compareBy<Arm>({ if (it.chosen) 0 else 1 }, { Math.abs(it.angle - near(it.angle)) }))
        val used = HashSet<Double>()
        val out = ArrayList<Arm>()
        for (a in order) {
            val prim = near(a.angle)
            val slot = if (prim !in used) prim
                else all.filter { it !in used }.minByOrNull { Math.abs(it - a.angle) } ?: prim
            used.add(slot)
            out.add(Arm(slot, a.number, a.chosen))
        }
        return out
    }

    private fun max1(x: Int) = if (x < 1) 1 else x

    private fun rel(bearing: Double, before: Double): Double {
        var d = (bearing - before) % 360.0
        if (d > 180) d -= 360.0
        if (d <= -180) d += 360.0
        return d
    }

    /** Radius in metres of the circle through the junctions of the roundabout (least squares), or null. */
    private fun fitRadius(inter: List<Routing.Intersection>): Double? {
        val pts = inter.filter { it.lon != 0.0 || it.lat != 0.0 }
        if (pts.size < 3) return null
        val lat0 = pts[0].lat
        val kx = 111320.0 * Math.cos(Math.toRadians(lat0))
        val xs = pts.map { (it.lon - pts[0].lon) * kx }
        val ys = pts.map { (it.lat - pts[0].lat) * 110540.0 }
        var sxx = 0.0; var sxy = 0.0; var syy = 0.0; var sx = 0.0; var sy = 0.0
        var b1 = 0.0; var b2 = 0.0; var b3 = 0.0
        val n = pts.size.toDouble()
        for (i in pts.indices) {
            val x = xs[i]; val y = ys[i]; val q = x * x + y * y
            sxx += x * x; sxy += x * y; syy += y * y; sx += x; sy += y
            b1 += x * q; b2 += y * q; b3 += q
        }
        // [sxx sxy sx; sxy syy sy; sx sy n] * [D E F] = -[b1 b2 b3]
        val a = arrayOf(doubleArrayOf(sxx, sxy, sx, -b1), doubleArrayOf(sxy, syy, sy, -b2), doubleArrayOf(sx, sy, n, -b3))
        for (c in 0..2) {
            var piv = c
            for (r in c + 1..2) if (Math.abs(a[r][c]) > Math.abs(a[piv][c])) piv = r
            if (Math.abs(a[piv][c]) < 1e-9) return null
            val t = a[c]; a[c] = a[piv]; a[piv] = t
            for (r in 0..2) if (r != c) {
                val f = a[r][c] / a[c][c]
                for (k in c..3) a[r][k] -= f * a[c][k]
            }
        }
        val d = a[0][3] / a[0][0]; val e = a[1][3] / a[1][1]; val f = a[2][3] / a[2][2]
        val r2 = d * d / 4 + e * e / 4 - f
        if (r2.isNaN() || r2 <= 0.0) return null
        val r = Math.sqrt(r2)
        return if (r in 4.0..90.0) r else null
    }

    /** Every real road that leaves the ring, numbered in driving order (right-hand traffic: first exit on the right). */
    private fun computeFromOsm(step: Routing.Step, entryBearing: Double?, exitBearing: Double?, osm: RoundOsm.Result): Boolean {
        val before = entryBearing ?: step.bearingBefore.toDouble()
        val lastX = step.intersections.lastOrNull()
        val provExit = if (lastX != null && lastX.outIdx in lastX.bearings.indices) lastX.bearings[lastX.outIdx].toDouble() else step.bearingAfter.toDouble()
        val chosenAngle = rel(exitBearing ?: provExit, before)
        val cand = ArrayList<Double>()
        for (a in osm.arms) {
            if (!a.exitOk) continue
            val r = rel(a.bearing, before)
            if (Math.abs(Math.abs(r) - 180.0) < 25.0) continue     // the road you came in on
            cand.add(r)
        }
        if (cand.isEmpty()) return false
        var best = -1
        var bd = 30.0
        for (i in cand.indices) { val d = Math.abs(cand[i] - chosenAngle); if (d < bd) { bd = d; best = i } }
        val list = ArrayList<Pair<Double, Boolean>>()
        cand.forEachIndexed { i, a -> if (i != best) list.add(a to false) }
        list.add((if (best >= 0) cand[best] else chosenAngle) to true)
        val right = step.drivingSide != "left"
        val ordered = if (right) list.sortedByDescending { it.first } else list.sortedBy { it.first }
        val out = ArrayList<Arm>()
        ordered.forEachIndexed { i, p -> out.add(Arm(p.first, i + 1, p.second)) }
        arms = out
        ringM = osm.ringM.coerceIn(6.0, 70.0)
        approx = false
        numApprox = step.exit > 0 && out.first { it.chosen }.number != step.exit
        armSource = "osm"
        return true
    }

    private fun computeArms(step: Routing.Step, entryBearing: Double?, exitBearing: Double?) {
        val before = entryBearing ?: step.bearingBefore.toDouble()
        val n = max1(step.exit)
        val lastX = step.intersections.lastOrNull()
        val provExit = if (lastX != null && lastX.outIdx in lastX.bearings.indices) lastX.bearings[lastX.outIdx].toDouble() else step.bearingAfter.toDouble()
        val chosenAngle = rel(exitBearing ?: provExit, before)
        val found = ArrayList<Double>()
        val inter = step.intersections
        for (k in 1 until inter.size - 1) {
            val x = inter[k]
            for (j in x.bearings.indices) {
                if (j == x.inIdx || j == x.outIdx) continue
                if (j < x.entry.size && x.entry[j]) found.add(rel(x.bearings[j].toDouble(), before))
            }
        }
        ringM = fitRadius(inter) ?: 22.0
        val out = ArrayList<Arm>()
        numApprox = false
        approx = false
        if (inter.size >= 2 && (found.isNotEmpty() || n == 1)) {
            // Real road angles. Numbers follow the order the exits are passed.
            found.forEachIndexed { i, a -> out.add(Arm(a, i + 1, false)) }
            val num = if (found.size == n - 1) n else maxOf(n, found.size + 1)
            if (found.size != n - 1) numApprox = true
            out.add(Arm(chosenAngle, num, true))
        } else {
            // No road angles for the other exits: draw only your own exit, at its true angle.
            out.add(Arm(chosenAngle, n, true))
            approx = true
        }
        arms = out
        armSource = if (approx) "own exit only" else "provider"
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        val s = min(w, h)
        val cx = w / 2
        val cy = if (compact) h * 0.5f else h * 0.56f
        val frac = ((ringM.coerceIn(8.0, 60.0) - 8.0) / 52.0).toFloat()
        val r = s * (0.12f + 0.09f * frac)
        val labelR = s * (if (compact) 0.075f else 0.065f)
        val extent = if (compact) 0.49f else 0.44f
        val len = s * extent - r - labelR * 1.6f
        ring.strokeWidth = s * 0.04f
        grey.strokeWidth = s * 0.05f
        blue.strokeWidth = s * 0.07f
        dark.strokeWidth = s * 0.07f
        txt.textSize = labelR * 1.15f

        if (!compact) {
            c.drawText(title, 16f, 44f, head)
            if (approx) c.drawText("other exits not available", 16f, 80f, small)
            else if (numApprox) c.drawText("exit numbers approximate", 16f, 80f, small)
        }

        // entry road from the bottom
        c.drawLine(cx, h - 4f, cx, cy + r, dark)
        // build 66: big entry arrow (black) on the road you come in on, pointing up into the ring
        val ap = Path().apply {
            moveTo(cx, cy + r + s * 0.02f)
            lineTo(cx - s * 0.12f, cy + r + s * 0.22f)
            lineTo(cx + s * 0.12f, cy + r + s * 0.22f)
            close()
        }
        c.drawPath(ap, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dark.color })

        c.drawCircle(cx, cy, r, ring)

        for (a in arms.sortedBy { if (it.chosen) 1 else 0 }) {
            val rad = Math.toRadians(a.angle)
            val sx = cx + (r * sin(rad)).toFloat()
            val sy = cy - (r * cos(rad)).toFloat()
            val ex = cx + ((r + len) * sin(rad)).toFloat()
            val ey = cy - ((r + len) * cos(rad)).toFloat()
            c.drawLine(sx, sy, ex, ey, if (a.chosen) blue else grey)
            if (a.chosen) {
                // build 66: big blue exit arrow on your exit
                val tipD = r + len * 0.5f
                val tx = cx + (tipD * sin(rad)).toFloat(); val ty = cy - (tipD * cos(rad)).toFloat()
                val hw = s * 0.12f; val hl = s * 0.2f
                val ux = sin(rad).toFloat(); val uy = -cos(rad).toFloat()
                val px = -uy; val py = ux
                val ar = Path().apply {
                    moveTo(tx + ux * hl * 0.5f, ty + uy * hl * 0.5f)
                    lineTo(tx - ux * hl * 0.5f + px * hw, ty - uy * hl * 0.5f + py * hw)
                    lineTo(tx - ux * hl * 0.5f - px * hw, ty - uy * hl * 0.5f - py * hw)
                    close()
                }
                c.drawPath(ar, fillBlue)
            }
            val lr = r + len + labelR * 0.6f
            val lx = cx + (lr * sin(rad)).toFloat()
            val ly = cy - (lr * cos(rad)).toFloat()
            c.drawCircle(lx, ly, labelR, if (a.chosen) fillBlue else fillGrey)
            c.drawText(a.number.toString(), lx, ly + txt.textSize * 0.35f, txt)
        }
        if (compact && approx) c.drawText("≈", w - s * 0.1f, s * 0.12f, small)
    }
}
