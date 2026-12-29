package com.nova.navigation

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog

/**
 * Build 183: "Maps and trips": one page with every map and trip function as a vertical row with its own icon, and two sub pages
 * (Offline maps and downloads, Trips). The rows open the existing pages; no setting number changes.
 */
abstract class HubBase : NovaActivity() {
    protected lateinit var p: Theme.Pal
    protected lateinit var content: LinearLayout
    protected abstract val pageTitle: String
    protected abstract fun render()

    protected fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        try {
            val dm = resources.displayMetrics
            if (dm.widthPixels > dm.heightPixels * 1.15) {
                val w = (dm.widthPixels * 0.30).toInt().coerceIn((dm.density * 300).toInt(), (dm.density * 460).toInt())
                window.setLayout(w, android.view.WindowManager.LayoutParams.MATCH_PARENT)
                window.setGravity(Gravity.START)
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
        } catch (_: Throwable) {}
        val rootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(p.card); setPadding(dp(8), dp(14), dp(8), dp(14)) }
        bar.addView(NTextView(this).apply { text = "←"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() } })
        bar.addView(NTextView(this).apply { text = T.t(pageTitle); textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        rootCol.addView(bar)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(4), dp(12), dp(16)) }
        val sv = ScrollView(this); sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        rootCol.addView(NTextView(this).apply { text = BuildInfo.footer(context); textSize = 12f; gravity = Gravity.CENTER; setTextColor(p.sub); setPadding(0, dp(8), 0, dp(8)) })
        setContentView(rootCol)
    }

    override fun onResume() { super.onResume(); content.removeAllViews(); try { render() } catch (e: Throwable) { NovaLog.error("SETTINGS", "Hub page failed", e) } }

    protected fun section(t: String) = content.addView(Ui.header(this, p, T.t(t)))

    protected fun hubRow(icon: String, color: String, title: String, sub: String?, go: (() -> Unit)?): View {
        val r = Ui.row(this, p, icon, color, "", T.t(title), sub, go)
        r.getChildAt(1).visibility = View.GONE
        if (go != null) r.addView(NTextView(this).apply { text = "›"; textSize = 24f; setTextColor(p.sub); setPadding(dp(8), 0, 0, 0) })
        return r
    }

    protected fun group(vararg rows: View) {
        val c = Ui.card(this, p)
        Ui.fill(this, p, c, rows.toList())
        content.addView(c, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
    }

    protected fun settings(page: String, focus: String? = null) {
        startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", page).apply { if (focus != null) putExtra("focus", focus) })
    }
    protected fun go(c: Class<*>) = startActivity(Intent(this, c))
}

class MapsTripsActivity : HubBase() {
    override val pageTitle = "Maps and trips"
    override fun render() {
        val pend = PendingDl.items(this)
        val top = pend.maxOfOrNull { it.pct } ?: -1
        section("Map")
        group(
            hubRow("🗺", "#5C6BC0", "Map style and layers", T.t("Base map, satellite, traffic")) { settings("mapbase") },
            hubRow("⬇", "#34A853", "Offline maps and downloads", (if (pend.isEmpty()) T.t("None waiting") else "${pend.size} " + T.t("waiting") + (if (top >= 0) " · $top %" else "")) + " · " + T.t("country maps, routing pack")) { go(OfflineHubActivity::class.java) },
            hubRow("📍", "#26A69A", "Map items", T.t("Cameras, petrol stations, mosques, hospitals…")) { settings("mapitems") }
        )
        section("Trips")
        group(
            hubRow("🛣", "#8E44AD", "Saved routes", SavedRoutes.list(this).size.toString() + " " + T.t("saved") + " · " + T.t("directions kept")) { go(SavedRoutesActivity::class.java) },
            hubRow("🕘", "#3DBE6E", "Trip history and reports", T.t("Records, share, export")) { go(TripsActivity::class.java) },
            hubRow("⏺", "#E53935", "Trip recorder", T.t("What is recorded")) { settings("recorder") },
            hubRow("💾", "#34A853", "Saved trip options and backup", T.t("Map strip with saved trips") + " · " + T.t(if (Prefs.routeMapStrip(this)) "on" else "off")) { go(TripsHubActivity::class.java) }
        )
        section("Automatic")
        group(
            hubRow("🔄", "#5C6BC0", "Updates on Wi-Fi", T.t("Country maps") + " · " + T.t(if (Prefs.novaMapAuto(this)) "on" else "off") + " · " + T.t("route maps") + " " + T.t(if (Prefs.routeMapStrip(this)) "on" else "off")) { settings("mapbase", "3.11") }
        )
    }
}

