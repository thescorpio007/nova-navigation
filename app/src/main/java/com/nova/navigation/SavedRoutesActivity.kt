package com.nova.navigation

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Saved routes (build 84, Settings 5.13): tap to drive one (works with no data); the red cross deletes it after a Yes / No question. */
class SavedRoutesActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout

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
        bar.addView(NTextView(this).apply { text = "Saved routes"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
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
    }

    override fun onStart() { super.onStart(); render() }

    private fun render() {
        content.removeAllViews()
        content.addView(NTextView(this).apply {
            text = "Routes you started and your usual routes, saved while on Wi-Fi with the map 2 km each side. Tap one to drive it, with or without data. With no data Nova cannot find a new road: it only shows the way back to the route."
            textSize = 13f; setTextColor(p.sub); setPadding(dp(4), dp(2), dp(4), dp(6))
        })
        val list = SavedRoutes.list(this)
        if (list.isEmpty()) content.addView(NTextView(this).apply { text = "No saved routes yet."; textSize = 16f; setTextColor(p.text); setPadding(dp(8), dp(10), dp(8), dp(10)) })
        val df = SimpleDateFormat("d MMM yyyy HH:mm", Locale.US)
        for (sr in list) {
            val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(8), dp(10)) }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(NTextView(this).apply { text = sr.title(); textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
            col.addView(NTextView(this).apply {
                text = (if (sr.kind == "mine") T.t("To") + " " + sr.destName + " · " else "") + T.t("From") + " " + sr.fromName.ifEmpty { "–" } + " · " + String.format(Locale.US, "%.1f km", sr.distM / 1000.0) + " · " + Math.round(sr.durS / 60.0) + " min"
                textSize = 12f; setTextColor(p.sub)
            })
            col.addView(NTextView(this).apply {
                text = T.t(if (sr.kind == "usual") "Usual route" else if (sr.kind == "mine") "Saved by you" else "Started route") + " · " + T.t("saved") + " " + df.format(Date(sr.created)) + " · " +
                    T.t(if (SavedRoutes.mapReady(context, sr)) "map saved" else "no map saved")
                textSize = 12f; setTextColor(p.sub)
            })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(NTextView(this).apply {
                text = "✕"; textSize = 20f; setTextColor(0xFFE53935.toInt()); gravity = Gravity.CENTER; setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { askDelete(Pick(sr.id, sr.title())) }
            })
            c.addView(row)
            c.setOnClickListener { SavedRoutes.pendingStart = sr.id; finish() }
            c.setOnLongClickListener { askDelete(Pick(sr.id, sr.title())); true }
            content.addView(c)
        }
    }

    private class Pick(val id: String, val name: String)

    private fun askDelete(x: Pick) {
        TBuilder(this).setTitle("Delete this saved route?")
            .setMessage(x.name + ": " + T.t("the route and its saved map are deleted from this phone."))
            .setNegativeButton("No", null)
            .setPositiveButton("Yes") { _, _ -> SavedRoutes.delete(this, x.id); render() }
            .show()
    }
}
