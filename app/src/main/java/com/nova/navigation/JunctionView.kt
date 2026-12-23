package com.nova.navigation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Small picture of the junction ahead: one icon per road you could take, left to right,
 * at the real angle of the road. The road you take is drawn in colour, the others in grey.
 */
class JunctionView(c: Context) : View(c) {
    class Road(val angle: Float, val mine: Boolean)

    var roads: List<Road?> = emptyList()
        set(v) { field = v; requestLayout(); invalidate() }
    var mineColor = 0xFF00C2FF.toInt()
    var otherColor = 0xFF8A8F98.toInt()
    var cellColor = 0x22888888
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.MITER; strokeMiter = 10f }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cell get() = Ui.dp(context, 46)
    private val gap get() = Ui.dp(context, 8)

    override fun onMeasure(w: Int, h: Int) {
        val n = roads.size.coerceAtLeast(1)
        setMeasuredDimension(n * cell + (n - 1) * gap, cell)
    }

    override fun onDraw(cv: Canvas) {
        val s = cell.toFloat()
        roads.forEachIndexed { i, r0 ->
            val r = r0 ?: return@forEachIndexed
            val ox = i * (s + gap)
            fill.color = cellColor
            cv.drawRoundRect(ox, 0f, ox + s, s, s * 0.2f, s * 0.2f, fill)
            val col = if (r.mine) mineColor else otherColor
            line.color = col; fill.color = col
            line.strokeWidth = s * (if (r.mine) 0.13f else 0.10f)
            val bx = ox + s / 2; val by = s * 0.88f
            val cx = bx; val cy = s * 0.55f
            val rad = Math.toRadians(r.angle.toDouble())
            val len = s * 0.36f
            val ex = cx + (sin(rad) * len).toFloat()
            val ey = cy - (cos(rad) * len).toFloat()
            // build 78: sharp corners: stem and road are one stroke with a mitre join, flat ends, pointed head
            val road = Path().apply { moveTo(bx, by); lineTo(cx, cy); lineTo(ex, ey) }
            cv.drawPath(road, line)
            val hl = s * 0.17f
            val head = Path()
            for ((k, sgn) in intArrayOf(-1, 1).withIndex()) {
                val a = rad + Math.PI + sgn * 0.5
                val hx = ex + (sin(a) * hl).toFloat(); val hy = ey - (cos(a) * hl).toFloat()
                if (k == 0) { head.moveTo(hx, hy); head.lineTo(ex, ey) } else head.lineTo(hx, hy)
            }
            cv.drawPath(head, line)
        }
    }
}
