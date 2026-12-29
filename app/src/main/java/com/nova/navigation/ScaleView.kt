package com.nova.navigation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.util.Locale

/**
 * Build 189: Nova's own scale bar for the driving screen (both map engines). White rounded box with a green outline, a bar with two ticks
 * and a round metric distance (20 m ... 20 km). `mpp` is metres per device pixel at the camera centre.
 */
class ScaleView(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    private val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 255, 255, 255); style = Paint.Style.FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1D9E75.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.5f * d }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF222222.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.6f * d }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF222222.toInt(); textSize = 11f * d; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private var barPx = 0f
    private var label = ""
    private val steps = doubleArrayOf(10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0, 20000.0, 50000.0, 100000.0)

    /** Returns true when the picture changed. */
    fun update(mpp: Double): Boolean {
        if (mpp <= 0.0 || mpp.isNaN() || mpp.isInfinite()) return false
        val maxPx = 100.0 * d
        var pick = steps[0]
        for (s in steps) { if (s / mpp <= maxPx) pick = s else break }
        val px = (pick / mpp).toFloat().coerceAtLeast(24f * d)
        val l = if (pick >= 1000) String.format(Locale.US, "%.0f km", pick / 1000.0) else String.format(Locale.US, "%.0f m", pick)
        if (l == label && Math.abs(px - barPx) < 1.5f) return false
        label = l; barPx = px
        requestLayout(); invalidate()
        return true
    }

    override fun onMeasure(w: Int, h: Int) {
        val wpx = (barPx + 20f * d).toInt().coerceAtLeast((54 * d).toInt())
        setMeasuredDimension(wpx, (26 * d).toInt())
    }

    override fun onDraw(cv: Canvas) {
        val r = RectF(1f * d, 1f * d, width - 1f * d, height - 1f * d)
        cv.drawRoundRect(r, 5f * d, 5f * d, box)
        cv.drawRoundRect(r, 5f * d, 5f * d, edge)
        cv.drawText(label, width / 2f, 12f * d, txt)
        val x0 = (width - barPx) / 2f; val x1 = x0 + barPx; val y = height - 6f * d
        cv.drawLine(x0, y, x1, y, line)
        cv.drawLine(x0, y - 5f * d, x0, y, line)
        cv.drawLine(x1, y - 5f * d, x1, y, line)
    }
}
