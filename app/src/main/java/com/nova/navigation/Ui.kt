package com.nova.navigation

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat

/** Rows, cards and shapes shared by the main screen and Settings. */
object Ui {
    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    fun round(color: Int, radiusPx: Float, strokeColor: Int? = null, strokePx: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx
            if (strokeColor != null) setStroke(strokePx, strokeColor)
        }

    fun topRound(color: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadii = floatArrayOf(radiusPx, radiusPx, radiusPx, radiusPx, 0f, 0f, 0f, 0f)
        }

    fun iconCircle(c: Context, emoji: String, colorHex: String, size: Int = 40): TextView = NTextView(c).apply {
        text = emoji
        textSize = 19f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor(colorHex)) }
        layoutParams = LinearLayout.LayoutParams(dp(c, size), dp(c, size)).apply { marginEnd = dp(c, 14) }
    }

    fun card(c: Context, p: Theme.Pal): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = round(p.card, dp(c, 14).toFloat())
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(c, 6), 0, dp(c, 6)) }
    }

    /** Build 206: a small round close button drawn by code (no font needed), for sheets and panels that have no Back button. The touch area is 44 dp. */
    fun closeX(c: Context, p: Theme.Pal, tap: () -> Unit): View = object : View(c) {
        private val ring = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.FILL; color = p.chip }
        private val edge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; color = p.line; strokeWidth = dp(c, 1).toFloat() }
        private val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE; color = p.text; strokeWidth = dp(c, 2).toFloat(); strokeCap = android.graphics.Paint.Cap.ROUND }
        override fun onDraw(cv: android.graphics.Canvas) {
            val cx = width / 2f; val cy = height / 2f; val r = dp(c, 15).toFloat(); val a = dp(c, 5).toFloat()
            cv.drawCircle(cx, cy, r, ring); cv.drawCircle(cx, cy, r, edge)
            cv.drawLine(cx - a, cy - a, cx + a, cy + a, line); cv.drawLine(cx - a, cy + a, cx + a, cy - a, line)
        }
    }.apply {
        isFocusable = false; isClickable = true
        contentDescription = T.t("Close")
        setOnClickListener { tap() }
    }

    fun header(c: Context, p: Theme.Pal, t: String) = NTextView(c).apply {
        tag = "hdr"
        text = t
        textSize = 14f
        setTextColor(p.sub)
        setPadding(dp(c, 8), dp(c, 18), 0, dp(c, 4))
    }

    fun divider(c: Context, p: Theme.Pal) = View(c).apply {
        setBackgroundColor(p.line)
        layoutParams = LinearLayout.LayoutParams(-1, 1).apply { marginStart = dp(c, 70) }
    }

    /** Adds rows to a card with thin dividers between them. */
    fun fill(c: Context, p: Theme.Pal, card: LinearLayout, rows: List<View>) {
        rows.forEachIndexed { i, r ->
            if (i > 0) card.addView(divider(c, p))
            card.addView(r)
        }
    }

    /** One row: coloured round icon, small Nova number, title, optional grey value under it. */
    fun row(
        c: Context, p: Theme.Pal, icon: String, color: String, num: String, title: String,
        sub: String? = null, onClick: (() -> Unit)? = null
    ): LinearLayout {
        val r = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12))
            minimumHeight = dp(c, 64)
            tag = null
        }
        r.addView(iconCircle(c, icon, color))
        r.addView(NTextView(c).apply {
            text = num
            textSize = 12f
            setTextColor(p.sub)
            minWidth = dp(c, 34)
        })
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        col.addView(NTextView(c).apply { text = title; textSize = 17f; setTextColor(p.text) })
        val subTv = NTextView(c).apply {
            textSize = 14f
            setTextColor(p.sub)
            visibility = if (sub == null) View.GONE else View.VISIBLE
            text = sub ?: ""
        }
        col.addView(subTv)
        r.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        r.tag = subTv
        if (onClick != null) {
            r.isClickable = true
            r.setOnClickListener { onClick() }
        }
        return r
    }

    fun setSub(row: View, t: String) {
        (row.tag as? TextView)?.apply { text = t; visibility = View.VISIBLE }
    }

    fun switchRow(
        c: Context, p: Theme.Pal, icon: String, color: String, num: String, title: String,
        checked: Boolean, onChange: (Boolean) -> Unit
    ): LinearLayout {
        val r = row(c, p, icon, color, num, title)
        val sw = SwitchCompat(c).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        r.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        r.isClickable = true
        r.setOnClickListener { sw.toggle() }
        return r
    }

    fun note(c: Context, p: Theme.Pal, t: String) = NTextView(c).apply {
        text = t
        textSize = 13f
        setTextColor(p.sub)
        setPadding(dp(c, 8), dp(c, 6), dp(c, 8), dp(c, 6))
    }
}
