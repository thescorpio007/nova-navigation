package com.nova.navigation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** The vehicle marker: own drawings, seen from above, pointing up. */
object VehicleIcon {
    val all = listOf("arrow" to "Arrow", "car" to "Car", "taxi" to "Taxi", "motorcycle" to "Motorcycle", "dot" to "Dot")

    fun label(k: String) = all.firstOrNull { it.first == k }?.second ?: "Arrow"

    fun bitmap(kind: String, px: Int, accent: Int): Bitmap {
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = px.toFloat()
        fun p(a: Paint.Style, col: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = a; color = col }
        fun rr(l: Float, t: Float, r: Float, b: Float, rad: Float, paint: Paint) =
            c.drawRoundRect(RectF(l * s, t * s, r * s, b * s), rad * s, rad * s, paint)
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(70, 0, 0, 0) }
        val white = p(Paint.Style.FILL, Color.WHITE)
        val ink = p(Paint.Style.FILL, Color.parseColor("#1B2733"))
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = s * 0.045f; strokeJoin = Paint.Join.ROUND }
        when (kind) {
            "car", "taxi" -> {
                val body = p(Paint.Style.FILL, if (kind == "taxi") Color.parseColor("#FFC107") else accent)
                rr(0.30f, 0.10f, 0.76f, 0.97f, 0.16f, shadow)
                rr(0.24f, 0.10f, 0.28f, 0.28f, 0.02f, ink); rr(0.72f, 0.10f, 0.76f, 0.28f, 0.02f, ink)
                rr(0.24f, 0.66f, 0.28f, 0.84f, 0.02f, ink); rr(0.72f, 0.66f, 0.76f, 0.84f, 0.02f, ink)
                rr(0.27f, 0.05f, 0.73f, 0.94f, 0.16f, body)
                rr(0.27f, 0.05f, 0.73f, 0.94f, 0.16f, edge)
                rr(0.32f, 0.26f, 0.68f, 0.40f, 0.04f, ink)       // windscreen
                rr(0.33f, 0.66f, 0.67f, 0.77f, 0.04f, ink)       // rear window
                rr(0.31f, 0.42f, 0.69f, 0.64f, 0.05f, p(Paint.Style.FILL, Color.argb(60, 255, 255, 255)))  // roof
                c.drawOval(RectF(0.31f * s, 0.07f * s, 0.43f * s, 0.12f * s), white)   // headlights
                c.drawOval(RectF(0.57f * s, 0.07f * s, 0.69f * s, 0.12f * s), white)
                if (kind == "taxi") rr(0.42f, 0.47f, 0.58f, 0.55f, 0.02f, ink)
            }
            "motorcycle" -> {
                val body = p(Paint.Style.FILL, accent)
                rr(0.45f, 0.04f, 0.55f, 0.32f, 0.04f, ink)
                rr(0.45f, 0.68f, 0.55f, 0.96f, 0.04f, ink)
                c.drawOval(RectF(0.37f * s, 0.28f * s, 0.63f * s, 0.74f * s), shadow)
                c.drawOval(RectF(0.36f * s, 0.26f * s, 0.64f * s, 0.72f * s), body)
                c.drawOval(RectF(0.36f * s, 0.26f * s, 0.64f * s, 0.72f * s), edge)
                c.drawCircle(0.5f * s, 0.52f * s, 0.11f * s, white)
                val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#1B2733"); strokeWidth = s * 0.05f; strokeCap = Paint.Cap.ROUND }
                c.drawLine(0.26f * s, 0.30f * s, 0.74f * s, 0.30f * s, bar)
            }
            "dot" -> {
                val col = p(Paint.Style.FILL, accent)
                val cone = Path().apply { moveTo(0.5f * s, 0.02f * s); lineTo(0.30f * s, 0.34f * s); lineTo(0.70f * s, 0.34f * s); close() }
                c.drawPath(cone, p(Paint.Style.FILL, Color.argb(130, Color.red(accent), Color.green(accent), Color.blue(accent))))
                c.drawCircle(0.5f * s, 0.56f * s, 0.27f * s, shadow)
                c.drawCircle(0.5f * s, 0.54f * s, 0.26f * s, col)
                c.drawCircle(0.5f * s, 0.54f * s, 0.26f * s, edge)
            }
            else -> {   // arrow
                val path = Path().apply {
                    moveTo(0.5f * s, 0.04f * s); lineTo(0.90f * s, 0.94f * s); lineTo(0.5f * s, 0.74f * s); lineTo(0.10f * s, 0.94f * s); close()
                }
                val sh = Path(path).apply { offset(0f, s * 0.03f) }
                c.drawPath(sh, shadow)
                // build 78: thin red outline around the arrow and its white edge
                c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE; color = 0xFFFF1A1A.toInt(); strokeJoin = Paint.Join.ROUND
                    strokeWidth = edge.strokeWidth + s * 0.036f
                })
                c.drawPath(path, p(Paint.Style.FILL, accent))
                c.drawPath(path, edge)
            }
        }
        return bmp
    }
}
