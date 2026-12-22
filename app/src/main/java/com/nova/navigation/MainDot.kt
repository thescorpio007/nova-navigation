package com.nova.navigation

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/**
 * The blue position dot on the main map (build 65). It is drawn from Nova's own merged position (LocationHub), so it never
 * depends on the map engine's own location feed. A small wedge shows the driving direction while the car moves.
 */
class MainDotView(c: Context) : View(c) {
    /** Direction in degrees on the screen (0 = up). */
    var heading = 0f
    var showHeading = false
    private val d = c.resources.displayMetrics.density
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#331A73E8") }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1A73E8") }
    private val wedge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#1A73E8") }
    private val path = Path()

    override fun onDraw(cv: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        cv.drawCircle(cx, cy, 26f * d, halo)
        if (showHeading) {
            cv.save()
            cv.rotate(heading, cx, cy)
            path.reset()
            path.moveTo(cx, cy - 25f * d)
            path.lineTo(cx - 9f * d, cy - 12f * d)
            path.lineTo(cx + 9f * d, cy - 12f * d)
            path.close()
            cv.drawPath(path, wedge)
            cv.restore()
        }
        cv.drawCircle(cx, cy, 11f * d, ring)
        cv.drawCircle(cx, cy, 8f * d, dot)
    }
}
