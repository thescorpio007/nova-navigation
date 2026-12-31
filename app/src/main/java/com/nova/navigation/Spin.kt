package com.nova.navigation

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.SystemClock

/** Build 224: a small turning circle (an open ring) shown while Nova looks for an update. */
class SpinDrawable(private val size: Int, color: Int) : Drawable(), Animatable, Runnable {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = size / 8f; this.color = color; strokeCap = Paint.Cap.ROUND }
    private val r = RectF()
    private var on = false
    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun draw(c: Canvas) {
        val b = bounds
        val m = p.strokeWidth
        r.set(b.left + m, b.top + m, b.right - m, b.bottom - m)
        val a = ((SystemClock.uptimeMillis() % 900L) / 900f) * 360f
        c.drawArc(r, a, 270f, false, p)
    }
    override fun setAlpha(alpha: Int) { p.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { p.colorFilter = cf }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
    override fun start() { if (!on) { on = true; scheduleSelf(this, SystemClock.uptimeMillis() + 40) } }
    override fun stop() { on = false; unscheduleSelf(this) }
    override fun isRunning() = on
    override fun run() { if (on) { invalidateSelf(); scheduleSelf(this, SystemClock.uptimeMillis() + 40) } }
}
