package com.nova.navigation

import android.app.AlertDialog
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.cos

/** Nova offline maps (build 126, Settings 2.10): download a map around you, around a place, or for a city or country; list, update, copy and delete them. */
class NovaMapsActivity : NovaActivity() {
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
        bar.addView(NTextView(this).apply { text = "Nova offline maps"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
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
        if (savedInstanceState == null && intent.getBooleanExtra("country", false)) content.post { countryDownload() }
    }

    /** Build 205, Settings 10.1: a whole country with Nova's own download (no Mapbox key); its routing pack and map items follow (Settings 10.3). */
    private fun countryDownload() {
        val et = EditText(this).apply {
            hint = T.t("Country (for example Oman, UAE, Tunisia, Saudi)"); inputType = InputType.TYPE_CLASS_TEXT; setSingleLine(true)
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        TBuilder(this).setTitle("Download a country").setView(et)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Search") { _, _ ->
                val q = et.text.toString().trim()
                if (q.length < 2) return@setPositiveButton
                val wait = TBuilder(this).setTitle("Searching…").setMessage("Reading the border").setCancelable(false).show()
                OfflineMaps.searchCountry(q, T.cur) { list, err ->
                    runOnUiThread {
                        try { wait.dismiss() } catch (_: Throwable) {}
                        if (isFinishing) return@runOnUiThread
                        if (err != null) { toast(err); return@runOnUiThread }
                        if (list.isEmpty()) { toast(T.t("No country found.")); return@runOnUiThread }
                        TBuilder(this).setTitle("Choose the country")
                            .setItems(list.map { it.name }.toTypedArray()) { _, i ->
                                val ct = list[i]
                                val iso = CountryGuard.named(ct.name)
                                start(if (iso != null) CountryNames.name(iso) else ct.name, "country", ct.w, ct.s, ct.e, ct.n, 14)
                            }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            }.show()
    }

    override fun onStart() { super.onStart(); render() }

    private fun toast(t: String) = T.toast(this, t, Toast.LENGTH_LONG).show()

    private fun action(icon: String, title: String, sub: String, onClick: () -> Unit) {
        val r = Ui.row(this, p, icon, "#5C6BC0", "", title, sub, onClick)
        val card = Ui.card(this, p)
        card.addView(r)
        content.addView(card)
    }

    private fun render() {
        content.removeAllViews()
        content.addView(NTextView(this).apply {
            text = "Maps drawn by Nova itself from the free OpenStreetMap data (Protomaps). They are stored on this phone and have no tile limit. Mapbox stays the online map: with no internet, Nova shows its own map wherever a saved map covers you. Routing and search still need internet."
            textSize = 13f; setTextColor(p.sub); setPadding(dp(4), dp(2), dp(4), dp(6))
        })
        summarySections()
        action("🌍", T.t("Download a country"), T.t("Search a country: map, routing pack and map items")) { countryDownload() }
        action("📍", T.t("Around me"), T.t("A map around your position (10, 25 or 50 km each side)")) { aroundMe() }
        action("🔎", T.t("Search a place or a country"), T.t("A city, a region or a whole country")) { searchDialog() }
        action("📦", T.t("Send a country bundle"), T.t("Routing pack, country map and map items to a trusted phone over Wi-Fi")) { sendBundleFlow() }
        action("⭐", T.t("Around a saved or recent place"), T.t("Home, Work, favourites and recent destinations")) { aroundSaved() }
        val sw = Ui.switchRow(this, p, "🔄", "#5C6BC0", "3.11", "Update the maps by themselves on Wi-Fi", Prefs.novaMapAuto(this)) { Prefs.setNovaMapAuto(this, it) }
        val swCard = Ui.card(this, p); swCard.addView(sw); content.addView(swCard)
        content.addView(NTextView(this).apply {
            text = "A map older than 7 days is refreshed when the phone is on Wi-Fi (never on mobile data). The old file stays in use until the new one is complete."
            textSize = 12f; setTextColor(p.sub); setPadding(dp(8), dp(0), dp(8), dp(6))
        })
        content.addView(Ui.header(this, p, T.t("Saved maps")))
        val maps = NovaTiles.list(this)
        if (maps.isEmpty()) content.addView(NTextView(this).apply { text = "No map downloaded yet."; textSize = 16f; setTextColor(p.text); setPadding(dp(8), dp(10), dp(8), dp(10)) })
        val dft = SimpleDateFormat("d MMM yyyy HH:mm", Locale.US)
        for (m in maps) {
            val card = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(10), dp(10)) }
            card.addView(NTextView(this).apply { text = CountryNames.display(this@NovaMapsActivity, m.name); textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
            val age = (System.currentTimeMillis() - m.updated) / (24L * 3600 * 1000)
            card.addView(NTextView(this).apply {
                text = NovaTiles.mb(m.bytes) + " · " + T.t("saved") + " " + dft.format(Date(m.updated)) + " · " + age + " " + T.t("days old") + " · " + T.t(NovaTiles.detail(m)) + " (z" + m.maxz + ")"
                textSize = 12f; setTextColor(p.sub)
            })
            val left = 7L - age
            card.addView(NTextView(this).apply {
                text = T.t("Next update") + ": " + (if (!Prefs.novaMapAuto(context)) T.t("automatic update is off") else if (left <= 0L) T.t("at the next Wi-Fi") else "$left " + T.t("day(s)"))
                textSize = 12f; setTextColor(0xFF43A047.toInt())
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
            fun tv(t: String, color: Int, f: () -> Unit) = NTextView(this).apply {
                text = t; textSize = 14f; setTextColor(color); gravity = Gravity.CENTER; setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener { f() }
            }
            row.addView(tv("⟳ " + T.t("Update"), 0xFF1E88E5.toInt()) { confirm(T.t("Update this map now?"), CountryNames.display(this, m.name) + " (" + NovaTiles.mb(m.bytes) + ")", T.t("Update")) { start(m.name, m.kind, m.w, m.s, m.e, m.n, m.maxz) } })
            row.addView(tv("📁 " + T.t("Folder"), 0xFF1E88E5.toInt()) { askCopy(m) })
            row.addView(tv("✕ " + T.t("Delete"), 0xFFE53935.toInt()) { askDelete(m) })
            card.addView(row)
            content.addView(card)
        }
    }

    // ------------------------------------------------------------------ choosing the box

    private fun box(lat: Double, lon: Double, km: Double): DoubleArray {
        val dLat = km / 111.0
        val dLon = km / (111.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
        return doubleArrayOf(lon - dLon, lat - dLat, lon + dLon, lat + dLat)
    }

    private fun askRadius(name: String, lat: Double, lon: Double) {
        val kms = intArrayOf(10, 25, 50)
        TBuilder(this).setTitle("How far around?")
            .setItems(arrayOf<CharSequence>("10 km", "25 km", "50 km")) { _, i ->
                val b = box(lat, lon, kms[i].toDouble())
                start("$name (${kms[i]} km)", "around", b[0], b[1], b[2], b[3], 15)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun aroundMe() {
        val loc = LocationHub.lastLoc
        if (loc == null) { toast("No position yet. Wait for the GPS fix first."); return }
        askRadius("Around me", loc.latitude, loc.longitude)
    }

    private fun aroundSaved() {
        val names = ArrayList<String>(); val pts = ArrayList<DoubleArray>()
        for (s in Saved.list(this)) { if (names.size >= 30) break; names.add(s.name); pts.add(doubleArrayOf(s.lat, s.lon)) }
        for (h in SearchHistory.list(this)) {
            if (names.size >= 30) break
            if (!h.isPlace || (h.lat == 0.0 && h.lon == 0.0) || names.contains(h.text)) continue
            names.add(h.text); pts.add(doubleArrayOf(h.lat, h.lon))
        }
        if (names.isEmpty()) { toast("No saved or recent places yet."); return }
        TBuilder(this).setTitle("Choose a place")
            .setItems(names.map { it as CharSequence }.toTypedArray()) { _, i -> askRadius(names[i], pts[i][0], pts[i][1]) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun searchDialog() {
        val et = EditText(this).apply {
            hint = T.t("City, region or country"); inputType = InputType.TYPE_CLASS_TEXT; setSingleLine(true)
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        TBuilder(this).setTitle("Search a place or a country").setView(et)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Search") { _, _ ->
                val q = et.text.toString().trim()
                if (q.isEmpty()) return@setPositiveButton
                val wait = TBuilder(this).setTitle("Searching").setMessage("…").setCancelable(false).show()
                NovaMapSearch.find(this, q) { hits, err ->
                    runOnUiThread {
                        try { wait.dismiss() } catch (_: Throwable) {}
                        if (isFinishing) return@runOnUiThread
                        if (err != null) { toast(err); return@runOnUiThread }
                        val labels = hits.map { (it.name + (if (it.detail.isNotBlank() && it.detail != it.name) "\n" + it.detail.take(70) else "")) as CharSequence }.toTypedArray()
                        TBuilder(this).setTitle("Choose the place")
                            .setItems(labels) { _, i -> val h = hits[i]; start(h.name, "place", h.w, h.s, h.e, h.n, 15) }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            }.show()
    }

    // ------------------------------------------------------------------ check the size, ask, download

    private fun start(name: String, kind: String, w: Double, s: Double, e: Double, n: Double, wantZ: Int) {
        if (NovaTiles.busy) { toast("A map job is already running."); return }
        val dlg = TBuilder(this).setTitle("Checking the size").setMessage("0 %").setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> NovaTiles.cancel() }.show()
        NovaTiles.plan(this, name, kind, w, s, e, n, wantZ, { pc -> runOnUiThread { try { dlg.setMessage("$pc %") } catch (_: Throwable) {} } }) { plan, err ->
            runOnUiThread {
                try { dlg.dismiss() } catch (_: Throwable) {}
                if (isFinishing) return@runOnUiThread
                if (plan == null) { if (err != "Cancelled.") toast(err ?: "The map check failed."); return@runOnUiThread }
                confirm(plan)
            }
        }
    }

    private fun confirm(plan: NovaTiles.Plan) {
        var msg = plan.name + "\n\n" + T.t("Size") + ": " + T.t("about") + " " + NovaTiles.mb(plan.bytes) + "\n" +
            T.t("Tiles") + ": " + plan.tiles + "\n" + T.t("Detail level") + ": " + plan.maxz
        if (plan.reduced) msg += "\n\n" + T.t("This area is very large, so the finest detail levels are left out.")
        val wifi = UpdateFlow.onWifi(this)
        if (plan.bigDownload && !wifi) msg += "\n\n" + T.t("Connect to Wi-Fi first: bigger maps are not downloaded on mobile data.")
        val d = TBuilder(this).setTitle("Download this map?").setMessage(msg)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Download") { _, _ ->
                if (plan.bigDownload && !UpdateFlow.onWifi(this)) { toast("Connect to Wi-Fi first: bigger maps are not downloaded on mobile data."); return@setPositiveButton }
                runDownload(plan)
            }.create()
        d.show()
        d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }

    private fun runDownload(plan: NovaTiles.Plan) {
        val dlg = TBuilder(this).setTitle("Downloading the map").setMessage("0 %").setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> NovaTiles.cancel() }.show()
        AutoGate.manual(this, "nova:" + plan.name)
        NovaTiles.execute(this, plan, { pc -> runOnUiThread { try { dlg.setMessage(plan.name + "\n$pc %") } catch (_: Throwable) {} } }) { err ->
            runOnUiThread {
                try { dlg.dismiss() } catch (_: Throwable) {}
                if (!isFinishing) { toast(if (err == null) "Map saved ✔" else if (err.isBlank()) "Cancelled." else err); render() }
            }
        }
    }

    // ------------------------------------------------------------------ copy and delete

    private fun askCopy(m: NovaTiles.MapInfo) {
        if (m.store != null) { toast("This map is already in Download/NovaNavigation/Maps ✔"); return }
        toast("Moving to Download/NovaNavigation/Maps…")
        thread {
            val ok = NovaTiles.publish(this, m.file)
            runOnUiThread { toast(if (ok) "Saved in Download/NovaNavigation/Maps ✔" else "It could not be moved. It stays in the app folder."); render() }
        }
    }


    // ------------------------------------------------------------------ build 176: one page for every map number

    private fun confirm(title: String, msg: String, yes: String, go: () -> Unit) {
        val d = TBuilder(this).setTitle(title).setMessage(msg).setNegativeButton("Cancel", null).setPositiveButton(yes) { _, _ -> go() }.create()
        d.show()
        d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }

    private fun infoCard(title: String, lines: List<String>, color: Int = 0): LinearLayout {
        val card = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(10), dp(10)) }
        card.addView(NTextView(this).apply { text = title; textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
        for (l in lines) card.addView(NTextView(this).apply { text = l; textSize = 12f; setTextColor(if (color != 0) color else p.sub); setPadding(0, dp(2), 0, 0) })
        content.addView(card)
        return card
    }

    private fun btn(card: LinearLayout, t: String, f: () -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
        row.addView(NTextView(this).apply { text = t; textSize = 14f; setTextColor(0xFF1E88E5.toInt()); gravity = Gravity.CENTER; setPadding(dp(10), dp(8), dp(10), dp(8)); setOnClickListener { f() } })
        card.addView(row)
    }

    private fun summarySections() {
        val dft = SimpleDateFormat("d MMM yyyy HH:mm", Locale.US)
        val maps = NovaTiles.list(this)
        val mb = try { OfflineMaps.metas(this) } catch (_: Throwable) { emptyList() }
        val poi = PoiStore.status(this)
        content.addView(Ui.header(this, p, T.t("Summary")))
        infoCard(T.t("Saved maps") + ": ${maps.size} · " + T.t("Mapbox areas") + ": ${mb.size}", listOf(
            T.t("Space used by Nova maps") + ": " + NovaTiles.mb(NovaTiles.totalBytes(this)),
            T.t("Map items (services)") + ": " + (if (poi.blocks == 0) T.t("not downloaded yet") else NovaTiles.mb(poi.bytes) + " · ${poi.blocks} " + T.t("blocks") + " · " + dft.format(Date(poi.updated))),
            T.t("Internet") + ": " + (if (NetHealth.down) T.t("down (Nova uses the saved maps)") else T.t("working"))))
        val pend = PendingDl.items(this)
        content.addView(Ui.header(this, p, T.t("Unfinished downloads")))
        if (pend.isEmpty()) content.addView(NTextView(this).apply { text = T.t("None. Everything is saved."); textSize = 14f; setTextColor(p.sub); setPadding(dp(8), dp(4), dp(8), dp(8)) })
        else {
            val c = infoCard("${pend.size} " + T.t("waiting"), pend.map { (if (it.pct >= 0) "${it.pct} %  " else "") + CountryNames.display(this, it.name) + " · " + it.detail + " · " + T.t("started") + " " + dft.format(Date(it.at)) } + listOf(T.t("They continue by themselves on Wi-Fi, the one with the highest percentage first, also with the next Mapbox key if one is refused.")), 0xFFFB8C00.toInt())
            btn(c, "📋 " + T.t("Open the downloads page")) { startActivity(android.content.Intent(this, DownloadsActivity::class.java)) }
            val top = pend.first()
            btn(c, "⏯ " + T.t("Continue now")) { confirm(T.t("Continue") + " " + CountryNames.display(this, top.name) + (if (top.pct >= 0) " (${top.pct} %)" else "") + "?", T.t("It has the highest percentage. The others follow by themselves. Wi-Fi is needed. A notification shows the progress."), T.t("Continue")) { PendingDl.resumeAsync(this); toast(T.t("Continuing in the background.")) } }
        }
        content.addView(Ui.header(this, p, T.t("Routing pack (offline roads)")))
        val rp = infoCard(RoutePack.status(this), listOf(T.t("Real road shapes, one-way streets, banned turns and a streets and places list for offline routes and search. Built monthly from OpenStreetMap.")))
        btn(rp, "⟳ " + T.t("Download or update now")) { confirm(T.t("Download or update the routing pack now?"), T.t("Wi-Fi is needed (about 45 MB for the Emirates)."), T.t("Download")) { RoutePack.runNow(this) { r -> runOnUiThread { toast(r ?: T.t("Routing pack saved.")); render() } }; toast(T.t("Started in the background.")) } }
        content.addView(Ui.header(this, p, T.t("Map items (services)")))
        val pc = infoCard(T.t("Speed cameras, petrol stations, mosques, hospitals, supermarkets, garages and more"), listOf(
            if (poi.blocks == 0) T.t("Not downloaded yet. It downloads by itself on Wi-Fi after a map is saved.") else NovaTiles.mb(poi.bytes) + " · ${poi.blocks} " + T.t("blocks") + " · " + T.t("saved") + " " + dft.format(Date(poi.updated)),
            T.t("Offline they show by themselves in the layers chosen in Map items. Data: OpenStreetMap, some places may be missing.") + (if (PoiStore.progress.isNotEmpty()) " · " + PoiStore.progress else "")))
        btn(pc, "⟳ " + T.t("Download or update now")) { confirm(T.t("Download the map items now?"), T.t("Wi-Fi is needed. It can take several minutes for a country."), T.t("Download")) { PoiStore.runAsync(this, true) { r -> runOnUiThread { toast(r ?: T.t("Map items saved.")); render() } }; toast(T.t("Started in the background.")) } }
        val prev = (DownloadStore.folder("Maps/Previous").listFiles() ?: emptyArray()).filter { it.name.endsWith(".novamap") }.sortedByDescending { DownloadStore.stampOf(it) }
        if (prev.isNotEmpty()) {
            content.addView(Ui.header(this, p, T.t("Previous version")))
            for (f in prev) {
                val label = NovaTiles.readInfo(f)?.name?.let { CountryNames.display(this, it) } ?: f.name
                val c = infoCard(label, listOf(NovaTiles.mb(f.length()) + " · " + T.t("saved") + " " + dft.format(Date(DownloadStore.stampOf(f))), T.t("Kept when the map was updated. Nova does not use it: copy it back into Maps to use it.")))
                btn(c, "✕ " + T.t("Delete")) { confirm(T.t("Delete this old map?"), label + " (" + NovaTiles.mb(f.length()) + ")", T.t("Delete")) { DownloadStore.delete(this, "Maps/Previous", f.name); render() } }
            }
        }
        if (!NovaFlavor.LITE) {
            content.addView(Ui.header(this, p, T.t("Mapbox areas")))
            if (mb.isEmpty()) content.addView(NTextView(this).apply { text = T.t("None."); textSize = 14f; setTextColor(p.sub); setPadding(dp(8), dp(4), dp(8), dp(8)) })
            for (m in mb) {
                val age = (System.currentTimeMillis() - m.updated) / 86_400_000L
                infoCard(m.name, listOf(m.kind + " · z" + m.maxZoom + " · " + m.packs + " " + T.t("tile packs"), T.t("saved") + " " + dft.format(Date(m.updated)) + " · $age " + T.t("days old") + " · " + T.t("next update") + ": " + (if (m.kind == "country") (30 - age).coerceAtLeast(0).toString() + " " + T.t("day(s)") else T.t("when you update it"))))
            }
            content.addView(Ui.header(this, p, T.t("Mapbox keys (automatic rotation)")))
            val seq = Keys.sequence(this, Prefs.MAPBOX)
            if (seq.isEmpty()) content.addView(NTextView(this).apply { text = T.t("No Mapbox key saved. Add one in Settings 17.2."); textSize = 14f; setTextColor(p.sub); setPadding(dp(8), dp(4), dp(8), dp(8)) })
            else infoCard("${seq.size} " + T.t("keys"), seq.map { it.key.name + " · " + T.t(it.state) + (if (it.key.coolUntil > System.currentTimeMillis()) " · " + T.t("rests until") + " " + dft.format(Date(it.key.coolUntil)) else "") } + listOf(T.t("When Mapbox refuses a key, Nova continues the same download with the next key by itself.")))
        }
    }

    private fun sendBundleFlow() {
        val isos = CountryBundle.countries(this)
        if (isos.isEmpty()) { toast(T.t("There is no country map or routing pack on this phone yet.")); return }
        val peers = CarLink.transferPeers().filter { FileTransfer.allowed(this, it) }
        if (peers.isEmpty()) { toast(T.t("No trusted phone of the room is linked now. Join the same room, switch 16.1 on and trust the phone (16.10).")); return }
        TBuilder(this).setTitle(T.t("Which country?"))
            .setItems(T.arr(isos.map { CountryNames.flag(it) + " " + CountryNames.name(it) }.toTypedArray())) { _, i ->
                val iso = isos[i]
                TBuilder(this).setTitle(T.t("Send to which phone?"))
                    .setItems(T.arr(peers.map { it.name }.toTypedArray())) { _, w ->
                        val peer = peers[w]
                        val ps = CountryBundle.parts(this, iso)
                        val total = ps.sumOf { it.file.length() }
                        confirm(T.t("Send the bundle to") + " " + peer.name + "?", ps.joinToString("\n") { "• " + it.title + " (" + NovaTiles.mb(it.file.length()) + ")" } + "\n\n" + T.t("Total") + " " + NovaTiles.mb(total) + ". " + T.t("It goes over the Wi-Fi both phones are on. The other phone must have Nova open."), T.t("Send")) { runBundleSend(peer, iso) }
                    }.setNegativeButton("Cancel", null).show()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun runBundleSend(peer: CarLink.Peer, iso: String) {
        MapShare.cancelled = false; MapShare.status = "Starting"
        val dlg = TBuilder(this).setTitle(T.t("Sending the bundle")).setMessage("Starting").setCancelable(false)
            .setNegativeButton("Stop") { _, _ -> MapShare.cancelled = true }.show()
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        var live = true
        val tick = object : Runnable { override fun run() { if (live) { try { dlg.setMessage(MapShare.status) } catch (_: Throwable) {}; h.postDelayed(this, 700) } } }
        h.post(tick)
        thread(name = "BundleSend") {
            val r = CountryBundle.send(this, peer, iso)
            runOnUiThread { live = false; try { dlg.dismiss() } catch (_: Throwable) {}; toast(if (r == null) T.t("The bundle arrived.") else r) }
        }
    }

    private fun askDelete(m: NovaTiles.MapInfo) {
        val d = TBuilder(this).setTitle("Delete this map?")
            .setMessage(CountryNames.display(this, m.name) + " (" + NovaTiles.mb(m.bytes) + "): " + T.t("the map file is removed from this phone. This cannot be undone."))
            .setNegativeButton("No", null)
            .setPositiveButton("Yes, delete") { _, _ ->
                NovaTiles.delete(this, m)
                if (!NovaTiles.hasAny(this) && Prefs.baseMap(this) == NovaTiles.ID) Prefs.setBaseMap(this, "auto")
                render()
            }.create()
        d.show()
        d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
    }
}
