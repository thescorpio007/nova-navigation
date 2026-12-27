package com.nova.navigation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Build 145: every Nova notice (what used to be a pop-up toast over the bottom bar) is shown in a thin strip at the very
 * bottom edge of the screen, one at a time, a few seconds each. The strip takes no touches: the map, the bottom bar and the
 * driving screen stay fully usable under and above it.
 */
class NovaNotice(private val c: Context, private val text: CharSequence, private val duration: Int) {
    fun show() { Notices.post(c, text, duration) }
}

object Notices {
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Pair<CharSequence, Long>>()
    private var bar: TextView? = null
    private var hostAct: Activity? = null
    private var showing = false
    private var current: CharSequence? = null
    private val advance = Runnable { next() }

    private fun activityOf(c: Context): Activity? {
        var x: Context? = c
        var n = 0
        while (x != null && n < 8) {
            if (x is Activity) return x
            x = (x as? ContextWrapper)?.baseContext
            n++
        }
        return null
    }

    fun post(c: Context, text: CharSequence, duration: Int) {
        main.post {
            val a = activityOf(c)
            if (a == null || a.isFinishing) {
                try { Toast.makeText(c, text, duration).show() } catch (_: Throwable) {}
            } else if (text != current && queue.none { it.first == text }) {
                while (queue.size >= 3) queue.removeFirst()
                queue.addLast(Pair(text, if (duration == Toast.LENGTH_LONG) 3500L else 2500L))
                hostAct = a
                if (!showing) next()
            }
        }
    }

    private fun next() {
        val item = queue.removeFirstOrNull()
        val a = hostAct
        if (item == null || a == null || a.isFinishing) {
            showing = false
            current = null
            removeBar()
            return
        }
        showing = true
        current = item.first
        try {
            val v = ensureBar(a)
            v.text = item.first
            v.visibility = View.VISIBLE
        } catch (e: Throwable) {
            NovaLog.warn("NOTICE", "Notice strip failed: ${e.message}")
        }
        main.removeCallbacks(advance)
        main.postDelayed(advance, item.second)
    }

    private fun ensureBar(a: Activity): TextView {
        val old = bar
        if (old != null && old.context === a && old.parent != null) return old
        removeBar()
        val d = a.resources.displayMetrics.density
        val tv = TextView(a)
        tv.textSize = 11f
        tv.setTextColor(Color.WHITE)
        tv.setBackgroundColor(0xE62D2D2D.toInt())
        tv.gravity = Gravity.CENTER
        tv.maxLines = 2
        tv.ellipsize = TextUtils.TruncateAt.END
        tv.isClickable = false
        tv.isFocusable = false
        tv.setPadding((8 * d).toInt(), (3 * d).toInt(), (8 * d).toInt(), (3 * d).toInt())
        tv.elevation = 100 * d
        val host = a.findViewById<ViewGroup>(android.R.id.content)
        host.addView(tv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        bar = tv
        return tv
    }

    private fun removeBar() {
        val b = bar ?: return
        try { (b.parent as? ViewGroup)?.removeView(b) } catch (_: Throwable) {}
        bar = null
    }
}