class OfflineHubActivity : HubBase() {
    override val pageTitle = "Offline maps and downloads"
    override fun render() {
        val pend = PendingDl.items(this)
        val top = pend.maxOfOrNull { it.pct } ?: -1
        val pi = PoiStore.status(this)
        section("Downloads")
        group(
            hubRow("⏳", "#FF8A00", "Waiting", if (pend.isEmpty()) T.t("None. Everything is saved.") else "${pend.size} " + T.t("waiting") + (if (top >= 0) " · $top % " + T.t("highest") else "") + " · " + T.t("tap to see the list with percentages")) { go(DownloadsActivity::class.java) }
        )
        section("Maps and roads")
        group(
            hubRow("🌍", "#34A853", "Country maps", T.t("Choose a map to download") + " · " + NovaTiles.info(this)) { go(NovaMapsActivity::class.java) },
            hubRow("🗂", "#5E35B1", "All downloads", T.t("Every downloaded item on its own line with Remove")) { go(AllDownloadsActivity::class.java) },
            hubRow("🛣", "#1E88E5", "Routing pack (offline roads)", RoutePack.status(this)) { go(DownloadsActivity::class.java) },
            hubRow("📍", "#26A69A", "Map items (services)", if (pi.blocks == 0) T.t("not downloaded yet") else NovaTiles.mb(pi.bytes) + " · ${pi.blocks} " + T.t("blocks")) { go(DownloadsActivity::class.java) }
        )
        section("More")
        group(
            hubRow("🔑", "#8E44AD", "Mapbox keys", T.t("Automatic rotation")) { settings("providers", "17.2") },
            hubRow("📁", "#607D8B", "Folder and space used", "Download/NovaNavigation/Maps") { go(NovaMapsActivity::class.java) },
            hubRow("🗺", "#1EA7E8", "Classic offline maps page", T.t("Areas, delete, update")) { settings("offline") }
        )
    }
}

class TripsHubActivity : HubBase() {
    override val pageTitle = "Trips"
    override fun render() {
        section("Trips")
        group(
            hubRow("🛣", "#8E44AD", "Saved routes", SavedRoutes.list(this).size.toString() + " " + T.t("saved")) { go(SavedRoutesActivity::class.java) },
            hubRow("🕘", "#3DBE6E", "Trip history and reports", T.t("Records, share, export")) { go(TripsActivity::class.java) },
            hubRow("⏺", "#E53935", "Trip recorder", T.t("What is recorded")) { settings("recorder") }
        )
        section("Saved trips")
        val sw = Ui.switchRow(this, p, "💾", "#34A853", "", T.t("Save a map strip with saved trips"), Prefs.routeMapStrip(this)) { Prefs.setRouteMapStrip(this, it) }
        sw.getChildAt(1).visibility = View.GONE
        group(sw)
        val sc = SavedRoutes.stripCount(this)
        group(hubRow("🧹", "#E53935", "Remove all route map strips", "$sc " + T.t("map strips") + " · " + T.t("routes and directions are kept")) {
            AlertDialog.Builder(this).setTitle(T.t("Remove all route map strips") + "?").setMessage(T.t("The map strips of saved routes are deleted from this phone. The routes and their directions stay.")).setNegativeButton(T.t("Cancel"), null)
                .setPositiveButton(T.t("Remove")) { _, _ -> val n = SavedRoutes.removeAllStrips(this); T.toast(this, T.t("Removed") + ": $n", android.widget.Toast.LENGTH_LONG).show(); content.postDelayed({ content.removeAllViews(); render() }, 800) }
                .create().also { d -> d.show(); d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus() }
        })
        content.addView(Ui.note(this, p, T.t("Off: a saved trip keeps its route line and directions only. Download the country map once instead. On: a small map strip is also saved for each trip on Wi-Fi.")))
        section("Share and backup")
        group(hubRow("📤", "#7E57C2", "Share and backup", T.t("Send to phone, save files")) { settings("backup") })
    }
}
