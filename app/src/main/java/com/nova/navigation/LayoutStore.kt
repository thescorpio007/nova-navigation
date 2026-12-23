package com.nova.navigation

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import org.json.JSONObject

/** Build 72: the person's own driving-screen layout (Settings 6.21 Edit layout). Offsets are relative to each element's normal place. */
object LayoutStore {
    class Item(var dx: Float = 0f, var dy: Float = 0f, var scale: Int = 100, var show: Boolean = true, var col: Int = 0, var thick: Int = 6) {
        fun isDefault() = dx == 0f && dy == 0f && scale == 100 && show && col == 0 && thick == 6
    }

    /** id, name, group (the same ids are used by the editor and by the driving screen) */
    val ITEMS = listOf(
        Triple("arrow", "Turn arrow", "Top bar"),
        Triple("signal", "Signal icon", "Top bar"),
        Triple("dist", "Distance", "Top bar"),
        Triple("chips", "Road chip", "Top bar"),
        Triple("street", "Street name", "Top bar"),
        Triple("then", "Then pill", "Top bar"),
        Triple("lane_straight", "Straight lane arrows", "Lane arrows"),
        Triple("lane_turn", "Turn lane arrows", "Lane arrows"),
        Triple("sat", "Satellite badge", "Right buttons"),
        Triple("ai", "AI button", "Right buttons"),
        Triple("zin", "Zoom +", "Right buttons"),
        Triple("zout", "Zoom −", "Right buttons"),
        Triple("items", "Map items", "Right buttons"),
        Triple("compass", "Compass", "Right buttons"),
        Triple("sound", "Sound", "Right buttons"),
        Triple("end", "End trip (X)", "Right buttons"),
        Triple("menu", "Settings menu", "Right buttons"),
        Triple("spd", "Speed chip (your speed)", "Bottom area"),
        Triple("lim", "Speed limit sign", "Bottom area"),
        Triple("ret", "Re-centre / back", "Bottom area"),
        Triple("eta", "Time and distance", "Bottom area"),
        Triple("ovw", "Overview button", "Bottom area")
    )

    @Volatile private var cache: MutableMap<String, Item>? = null

    fun all(c: Context): MutableMap<String, Item> {
        cache?.let { return it }
        val m = HashMap<String, Item>()
        try {
            val t = Prefs.layoutJson(c)
            if (t.isNotEmpty()) {
                val j = JSONObject(t)
                for (k in j.keys()) {
                    val o = j.getJSONObject(k)
                    m[k] = Item(o.optDouble("dx", 0.0).toFloat(), o.optDouble("dy", 0.0).toFloat(), o.optInt("s", 100), o.optBoolean("show", true), o.optInt("col", 0), o.optInt("w", 6))
                }
            }
        } catch (e: Throwable) { NovaLog.warn("LAYOUT", "Saved layout unreadable: ${e.message}") }
        cache = m
        return m
    }

    fun get(c: Context, id: String): Item = all(c).getOrPut(id) { Item() }

    fun lane(c: Context, straight: Boolean): Item = get(c, if (straight) "lane_straight" else "lane_turn")

    fun save(c: Context) {
        val j = JSONObject()
        for ((k, v) in all(c)) if (!v.isDefault()) j.put(k, JSONObject().put("dx", v.dx.toDouble()).put("dy", v.dy.toDouble()).put("s", v.scale).put("show", v.show).put("col", v.col).put("w", v.thick))
        Prefs.setLayoutJson(c, if (j.length() == 0) "" else j.toString())
        NovaLog.info("LAYOUT", "Layout saved: ${j.length()} element(s) changed")
    }

    fun resetCache() { cache = null }

    fun resetAll(c: Context) { cache = HashMap(); Prefs.setLayoutJson(c, "") }

    /** Puts the saved look on a view of the driving screen (or removes it when [on] is false). */
    fun apply(c: Context, id: String, v: View?, on: Boolean = true) {
        if (v == null) return
        val it = get(c, id)
        val d = c.resources.displayMetrics.density
        if (!on || it.isDefault()) {
            v.translationX = 0f; v.translationY = 0f; v.scaleX = 1f; v.scaleY = 1f
            if (v.alpha == 0f && id != "lane_straight") v.alpha = 1f
            return
        }
        v.translationX = it.dx * d; v.translationY = it.dy * d
        v.scaleX = it.scale / 100f; v.scaleY = it.scale / 100f
        v.alpha = if (it.show) 1f else 0f
        if (!it.show) { v.isClickable = false; v.setOnClickListener(null) }
        if (it.col != 0) {
            when {
                v is ArrowView -> v.color = it.col
                v is TextView && id in setOf("dist", "street", "eta", "ovw") -> v.setTextColor(it.col)
                else -> v.backgroundTintList = ColorStateList.valueOf(it.col)
            }
        }
    }
}
