package com.nova.navigation

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Trip history and reports: totals, every trip, share or save the report. */
class TripsActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private var filter = 0   // 0 all, 1 last 30 days, 2 last 7 days

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        val rootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.card)
            setPadding(dp(8), dp(14), dp(8), dp(14))
        }
        bar.addView(NTextView(this).apply {
            text = "←"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() }
        })
        bar.addView(NTextView(this).apply { text = "Trips & reports"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
        rootCol.addView(bar)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(32)) }
        val sv = ScrollView(this)
        sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(rootCol)
        render()
    }

    private fun chip(t: String, on: Boolean, f: () -> Unit) = NTextView(this).apply {
        text = t
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(if (on) android.graphics.Color.BLACK else p.text)
        background = Ui.round(if (on) p.accent else p.chip, dp(18).toFloat())
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setOnClickListener { f() }
    }

    private fun button(t: String, f: () -> Unit) = NTextView(this).apply {
        text = t
        textSize = 16f
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(p.accent)
        background = Ui.round(p.chip, dp(22).toFloat())
        setPadding(dp(12), dp(12), dp(12), dp(12))
        setOnClickListener { f() }
    }

    private fun render() {
        content.removeAllViews()
        val all = Trips.list(this)
        val now = System.currentTimeMillis()
        val days = when (filter) { 1 -> 30; 2 -> 7; else -> 100000 }
        val shown = all.filter { now - it.startedAt <= days * 86_400_000L }
        val counted = if (Prefs.simInTotals(this)) shown else shown.filter { !it.sim }

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(8)) }
        listOf("All", "30 days", "7 days").forEachIndexed { i, t ->
            chips.addView(chip(t, filter == i) { filter = i; render() }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        }
        content.addView(chips)

        val card = Ui.card(this, p)
        card.setPadding(dp(16), dp(14), dp(16), dp(14))
        card.addView(NTextView(this).apply { text = Trips.summary(counted); textSize = 17f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
        if (!Prefs.simInTotals(this)) card.addView(NTextView(this).apply { text = "Simulated drives are listed but not counted (Settings 13.3)."; textSize = 13f; setTextColor(p.sub) })
        content.addView(card)

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, dp(10)) }
        actions.addView(button("Share report") {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Nova Navigation trip report")
                putExtra(Intent.EXTRA_TEXT, Trips.report(this@TripsActivity))
            }
            startActivity(Intent.createChooser(send, "Share report"))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        actions.addView(button("Save files") {
            val ok = DownloadStore.write(this, "Reports", "trips-report.md", Trips.report(this).toByteArray(), "text/markdown") &&
                DownloadStore.write(this, "Reports", "trips.csv", Trips.csv(this).toByteArray(), "text/csv")
            T.toast(this, if (ok) "Saved in Download/NovaNavigation/Reports" else "Could not save the files.", Toast.LENGTH_LONG).show()
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        actions.addView(button("Trip records") { Recorder.openList(this) }, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(actions)

        if (shown.isEmpty()) content.addView(Ui.note(this, p, "No trips here yet. A trip is saved when a drive or simulation ends."))
        val fmt = SimpleDateFormat("EEE d MMM · HH:mm", Locale.US)
        shown.forEach { t ->
            val r = Ui.card(this, p)
            r.setPadding(dp(16), dp(12), dp(16), dp(12))
            r.addView(NTextView(this).apply {
                text = fmt.format(Date(t.startedAt)) + if (t.sim) "   🎬 simulation" else ""
                textSize = 13f; setTextColor(p.sub)
            })
            r.addView(NTextView(this).apply {
                text = "${t.from} → ${t.to}"; textSize = 17f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD); maxLines = 2
            })
            r.addView(NTextView(this).apply {
                text = "${Trips.km(t.distanceM)} · ${Units.hm(t.durationS)} · avg ${String.format(Locale.US, "%.0f", t.avgKmh)} km/h"
                textSize = 15f; setTextColor(p.sub)
            })
            r.setOnClickListener { showDetail(t) }
            content.addView(r, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }

        if (all.isNotEmpty()) content.addView(NTextView(this).apply {
            text = "Clear all trips"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.parseColor("#E5484D"))
            setPadding(dp(8), dp(24), dp(8), dp(8))
            setOnClickListener {
                // Cancel is the default so a mistaken tap cannot erase the history.
                TBuilder(this@TripsActivity)
                    .setTitle("Clear all trips?")
                    .setMessage("This cannot be undone.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Yes, clear") { _, _ -> Trips.clear(this@TripsActivity); render() }
                    .show()
            }
        })
        content.addView(NTextView(this).apply {
            text = BuildInfo.footer(context); textSize = 12f; setTextColor(p.sub); gravity = Gravity.CENTER; setPadding(0, dp(24), 0, 0)
        })
    }

    private fun showDetail(t: Trips.Trip) {
        TBuilder(this)
            .setTitle("Trip")
            .setMessage(Trips.detail(t))
            .setNegativeButton("Review this trip") { _, _ -> TripReview.start(this, t) }
            .setNeutralButton("Delete") { _, _ ->
                TBuilder(this)
                    .setTitle("Delete this trip?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Yes, delete") { _, _ -> Trips.remove(this, t.id); render() }
                    .show()
            }
            .setPositiveButton("Share") { _, _ ->
                val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, Trips.detail(t)) }
                startActivity(Intent.createChooser(send, "Share trip"))
            }
            .show()
    }
}
