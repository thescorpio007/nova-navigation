package com.nova.navigation

import androidx.appcompat.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * Build 179 (Settings 10.23): one page for every download. Waiting downloads with their percentage (refreshed by itself),
 * Continue / Remove for each one, a button for the highest, and what can be downloaded: the routing pack of any country,
 * the map items (services) and the Nova country maps.
 */
class DownloadsActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { render(); h.postDelayed(this, 3000) } }

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun toast(t: String) = T.toast(this, t, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        val rootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(p.card); setPadding(dp(8), dp(14), dp(8), dp(14)) }
        bar.addView(NTextView(this).apply { text = "←"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() } })
        bar.addView(NTextView(this).apply { text = "10.23 · " + T.t("Downloads"); textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        rootCol.addView(bar)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
        val sv = ScrollView(this); sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        rootCol.addView(NTextView(this).apply { text = BuildInfo.footer(context); textSize = 12f; gravity = Gravity.CENTER; setTextColor(p.sub); setPadding(0, dp(8), 0, dp(8)) })
        setContentView(rootCol)
    }

    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { super.onPause(); h.removeCallbacks(tick) }

    private fun confirm(title: String, msg: String, yes: String, go: () -> Unit) {
        val d = TBuilder(this).setTitle(title).setMessage(msg).setNegativeButton("Cancel", null).setPositiveButton(yes) { _, _ -> go() }.create()
        d.show(); d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }

    private fun card(): LinearLayout { val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(10), dp(10)) }; content.addView(c); return c }
    private fun line(c: LinearLayout, t: String, size: Float = 12f, bold: Boolean = false) = c.addView(NTextView(this).apply { text = t; textSize = size; setTextColor(if (bold) p.text else p.sub); if (bold) setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(2), 0, 0) })
    private fun btn(c: LinearLayout, t: String, f: () -> Unit) = c.addView(NTextView(this).apply { text = t; textSize = 14f; setTextColor(0xFF1E88E5.toInt()); setPadding(dp(4), dp(10), dp(10), dp(6)); setOnClickListener { f() } })
    private fun head(t: String) = content.addView(Ui.header(this, p, t))

    private fun render() {
        val sy = (content.parent as? ScrollView)?.scrollY ?: 0
        content.removeAllViews()
        val wifi = UpdateFlow.onWifi(this)
        val pend = PendingDl.items(this)
        head(T.t("Waiting") + " (${pend.size})")
        if (pend.isEmpty()) line(card(), T.t("None. Everything is saved."), 14f)
        for (d in pend) {
            val c = card()
            line(c, (if (d.pct >= 0) "${d.pct} %  " else "") + CountryNames.display(this, d.name), 15f, true)
            c.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = d.pct.coerceAtLeast(0) }, LinearLayout.LayoutParams(-1, dp(10)).apply { topMargin = dp(6); bottomMargin = dp(4) })
            line(c, d.detail + (if (RoutePack.busy && d.type == "pack") " · " + T.t("downloading") else ""))
            c.setOnClickListener { itemMenu(d) }
        }
        if (pend.isNotEmpty()) {
            val top = pend.first()
            btn(card(), "⏯ " + T.t("Continue the highest") + (if (top.pct >= 0) " (${top.pct} %)" else "")) {
                confirm(T.t("Continue") + " " + CountryNames.display(this, top.name) + (if (top.pct >= 0) " (${top.pct} %)" else "") + "?", T.t("It has the highest percentage. The others follow by themselves. Wi-Fi is needed."), T.t("Continue")) { PendingDl.resumeAsync(this, top.key); toast(T.t("Continuing in the background.")) }
            }
            if (!wifi) line(card(), T.t("No Wi-Fi now: they continue when Wi-Fi is back."))
            val routeMaps = pend.filter { it.name.startsWith("Route ") }
            if (routeMaps.isNotEmpty()) btn(card(), "🧹 " + T.t("Remove all unfinished route maps") + " (${routeMaps.size})") {
                confirm(T.t("Remove all unfinished route maps") + "?", T.t("The part already downloaded is deleted. You can download it again later."), T.t("Remove")) { for (d in routeMaps) PendingDl.discard(this, d.key); render() }
            }
        }
        btn(card(), "🗂 " + T.t("All downloads (every item, with Remove)")) { startActivity(Intent(this, AllDownloadsActivity::class.java)) }
        head(T.t("Available to download"))
        val rp = card()
        line(rp, T.t("Routing pack (offline roads)"), 15f, true)
        line(rp, RoutePack.status(this))
        line(rp, T.t("Real road shapes, one-way streets, banned turns and a streets and places list for offline routes and search. Built monthly from OpenStreetMap."))
        btn(rp, "🌍 " + T.t("Choose a country")) { chooseCountry() }
        btn(rp, "⟳ " + T.t("Update the saved packs")) { confirm(T.t("Download or update the routing pack now?"), T.t("Wi-Fi is needed (about 45 MB for the Emirates)."), T.t("Download")) { RoutePack.runNow(this) { r -> runOnUiThread { toast(r ?: T.t("Routing pack saved.")) } }; toast(T.t("Started in the background.")) } }
        val pi = PoiStore.status(this)
        val pc = card()
        line(pc, T.t("Map items (services)"), 15f, true)
        line(pc, if (pi.blocks == 0) T.t("not downloaded yet") else NovaTiles.mb(pi.bytes) + " · ${pi.blocks} " + T.t("blocks"))
        line(pc, T.t("Speed cameras, petrol stations, mosques, hospitals, supermarkets, garages and more"))
        btn(pc, "⟳ " + T.t("Download or update now")) { confirm(T.t("Download the map items now?"), T.t("Wi-Fi is needed. It can take several minutes for a country."), T.t("Download")) { PoiStore.runAsync(this, true) { r -> runOnUiThread { toast(r ?: T.t("Map items saved.")) } }; toast(T.t("Started in the background.")) } }
        val nc = card()
        line(nc, T.t("Nova offline maps"), 15f, true)
        line(nc, T.t("Drawn maps of an area, a city or a whole country."))
        btn(nc, "🗺 " + T.t("Choose a map to download")) { startActivity(Intent(this, NovaMapsActivity::class.java)) }
        (content.parent as? ScrollView)?.post { (content.parent as? ScrollView)?.scrollTo(0, sy) }
    }

    private fun itemMenu(d: PendingDl.Item) {
        val opts = arrayOf(T.t("Continue this one"), T.t("Remove it from the list"))
        TBuilder(this).setTitle(CountryNames.display(this, d.name) + (if (d.pct >= 0) " (${d.pct} %)" else "")).setItems(opts) { _, which ->
            if (which == 0) confirm(T.t("Continue") + " " + CountryNames.display(this, d.name) + "?", T.t("Wi-Fi is needed. A notification shows the progress."), T.t("Continue")) { PendingDl.resumeAsync(this, d.key); toast(T.t("Continuing in the background.")) }
            else confirm(T.t("Remove") + " " + CountryNames.display(this, d.name) + "?", T.t("The part already downloaded is deleted. You can download it again later."), T.t("Remove")) { PendingDl.discard(this, d.key); render() }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun chooseCountry() {
        toast(T.t("Loading the list…"))
        thread {
            val idx = RoutePack.fetchIndex()
            runOnUiThread {
                if (idx == null || idx.isEmpty()) { toast(T.t("The routing pack list is not available now. Check the internet.")); return@runOnUiThread }
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
                val q = EditText(this).apply { hint = T.t("Type a country"); setSingleLine(true) }
                val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val sv = ScrollView(this); sv.addView(list)
                box.addView(q); box.addView(sv, LinearLayout.LayoutParams(-1, dp(360)))
                var dlg: AlertDialog? = null
                val have = RoutePack.installed(this).map { it.id }.toSet()
                fun fill(f: String) {
                    list.removeAllViews()
                    val l = idx.filter { f.isBlank() || it.name.contains(f.trim(), true) }.sortedBy { it.name }
                    if (l.isEmpty()) list.addView(NTextView(this).apply { text = T.t("None."); textSize = 14f; setPadding(0, dp(8), 0, dp(8)) })
                    for (i in l) list.addView(NTextView(this).apply {
                        text = CountryNames.packLabel(i.name) + " · " + NovaTiles.mb(i.bytes) + (if (i.id in have) "  ✓" else ""); textSize = 16f; setPadding(0, dp(12), 0, dp(12))
                        setOnClickListener {
                            dlg?.dismiss()
                            confirm(T.t("Download the routing pack of") + " " + CountryNames.packLabel(i.name) + "?", NovaTiles.mb(i.bytes) + ". " + T.t("Wi-Fi is needed. A notification shows the progress."), T.t("Download")) {
                                RoutePack.downloadAsync(this@DownloadsActivity, i.id) { r -> runOnUiThread { toast(r ?: (T.t("Routing pack saved") + ": " + CountryNames.packLabel(i.name))) } }
                                toast(T.t("Started in the background."))
                            }
                        }
                    })
                }
                fill("")
                q.addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(s: Editable?) { fill(s?.toString() ?: "") }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
                val d2 = TBuilder(this).setTitle(T.t("Routing pack of a country")).setView(box).setNegativeButton("Cancel", null).create()
                dlg = d2
                d2.show()
            }
        }
    }
}
