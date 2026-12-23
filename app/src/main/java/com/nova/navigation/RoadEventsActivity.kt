package com.nova.navigation

import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import com.mapbox.geojson.Point
import java.util.Locale
import kotlin.concurrent.thread

/** Road events screen (build 79): jams and slow traffic from all providers in one list, with filters per source and type. */
class RoadEventsActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private var busy = false
    private var running = false
    private val auto = object : Runnable {
        override fun run() { if (!running) return; load(); h.postDelayed(this, 60_000) }
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        val rootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.card); setPadding(dp(8), dp(14), dp(8), dp(14))
        }
        bar.addView(NTextView(this).apply {
            text = "←"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() }
        })
        bar.addView(NTextView(this).apply { text = "Road events"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(NTextView(this).apply {
            text = "⟳"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0); setOnClickListener { load() }
        })
        rootCol.addView(bar)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
        val sv = ScrollView(this)
        sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        rootCol.addView(NTextView(this).apply {
            text = BuildInfo.footer(context); textSize = 12f; gravity = Gravity.CENTER; setTextColor(p.sub)
            setPadding(0, dp(8), 0, dp(8))
        })
        setContentView(rootCol)
        render()
    }

    override fun onStart() { super.onStart(); running = true; h.post(auto) }
    override fun onStop() { super.onStop(); running = false; h.removeCallbacks(auto) }

    private fun load() {
        if (busy) return
        busy = true
        val c = applicationContext
        val me = LocationHub.lastLoc?.let { Point.fromLngLat(it.longitude, it.latitude) }
        thread {
            try { RoadEvents.collect(c, me) } catch (_: Throwable) {}
            h.post { busy = false; if (running) render(); RoadEventsMap.changed() }
        }
        render()
    }

    private fun chip(label: String, on: Boolean, f: () -> Unit) = NTextView(this).apply {
        text = (if (on) "✓ " else "") + label; textSize = 14f
        setTextColor(if (on) 0xFFFFFFFF.toInt() else p.text)
        background = Ui.round(if (on) 0xFF1E88E5.toInt() else p.card, dp(16).toFloat())
        setPadding(dp(12), dp(7), dp(12), dp(7))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) }
        setOnClickListener { f() }
    }

    private fun switchRow(label: String, sub: String, on: Boolean, f: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(6), dp(4), dp(6))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(NTextView(context).apply { text = label; textSize = 15f; setTextColor(p.text) })
            if (sub.isNotEmpty()) addView(NTextView(context).apply { text = sub; textSize = 12f; setTextColor(p.sub) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(Switch(context).apply { isChecked = on; setOnCheckedChangeListener { _, v -> f(v) } })
    }

    private fun render() {
        content.removeAllViews()
        val r = RoadEvents.last
        // filters: sources, then types
        fun row(items: List<android.view.View>) = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; items.forEach { addView(it) } })
            setPadding(0, dp(4), 0, dp(4))
        }
        content.addView(row(RoadEvents.sourcesAll.map { s -> chip(s, Prefs.reFilterOn(this, "s_$s")) { Prefs.setReFilterOn(this, "s_$s", !Prefs.reFilterOn(this, "s_$s")); RoadEventsMap.changed(); render() } }))
        content.addView(row(RoadEvents.typesAll.map { t -> chip(RoadEvents.typeEmoji(t) + " " + T.t(RoadEvents.typeTitle(t)), Prefs.reFilterOn(this, "t_$t")) { Prefs.setReFilterOn(this, "t_$t", !Prefs.reFilterOn(this, "t_$t")); RoadEventsMap.changed(); render() } }))
        val opts = Ui.card(this, p).apply { setPadding(dp(12), dp(4), dp(12), dp(4)) }
        opts.addView(switchRow(T.t("Show on the map"), T.t("Only what is ticked above"), Prefs.reMapOn(this)) { Prefs.setReMapOn(this, it); RoadEventsMap.changed() })
        opts.addView(switchRow(T.t("Same event from several providers"), T.t(if (Prefs.reMerge(this)) "Merged into one row with both sources" else "Shown separately, one row per provider"), Prefs.reMerge(this)) {
            Prefs.setReMerge(this, it); load()
        })
        content.addView(opts)
        if (busy) content.addView(NTextView(this).apply { text = "Looking for traffic problems…"; textSize = 14f; setTextColor(p.sub); setPadding(dp(8), dp(6), dp(8), dp(6)) })
        if (r == null) {
            if (!busy) content.addView(NTextView(this).apply { text = "Tap ⟳ to look for traffic problems."; textSize = 15f; setTextColor(p.sub); setPadding(dp(8), dp(10), dp(8), dp(10)) })
            return
        }
        val list = RoadEvents.filtered(this, r)
        content.addView(NTextView(this).apply {
            text = T.t(if (RoadEvents.engine != null) "Sorted by distance ahead on your route" else "Sorted by distance from you")
            textSize = 12f; setTextColor(p.sub); setPadding(dp(8), dp(8), dp(8), dp(2))
        })
        if (list.isEmpty()) content.addView(NTextView(this).apply { text = "No jams or slow traffic found."; textSize = 16f; setTextColor(p.text); setPadding(dp(8), dp(10), dp(8), dp(10)) })
        for (e in list) {
            val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
            val dist = e.aheadM?.let { Units.distance(it) + " " + T.t("ahead") } ?: (Units.distance(e.distM) + " " + T.t("from you"))
            c.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(NTextView(context).apply { text = RoadEvents.typeEmoji(e.type) + " " + T.t(RoadEvents.typeTitle(e.type)) + (if (e.road.isNotEmpty()) " · " + e.road else ""); textSize = 15f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(NTextView(context).apply { text = dist; textSize = 14f; setTextColor(p.text); gravity = Gravity.END })
            })
            val bits = ArrayList<String>()
            if (e.delayS >= 30) bits.add("+" + String.format(Locale.US, "%.0f", e.delayS / 60.0).let { if (it == "0") "1" else it } + " " + T.t("min"))
            if (e.lengthM >= 50) bits.add(Units.distance(e.lengthM))
            bits.add(e.sources.joinToString(" + "))
            c.addView(NTextView(this).apply { text = bits.joinToString(" · "); textSize = 13f; setTextColor(p.sub); setPadding(0, dp(3), 0, 0) })
            content.addView(c)
        }
        for (n in r.notes) content.addView(NTextView(this).apply { text = n; textSize = 12f; setTextColor(p.sub); setPadding(dp(8), dp(1), dp(8), dp(1)) })
        content.addView(NTextView(this).apply {
            text = "Sources: TomTom incidents, and the traffic colours of the route you are driving (Mapbox or Google). Waze data is not available. Coverage depends on the country."
            textSize = 12f; setTextColor(p.sub); setPadding(dp(8), dp(10), dp(8), dp(4))
        })
    }
}
