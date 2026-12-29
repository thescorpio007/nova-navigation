package com.nova.navigation

import androidx.appcompat.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Build 188: every downloaded item on its own line, grouped by type (country maps, other maps, route strips, previous versions,
 * routing packs, map items, trip copy, backups and updates) with size, date, folder and a Remove button (always asks first, Cancel is the default).
 */
class AllDownloadsActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private val dft = SimpleDateFormat("d MMM yyyy HH:mm", Locale.US)

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun toast(t: String) = T.toast(this, t, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        val rootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(p.card); setPadding(dp(8), dp(14), dp(8), dp(14)) }
        bar.addView(NTextView(this).apply { text = "←"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() } })
        bar.addView(NTextView(this).apply { text = T.t("All downloads"); textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        rootCol.addView(bar)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
        val sv = ScrollView(this); sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        rootCol.addView(NTextView(this).apply { text = BuildInfo.footer(context); textSize = 12f; gravity = Gravity.CENTER; setTextColor(p.sub); setPadding(0, dp(8), 0, dp(8)) })
        setContentView(rootCol)
    }

    override fun onResume() { super.onResume(); render() }

    private fun confirm(title: String, msg: String, yes: String, go: () -> Unit) {
        val d = TBuilder(this).setTitle(title).setMessage(msg).setNegativeButton("Cancel", null).setPositiveButton(yes) { _, _ -> go() }.create()
        d.show(); d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }

    private fun head(t: String) = content.addView(Ui.header(this, p, t))

    private fun item(title: String, sub: String, remove: (() -> Unit)?, what: String = title) {
        val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(10), dp(10)) }
        content.addView(c)
        c.addView(NTextView(this).apply { text = title; textSize = 15f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
        c.addView(NTextView(this).apply { text = sub; textSize = 12f; setTextColor(p.sub); setPadding(0, dp(2), 0, 0) })
        if (remove != null) c.addView(NTextView(this).apply {
            text = "✕ " + T.t("Remove"); textSize = 14f; setTextColor(0xFFE53935.toInt()); setPadding(dp(4), dp(10), dp(10), dp(6))
            setOnClickListener { confirm(T.t("Remove this download?"), what + "\n" + T.t("It is deleted from this phone and from Download/NovaNavigation. You can download it again later."), T.t("Remove")) { remove(); render() } }
        })
    }

    private fun render() {
        content.removeAllViews()
        var count = 0; var total = 0L
        fun add(bytes: Long) { count++; total += bytes }

        val maps = try { NovaTiles.list(this) } catch (_: Throwable) { emptyList() }
        val countries = maps.filter { it.kind == "country" }
        val others = maps.filter { it.kind != "country" && it.kind != "route" }
        val strips = maps.filter { it.kind == "route" }

        head(T.t("Country maps"))
        if (countries.isEmpty()) none()
        for (m in countries) { add(m.bytes); item(CountryNames.display(this, m.name), NovaTiles.mb(m.bytes) + " · " + dft.format(Date(m.updated)) + " · Maps", { NovaTiles.delete(this, m) }) }

        head(T.t("Previous versions"))
        val prev = (DownloadStore.folder("Maps/Previous").listFiles() ?: emptyArray()).filter { it.name.endsWith(".novamap") }.sortedByDescending { DownloadStore.stampOf(it) }
        if (prev.isEmpty()) none()
        for (f in prev) {
            add(f.length())
            val label = NovaTiles.readInfo(f)?.name?.let { CountryNames.display(this, it) } ?: f.name
            item(label, NovaTiles.mb(f.length()) + " · " + dft.format(Date(DownloadStore.stampOf(f))) + " · Maps/Previous", { DownloadStore.delete(this, "Maps/Previous", f.name) }, label)
        }

        head(T.t("Routing packs"))
        val packs = RoutePack.installed(this)
        if (packs.isEmpty()) none()
        for (k in packs) { add(k.file.length()); item(CountryNames.packLabel(k.name), NovaTiles.mb(k.file.length()) + " · " + k.built + " · RoutingPacks", { RoutePack.remove(this, k.id) }, CountryNames.packLabel(k.name)) }

        head(T.t("Map items (services)"))
        val pi = PoiStore.status(this)
        if (pi.blocks == 0) none()
        else { add(pi.bytes); item(T.t("Map items") + " · ${pi.blocks} " + T.t("blocks"), NovaTiles.mb(pi.bytes) + " · " + dft.format(Date(pi.updated)) + " · MapItems", { PoiStore.delete(this); DownloadStore.delete(this, "MapItems", "map-items.zip") }, T.t("Map items")) }

        if (others.isNotEmpty()) {
            head(T.t("Other maps"))
            for (m in others) { add(m.bytes); item(CountryNames.display(this, m.name), NovaTiles.mb(m.bytes) + " · " + dft.format(Date(m.updated)) + " · Maps", { NovaTiles.delete(this, m) }) }
        }
        if (strips.isNotEmpty()) {
            head(T.t("Route map strips"))
            for (m in strips) { add(m.bytes); item(CountryNames.display(this, m.name), NovaTiles.mb(m.bytes) + " · " + dft.format(Date(m.updated)) + " · Maps", { NovaTiles.delete(this, m) }) }
        }

        head(T.t("Trips"))
        val tf = File(filesDir, "trips.json")
        if (!tf.exists() || tf.length() == 0L) none()
        else { add(tf.length()); item(T.t("Trip history"), NovaTiles.mb(tf.length()).let { if (tf.length() < 1000) "${tf.length()} B" else it } + " · " + dft.format(Date(tf.lastModified())) + " · Trips", null) }

        for ((sub, title) in listOf("Backups" to "Backups", "Updates" to "Update files")) {
            val fs = (DownloadStore.folder(sub).listFiles() ?: emptyArray()).filter { it.isFile }.sortedByDescending { it.lastModified() }
            if (fs.isEmpty()) continue
            head(T.t(title))
            for (f in fs) { add(f.length()); item(f.name, NovaTiles.mb(f.length()) + " · " + dft.format(Date(f.lastModified())) + " · $sub", { DownloadStore.delete(this, sub, f.name) }, f.name) }
        }

        content.addView(NTextView(this).apply {
            text = T.t("Total") + ": $count · " + NovaTiles.mb(total) + " · " + T.t("Mapbox areas (normal app) are in the offline maps page.")
            textSize = 12f; setTextColor(p.sub); setPadding(dp(4), dp(10), dp(4), dp(4))
        })
    }

    private fun none() = content.addView(NTextView(this).apply { text = T.t("None."); textSize = 14f; setTextColor(p.sub); setPadding(dp(8), dp(4), dp(8), dp(8)) })
}
