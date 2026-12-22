package com.nova.navigation

import android.graphics.Outline
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager

/** The Settings list as a floating sheet over the driving screen (the trip keeps running behind it). */
class SettingsSheetActivity : SettingsActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            val h = (resources.displayMetrics.heightPixels * 0.72f).toInt()
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, h)
            window.setGravity(Gravity.BOTTOM)
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val r = resources.displayMetrics.density * 22f
            window.decorView.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height + r.toInt(), r) }
            }
            window.decorView.clipToOutline = true
        } catch (e: Throwable) { NovaLog.warn("SETTINGS", "Sheet layout failed: ${e.message}") }
    }
}
