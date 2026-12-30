package com.nova.navigation

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/**
 * Settings in a list of rounded rows, one page per group. Every group and row keeps its Nova number.
 *  1 General   2 Map display   3 Voice and sound
 *  4 Navigation   5 Vehicle details   6 Alerts and reports   7 Map provider & keys
 *  8 Location & GPS   9 Claude connector   10 Issues & history   11 About
 * Changes are saved as soon as you make them.
 */
open class SettingsActivity : NovaActivity() {

    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private var page: String? = null

    private val providers = listOf(
        Prefs.MAPBOX to "Mapbox",
        Prefs.TOMTOM to "TomTom",
        Prefs.GOOGLE to "Google",
        Prefs.OSM to "OpenStreetMap (no key)"
    )

    private class Group(val num: String, val id: String, val title: String, val icon: String, val color: String, val keywords: String)

    private val groups = listOf(
        Group("1", "general", "General", "⚙", "#29B6D6", "was16 language units name help tutorial"),
        Group("2", "map", "Map display", "🗺", "#34A853", "was3 map day night dark light colour theme"),
        Group("5", "voice", "Voice and sound", "🔊", "#1E9BFF", "was9 voice sound speak directions test"),
        Group("6", "navigation", "Navigation", "🧭", "#4C7DF0", "was6 navigation avoid toll ferry freeway motorway unpaved roundabout screen faster"),
        Group("8", "vehicle", "Vehicle details", "🚗", "#1EA7E8", "was7 vehicle car taxi motorcycle type"),
        Group("7", "alerts", "Alerts and reports", "📣", "#FF8A00", "was8 alerts speed limit camera radar over-speed"),
        Group("17", "providers", "Map provider & keys", "🔑", "#8E44AD", "was1 provider mapbox tomtom google openstreetmap key token"),
        Group("13", "gps", "Location & GPS", "📡", "#26A69A", "was10 location gps satellite accuracy permission"),
        Group("20", "connector", "Claude connector", "🤖", "#7E57C2", "was18 claude connector github token relay"),
        Group("22", "issues", "Issues & history", "🧾", "#D9534F", "was19 issues history log error crash files"),
        Group("23", "about", "About", "ℹ", "#1CA3DC", "was20 about build version update"),
        Group("21", "recorder", "Recorder", "⏺", "#E53935", "was21 recorder record trip button screen pictures pdf share log data zip"),
        Group("19", "brain", "Brain", "🧠", "#7E57C2", "was22 brain supervisor rules corrections ai review revert reset history numbers tunnel lanes jump off-route"),
        Group("18", "simulation", "Simulation", "🎬", "#FF8A00", "was17 simulation simulate drive test speed demo"),
        Group("9", "trips", "Saved places & trips", "🕘", "#3DBE6E", "was13 saved places home work favourite trips history report record simulated totals"),
        Group("12", "ai", "Ask AI", "🤖", "#7E57C2", "was14 ai ask gemini groq mistral key keys model assistant rotation speak"),
        Group("10", "offline", "Offline maps", "🗺", "#1EA7E8", "was5 offline maps download area region storage delete"),
        Group("11", "backup", "Backup & restore", "🔒", "#D9534F", "was15 backup restore password share export import lock"),
        Group("15", "permissions", "Permissions", "🛡", "#E5484D", "was12 permissions display over other apps floating window background location all the time notifications battery unrestricted microphone"),
        Group("4", "mapitems", "Map items", "📍", "#26A69A", "was4 map items petrol gas station fuel mosque prayer camera radar charging ev parking hospital pharmacy restaurant cafe supermarket atm bank car wash garage toilet report"),
        Group("14", "carlink", "Car link", "🚘", "#FF6F00", "was11 car link bluetooth share position phones family same car host join"),
        Group("16", "sharing", "Nova Share: files and internet", "🔗", "#FF6F00", "was23 sharing files transfer internet share trusted phones folder wifi bluetooth hotspot tethering send receive"),
        Group("3", "mapbase", "Map base & layers", "🗺", "#5C6BC0", "was2 map base layers satellite dark tomtom openstreetmap traffic flow incidents opacity style")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        // Build 156: on a wide screen Settings is a panel on the left, 30 % of the width; the map stays visible on the rest
        try {
            val dm = resources.displayMetrics
            if (this !is SettingsSheetActivity && dm.widthPixels > dm.heightPixels * 1.15) {
                val w = (dm.widthPixels * 0.30).toInt().coerceIn((dm.density * 300).toInt(), (dm.density * 460).toInt())
                window.setLayout(w, android.view.WindowManager.LayoutParams.MATCH_PARENT)
                window.setGravity(android.view.Gravity.START)
                window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
        } catch (_: Throwable) {}
        page = intent.getStringExtra("page")
        val g = groups.firstOrNull { it.id == page }
        val aiSub = page?.startsWith("ai:") == true
        val aiId = if (aiSub) page!!.removePrefix("ai:") else ""

        val rootCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.bg)
        }
        rootCol.addView(topBar(
            when {
                aiSub -> "12.2.${Ai.providers.indexOfFirst { it.first == aiId } + 1} · ${Ai.label(aiId)}"
                g != null -> "${g.num} · " + (secsOf(page).firstOrNull { it.id == intent.getStringExtra("sub") }?.title ?: g.title)
                else -> "Settings"
            }, g != null || aiSub))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@SettingsActivity, 12), Ui.dp(this@SettingsActivity, 4), Ui.dp(this@SettingsActivity, 12), Ui.dp(this@SettingsActivity, 32))
        }
        val sv = ScrollView(this)
        sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(rootCol)

        try {
            if (aiSub) buildAiProvider(aiId) else if (g == null) buildRoot() else { buildPage(g.id); sortPage() }
            intent.getStringExtra("focus")?.let { f -> content.post { focusRow(f) } }
        } catch (e: Throwable) {
            NovaLog.error("SETTINGS", "Could not build page $page", e)
            content.addView(Ui.note(this, p, "This page could not open. The problem was recorded in Issues & history."))
        }
        content.addView(NTextView(this).apply {
            text = BuildInfo.footer(context)
            textSize = 12f
            setTextColor(p.sub)
            gravity = Gravity.CENTER
            setPadding(0, Ui.dp(this@SettingsActivity, 32), 0, 0)
        })
    }

    private fun topBar(title: String, sub: Boolean): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.card)
            setPadding(Ui.dp(this@SettingsActivity, 8), Ui.dp(this@SettingsActivity, 14), Ui.dp(this@SettingsActivity, 8), Ui.dp(this@SettingsActivity, 14))
        }
        fun icon(t: String, f: () -> Unit) = NTextView(this).apply {
            text = t; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(Ui.dp(this@SettingsActivity, 14), 0, Ui.dp(this@SettingsActivity, 14), 0)
            setOnClickListener { f() }
        }
        bar.addView(icon("←") {
            if (intent.getBooleanExtra("direct", false) && secsOf(page).isNotEmpty()) startActivity(Intent(this, this::class.java).putExtra("page", page))
            finish()
        })
        bar.addView(NTextView(this).apply { text = title; textSize = 22f; setTextColor(p.text); setTypeface(typeface, android.graphics.Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(icon("✕") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        })
        return bar
    }

    /** Build 164: pages 14 (Car link) and 16 (Nova Share) are split into sections; each section opens from its own button. Row numbers never change. */
    class Sec(val id: String, val icon: String, val title: String, val sub: String, val rows: List<String>)

    private val carSecs = listOf(
        Sec("me", "📱", "This device", "Car link switch, status, send and use GPS, leave the room", listOf("14.1", "14.4", "14.27", "14.28", "14.35", "14.36", "14.29")),
        Sec("invite", "➕", "Invite others", "Create the room, QR code, 6 numbers, remove a device, close the room", listOf("14.22", "14.23", "14.24", "14.33", "14.34", "14.30")),
        Sec("join", "🔑", "Join a room", "Nova devices nearby, scan a QR code or type 6 numbers shown on a device of the room", listOf("14.25", "14.26")),
        Sec("devices", "📡", "Devices in the room", "Who is connected and over which path", listOf("14.31", "14.32")),
        Sec("box", "🚗", "Car box mode", "Screen direction, size, map download, commands for the box", listOf("14.9", "14.10", "14.11", "14.12", "14.13", "14.14", "14.15", "14.16"))
    )
    private val shareSecs = listOf(
        Sec("files", "📁", "Files", "Send and receive files, Wi-Fi first, Share to Nova", listOf("16.1", "16.2", "16.3")),
        Sec("internet", "🌐", "Internet", "Share my internet, use internet through Nova, status and test", listOf("16.4", "16.5", "16.6", "16.8", "16.9")),
        Sec("trusted", "🛡", "Trusted devices", "Which devices may send files and share internet", listOf("16.7", "16.10"))
    )
    private fun secsOf(pg: String?): List<Sec> = when (pg) { "carlink" -> carSecs; "sharing" -> shareSecs; else -> emptyList() }
    private fun secFor(pg: String, num: String): String? {
        if (pg == "carlink" && num == "14.22") return if (Room.get(this)?.mine == false) "me" else "invite"
        return secsOf(pg).firstOrNull { num in it.rows }?.id
    }
    private fun sectionMenu(pg: String) {
        val col = groups.firstOrNull { it.id == pg }?.color ?: "#29B6D6"
        addCard(secsOf(pg).map { sc ->
            Ui.row(this, p, sc.icon, col, "", sc.title, T.t(sc.sub) + "\n" + sc.rows.joinToString(" · ")) {
                startActivity(Intent(this, this::class.java).putExtra("page", pg).putExtra("sub", sc.id))
            }
        })
    }

    private fun open(id: String, focus: String? = null) = startActivity(Intent(this, this::class.java).putExtra("page", id).apply {
        if (focus != null) {
            putExtra("focus", focus)
            secFor(id, focus)?.let { putExtra("sub", it); putExtra("direct", true) }
        }
    })

    /** Build 161: after a search result was tapped, the row is scrolled into view and lit for a moment. */
    private fun findRowView(v: View, key: List<Int>): View? {
        if (numKey(v) == key) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) { val r = findRowView(v.getChildAt(i), key); if (r != null) return r }
        return null
    }

    private fun focusRow(num: String) {
        try {
            val key = num.split(".").map { it.toInt() }
            val v = findRowView(content, key) ?: return
            val sv = content.parent as? ScrollView
            val r = android.graphics.Rect()
            v.getDrawingRect(r)
            content.offsetDescendantRectToMyCoords(v, r)
            sv?.smoothScrollTo(0, (r.top - Ui.dp(this, 120)).coerceAtLeast(0))
            val ob = v.background
            v.setBackgroundColor(p.chip)
            v.postDelayed({ v.background = ob }, 2500)
        } catch (_: Throwable) {}
    }

    private fun addCard(rows: List<View>): LinearLayout {
        val c = Ui.card(this, p)
        Ui.fill(this, p, c, rows)
        content.addView(c)
        return c
    }

    private fun addNote(t: String) = content.addView(Ui.note(this, p, t))

    // ------------------------------------------------------------------ root list

    // ------------------------------------------------------------------ build 127: rows and sections in number order

    private fun numKey(v: View): List<Int>? {
        if (v !is LinearLayout || v.childCount < 2) return null
        val t = v.getChildAt(1) as? TextView ?: return null
        val s = t.text.toString().trim()
        if (!Regex("^\\d+(\\.\\d+)*$").matches(s)) return null
        return s.split(".").map { it.toInt() }
    }

    private fun cmpKey(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return a[i].compareTo(b[i])
        return a.size.compareTo(b.size)
    }

    private fun cardRows(card: LinearLayout): List<View>? {
        val kids = (0 until card.childCount).map { card.getChildAt(it) }
        val rows = kids.filter { numKey(it) != null }
        val others = kids.filter { numKey(it) == null }
        if (rows.isEmpty() || others.any { it is android.view.ViewGroup }) return null
        return rows
    }

    /** Rows inside every card, and the sections of a page, are shown in number order (the numbers themselves never change). */
    private fun sortPage() {
        try {
            for (i in 0 until content.childCount) {
                val card = content.getChildAt(i) as? LinearLayout ?: continue
                val rows = cardRows(card) ?: continue
                if (rows.size < 2) continue
                val sorted = rows.sortedWith { a, b -> cmpKey(numKey(a)!!, numKey(b)!!) }
                if (sorted == rows) continue
                card.removeAllViews()
                Ui.fill(this, p, card, sorted)
            }
            // sections: [headers] + card + [notes]; only when the page holds nothing else between its cards
            val kids = (0 until content.childCount).map { content.getChildAt(it) }
            val firstCard = kids.indexOfFirst { it is LinearLayout && cardRows(it) != null }
            if (firstCard < 0) return
            val top = kids.subList(0, firstCard).toMutableList()
            val rest = kids.subList(firstCard, kids.size)
            if (rest.any { !(it is TextView || (it is LinearLayout && cardRows(it) != null)) }) return
            class Unit2(val views: MutableList<View>, val key: List<Int>)
            val units = ArrayList<Unit2>()
            var pendingHdr = ArrayList<View>()
            var cur: Unit2? = null
            for (v in rest) {
                if (v is LinearLayout) {
                    val keys = cardRows(v)!!.map { numKey(it)!! }
                    val mk = keys.minWithOrNull { a, b -> cmpKey(a, b) }!!
                    val u = Unit2(ArrayList(pendingHdr), mk); u.views.add(v); units.add(u); cur = u; pendingHdr = ArrayList()
                } else if (v.tag == "hdr") {
                    pendingHdr.add(v)
                } else {
                    // a note: belongs to the card before it; headers collected so far then belong to the next card
                    if (pendingHdr.isNotEmpty()) { cur?.views?.addAll(pendingHdr); pendingHdr = ArrayList() }
                    cur?.views?.add(v)
                }
            }
            if (pendingHdr.isNotEmpty()) cur?.views?.addAll(pendingHdr)
            val sortedUnits = units.sortedWith { a, b -> cmpKey(a.key, b.key) }
            if (sortedUnits.map { it.key } == units.map { it.key }) return
            content.removeAllViews()
            top.forEach { content.addView(it) }
            sortedUnits.forEach { u -> u.views.forEach { content.addView(it) } }
        } catch (e: Throwable) {
            NovaLog.warn("SETTINGS", "Rows could not be sorted on page $page: ${e.message}")
        }
    }

    private fun buildRoot() {
        val search = NEditText(this).apply {
            hint = "🔍 Search settings"
            isSingleLine = true
            textSize = 16f
            setTextColor(p.text)
            setHintTextColor(p.sub)
            background = Ui.round(p.chip, Ui.dp(this@SettingsActivity, 24).toFloat())
            setPadding(Ui.dp(this@SettingsActivity, 18), Ui.dp(this@SettingsActivity, 12), Ui.dp(this@SettingsActivity, 18), Ui.dp(this@SettingsActivity, 12))
        }
        content.addView(search, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, Ui.dp(this@SettingsActivity, 8), 0, Ui.dp(this@SettingsActivity, 4)) })

        run {
            val hubCard = Ui.card(this, p)
            Ui.fill(this, p, hubCard, listOf(Ui.row(this, p, "🗺", "#1EA7E8", "", "Maps and trips", "Map style, offline maps and downloads, saved routes, trip history") { startActivity(Intent(this, MapsTripsActivity::class.java)) }))
            content.addView(hubCard, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, Ui.dp(this@SettingsActivity, 4), 0, Ui.dp(this@SettingsActivity, 4)) })
        }
        val rowsById = HashMap<String, View>()
        fun rowFor(g: Group): View {
            val r = Ui.row(this, p, g.icon, g.color, g.num, g.title, null) { open(g.id) }
            rowsById[g.id] = r
            return r
        }
        val blocks = ArrayList<View>()
        fun block(header: String?, ids: List<String>) {
            val hv = if (header != null) Ui.header(this, p, header) else null
            val card = Ui.card(this, p)
            Ui.fill(this, p, card, ids.map { id -> rowFor(groups.first { it.id == id }) })
            if (hv != null) { content.addView(hv); blocks.add(hv) }
            content.addView(card); blocks.add(card)
        }
        block("Everyday", listOf("general", "map", "mapbase", "mapitems", "voice", "navigation", "alerts", "vehicle"))
        block("Your data", listOf("trips", "offline", "backup", "ai"))
        block("Phone and connections", listOf("gps", "carlink", "permissions", "sharing"))
        block("Advanced", listOf("providers", "simulation", "brain"))
        block("Support", listOf("connector", "recorder", "issues", "about"))

        // build 161: the search finds pages and every numbered row ("3.10", "3", "offline", "satellite")
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        content.addView(results)
        fun numHit(n: String, q: String): Boolean = n == q || n.startsWith(q.trimEnd('.') + ".")
        fun search(q: String) {
            results.removeAllViews()
            val numeric = Regex("^\\d+(\\.\\d+)*\\.?$").matches(q)
            val words = q.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val pages = groups.filter { g ->
                if (numeric) numHit(g.num, q)
                else { val hay = "${g.num} ${g.title} ${T.t(g.title)} ${g.keywords}".lowercase(); words.all { hay.contains(it) } }
            }.sortedBy { it.num.toInt() }
            val rows = SettingsIndex.rows.filter { (n, t) ->
                if (numeric) numHit(n, q)
                else { val hay = "$n $t ${T.t(t)}".lowercase(); words.all { hay.contains(it) } }
            }
            if (pages.isEmpty() && rows.isEmpty()) {
                results.addView(Ui.note(this, p, "Nothing found. Try a number such as 3.10 or a word such as offline."))
                return
            }
            if (pages.isNotEmpty()) {
                results.addView(Ui.header(this, p, "Pages"))
                val card = Ui.card(this, p)
                Ui.fill(this, p, card, pages.map { g -> Ui.row(this, p, g.icon, g.color, g.num, g.title, null) { open(g.id) } })
                results.addView(card)
            }
            if (rows.isNotEmpty()) {
                results.addView(Ui.header(this, p, "Settings"))
                val card = Ui.card(this, p)
                Ui.fill(this, p, card, rows.take(60).map { (n, t) ->
                    val g = groups.firstOrNull { it.num == n.substringBefore('.') }
                    Ui.row(this, p, g?.icon ?: "⚙", g?.color ?: "#29B6D6", n, t, if (g != null) g.num + " · " + g.title else null) { if (g != null) open(g.id, n) }
                })
                results.addView(card)
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                val on = q.isNotEmpty()
                for (b in blocks) b.visibility = if (on) View.GONE else View.VISIBLE
                results.visibility = if (on) View.VISIBLE else View.GONE
                if (on) search(q)
            }
        })
    }

    // ------------------------------------------------------------------ pages

    /** Confirmation with Cancel as the default (the safe button). */
    private fun confirmClear(title: String, msg: String = "This cannot be undone.", yes: String = "Yes, clear", onYes: () -> Unit) {
        TBuilder(this)
            .setTitle(title)
            .setMessage(msg)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .show()
    }

    private fun choose(title: String, items: List<String>, current: Int, onPick: (Int) -> Unit) {
        TBuilder(this)
            .setTitle(title)
            .setSingleChoiceItems(T.arr(items.toTypedArray()), current) { d, which -> d.dismiss(); onPick(which) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val pickBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val bytes = try { contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (e: Throwable) { null }
        if (bytes == null) { T.toast(this, "Could not read that file.", Toast.LENGTH_LONG).show(); return@registerForActivityResult }
        askPassword(false) { pw ->
            val j = Backup.open(bytes, pw)
            if (j == null) { T.toast(this, "Wrong password, or not a Nova Navigation backup.", Toast.LENGTH_LONG).show(); return@askPassword }
            Backup.restoreNow(this, j) {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
                finish()
            }
        }
    }

    private var lastBackup: java.io.File? = null

    private fun askPassword(confirm: Boolean, then: (String) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(this@SettingsActivity, 20), Ui.dp(this@SettingsActivity, 8), Ui.dp(this@SettingsActivity, 20), 0) }
        fun field(h: String) = NEditText(this).apply {
            hint = h; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val a = field("Password"); val b = field("Repeat the password")
        box.addView(a); if (confirm) box.addView(b)
        TBuilder(this)
            .setTitle(if (confirm) "Choose a backup password" else "Backup password")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("OK") { _, _ ->
                val pw = a.text.toString()
                when {
                    pw.length < 6 -> T.toast(this, "Use at least 6 characters.", Toast.LENGTH_LONG).show()
                    confirm && pw != b.text.toString() -> T.toast(this, "The two passwords differ.", Toast.LENGTH_LONG).show()
                    else -> then(pw)
                }
            }
            .show()
    }

    private fun createBackup(pw: String, keysOnly: Boolean = false) {
        try {
            val bytes = Backup.build(this, pw, keysOnly)
            val name = if (keysOnly) Backup.keysFileName() else Backup.fileName()
            val dir = java.io.File(cacheDir, "backups").apply { mkdirs() }
            val f = java.io.File(dir, name)
            f.writeBytes(bytes)
            if (!keysOnly) lastBackup = f
            val ok = DownloadStore.write(this, "Backups", name, bytes, "application/octet-stream")
            NovaLog.info("BACKUP", if (keysOnly) "Keys-only backup created" else "Backup created")
            T.toast(this, if (ok) "Saved in Download/NovaNavigation/Backups ✔" else "Could not save to Downloads. Use Share.", Toast.LENGTH_LONG).show()
        } catch (e: Throwable) {
            NovaLog.error("BACKUP", "Backup failed", e)
            T.toast(this, "The backup failed. See Issues & history.", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareLastBackup(keysOnly: Boolean = false) {
        val f = if (keysOnly) java.io.File(cacheDir, "backups").listFiles()?.filter { it.name.startsWith("NovaNavigation-Keys-") }?.maxByOrNull { it.lastModified() }
                else lastBackup ?: java.io.File(cacheDir, "backups").listFiles()?.maxByOrNull { it.lastModified() }
        if (f == null) { T.toast(this, "Create a backup first.", Toast.LENGTH_LONG).show(); return }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Share backup"))
        } catch (e: Throwable) {
            NovaLog.error("BACKUP", "Share failed", e)
            T.toast(this, "Could not share the file.", Toast.LENGTH_LONG).show()
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun lastKnown(): com.mapbox.geojson.Point? {
        return try {
            val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
            val l = lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            l?.let { com.mapbox.geojson.Point.fromLngLat(it.longitude, it.latitude) }
        } catch (_: Throwable) { null }
    }

    private var resumedOnce = false
    override fun onResume() {
        super.onResume()
        if (resumedOnce && page == "permissions") recreate()
        resumedOnce = true
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (android.os.Build.VERSION.SDK_INT < 29 && code == 17 && results.isNotEmpty() && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            val app = applicationContext
            Thread { DownloadStore.ensureFolders(app); DownloadStore.exportAll(app) }.start()
        }
        if (page == "permissions") recreate()
        if (page == "carlink") recreate()
    }

    private fun appSettings() = try {
        startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    } catch (_: Throwable) {}

    /** Settings 12: the strong permissions, each with its status and a button to the matching Android screen. */
    private fun graceLabel(m: Int) = when (m) { 0 -> "Never stop while Nova is running"; 1 -> "1 minute"; else -> "$m minutes" }

    private val OWNER_NOTE = "Owner (build 119): the device that created the room is its owner. Only the owner can remove a device (14.33) or close the room for everyone (14.30); every device can rename the room (the latest name wins on every device), add devices and leave. Removing a device changes the room key. A room made before build 119 has no owner: leave it and create a new one on the device that should own it. Room (build 116): a room is a private group of your devices with one shared secret key. Create it on one device (14.22), then add each other device once with a QR code (14.23 and 14.25) or 6 numbers (14.24 and 14.26). After that every device connects to every other device by itself over Bluetooth, with no master and no slave, and every device sees the GPS of all of them in the GPS status page. Devices in the room never need Android pairing and the link is always encrypted. If a device is lost or not trusted, close the room (14.30) and make a new one. Files, internet sharing and the whole-device VPN are not in Car link any more: they are in Nova Share (Settings 23). Devices that were linked before build 116 must join the room once; the old plain link is removed."

    private fun buildCarLink() {
        val ctx = this
        val sub = intent.getStringExtra("sub")
        if (sub == null) { sectionMenu("carlink"); return }
        val on = Prefs.carLinkOn(ctx)
        val r1 = Ui.row(ctx, p, "🚘", "#FF6F00", "14.1", "Car link", if (on) "On" else "Off (tap to switch on)") {
            if (!on) {
                if (!CarLink.hasPermission(ctx)) { requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 19); return@row }
                TBuilder(ctx).setTitle("Switch on Car link?")
                    .setMessage("The devices of your room share their GPS position over Bluetooth and every device sees all of them. Only the GPS is shared here; files and internet are in Nova Share.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Yes, switch on") { _, _ -> Prefs.setCarLinkOn(ctx, true); CarLink.start(ctx); recreate() }
                    .show()
            } else {
                Prefs.setCarLinkOn(ctx, false); CarLink.stop(); recreate()
            }
        }
        val room = Room.get(ctx)
        val rows = arrayListOf<View>(r1)
        val names = CarLink.connectedNames()
        val stRow = Ui.row(ctx, p, "📶", "#FF6F00", "14.4", "Status", CarLink.status + "\n(tap to refresh)") { CarLink.wake(); recreate() }
        rows.add(stRow)
        val invRows = arrayListOf<View>()
        val joinRows = arrayListOf<View>()
        val roomRows = arrayListOf<View>()
        if (sub == "me") rows.add(Ui.switchRow(ctx, p, "📤", "#FF6F00", "14.27", "Send my GPS to the room", Prefs.carSend(ctx)) { Prefs.setCarSend(ctx, it) })
        if (sub == "me") rows.add(Ui.switchRow(ctx, p, "👁", "#FF6F00", "14.35", "Be seen by other Nova devices nearby (Wi-Fi and Bluetooth)", Prefs.nearbyVisible(ctx)) { Prefs.setNearbyVisible(ctx, it); NearbyNova.refresh(ctx) })
        if (sub == "me") rows.add(Ui.switchRow(ctx, p, "📥", "#FF6F00", "14.36", "Receive files from nearby devices (same Wi-Fi, a 6-digit code every time)", Prefs.nearbyRecv(ctx)) { Prefs.setNearbyRecv(ctx, it) })
        if (sub == "me") rows.add(Ui.switchRow(ctx, p, "📥", "#FF6F00", "14.28", "Use the room's GPS when it is better", Prefs.carUse(ctx)) { Prefs.setCarUse(ctx, it) })
        if (room == null) {
            val createRow = (Ui.row(ctx, p, "🏠", "#FF6F00", "14.22", "Create a room", "A private room for your devices. Then add the other devices to it.") {
                val et = NEditText(ctx).apply { setText("My devices"); setSingleLine(true); setSelectAllOnFocus(true) }
                val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(ctx, 24), Ui.dp(ctx, 8), Ui.dp(ctx, 24), 0) }
                box.addView(et)
                TBuilder(ctx).setTitle("Name of the room").setView(box)
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Create") { _, _ -> Room.create(ctx, et.text.toString()); if (Prefs.carLinkOn(ctx)) CarLink.start(ctx); recreate() }
                    .show()
            })
            invRows.add(createRow)
            joinRows.add(createRow)
        } else {
            val ownerLabel = if (room.mine) T.t("You are the owner of this room") else T.t("The owner is") + " " + (room.members.firstOrNull { it.addr == room.owner }?.name?.ifEmpty { room.owner } ?: T.t("not known (room made before build 119)"))
            val roomRow = (Ui.row(ctx, p, "🏠", "#FF6F00", "14.22", room.name, "${room.members.size + 1} " + T.t("devices in the room, this one included") + "\n" + ownerLabel + " (" + T.t("tap to open") + ")") {
                val st = CarLink.roomState(ctx)
                val lines = ArrayList<String>()
                lines.add("• " + T.t("This device") + (if (room.mine) " (" + T.t("owner") + ")" else ""))
                for (m in room.members) {
                    val x = st.firstOrNull { it.addr == m.addr }
                    lines.add("• " + m.name.ifEmpty { m.addr } + (if (m.addr == room.owner) " (" + T.t("owner") + ")" else "") + " — " + (if (x != null && x.connected) T.t("connected") else T.t("not connected")))
                }
                val tv = NTextView(ctx).apply { text = lines.joinToString("\n"); textSize = 16f; setTextColor(p.text); setPadding(Ui.dp(ctx, 24), Ui.dp(ctx, 8), Ui.dp(ctx, 24), 0) }
                val b = TBuilder(ctx).setTitle(room.name).setView(tv)
                    .setNegativeButton("Close", null)
                    .setPositiveButton("Rename") { _, _ ->
                        val et = NEditText(ctx).apply { setText(room.name); setSingleLine(true); setSelectAllOnFocus(true) }
                        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(ctx, 24), Ui.dp(ctx, 8), Ui.dp(ctx, 24), 0) }
                        box.addView(et)
                        TBuilder(ctx).setTitle("Name of the room (every device gets the new name)").setView(box)
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Save") { _, _ -> Room.rename(ctx, et.text.toString()); CarLink.broadcastName(ctx); recreate() }
                            .show()
                    }
                b.show()
            })
            if (room.mine) invRows.add(roomRow) else rows.add(roomRow)
        }
        fun needOn(): Boolean { if (!Prefs.carLinkOn(ctx)) { T.toast(ctx, "Switch Car link on first (14.1).", Toast.LENGTH_LONG).show(); return false }; return true }
        fun needAdvertise(): Boolean {
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_ADVERTISE), 21); return false
            }
            return true
        }
        invRows.add(Ui.row(ctx, p, "🔳", "#FF6F00", "14.23", "Add a device: show a QR code", "The other device scans it and joins the room") {
            if (!needOn() || !needAdvertise()) return@row
            TBuilder(ctx).setTitle("Show the QR code?")
                .setMessage("Nova shows a code for 5 minutes and starts a Bluetooth signal. For the first 2 minutes this device must be visible by Bluetooth: Android asks you once to allow it. The device that scans the code joins your room" + (if (room == null) " (a room is created now)." else "."))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Show code") { _, _ -> Room.ensure(ctx); askVisible { showCodeDialog() } }
                .show()
        })
        invRows.add(Ui.row(ctx, p, "🔢", "#FF6F00", "14.24", "Add a device: show 6 numbers", "For a device without a camera, for example the car box") {
            if (!needOn() || !needAdvertise()) return@row
            TBuilder(ctx).setTitle("Show 6 numbers?")
                .setMessage("Nova shows 6 numbers for 5 minutes. For the first 2 minutes this device must be visible by Bluetooth so the other device can find it: Android asks you once to allow it. On the other device open 14.26 and type the numbers.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Continue") { _, _ -> Room.ensure(ctx); askVisible() }
                .show()
        })
        joinRows.add(Ui.row(ctx, p, "📷", "#FF6F00", "14.25", "Join a room: scan a QR code", "Scan the code shown on a device of the room") {
            if (!needOn()) return@row
            if (!CarLink.hasScanPermission(ctx)) { requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_SCAN), 20); return@row }
            TBuilder(ctx).setTitle("Join a room?")
                .setMessage(if (room == null) "The camera opens to scan the code on a device of the room." else "You are already in the room ${room.name}. Joining another room replaces it on this device.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Scan") { _, _ -> scanCodeNow() }
                .show()
        })
        joinRows.add(Ui.row(ctx, p, "⌨️", "#FF6F00", "14.26", "Join a room: type 6 numbers", "A device of the room shows 6 numbers; type them here") {
            if (!needOn()) return@row
            if (!CarLink.hasScanPermission(ctx)) { requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_SCAN), 20); return@row }
            TBuilder(ctx).setTitle("Join a room?")
                .setMessage("First open 14.24 on a device of the room. Then Nova looks for it and asks you for the 6 numbers it shows." + (if (room != null) " Joining another room replaces ${room.name} on this device." else ""))
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Look for it") { _, _ -> typeNumbersNow() }
                .show()
        })
        if (room != null) {
            rows.add(Ui.row(ctx, p, "🚪", "#FF6F00", "14.29", "Leave the room", "Any device can leave; the others stay") {
                TBuilder(ctx).setTitle("Leave the room ${room.name}?")
                    .setMessage("This device forgets the room key and disconnects from the room devices. It needs a new QR code or 6 numbers to come back.")
                    .setNegativeButton("No", null)
                    .setPositiveButton("Yes, leave") { _, _ -> Room.leave(ctx); CarLink.stop(); if (Prefs.carLinkOn(ctx)) CarLink.start(ctx); recreate() }
                    .show()
            })
            if (room.mine) invRows.add(Ui.row(ctx, p, "👤", "#FF6F00", "14.33", "Remove a device from the room", "Only the owner can; the device is cut off and the room key changes") {
                if (room.members.isEmpty()) { T.toast(ctx, "No other device in the room.", Toast.LENGTH_LONG).show(); return@row }
                choose("Remove which device?", room.members.map { it.name.ifEmpty { it.addr } }, -1) { i ->
                    val m = room.members[i]
                    TBuilder(ctx).setTitle("Remove ${m.name.ifEmpty { m.addr }}?")
                        .setMessage("This device leaves the room at once and can only come back if you add it again. Every other device gets a new room key; a device that is away gets it when it connects.")
                        .setNegativeButton("No", null)
                        .setPositiveButton("Yes, remove it") { _, _ -> Thread { CarLink.removeFromRoom(ctx, m.addr); runOnUiThread { if (Prefs.relayToken(ctx).isNotEmpty() || KeyGuard.keysLine(ctx)?.optJSONArray("keys")?.length() ?: 0 > 0) TBuilder(ctx).setTitle("Replace the shared tokens and keys").setMessage("A device that was offline may still have the connector token and the keys you shared. Create a new connector token and replace the keys you want to keep private.").setPositiveButton("OK", null).show(); recreate() } }.start() }
                        .show()
                }
            })
            if (room.mine) invRows.add(Ui.switchRow(ctx, p, "🤖", "#FF6F00", "14.34", "Claude connector (20.0) on the room devices starts as On", Prefs.roomConnectorDefault(ctx)) { Prefs.setRoomConnectorDefault(ctx, it); CarLink.sendTokenToRoom(ctx) })
            if (room.mine) invRows.add(Ui.row(ctx, p, "🗑", "#FF6F00", "14.30", "Close the room for everyone", "Every connected device leaves it; make a new room to start again") {
                TBuilder(ctx).setTitle("Close the room ${room.name} for everyone?")
                    .setMessage("Every device that is connected now leaves the room. A device that is not connected now leaves it when you leave. Use this to remove a device you do not trust any more, then create a new room.")
                    .setNegativeButton("No", null)
                    .setPositiveButton("Yes, close it") { _, _ ->
                        Thread { CarLink.closeRoomForAll(ctx); runOnUiThread { CarLink.stop(); if (Prefs.carLinkOn(ctx)) CarLink.start(ctx); recreate() } }.start()
                    }
                    .show()
            })
        }
        if (sub == "me") addCard(rows)
        if (sub == "invite") {
            if (room != null && !room.mine) addNote("Only the owner of the room can invite devices, remove a device or close the room. Ask the owner, or leave the room in 'This device' (14.29) and make your own.")
            else {
                addCard(invRows)
                addNote(OWNER_NOTE)
            }
        }
        if (sub == "join") {
            content.addView(nearbyBlock())
            addCard(joinRows)
            addNote("Join a room: a device of the room shows a QR code (14.23) or 6 numbers (14.24). Scan it here (14.25) or type the numbers (14.26). Joining another room replaces the room on this device. After that Nova connects to every device of the room by itself.")
        }

        if (sub == "devices" && room == null) addNote("This device is not in a room yet. Create one in 'Invite others' or join one in 'Join a room'.")
        if (sub == "devices" && room != null) {
            content.addView(Ui.header(ctx, p, "Devices in the room"))
            val memRows = arrayListOf<View>()
            val me = Ui.row(ctx, p, "📱", "#FF6F00", "14.31", "This device", "")
            memRows.add(me)
            val rowsByAddr = LinkedHashMap<String, View>()
            for (m in room.members) { val r = Ui.row(ctx, p, "📱", "#FF6F00", "14.32", m.name.ifEmpty { m.addr }, ""); rowsByAddr[m.addr] = r; memRows.add(r) }
            addCard(memRows)
            val h = Handler(Looper.getMainLooper())
            lateinit var tick: Runnable
            tick = Runnable {
                if (isFinishing || isDestroyed) return@Runnable
                if (CarLink.nameChanged) { CarLink.nameChanged = false; recreate(); return@Runnable }
                try {
                    val l = LocationHub.lastLoc
                    val stt = LocationHub.status
                    Ui.setSub(me, if (l == null) T.t("No position yet") else "±" + l.accuracy.toInt() + " m · " + (stt?.used ?: 0) + " / " + (stt?.seen ?: 0) + " " + T.t("satellites"))
                    for (st in CarLink.roomState(ctx)) {
                        val row = rowsByAddr[st.addr] ?: continue
                        val fresh = st.connected && st.ageMs in 0..5000
                        val txt = if (!st.connected) T.t("Not connected") + (if (st.ageMs >= 0) " · " + T.t("last heard") + " " + (st.ageMs / 1000) + " s" else "")
                        else (if (fresh) "✓ " else "… ") + st.path + (if (st.build.isNotEmpty()) " · build " + st.build else "") +
                            (if (st.seen > 0 || st.used > 0) "\n" + st.used + " / " + st.seen + " " + T.t("satellites") + (if (st.acc >= 0) " · ±" + st.acc.toInt() + " m" else "") + (if (st.src.isNotEmpty()) " · " + st.src else "") + (if (st.spd >= 0) " · " + (st.spd * 3.6f).toInt() + " km/h" else "") else "") +
                            (if (st.delayMs >= 0) "\n" + T.t("Delay") + " " + st.delayMs + " ms" else "")
                        Ui.setSub(row, txt)
                        row.alpha = if (st.connected && fresh) 1f else 0.5f
                    }
                } catch (_: Throwable) {}
                h.postDelayed(tick, 1000)
            }
            h.post(tick)
        }

        if (sub != "box") return
        content.addView(Ui.header(ctx, p, "Car box"))
        val ors = listOf("auto", "landscape", "portrait")
        val orLabels = listOf("Automatic", "Landscape", "Portrait")
        val orRow = Ui.row(ctx, p, "🔄", "#FF6F00", "14.9", "Screen direction", orLabels[ors.indexOf(Prefs.boxOrient(ctx)).coerceAtLeast(0)])
        orRow.setOnClickListener {
            choose("Screen direction", orLabels, ors.indexOf(Prefs.boxOrient(ctx)).coerceAtLeast(0)) { i ->
                Prefs.setBoxOrient(ctx, ors[i]); Ui.setSub(orRow, orLabels[i]); recreate()
            }
        }
        val sizes = listOf(100, 125, 150, 175)
        val sizeLabels = listOf("Normal", "Large", "Extra large", "Huge")
        val sizeRow = Ui.row(ctx, p, "🔍", "#FF6F00", "14.10", "Size of buttons and text", sizeLabels[sizes.indexOf(Prefs.boxScale(ctx)).coerceAtLeast(0)])
        sizeRow.setOnClickListener {
            choose("Size of buttons and text", sizeLabels, sizes.indexOf(Prefs.boxScale(ctx)).coerceAtLeast(0)) { i ->
                Prefs.setBoxScale(ctx, sizes[i]); Ui.setSub(sizeRow, sizeLabels[i]); recreate()
            }
        }
        val dls = listOf("any", "wifi_bt", "wifi", "bt")
        val dlLabels = listOf("Any connection", "Wi-Fi, Bluetooth as backup", "Wi-Fi only", "Bluetooth tethering only")
        val dlRow = Ui.row(ctx, p, "📶", "#FF6F00", "14.12", "Map download connection", dlLabels[dls.indexOf(Prefs.dlNet(ctx)).coerceAtLeast(0)])
        dlRow.setOnClickListener {
            choose("Map download connection", dlLabels, dls.indexOf(Prefs.dlNet(ctx)).coerceAtLeast(0)) { i ->
                Prefs.setDlNet(ctx, dls[i]); Ui.setSub(dlRow, dlLabels[i])
            }
        }
        fun askSend(title: String, msg: String, ok: String, make: () -> org.json.JSONObject?) {
            val who = CarCmd.linked()
            if (who == null) { T.toast(ctx, "No other Nova device is linked now. Check 14.4.", Toast.LENGTH_LONG).show(); return }
            TBuilder(ctx).setTitle(title).setMessage(msg.replace("%s", who))
                .setNegativeButton("Cancel", null)
                .setPositiveButton(ok) { _, _ -> make()?.let { CarCmd.send(this, title, it) } }
                .show()
        }
        val dlSend = Ui.row(ctx, p, "📥", "#FF6F00", "14.14", "Send a map download to the linked slave", "Around my position or around Home")
        dlSend.setOnClickListener {
            val kms = listOf(10, 25, 50)
            choose("Download for the linked slave", listOf("Around my position", "Around Home"), 0) { w ->
                val centre = if (w == 0) lastKnown() else Saved.home(ctx)?.let { com.mapbox.geojson.Point.fromLngLat(it.lon, it.lat) }
                if (centre == null) { T.toast(ctx, if (w == 0) "No position yet. Open the map first." else "Set Home on the main screen first.", Toast.LENGTH_LONG).show(); return@choose }
                choose("Radius", kms.map { "$it km" }, 1) { k ->
                    val label = if (w == 0) "my position" else "Home"
                    askSend("Send a map download", "Ask %s to download the map around $label (${kms[k]} km each side)? It must approve on its screen.", "Send") {
                        org.json.JSONObject().put("cmd", "dl").put("nm", label).put("lat", centre.latitude()).put("lon", centre.longitude()).put("km", kms[k].toDouble())
                    }
                }
            }
        }
        val stopSend = Ui.row(ctx, p, "⏹", "#FF6F00", "14.15", "Stop the trip on the linked slave", "Ends its navigation")
        stopSend.setOnClickListener { askSend("Stop the trip", "Stop the trip on %s?", "Stop") { org.json.JSONObject().put("cmd", "stop") } }
        val offSend = Ui.row(ctx, p, "🔴", "#FF6F00", "14.16", "Shut off Nova on the linked slave", "Closes it completely")
        offSend.setOnClickListener { askSend("Shut off Nova", "Shut off Nova completely on %s? It must approve on its screen.", "Shut off") { org.json.JSONObject().put("cmd", "off") } }
        addCard(listOf(
            orRow, sizeRow,
            Ui.switchRow(ctx, p, "📡", "#FF6F00", "14.11", "Use the master's position first", Prefs.phonePosFirst(ctx)) { Prefs.setPhonePosFirst(ctx, it); LocationHub.phoneFirst = it },
            dlRow,
            Ui.switchRow(ctx, p, "📲", "#FF6F00", "14.13", "Let the linked master control me (slave)", Prefs.carCmdOn(ctx)) { Prefs.setCarCmdOn(ctx, it) },
            dlSend, stopSend, offSend
        ))
        addNote("Car box (Nova installed on an Android head unit): 14.9 and 14.10 let a wide car screen use the app (turn it to landscape and make buttons and text bigger). 14.11 makes the box use the device's position while it arrives. 14.12 chooses the internet the map download may use. 14.13 to 14.16: a device of the room can ask the box to download a map area, start a trip, stop or shut off; the box shows a popup first. Tiles never travel over Bluetooth.")
    }


    private fun showCodeDialog() {
        val ctx = this
        CarLink.startCode(ctx, { payload ->
            val size = 640
            val m = com.google.zxing.qrcode.QRCodeWriter().encode(payload, com.google.zxing.BarcodeFormat.QR_CODE, size, size, mapOf(com.google.zxing.EncodeHintType.MARGIN to 2))
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            for (x in 0 until size) for (y in 0 until size) bmp.setPixel(x, y, if (m.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER; setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 8), Ui.dp(ctx, 16), 0) }
            box.addView(android.widget.ImageView(ctx).apply { setImageBitmap(bmp); setBackgroundColor(android.graphics.Color.WHITE) }, LinearLayout.LayoutParams(Ui.dp(ctx, 260), Ui.dp(ctx, 260)))
            box.addView(NTextView(ctx).apply { text = "On the other device: Settings 14.25 Join a room: scan a QR code. Valid for 5 minutes."; textSize = 13f; setTextColor(p.sub); gravity = android.view.Gravity.CENTER; setPadding(0, Ui.dp(ctx, 8), 0, 0) })
            val dlg = TBuilder(ctx).setTitle("Code for the other device").setView(box).setNegativeButton("Close", null).create()
            dlg.setOnDismissListener { CarLink.stopCode() }
            dlg.show()
            Handler(Looper.getMainLooper()).postDelayed({ try { if (dlg.isShowing) dlg.dismiss() } catch (_: Throwable) {} }, 5 * 60_000L)
        }, { msg -> T.toast(ctx, msg, Toast.LENGTH_LONG).show() })
    }

    /** Build 101: this phone SHOWS the 6 numbers (they appear when the other phone connects). */
    /** Build 165: the live list of Nova phones around (Wi-Fi announcements and Bluetooth signal), refreshed every 2 seconds. */
    private fun nearbyBlock(): LinearLayout {
        val ctx = this
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val status = NTextView(ctx).apply { textSize = 12f; setTextColor(p.sub); setPadding(Ui.dp(ctx, 8), 0, 0, Ui.dp(ctx, 6)) }
        val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(Ui.header(ctx, p, "Nova devices nearby"))
        box.addView(status)
        box.addView(list)
        val h = Handler(Looper.getMainLooper())
        lateinit var tick: Runnable
        tick = Runnable {
            if (isFinishing || isDestroyed) { NearbyNova.stopScan(); return@Runnable }
            try {
                if (window.decorView.hasWindowFocus()) NearbyNova.scanOn(ctx)
                val s = NearbyNova.snapshot(ctx)
                status.text = "Bluetooth: " + s.bt + " · Wi-Fi: " + s.wifi + " · " + T.t("updates by itself")
                list.removeAllViews()
                if (!Prefs.carLinkOn(ctx)) list.addView(Ui.note(ctx, p, "Car link is off. Switch it on in 'This device' (14.1) to find Nova devices."))
                else if (s.rows.isEmpty()) list.addView(Ui.note(ctx, p, "No Nova device found yet. Both devices need Nova open and Car link on (14.1). The list fills by itself."))
                else {
                    val card = Ui.card(ctx, p)
                    Ui.fill(ctx, p, card, s.rows.map { r ->
                        Ui.row(ctx, p, "📱", "#FF6F00", "", r.name, r.sub) {
                            if (r.inMyRoom) { T.toast(ctx, "This device is already in your room.", Toast.LENGTH_LONG).show(); return@row }
                            if (!CarLink.hasScanPermission(ctx)) { requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_SCAN), 20); return@row }
                            TBuilder(ctx).setTitle(T.t("Join a room with") + " " + r.name + "?")
                                .setMessage("On " + r.name + " open 'Invite others' and press 14.24 'Add a device: show 6 numbers'. Then press 'Look for it' here and type the 6 numbers it shows. Nova searches for 2 minutes.")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Look for it") { _, _ -> typeNumbersNow() }
                                .show()
                        }
                    })
                    list.addView(card)
                }
            } catch (_: Throwable) {}
            h.postDelayed(tick, 2000)
        }
        h.post(tick)
        return box
    }

    /** Build 166: the phone that shows the numbers becomes visible by Bluetooth for 2 minutes (Android asks once), so the typing phone finds its real address. */
    private var afterVisible: (() -> Unit)? = null
    private fun askVisible(then: () -> Unit = { showNumbersDialog() }) {
        afterVisible = then
        try {
            startActivityForResult(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120), 79)
        } catch (e: Throwable) {
            NovaLog.warn("CARLINK", "Numbers link: could not ask to be visible: ${e.message}")
            afterVisible?.invoke(); afterVisible = null
        }
    }

    private fun showNumbersDialog() {
        val ctx = this
        val num = NTextView(ctx).apply { text = "…"; textSize = 40f; setTextColor(p.text); gravity = android.view.Gravity.CENTER; setPadding(0, Ui.dp(ctx, 12), 0, Ui.dp(ctx, 12)); typeface = android.graphics.Typeface.DEFAULT_BOLD }
        val info = NTextView(ctx).apply { text = "Waiting for the other device to find this one. On the other device open 14.26 Join a room: type 6 numbers. The 6 numbers appear here after it finds this device."; textSize = 13f; setTextColor(p.sub); gravity = android.view.Gravity.CENTER }
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER; setPadding(Ui.dp(ctx, 16), Ui.dp(ctx, 8), Ui.dp(ctx, 16), 0) }
        val near = NTextView(ctx).apply { text = ""; textSize = 13f; setTextColor(p.sub); gravity = android.view.Gravity.CENTER; setPadding(0, Ui.dp(ctx, 12), 0, 0) }
        box.addView(num); box.addView(info); box.addView(near)
        val dlg = TBuilder(ctx).setTitle("Numbers for the other device").setView(box).setNegativeButton("Close", null).create()
        dlg.setOnDismissListener { CarLink.stopNumbers(); NearbyNova.stopScan() }
        dlg.show()
        val nh = Handler(Looper.getMainLooper())
        val nTick = object : Runnable {
            override fun run() {
                if (!dlg.isShowing) return
                try {
                    NearbyNova.scanOn(ctx)
                    val s = NearbyNova.snapshot(ctx)
                    near.text = "Bluetooth: " + s.bt + " · Wi-Fi: " + s.wifi + "\n" + (if (s.rows.isEmpty()) T.t("No Nova device detected yet") else s.rows.joinToString("\n") { it.name + " (" + (if (it.wifi && it.bt) T.t("Wi-Fi and Bluetooth") else if (it.wifi) T.t("Wi-Fi") else T.t("Bluetooth")) + ")" })
                } catch (_: Throwable) {}
                nh.postDelayed(this, 2000)
            }
        }
        nh.post(nTick)
        CarLink.startNumbers(ctx,
            { },
            { code, tryNo -> num.text = code.substring(0, 3) + " " + code.substring(3); info.text = T.t("Type these 6 numbers on the other device.") + " (" + tryNo + "/3)" },
            { ok, msg -> try { if (dlg.isShowing) dlg.dismiss() } catch (_: Throwable) {}; T.toast(ctx, if (ok) "Linked. The devices are connected." else msg, Toast.LENGTH_LONG).show(); if (ok) recreate() })
        Handler(Looper.getMainLooper()).postDelayed({ try { if (dlg.isShowing) dlg.dismiss() } catch (_: Throwable) {} }, 5 * 60_000L)
    }

    /** Build 101: this phone TYPES the 6 numbers that the other phone shows. */
    private fun typeNumbersNow() {
        val ctx = this
        val sTxt = NTextView(ctx).apply { text = "Searching for the other device…"; textSize = 15f; setTextColor(p.text); gravity = android.view.Gravity.CENTER; setPadding(Ui.dp(ctx, 20), Ui.dp(ctx, 16), Ui.dp(ctx, 20), Ui.dp(ctx, 8)) }
        val sDlg = TBuilder(ctx).setTitle("Looking for the other device").setView(sTxt).setNegativeButton("Cancel", null).create()
        sDlg.show()
        val sH = Handler(Looper.getMainLooper())
        val sPoll = object : Runnable {
            override fun run() {
                if (!sDlg.isShowing) return
                val n = CarLink.searchNote
                if (n.isEmpty()) { try { sDlg.dismiss() } catch (_: Throwable) {}; return }
                sTxt.text = T.t("Searching for the other device…") + " " + n.substringAfterLast("… ") + "\n" + T.t("Bluetooth search: devices seen") + ": " + CarLink.searchSeen
                sH.postDelayed(this, 500)
            }
        }
        sH.postDelayed(sPoll, 500)
        CarLink.joinNumbers(ctx,
            { deliver ->
                val et = NEditText(ctx).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    filters = arrayOf(android.text.InputFilter.LengthFilter(6))
                    gravity = android.view.Gravity.CENTER
                    textSize = 30f
                    hint = "000000"
                }
                val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(ctx, 24), Ui.dp(ctx, 8), Ui.dp(ctx, 24), 0) }
                box.addView(et)
                val dlg = TBuilder(ctx).setTitle("Type the 6 numbers shown on the other device")
                    .setView(box)
                    .setNegativeButton("Cancel") { _, _ -> deliver(null) }
                    .setPositiveButton("Link") { _, _ -> deliver(et.text.toString()) }
                    .create()
                dlg.setOnDismissListener { deliver(null) }
                dlg.show()
            },
            { ok, msg -> try { if (sDlg.isShowing) sDlg.dismiss() } catch (_: Throwable) {}; T.toast(ctx, msg, Toast.LENGTH_LONG).show(); if (ok) recreate() })
    }

    private fun scanCodeNow() {
        val ctx = this
        try {
            val opts = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder().setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build()
            com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(ctx, opts).startScan()
                .addOnSuccessListener { b ->
                    T.toast(ctx, "Connecting…", Toast.LENGTH_SHORT).show()
                    CarLink.joinWithCode(ctx, b.rawValue ?: "") { ok, msg -> T.toast(ctx, msg, Toast.LENGTH_LONG).show(); if (ok) recreate() }
                }
                .addOnFailureListener { e ->
                    NovaLog.warn("CARLINK", "Code scanner failed: ${e.message}")
                    T.toast(ctx, "The scanner could not open: ${e.message}. It needs Google Play services and internet the first time.", Toast.LENGTH_LONG).show()
                }
        } catch (e: Throwable) {
            T.toast(ctx, "The scanner could not open: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun buildMapBase() {
        val ctx = this
        val cur = BaseMaps.bases.indexOfFirst { it.id == Prefs.baseMap(ctx) }.coerceAtLeast(0)
        val r1 = Ui.row(ctx, p, "🗺", "#5C6BC0", "3.1", "Base map", BaseMaps.title(ctx)) {
            choose("Base map", BaseMaps.bases.map { it.title }, cur) { i -> Prefs.setBaseMap(ctx, BaseMaps.bases[i].id); recreate() }
        }
        val r2 = Ui.switchRow(ctx, p, "🚦", "#5C6BC0", "3.2", "TomTom traffic flow", Prefs.ttFlow(ctx)) { Prefs.setTtFlow(ctx, it) }
        val r3 = Ui.switchRow(ctx, p, "⚠️", "#5C6BC0", "3.3", "TomTom traffic incidents", Prefs.ttIncidents(ctx)) { Prefs.setTtIncidents(ctx, it) }
        val ops = listOf(30, 50, 70, 100)
        val oi = ops.indexOf(Prefs.layerOpacity(ctx)).let { if (it < 0) 1 else it }
        val r4 = Ui.row(ctx, p, "🌓", "#5C6BC0", "3.4", "Layer opacity", "${Prefs.layerOpacity(ctx)} %") {
            choose("Layer opacity", ops.map { "$it %" }, oi) { i -> Prefs.setLayerOpacity(ctx, ops[i]); recreate() }
        }
        val fs = listOf("Slow roads only", "All roads")
        val r5 = Ui.row(ctx, p, "🚥", "#5C6BC0", "3.5", "Flow style", fs[if (Prefs.flowStyle(ctx) == "all") 1 else 0]) {
            choose("Flow style", fs, if (Prefs.flowStyle(ctx) == "all") 1 else 0) { i -> Prefs.setFlowStyle(ctx, if (i == 1) "all" else "slow"); recreate() }
        }
        val r6 = Ui.switchRow(ctx, p, "🔎", "#5C6BC0", "3.6", "Hide flow when zoomed in", Prefs.flowHideZoom(ctx)) { Prefs.setFlowHideZoom(ctx, it) }
        val r7 = Ui.switchRow(ctx, p, "🛣", "#5C6BC0", "3.7", "Mapbox traffic layer", Prefs.mbTraffic(ctx)) { Prefs.setMbTraffic(ctx, it) }
        val r10 = Ui.row(ctx, p, "🗺", "#5C6BC0", "3.10", "Nova offline maps", NovaTiles.info(ctx)) {
            startActivity(Intent(ctx, NovaMapsActivity::class.java))
        }
        val r11 = Ui.switchRow(ctx, p, "🔄", "#5C6BC0", "3.11", "Update the country maps by themselves on Wi-Fi", Prefs.novaMapAuto(ctx)) { Prefs.setNovaMapAuto(ctx, it) }
        val satIds = listOf("mb_satellite", "mb_satstreets", "sat_s2y", "sat_nasa", "sat_s2l")
        val satTitles = satIds.map { id -> BaseMaps.bases.first { it.id == id }.title }
        val r12 = Ui.row(ctx, p, "🛰", "#5C6BC0", "3.12", "Satellite source", BaseMaps.satTitle(ctx)) {
            choose("Satellite source", satTitles, satIds.indexOf(Prefs.satSource(ctx)).coerceAtLeast(0)) { i -> Prefs.setSatSource(ctx, satIds[i]); recreate() }
        }
        val normalBases = BaseMaps.bases.filter { !BaseMaps.isSat(it.id) }
        val nIds = listOf("") + normalBases.map { it.id }
        val nTitles = listOf("Same as 3.1 (the one used before)") + normalBases.map { it.title }
        val r13 = Ui.row(ctx, p, "🔁", "#5C6BC0", "3.13", "Normal view for the button", nTitles[nIds.indexOf(Prefs.btnNormal(ctx)).coerceAtLeast(0)]) {
            choose("Normal view for the button", nTitles, nIds.indexOf(Prefs.btnNormal(ctx)).coerceAtLeast(0)) { i -> Prefs.setBtnNormal(ctx, nIds[i]); recreate() }
        }
        val r14 = Ui.switchRow(ctx, p, "🛰", "#5C6BC0", "3.14", "Map / Satellite button", Prefs.satButton(ctx)) { Prefs.setSatButton(ctx, it) }
        val r15 = Ui.row(ctx, p, "🔑", "#5C6BC0", "3.15", "Sentinel-2 latest: instance ID", if (Prefs.s2LatestKey(ctx).isEmpty()) "Not set" else "✓ Saved (hidden)") {
            val et = NEditText(ctx).apply { setSingleLine(true); hint = "Instance ID, or instance ID|LAYER-NAME" }
            val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(ctx, 24), Ui.dp(ctx, 8), Ui.dp(ctx, 24), 0) }
            box.addView(et)
            TBuilder(ctx).setTitle("Sentinel Hub instance ID")
                .setMessage("Free account at dataspace.copernicus.eu. Create a configuration with a layer named TRUE-COLOR, then type its instance ID here. It is kept encrypted on this phone.")
                .setView(box)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Clear") { _, _ -> Prefs.setS2LatestKey(ctx, ""); recreate() }
                .setPositiveButton("Save") { _, _ -> Prefs.setS2LatestKey(ctx, et.text.toString()); recreate() }
                .show()
        }
        addCard(listOf(r1, r2, r3, r4, r5, r6, r7, r10, r11, r12, r13, r14, r15))
        addNote("3.12 to 3.15 (build 131): the Map / Satellite button on the map switches between your normal map (3.13, or the one you used before) and the satellite source chosen in 3.12. Mapbox satellite is sharp but 1 to 3 years old. Sentinel-2 yearly (EOX, free, 10 m) is the latest full-year picture. NASA daily (free) is new every day but only about 250 m detail. Sentinel-2 latest (free account, 3.15) shows pictures from the last 20 days, with some clouds. Satellite maps need internet and are not replaced by the Nova offline map.")
        addNote("3.10 and 3.11 (build 126): Nova draws its own offline maps from free OpenStreetMap data (Protomaps). Download a map around you, around a saved place, or for a city or a whole country; the page shows the real size first. The maps are stored on this phone and have no tile limit (the 750 limit of 10.5 is only for the Mapbox maps). Mapbox stays the online map: with no internet, Nova shows its own map wherever a saved map covers you (3.1 can also choose it all the time). With 3.11 on (build 160), every map older than 7 days is refreshed on Wi-Fi, never on mobile data, and Nova saves by itself a map strip around each saved route and the whole country where you are, then shows a small notice. With no internet the map switches to the Nova map by itself and back when the internet returns; with no saved map for the place, the route is drawn without a map. Nova routing and search still need internet. Numbers 3.8 and 3.9 were only used by a test build and are not used any more.")
        addNote("3.7 (build 102): Mapbox's own live traffic drawn over the map, using your Mapbox token and not the TomTom allowance. It follows 3.4 opacity and 3.5 flow style (slow roads only, or all roads). Off until you switch it on. Whether Mapbox has traffic data for your area is not confirmed for the UAE: switch it on and look at the map. Changes show the next time the map opens.")
        addNote("3.5 and 3.6 (build 100): the TomTom flow tiles are only about 256 pixels wide, so they look blurry when zoomed in. Slow roads only draws thin lines just on slow or jammed roads; All roads colours every road, free-flowing ones green. With 3.6 on, the flow layer is hidden when you zoom in closer than level 17. Changes show the next time the map opens.")
        addNote("The map changes the next time you open the map screen, and also from the Layers button on the map. Mapbox styles are the default. The TomTom base map and the two traffic layers need the TomTom key (Settings 17.3), internet, and count against your TomTom free allowance (tiles are limited per day). OpenStreetMap standard tiles are free but only for light use. Offline maps stay Mapbox only, and only the Mapbox and TomTom base maps have a dark version. If a base map fails to load Nova goes back to Mapbox and tells you. Traffic layers are drawn under your route, also on the driving screen.")
    }

    private fun buildMapItems() {
        val ctx = this
        val rows = ArrayList<View>()
        PoiMap.cats.forEachIndexed { i, c ->
            rows.add(Ui.switchRow(ctx, p, c.emoji, "#26A69A", "4.${i + 1}", c.title, PoiMap.on(ctx, c.key)) { Prefs.setPoiOn(ctx, c.key, it); PoiMap.selectionChanged() })
        }
        addCard(rows)
        val n = PoiMap.userCams(ctx).size
        addCard(listOf(
            Ui.row(ctx, p, "➕", "#8E44AD", "4.${PoiMap.cats.size + 1}", "Report a camera at my position", "Saved on this phone ($n so far), included in the backup") {
                val l = LocationHub.lastLoc
                if (l == null) { T.toast(ctx, "Waiting for your GPS position…", android.widget.Toast.LENGTH_SHORT).show(); return@row }
                TBuilder(ctx).setTitle("Report a camera here?")
                    .setMessage("A camera marker is saved at your current position and Nova will warn you near it.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Yes, add it") { _, _ ->
                        PoiMap.addUserCam(ctx, com.mapbox.geojson.Point.fromLngLat(l.longitude, l.latitude))
                        recreate()
                    }.show()
            },
            Ui.row(ctx, p, "🗑", "#D9534F", "4.${PoiMap.cats.size + 2}", "Remove my cameras", "Deletes the cameras I added") {
                confirmClear("Remove my cameras?") { Prefs.setMyCams(ctx, "[]"); PoiMap.changed(); recreate() }
            }
        ))
        addNote("Map items come from OpenStreetMap through the Overpass service. Internet is needed the first time an area is looked at; after that it is kept on the phone for 24 hours. Icons show when the map is zoomed in (busy kinds such as parking and restaurants only when zoomed in closer), also during a trip. Tap an icon for its name, distance, opening hours if known, Go there and Share. The data is made by volunteers: some items are missing, old or in the wrong place. Never rely on it alone.")
    }

    private fun buildPermissions() {
        val ctx = this
        fun granted(perm: String) = checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED
        fun st(ok: Boolean) = if (ok) "✓ Allowed" else "✗ Not allowed (tap to allow)"
        val sdk = android.os.Build.VERSION.SDK_INT

        val overlay = android.provider.Settings.canDrawOverlays(ctx)
        val r1 = Ui.row(ctx, p, "🪟", "#4C7DF0", "15.1", "Display over other apps", st(overlay) + "\nFor a small floating window above other apps") {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (_: Throwable) { appSettings() }
        }

        val fine = granted(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val bg = if (sdk < 29) fine else granted(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        val r2 = Ui.row(ctx, p, "📍", "#26A69A", "15.2", "Location: Allow all the time", st(bg) + "\nSo navigation can keep working with the screen off") {
            when {
                !fine -> requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 17)
                sdk == 29 -> requestPermissions(arrayOf(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION), 17)
                else -> {
                    T.toast(ctx, "Open Permissions, then Location, then choose Allow all the time.", Toast.LENGTH_LONG).show()
                    appSettings()
                }
            }
        }

        val notif = androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        val r3 = Ui.row(ctx, p, "🔔", "#FF8A00", "15.3", "Notifications", st(notif) + "\nFor the navigation notice and alerts") {
            if (sdk >= 33 && !granted(android.Manifest.permission.POST_NOTIFICATIONS)) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 17)
            } else try {
                startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
            } catch (_: Throwable) { appSettings() }
        }

        val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
        val free = pm.isIgnoringBatteryOptimizations(packageName)
        val r4 = Ui.row(ctx, p, "🔋", "#3DBE6E", "15.4", "Battery: Unrestricted", st(free) + "\nStops Android from putting Nova to sleep") {
            try {
                startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
                try { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Throwable) { appSettings() }
            }
        }

        val mic = granted(android.Manifest.permission.RECORD_AUDIO)
        val r5 = Ui.row(ctx, p, "🎤", "#8E44AD", "15.5", "Microphone", st(mic) + "\nFor voice search") {
            if (!mic) requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 17) else appSettings()
        }
        val allFiles = if (sdk >= 30) android.os.Environment.isExternalStorageManager() else true
        val legacyFiles = sdk < 29
        val storeOk = DownloadStore.hasStoragePermission(ctx)
        val r6 = Ui.row(ctx, p, "📁", "#5C6BC0", "15.6", if (legacyFiles) "Storage (Download folder)" else "All files access",
            (if (legacyFiles) st(storeOk) else if (sdk >= 30) st(allFiles) else "Not needed on this Android") +
                (if (legacyFiles) "\nLets Nova make Download/NovaNavigation and save backups, logs and updates there" else "\nLets Nova replace its own old log and report files in Download")) {
            if (legacyFiles) {
                if (!storeOk) requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 17) else appSettings()
            } else if (sdk >= 30) {
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Throwable) {
                    try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Throwable) { appSettings() }
                }
            }
        }
        val boot = Ui.switchRow(ctx, p, "🔌", "#E5484D", "15.7", "Start Nova when the device starts", Prefs.autoBoot(ctx)) { on ->
            if (!on) { Prefs.setAutoBoot(ctx, false) } else {
                TBuilder(ctx).setTitle("Start Nova when the device starts?")
                    .setMessage("After every start of this device Nova starts by itself in the background (Car link if it is on, update check). It uses a little battery.")
                    .setCancelable(false)
                    .setNegativeButton("No") { _, _ -> recreate() }
                    .setPositiveButton("Yes") { _, _ -> Prefs.setAutoBoot(ctx, true); recreate() }
                    .show()
            }
        }
        val bootOpen = Ui.switchRow(ctx, p, "🗺", "#E5484D", "15.8", "Open the map when the device starts", Prefs.autoBootOpen(ctx)) { on ->
            Prefs.setAutoBootOpen(ctx, on)
            if (on && !android.provider.Settings.canDrawOverlays(ctx)) {
                T.toast(ctx, "Opening the map needs 15.1 Display over other apps. Allow it on the next screen.", Toast.LENGTH_LONG).show()
                try { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (_: Throwable) { appSettings() }
            }
        }
        val r9 = Ui.row(ctx, p, "📶", "#5C6BC0", "15.9", "Permission to start at boot", "✓ Allowed by Android (no question needed)\nOpening the map also needs 15.1: " + (if (overlay) "✓ Allowed" else "✗ Not allowed"))
        addCard(listOf(r1, r2, r3, r4, r5, r6, boot, bootOpen, r9))
        addNote("15.7 to 15.9: with 15.7 on, Nova starts by itself in the background when the device starts (Car link if it is on, the update check). With 15.8 on it also opens the map about 4 seconds later; Android allows that only with 15.1 Display over other apps. Some phones (Ulefone, Oppo, realme and many car boxes) have their own Auto-start or Startup manager that blocks apps: if Nova does not start after a restart, allow Nova there and set the battery to Unrestricted (15.4). Both switches belong to this device and are not restored from a backup made on another one. Each start is written to Issues & history (BOOT).")
        addNote("Android never lets an app give itself these permissions: you switch each one on, and the status here updates when you come back. Allowing them changes nothing yet: the floating window and navigation with the screen off are not built, so nothing in Nova uses 15.1 to 15.4 today. Voice search uses Android's own voice screen and works with or without 15.5. On the Ulefone the Android screens may look different from the description.")
    }

    private fun buildPage(id: String) {
        val ctx = this
        when (id) {
            "general" -> {
                val langs = listOf("auto" to "Automatic (follows the phone)", "en" to "English", "ar" to "العربية", "fr" to "Français")
                fun langLabel(v: String) = langs.firstOrNull { it.first == v }?.second ?: langs[0].second
                val langRow = Ui.row(ctx, p, "🌐", "#29B6D6", "1.1", "App language", langLabel(Prefs.appLangRaw(ctx)))
                langRow.setOnClickListener {
                    choose("App language", langs.map { it.second }, langs.indexOfFirst { it.first == Prefs.appLangRaw(ctx) }.coerceAtLeast(0)) { i ->
                        Prefs.setAppLang(ctx, langs[i].first)
                        T.refresh(ctx)
                        recreate()
                    }
                }
                val units = Ui.row(ctx, p, "📏", "#4C7DF0", "1.2", "Units", "Kilometres, km/h, 24-hour clock (fixed)")
                val help = Ui.row(ctx, p, "📖", "#34A853", "1.4", "Help & tutorials", "How it works and a guide for each provider") {
                    startActivity(Intent(ctx, GuideActivity::class.java).putExtra("guide", "overview"))
                }
                addCard(listOf(langRow, units))
                addNote("1.3  Your name (shown in the menu)")
                content.addView(field(Prefs.userName(ctx), "Name", false) { Prefs.setUserName(ctx, it) })
                addCard(listOf(help))
                addNote("1.1 is the language of the screens, the tutorials, the search results and Ask AI. Automatic follows the phone (English, Arabic or French; English for any other phone language). Arabic reads right to left. The spoken directions have their own language in 5.3. Digits stay 0-9 and distances stay in km and km/h.")
            }
            "map" -> {
                val modes = listOf("auto", "day", "night")
                val row = Ui.row(ctx, p, "🌗", "#34A853", "2.1", "Colour scheme", Theme.label(Prefs.themeMode(ctx)))
                row.setOnClickListener {
                    choose("Colour scheme", modes.map { Theme.label(it) }, modes.indexOf(Prefs.themeMode(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setThemeMode(ctx, modes[i])
                        Theme.apply(ctx)
                        recreate()
                    }
                }
                val dirRow = Ui.row(ctx, p, "🧭", "#34A853", "2.2", "Map direction", if (Prefs.northUp(ctx)) "North up" else "Heading up (follows your drive)")
                dirRow.setOnClickListener {
                    choose("Map direction", listOf("Heading up (follows your drive)", "North up"), if (Prefs.northUp(ctx)) 1 else 0) { i ->
                        Prefs.setNorthUp(ctx, i == 1)
                        Ui.setSub(dirRow, if (i == 1) "North up" else "Heading up (follows your drive)")
                    }
                }
                val iconKeys = VehicleIcon.all.map { it.first }
                val iconRow = Ui.row(ctx, p, "🚗", "#34A853", "2.3", "Vehicle icon", VehicleIcon.label(Prefs.vehicleIcon(ctx)))
                iconRow.setOnClickListener {
                    choose("Vehicle icon", VehicleIcon.all.map { it.second }, iconKeys.indexOf(Prefs.vehicleIcon(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setVehicleIcon(ctx, iconKeys[i])
                        Ui.setSub(iconRow, VehicleIcon.label(iconKeys[i]))
                    }
                }
                val sizes = listOf("small" to "Small", "normal" to "Normal", "large" to "Large")
                val sizeRow = Ui.row(ctx, p, "🔎", "#34A853", "2.4", "Icon size", sizes.first { it.first == Prefs.iconSize(ctx) }.second)
                sizeRow.setOnClickListener {
                    choose("Icon size", sizes.map { it.second }, sizes.indexOfFirst { it.first == Prefs.iconSize(ctx) }.coerceAtLeast(0)) { i ->
                        Prefs.setIconSize(ctx, sizes[i].first)
                        Ui.setSub(sizeRow, sizes[i].second)
                    }
                }
                addCard(listOf(row, dirRow, iconRow, sizeRow))
                addNote("2.3 and 2.4 change the vehicle on the map from the next trip. The default is the arrow. The compass button on the driving screen changes this too. Auto switches at sunrise and sunset where you are, worked out on the phone. Day and Night stay as you set them. It changes the map and every screen. During a trip the map keeps the colours it started with.")
                fun pctLbl(v: Int) = (if (v > 0) "+" else if (v < 0) "−" else "") + Math.abs(v) + " %"
                fun scaleSub() = T.t("Portrait") + " " + pctLbl(Prefs.uiPctPort(ctx)) + " · " + T.t("Landscape") + " " + pctLbl(Prefs.uiPctLand(ctx))
                val btnNames = listOf("N" to "N  Compass", "ZI" to "+  Zoom in", "ZO" to "−  Zoom out", "IT" to "Items  Map items", "MP" to "Map  Satellite / map", "AI" to "AI  Ask AI",
                    "GP" to "GPS  Satellites badge", "FD" to "Find  Search", "SN" to "Sound  Voice, beeps, mute", "SH" to "Share  Share route", "EN" to "End  End navigation")
                fun btnSub() = (btnNames.size - Prefs.rightOff(ctx).count { id -> btnNames.any { it.first == id } }).toString() + " " + T.t("of") + " " + btnNames.size + " " + T.t("shown") + " · " + T.t("Menu is always on")
                val scaleRow = Ui.row(ctx, p, "📐", "#34A853", "2.16", "Screen size (buttons and bars)", scaleSub())
                val btnRow = Ui.row(ctx, p, "🔘", "#34A853", "2.17", "Right buttons", btnSub())
                scaleRow.setOnClickListener {
                    var port = Prefs.uiPctPort(ctx); var land = Prefs.uiPctLand(ctx)
                    val seeks = ArrayList<android.widget.SeekBar>()
                    val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; val q = Ui.dp(ctx, 20); setPadding(q, q / 2, q, 0) }
                    fun addSeek(title: String, start: Int, set: (Int) -> Unit) {
                        val t = TextView(ctx).apply { textSize = 16f; setTextColor(p.text); setPadding(0, Ui.dp(ctx, 12), 0, 0) }
                        val sb = android.widget.SeekBar(ctx).apply { max = 20; progress = (start + 50) / 5 }
                        fun upd() { t.text = T.t(title) + ":  " + pctLbl(sb.progress * 5 - 50) }
                        upd()
                        sb.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s: android.widget.SeekBar?, v: Int, u: Boolean) { set(v * 5 - 50); upd() }
                            override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                            override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
                        })
                        box.addView(t); box.addView(sb); seeks.add(sb)
                    }
                    addSeek("Portrait", port) { port = it }
                    addSeek("Landscape", land) { land = it }
                    val autoBox = android.widget.CheckBox(ctx).apply { text = T.t("Automatic screen size (car screen = 100 %)"); isChecked = Prefs.uiAuto(ctx); setTextColor(p.text) }
                    box.addView(autoBox)
                    val hint = TextView(ctx).apply { text = T.t("The percentage is added on top of the automatic fit. The map is not scaled. Buttons never go below a safe tapping size."); textSize = 13f; setTextColor(p.sub); setPadding(0, Ui.dp(ctx, 8), 0, 0) }
                    box.addView(hint)
                    val dlg = TBuilder(this).setTitle(T.t("Screen size")).setView(box).setNegativeButton("Cancel", null)
                        .setNeutralButton(T.t("Reset to 0 %"), null)
                        .setPositiveButton(T.t("Apply")) { _, _ ->
                            Prefs.setUiPct(ctx, port, land); Prefs.setUiAuto(ctx, autoBox.isChecked)
                            Ui.setSub(scaleRow, scaleSub())
                        }.create()
                    dlg.show()
                    dlg.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { for (sb in seeks) sb.progress = 10 }
                    dlg.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
                }
                btnRow.setOnClickListener {
                    val off = Prefs.rightOff(ctx)
                    val checked = BooleanArray(btnNames.size) { btnNames[it].first !in off }
                    TBuilder(this).setTitle(T.t("Right buttons")).setMultiChoiceItems(btnNames.map { T.t(it.second) }.toTypedArray(), checked) { _, i, c -> checked[i] = c }
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton(T.t("Save")) { _, _ ->
                            Prefs.setRightOff(ctx, btnNames.indices.filter { !checked[it] }.map { btnNames[it].first }.toSet())
                            Ui.setSub(btnRow, btnSub())
                        }.show()
                }
                fun rbSub() = T.t("Portrait") + " " + Prefs.rbSize(ctx, false) + " %" + " · " + T.t("Landscape") + " " + Prefs.rbSize(ctx, true) + " %"
                val rbRow = Ui.row(ctx, p, "↕️", "#34A853", "2.18", "Right buttons: size and position", rbSub())
                rbRow.setOnClickListener {
                    var sP = Prefs.rbSize(ctx, false); var sL = Prefs.rbSize(ctx, true)
                    var mP = Prefs.rbMove(ctx, false); var mL = Prefs.rbMove(ctx, true)
                    val seeks = ArrayList<Triple<android.widget.SeekBar, Int, Int>>()
                    val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; val q = Ui.dp(ctx, 20); setPadding(q, q / 2, q, 0) }
                    fun addSeek(title: String, start: Int, lo: Int, step: Int, steps: Int, unit: String, set: (Int) -> Unit) {
                        val t = TextView(ctx).apply { textSize = 15f; setTextColor(p.text); setPadding(0, Ui.dp(ctx, 10), 0, 0) }
                        val sb = android.widget.SeekBar(ctx).apply { max = steps; progress = ((start - lo) / step).coerceIn(0, steps) }
                        fun upd() { val v = lo + sb.progress * step; t.text = T.t(title) + ":  " + (if (unit == "dp" && v > 0) "+" else "") + v + " " + unit }
                        upd()
                        sb.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(s: android.widget.SeekBar?, v: Int, u: Boolean) { set(lo + v * step); upd() }
                            override fun onStartTrackingTouch(s: android.widget.SeekBar?) {}
                            override fun onStopTrackingTouch(s: android.widget.SeekBar?) {}
                        })
                        box.addView(t); box.addView(sb); seeks.add(Triple(sb, (if (unit == "%") 100 else 0) - lo, step))
                    }
                    addSeek("Portrait size", sP, 50, 5, 30, "%") { sP = it }
                    addSeek("Landscape size", sL, 50, 5, 30, "%") { sL = it }
                    addSeek("Portrait up / down", mP, -40, 5, 68, "dp") { mP = it }
                    addSeek("Landscape up / down", mL, -40, 5, 68, "dp") { mL = it }
                    val colBox = android.widget.CheckBox(ctx).apply { text = T.t("Second column when they do not fit"); isChecked = Prefs.rbCols(ctx); setTextColor(p.text) }
                    box.addView(colBox)
                    val hint = TextView(ctx).apply { text = T.t("100 % makes the buttons fill the free space between the top and bottom bars. Below 100 % they get smaller, above 100 % a second column opens. Up / down moves them between the bars. + and − are on the left under Record. Menu is a square at the bottom. With the switch off, the buttons shrink to fit one column."); textSize = 13f; setTextColor(p.sub); setPadding(0, Ui.dp(ctx, 8), 0, 0) }
                    box.addView(hint)
                    val sv = android.widget.ScrollView(ctx); sv.addView(box)
                    val dlg = TBuilder(this).setTitle(T.t("Right buttons: size and position")).setView(sv).setNegativeButton("Cancel", null)
                        .setNeutralButton(T.t("Reset"), null)
                        .setPositiveButton(T.t("Apply")) { _, _ ->
                            Prefs.setRb(ctx, sP, sL, mP, mL, colBox.isChecked)
                            Ui.setSub(rbRow, rbSub())
                        }.create()
                    dlg.show()
                    dlg.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                        for ((i, e) in seeks.withIndex()) e.first.progress = if (i < 2) 10 else 8
                        colBox.isChecked = true
                    }
                    dlg.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
                }
                addCard(listOf(scaleRow, btnRow, rbRow))
                addNote("2.16 and 2.17 (build 190): everything above the map follows the screen: the car screen is the 100 % benchmark and other screens are scaled by their height. The two sliders are added on top, one for portrait and one for landscape. 2.17 chooses which buttons show on the right; the column is fixed at the bottom with the Menu button, so fewer buttons shorten it from the top. 2.18 (build 192, filling the space from build 193) sets the size of the right buttons and moves them up or down, separately for portrait and landscape. When they do not fit in one column Nova adds a second column. The top and bottom bars always use the full width of the screen.")
            }
            "voice" -> {
                val vls = listOf("en" to "English", "ar" to "العربية", "fr" to "Français")
                fun vLabel() = vls.first { it.first == Prefs.voiceLang(ctx) }.second
                val vRow = Ui.row(ctx, p, "🗣", "#1E9BFF", "5.3", "Voice language", vLabel() + if (Prefs.voiceLangRaw(ctx).isBlank()) " (follows the phone)" else "")
                vRow.setOnClickListener {
                    choose("Voice language", vls.map { it.second }, vls.indexOfFirst { it.first == Prefs.voiceLang(ctx) }.coerceAtLeast(0)) { i ->
                        Prefs.setVoiceLang(ctx, vls[i].first)
                        Ui.setSub(vRow, vls[i].second)
                    }
                }
                val test = Ui.row(ctx, p, "🔊", "#1E9BFF", "5.2", "Hear a sample", "Plays a short sentence in the voice language") {
                    val l = Prefs.voiceLang(ctx)
                    val vg = VoiceGuide(ctx, l)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        if (!vg.languageOk) {
                            TBuilder(ctx)
                                .setTitle("No voice for ${vls.first { it.first == l }.second}")
                                .setMessage("This phone has no voice installed for that language. Install it in Android settings › Text-to-speech, then try again.")
                                .setNegativeButton("Close", null)
                                .setPositiveButton("Open Android voice settings") { _, _ ->
                                    try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                                    catch (_: Throwable) { try { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) } catch (_: Throwable) {} }
                                }
                                .show()
                        } else vg.speak(VoiceGuide.phrase(l, "test"))
                    }, 1200)
                }
                addCard(listOf(
                    Ui.switchRow(ctx, p, "🗣", "#1E9BFF", "5.1", "Speak the directions", Prefs.voiceOn(ctx)) { Prefs.setSoundMode(ctx, if (it) "voice" else "mute") },
                    test,
                    vRow,
                    Ui.switchRow(ctx, p, "🧭", "#34A853", "5.4", "Say the compass direction", Prefs.compassVoice(ctx)) { Prefs.setCompassVoice(ctx, it) }
                ))
                content.addView(Ui.header(ctx, p, "Sound alerts"))
                val smNames = listOf("Voice", "Beeps (1, 2 or 3)", "Mute")
                val smIds = listOf("voice", "beep", "mute")
                val smRow = Ui.row(ctx, p, "🔔", "#1E9BFF", "5.10", "Sound mode", smNames[smIds.indexOf(Prefs.soundMode(ctx)).coerceAtLeast(0)])
                smRow.setOnClickListener {
                    choose("Sound mode", smNames, smIds.indexOf(Prefs.soundMode(ctx)).coerceAtLeast(0)) { i -> Prefs.setSoundMode(ctx, smIds[i]); recreate() }
                }
                val beepRow = Ui.row(ctx, p, "🔔", "#1E9BFF", "5.14", "Hear the beeps", "1 beep, 2 beeps, 3 beeps") {
                    choose("Hear the beeps", listOf("1 beep (information)", "2 beeps (warning)", "3 beeps (urgent)"), 0) { i -> Beeper.play(ctx, i + 1) }
                }
                addCard(listOf(smRow, beepRow))
                addNote("5.10 (build 131): Voice speaks the directions. Beeps plays no voice: 1 beep for information, 2 for a warning, 3 for urgent. Mute is silent. The voice button on the driving screen opens the same three choices.")
                addNote("5.15 Levels: 1 beep = turns, lane advice, arriving, traffic lights, a faster route. 2 beeps = over speed, speed camera, jam ahead, rerouting. 3 beeps = accident or road closed ahead, GPS signal disturbed.")
                content.addView(Ui.header(ctx, p, "Voice sound"))
                val vl = Prefs.voiceLang(ctx)
                fun sample() {
                    val vg = VoiceGuide(ctx, vl)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ vg.speak(VoiceGuide.phrase(vl, "test")) }, 1200)
                }
                val engRow = Ui.row(ctx, p, "⚙", "#1E9BFF", "5.5", "Speech engine", Prefs.ttsEngine(ctx).ifBlank { "Phone default" })
                engRow.setOnClickListener {
                    VoiceGuide.withVoices(ctx, null) { _, engines ->
                        val names = listOf("Phone default") + engines.map { it.label }
                        val ids = listOf("") + engines.map { it.name }
                        choose("Speech engine", names, ids.indexOf(Prefs.ttsEngine(ctx)).coerceAtLeast(0)) { i ->
                            Prefs.setTtsEngine(ctx, ids[i]); Prefs.setTtsVoice(ctx, vl, "")
                            Ui.setSub(engRow, names[i]); sample()
                        }
                    }
                }
                val vcRow = Ui.row(ctx, p, "🎙", "#1E9BFF", "5.6", "Voice", Prefs.ttsVoice(ctx, vl).ifBlank { "Automatic" })
                vcRow.setOnClickListener {
                    VoiceGuide.withVoices(ctx, Prefs.ttsEngine(ctx).ifBlank { null }) { voices, _ ->
                        val list = voices.filter { it.locale.language == vl }.sortedByDescending { it.quality }
                        if (list.isEmpty()) { T.toast(ctx, "This engine has no voice for the voice language. Use 5.10 to install one.", Toast.LENGTH_LONG).show(); return@withVoices }
                        val names = listOf("Automatic") + list.map { it.name + " · " + (if (it.isNetworkConnectionRequired) "needs internet" else "offline") }
                        val cur = if (Prefs.ttsVoice(ctx, vl).isBlank()) 0 else (list.indexOfFirst { it.name == Prefs.ttsVoice(ctx, vl) } + 1).coerceAtLeast(0)
                        choose("Voice", names, cur) { i ->
                            val n = if (i == 0) "" else list[i - 1].name
                            Prefs.setTtsVoice(ctx, vl, n); Ui.setSub(vcRow, n.ifBlank { "Automatic" }); sample()
                        }
                    }
                }
                val rates = listOf(70, 85, 100, 115, 130)
                val rateRow = Ui.row(ctx, p, "⏩", "#1E9BFF", "5.7", "Speech speed", "${Prefs.ttsRate(ctx)} %")
                rateRow.setOnClickListener {
                    choose("Speech speed", rates.map { "$it %" }, rates.indexOf(Prefs.ttsRate(ctx)).coerceAtLeast(2)) { i ->
                        Prefs.setTtsRate(ctx, rates[i]); Ui.setSub(rateRow, "${rates[i]} %"); sample()
                    }
                }
                val pitches = listOf(80, 90, 100, 110, 120)
                val pitchRow = Ui.row(ctx, p, "🎚", "#1E9BFF", "5.8", "Voice pitch", "${Prefs.ttsPitch(ctx)} %")
                pitchRow.setOnClickListener {
                    choose("Voice pitch", pitches.map { "$it %" }, pitches.indexOf(Prefs.ttsPitch(ctx)).coerceAtLeast(2)) { i ->
                        Prefs.setTtsPitch(ctx, pitches[i]); Ui.setSub(pitchRow, "${pitches[i]} %"); sample()
                    }
                }
                val arModes = listOf("script", "none", "all")
                val arLabels = listOf("Only names in Arabic letters", "No street names", "All street names")
                val arRow = Ui.row(ctx, p, "🔤", "#1E9BFF", "5.9", "Arabic voice: street names", arLabels[arModes.indexOf(Prefs.arNames(ctx)).coerceAtLeast(0)])
                arRow.setOnClickListener {
                    choose("Arabic voice: street names", arLabels, arModes.indexOf(Prefs.arNames(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setArNames(ctx, arModes[i]); Ui.setSub(arRow, arLabels[i])
                    }
                }
                val instRow = Ui.row(ctx, p, "⬇", "#1E9BFF", "5.10", "Install a better voice", "Opens the Android voice settings")
                instRow.setOnClickListener {
                    try { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                    catch (_: Throwable) { try { startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) } catch (_: Throwable) {} }
                }
                val spkRow = Ui.row(ctx, p, "🔈", "#1E9BFF", "5.11", "Speaker check", "Where the voice plays and how loud")
                spkRow.setOnClickListener {
                    val am = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                    val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { d ->
                        when (d.type) {
                            android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
                            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth: ${d.productName}"
                            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headset"
                            android.media.AudioDeviceInfo.TYPE_USB_DEVICE, android.media.AudioDeviceInfo.TYPE_USB_HEADSET -> "USB audio"
                            android.media.AudioDeviceInfo.TYPE_HDMI -> "HDMI"
                            else -> null
                        }
                    }.distinct()
                    val vol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                    val maxV = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                    val vg = VoiceGuide(ctx, vl)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        val msg = "Sound goes to: ${outs.joinToString(", ").ifEmpty { "unknown" }}\nVolume: $vol of $maxV" +
                            (if (vol == 0) "\nThe volume is 0: raise it with the volume keys." else "") +
                            (if (!vg.languageOk) "\nThis device has no voice for the voice language. Use 5.10 to install one." else "\nA sample sentence is playing now.")
                        if (vg.languageOk) vg.speak(VoiceGuide.phrase(vl, "test"))
                        TBuilder(ctx).setTitle("Speaker check").setMessage(msg).setPositiveButton("Close", null).show()
                    }, 1200)
                }
                val learnRow = Ui.row(ctx, p, "🧠", "#1E9BFF", "5.15", "Places Nova learned from you", "Words you said or typed and the place you chose")
                learnRow.setOnClickListener {
                    val l = VoiceLearn.list(ctx).sortedByDescending { it.last }
                    if (l.isEmpty()) { TBuilder(ctx).setTitle("Places Nova learned from you").setMessage("Nothing yet. When you search by voice or by typing and choose a place, it is remembered here, on this phone only.").setPositiveButton("Close", null).show() }
                    else {
                        val items = l.map { "\u201C${it.phrase}\u201D \u2192 ${it.name}  \u00D7${it.n}" }
                        TBuilder(ctx).setTitle("Tap a line to delete it").setItems(items.toTypedArray()) { _, i ->
                            TBuilder(ctx).setTitle("Delete this line?").setMessage(items[i]).setNegativeButton("No", null)
                                .setPositiveButton("Delete") { _, _ -> VoiceLearn.remove(ctx, l[i]); Ui.setSub(learnRow, "${VoiceLearn.list(ctx).size} lines") }.show()
                        }.setNeutralButton("Delete all") { _, _ ->
                            TBuilder(ctx).setTitle("Delete everything Nova learned?").setMessage("This cannot be undone.").setNegativeButton("No", null)
                                .setPositiveButton("Delete all") { _, _ -> VoiceLearn.clear(ctx); Ui.setSub(learnRow, "Nothing yet") }.show()
                        }.setNegativeButton("Close", null).show()
                    }
                }
                addCard(listOf(engRow, vcRow, rateRow, pitchRow, arRow, instRow, spkRow, learnRow))
                addNote("5.5 to 5.8 change how the phone's own voice sounds; a sample plays after each change. 5.9: the Arabic voice reads English street names badly, so by default it skips names written in Latin letters (distances and turns are still spoken). 5.10 opens Android's voice settings, where Google's Speech Services can add a better Arabic voice. 5.11 shows where the sound goes (phone speaker, Bluetooth, USB) and the volume. 5.15 lists the places Nova learned from your searches (kept only on this phone); you can delete any line or all.")
                addNote("5.3 is only for the voice and the banner and Next turns texts during a trip; the screens keep the app language (1.1). Before you choose, it follows the phone if the phone is English, Arabic or French, otherwise English. A new language is used from the next trip. 5.4: when the map is North up, the voice adds the direction after each instruction, for example: turn left, heading east.")
            }
            "navigation" -> {
                val autoVals = listOf(0, 10, 15, 30, 60)
                fun autoLabel(v: Int) = if (v == 0) "Off" else "$v seconds"
                val autoRow = Ui.row(ctx, p, "↩", "#4C7DF0", "6.9", "Return to navigation automatically", autoLabel(Prefs.autoReturn(ctx)))
                autoRow.setOnClickListener {
                    choose("After no touch for", autoVals.map { autoLabel(it) }, autoVals.indexOf(Prefs.autoReturn(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setAutoReturn(ctx, autoVals[i])
                        Ui.setSub(autoRow, autoLabel(autoVals[i]))
                    }
                }
                val warnVals = listOf(10, 20, 30, 40, 0)
                fun warnLabel(v: Int) = if (v == 0) "Any distance" else "$v min"
                val warnRow = Ui.row(ctx, p, "⏳", "#E5484D", "6.22", "Warn only if the problem is within", warnLabel(Prefs.warnWithinMin(ctx)))
                warnRow.setOnClickListener {
                    choose("Warn only if the problem is within", warnVals.map { warnLabel(it) }, warnVals.indexOf(Prefs.warnWithinMin(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setWarnWithinMin(ctx, warnVals[i])
                        Ui.setSub(warnRow, warnLabel(warnVals[i]))
                    }
                }
                val unpaved = Ui.row(ctx, p, "🛞", "#C0651E", "6.4", "Unpaved roads", if (Prefs.allowUnpaved(ctx)) "Allow" else "Don't allow")
                unpaved.setOnClickListener {
                    choose("Unpaved roads", listOf("Don't allow", "Allow"), if (Prefs.allowUnpaved(ctx)) 1 else 0) { i ->
                        Prefs.setAllowUnpaved(ctx, i == 1)
                        Ui.setSub(unpaved, if (i == 1) "Allow" else "Don't allow")
                    }
                }
                content.addView(Ui.header(ctx, p, "Preferences"))
                addCard(listOf(
                    Ui.switchRow(ctx, p, "🚧", "#F25C5C", "6.1", "Avoid toll roads", Prefs.avoidToll(ctx)) { Prefs.setAvoidToll(ctx, it) },
                    Ui.switchRow(ctx, p, "⛴", "#1EB5F0", "6.2", "Avoid ferries", Prefs.avoidFerry(ctx)) { Prefs.setAvoidFerry(ctx, it) },
                    Ui.switchRow(ctx, p, "🛣", "#3DBE6E", "6.3", "Avoid freeways", Prefs.avoidMotorway(ctx)) { Prefs.setAvoidMotorway(ctx, it) },
                    unpaved
                ))
                addNote("Applied to the next route you search. Unpaved roads: Mapbox and TomTom only. OpenStreetMap may ignore these choices.")
                content.addView(Ui.header(ctx, p, "While driving"))
                addCard(listOf(
                    Ui.switchRow(ctx, p, "⟳", "#4C7DF0", "6.5", "Roundabout diagram", Prefs.roundaboutOn(ctx)) { Prefs.setRoundaboutOn(ctx, it) },
                    Ui.switchRow(ctx, p, "📱", "#26A69A", "6.6", "Keep the screen on", Prefs.keepScreen(ctx)) { Prefs.setKeepScreen(ctx, it) },
                    Ui.switchRow(ctx, p, "⏱", "#FF8A00", "6.7", "Suggest a faster route", Prefs.fasterRoute(ctx)) { Prefs.setFasterRoute(ctx, it) },
                    Ui.row(ctx, p, "🚗", "#1EA7E8", "6.8", "Vehicle details", "Open page 5") { open("vehicle") },
                    autoRow,
                    Ui.switchRow(ctx, p, "〰", "#8E6CF0", "6.10", "Smooth car movement", Prefs.smoothMove(ctx)) { Prefs.setSmoothMove(ctx, it) },
                    Ui.switchRow(ctx, p, "🚇", "#5C6BC0", "6.18", "Tunnel mode (keep my place, dark screen)", Prefs.tunnelMode(ctx)) { Prefs.setTunnelMode(ctx, it) },
                    Ui.switchRow(ctx, p, "🚦", "#E53935", "6.19", "Traffic lights ahead (bigger, with a warning)", Prefs.trafficLights(ctx)) { Prefs.setTrafficLights(ctx, it) },
                    Ui.switchRow(ctx, p, "🪟", "#1CA3DC", "6.20", "Floating window while driving (when I leave Nova)", Prefs.pipOn(ctx)) { Prefs.setPipOn(ctx, it) },
                    Ui.row(ctx, p, "🧩", "#7E57C2", "6.21", "Edit layout", "Move, resize, recolour or hide each element of the driving screen") {
                        if (LocationHub.tracking) T.toast(ctx, "Not while a trip is running.", android.widget.Toast.LENGTH_LONG).show()
                        else startActivity(Intent(ctx, EditLayoutActivity::class.java))
                    },
                    warnRow
                ))
                val maxVals = listOf(1, 2, 3, 4, 6, 8)
                val maxRow = Ui.row(ctx, p, "🧭", "#1EA7E8", "6.11", "Maximum routes", "${Prefs.routeMax(ctx)}")
                maxRow.setOnClickListener {
                    choose("Maximum routes", maxVals.map { "$it" }, maxVals.indexOf(Prefs.routeMax(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setRouteMax(ctx, maxVals[i])
                        Ui.setSub(maxRow, "${maxVals[i]}")
                    }
                }
                content.addView(Ui.header(ctx, p, "Route options"))
                addCard(listOf(
                    maxRow,
                    Ui.switchRow(ctx, p, "🗺", "#1E9BFF", "6.12", "Routes from Mapbox", Prefs.routeSrc(ctx, Prefs.MAPBOX)) { Prefs.setRouteSrc(ctx, Prefs.MAPBOX, it) },
                    Ui.switchRow(ctx, p, "🚦", "#F25C5C", "6.13", "Routes from TomTom", Prefs.routeSrc(ctx, Prefs.TOMTOM)) { Prefs.setRouteSrc(ctx, Prefs.TOMTOM, it) },
                    Ui.switchRow(ctx, p, "📍", "#3DBE6E", "6.14", "Routes from Google", Prefs.routeSrc(ctx, Prefs.GOOGLE)) { Prefs.setRouteSrc(ctx, Prefs.GOOGLE, it) },
                    Ui.switchRow(ctx, p, "🌍", "#8E6CF0", "6.15", "Routes from OpenStreetMap", Prefs.routeSrc(ctx, Prefs.OSM)) { Prefs.setRouteSrc(ctx, Prefs.OSM, it) },
                    Ui.switchRow(ctx, p, "🔀", "#FF8A00", "6.16", "Mapbox variants (no toll, shortest, less highway)", Prefs.routeVariants(ctx)) { Prefs.setRouteVariants(ctx, it) },
                    Ui.switchRow(ctx, p, "↔", "#26A69A", "6.17", "Other roads (forced corridors)", Prefs.routeCorridors(ctx)) { Prefs.setRouteCorridors(ctx, it) }
                ))
                addNote("6.11 is the most routes shown (the fastest is always first). 6.12 to 6.15: Nova asks every provider that is on and has a key, and keeps the different routes. 6.16 works when Mapbox is your first provider. 6.17 asks for routes through hidden points on parallel roads and drops those over 25% slower or 35% longer. More sources mean a slower search. Not used with Leave later or with stops.")
                addNote("Navigation works while the app is open on screen. Use a car holder and charger.")
                addNote("6.22 (build 100): the Faster route card (6.7) and the early warning (7.5) stay silent for a jam, accident or closure that you would reach in more than this many minutes of driving. The card shows how far away it is and the Where button shows it on the map. Any distance switches the limit off.")
                addNote("Smooth car movement glides the icon and map between GPS fixes. It applies from the next navigation.")
                addNote("6.18: when the GPS goes quiet while you drive on the route (a tunnel), Nova keeps your car on the route at your last speed for up to 10 minutes, never says you left the route, and turns the screen dark. The normal screen returns 5 seconds after the GPS is back. 6.19: Nova loads the traffic lights along your route from OpenStreetMap, draws them bigger and warns you about 10 seconds before the next one (never closer than 80 m); only lights on your route count. If OpenStreetMap has no light data for a road, there is no warning there.")
            }
            "simulation" -> {
                val speeds = listOf(1, 2, 5, 10)
                val row = Ui.row(ctx, p, "⏩", "#FF8A00", "18.1", "Start speed", "×${Prefs.simSpeed(ctx)}")
                row.setOnClickListener {
                    choose("Start speed", speeds.map { "×$it" }, speeds.indexOf(Prefs.simSpeed(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setSimSpeed(ctx, speeds[i])
                        Ui.setSub(row, "×${speeds[i]}")
                    }
                }
                addCard(listOf(
                    Ui.row(ctx, p, "🎬", "#FF8A00", "18.2", "How to use", "Menu › Simulation: pick the start and the end, then Simulate"),
                    row
                ))
                addNote("The car drives the chosen route at the posted speed limit, with the same screens, voice, cameras, roundabout view and traffic colours as a real drive. Where no limit is known it uses the road's average speed. The voice is silent at ×5 and ×10. Simulated drives are marked in Issues & history.")
            }
            "trips" -> {
                val count = Trips.list(ctx).size
                addCard(listOf(
                    Ui.switchRow(ctx, p, "⏺", "#3DBE6E", "9.1", "Record trips", Prefs.recordTrips(ctx)) { Prefs.setRecordTrips(ctx, it) },
                    Ui.row(ctx, p, "🕘", "#3DBE6E", "9.2", "Open trips & reports", "$count saved") {
                        startActivity(Intent(ctx, TripsActivity::class.java))
                    },
                    Ui.switchRow(ctx, p, "🎬", "#FF8A00", "9.3", "Count simulated drives in the totals", Prefs.simInTotals(ctx)) { Prefs.setSimInTotals(ctx, it) },
                    Ui.row(ctx, p, "🧹", "#3DBE6E", "9.4", "Clear destination history", "${Recents.entries(ctx).size} saved (last ${Recents.MAX} plus pinned)") {
                        confirmClear("Clear the destination history?") { Recents.clear(ctx); T.toast(ctx, "Cleared.", Toast.LENGTH_SHORT).show() }
                    },
                    Ui.row(ctx, p, "🧹", "#FF8A00", "9.5", "Clear simulation history", "${SimHistory.list(ctx).size} saved (last ${SimHistory.MAX} plus pinned)") {
                        confirmClear("Clear the simulation history?") { SimHistory.clear(ctx); T.toast(ctx, "Cleared.", Toast.LENGTH_SHORT).show() }
                    },
                    Ui.row(ctx, p, "📤", "#7E57C2", "9.6", "Share the roundabout test log", "${RoundLog.list(ctx).size} roundabouts recorded") {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Nova Navigation roundabout test log")
                            putExtra(Intent.EXTRA_TEXT, RoundLog.text(ctx))
                        }
                        startActivity(Intent.createChooser(send, "Share the test log"))
                    },
                    Ui.row(ctx, p, "🧹", "#7E57C2", "9.7", "Clear the roundabout test log", "") {
                        confirmClear("Clear the roundabout test log?") { RoundLog.clear(ctx); T.toast(ctx, "Cleared.", Toast.LENGTH_SHORT).show() }
                    }
                ))
                val saved = Saved.list(ctx).size
                addNote("Saved places: $saved. On the main screen tap Home or Work to go there, or to set it the first time; hold to change it. ＋ New saves any place with your own name; hold a saved place in the list to rename it or make it Home or Work. Trips are kept on this phone only (up to 500). Simulated drives are always listed with 🎬.")
            }
            "ai" -> {
                val cur = Prefs.aiProvider(ctx)
                content.addView(Ui.header(ctx, p, "12.1  Active assistant"))
                val provRows = Ai.providers.mapIndexed { n, (id, name) ->
                    val keys = Prefs.aiKeys(ctx, id)
                    val model = Prefs.aiModel(ctx, id).ifBlank { "Auto" }
                    val r = Ui.row(ctx, p, if (id == cur) "✔" else "🤖", if (id == cur) "#3DBE6E" else "#7E57C2", "12.1.${n + 1}", name,
                        (if (keys.isEmpty()) "No key yet" else "${keys.size} key" + (if (keys.size == 1) "" else "s")) + " · model $model") {
                        Prefs.setAiProvider(ctx, id)
                        recreate()
                    }
                    r.addView(NTextView(ctx).apply {
                        text = if (id == cur) "Active" else "Use"
                        textSize = 13f
                        setTextColor(if (id == cur) android.graphics.Color.parseColor("#3DBE6E") else p.sub)
                    })
                    r
                }
                addCard(provRows)
                content.addView(Ui.header(ctx, p, "12.2  Keys and models"))
                addCard(Ai.providers.mapIndexed { n, (id, name) ->
                    Ui.row(ctx, p, "🔑", "#7E57C2", "12.2.${n + 1}", "$name keys and model", "Add up to ${Ai.MAX_KEYS} keys, Test, order, model") { open("ai:$id") }
                })
                content.addView(Ui.header(ctx, p, "12.3  When no key works"))
                addCard(listOf(
                    Ui.switchRow(ctx, p, "↔", "#7E57C2", "12.3.1", "Ask before using another assistant", Prefs.aiAskSwitch(ctx)) { Prefs.setAiAskSwitch(ctx, it) },
                    Ui.switchRow(ctx, p, "🔊", "#7E57C2", "12.3.2", "Speak the answers", Prefs.aiSpeak(ctx)) { Prefs.setAiSpeak(ctx, it) }
                ))
                content.addView(Ui.header(ctx, p, "12.5  Voice input"))
                addCard(listOf(
                    Ui.switchRow(ctx, p, "🎙", "#7E57C2", "12.5.1", "Send my voice to the AI (on) or use the Google voice box (off)", Prefs.voiceAi(ctx)) { on ->
                        if (!on) Prefs.setVoiceAi(ctx, false) else {
                            TBuilder(ctx).setTitle("Send my voice to the AI?")
                                .setMessage("In Ask AI the microphone button records your voice in Nova and sends the recording to your chosen AI (Groq first, then Gemini) to turn it into text. The recording is not kept on the phone. Without internet or a key the Google voice box is used.")
                                .setCancelable(false)
                                .setNegativeButton("No") { _, _ -> recreate() }
                                .setPositiveButton("Yes") { _, _ -> Prefs.setVoiceAi(ctx, true); recreate() }
                                .show()
                        }
                    }
                ))
                addNote("12.5.1 On: tap the microphone in Ask AI, it records at once, tap again to send; the AI writes your words and the question is asked. Needs a Groq or Gemini key and the microphone permission (15.5). Off: the Google voice box is used, as before. Your voice is sent only to the AI you chose.")
                content.addView(Ui.header(ctx, p, "12.6  Search along my route"))
                val widthRow = Ui.row(ctx, p, "↔", "#7E57C2", "12.6.1", "How far from the road", "${Prefs.routeSearchM(ctx) / 1000.0} km each side")
                widthRow.setOnClickListener {
                    val v = listOf(500, 1000, 2000, 3000)
                    choose("How far from the road", v.map { "${it / 1000.0} km each side" }, v.indexOf(Prefs.routeSearchM(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setRouteSearchM(ctx, v[i]); recreate()
                    }
                }
                addCard(listOf(widthRow))
                addNote("12.6.1: in Ask AI, say for example: all the mosques on my way from Abu Dhabi to Fujairah (any language). Nova plans the route, finds every such place within this distance of the road in the map data (OpenStreetMap), and shows the distance and the time to reach each one, on the map as numbered pins. A wider road means more places and a longer search. Some places may be missing in the map data.")
                content.addView(Ui.header(ctx, p, "12.4  Navigation support"))
                addCard(listOf(
                    Ui.switchRow(ctx, p, "💬", "#7E57C2", "12.4.1", "Short card when Nova finds a problem", Prefs.aiCard(ctx)) { Prefs.setAiCard(ctx, it) }
                ))
                addNote("In Ask AI there are four ready questions: Route second opinion (Mapbox, TomTom and Google compared), What is ahead?, Health check (keys, GPS and Nova's own log) and Drive debrief (your last real drive). They send only position, route and provider numbers, never keys, backups or saved places. The card on the driving screen appears when another provider estimates 10 min or more less for the rest of the trip, or when a map key tested red. It is never spoken. Ask AI on the card first asks you to confirm. Advice only: the AI never changes your route.")
                addNote("Open Ask AI from the menu or the 🤖 button on the driving screen. It uses the active assistant above, with the keys of that assistant in the order of its page. When a key reaches its limit, Nova uses the next key. If no key of the active assistant works, Nova asks you (Switch or Keep) before using another assistant that has a key. It knows your position and your trip (arrival time, next turn, speed). It cannot see live traffic, cameras or opening hours, and answers can be wrong. Your questions, with your position and trip details, are sent to the company whose assistant you use. On free plans that company may use them to improve its products.")
            }
            "offline" -> {
                val kms = listOf(10, 25, 50)
                fun startDownload(label: String, centre: com.mapbox.geojson.Point?) {
                    if (centre == null) { T.toast(ctx, "No position yet. Open the map first.", Toast.LENGTH_LONG).show(); return }
                    if (Prefs.mapboxToken(ctx).isBlank()) { T.toast(ctx, "Add the Mapbox token first (Settings 17).", Toast.LENGTH_LONG).show(); return }
                    choose("Radius around $label", kms.map { "$it km" }, 1) { i ->
                        val dlg = TBuilder(ctx).setTitle("Downloading $label").setMessage("0 %").setCancelable(false).show()
                        OfflineMaps.download(ctx, label, centre, kms[i].toDouble(), { pc ->
                            runOnUiThread { dlg.setMessage("$pc %") }
                        }) { err ->
                            runOnUiThread {
                                dlg.dismiss()
                                T.toast(ctx, err ?: "Area saved for offline use ✔", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                val here = Ui.row(ctx, p, "📍", "#1EA7E8", "10.1", "Download around me", "Map of the area where you are now")
                here.setOnClickListener { startDownload("my position", lastKnown()) }
                val home = Ui.row(ctx, p, "🏠", "#1EA7E8", "10.2", "Download around Home", Saved.home(ctx)?.name ?: "Set Home first")
                home.setOnClickListener {
                    val h = Saved.home(ctx)
                    if (h == null) T.toast(ctx, "Set Home on the main screen first.", Toast.LENGTH_LONG).show()
                    else startDownload("Home", com.mapbox.geojson.Point.fromLngLat(h.lon, h.lat))
                }
                val mine = Ui.row(ctx, p, "🗂", "#1EA7E8", "10.3", "Downloaded areas", "Tap to see, tap an area to delete")
                mine.setOnClickListener {
                    OfflineMaps.dedupe(ctx) { removed ->
                        OfflineMaps.list(ctx) { areas ->
                            runOnUiThread {
                                if (areas.isEmpty()) { T.toast(ctx, "No offline areas yet.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                                if (removed > 0) T.toast(ctx, removed.toString() + " " + T.t(if (removed == 1) "duplicate removed" else "duplicates removed"), Toast.LENGTH_LONG).show()
                                TBuilder(ctx).setTitle("Downloaded areas")
                                    .setItems(areas.map { "${it.label}  ·  ${it.bytes / 1_000_000} MB" + (if (it.stamp.isNotEmpty()) "\n" + it.stamp else "") }.toTypedArray()) { _, i ->
                                        TBuilder(ctx).setTitle("Delete ${areas[i].label}?")
                                            .setNegativeButton("Cancel", null)
                                            .setPositiveButton("Yes, delete") { _, _ -> OfflineMaps.remove(ctx, areas[i].id); T.toast(ctx, "Deleted", Toast.LENGTH_SHORT).show() }
                                            .show()
                                    }
                                    .setNegativeButton("Close", null).show()
                            }
                        }
                    }
                }
                val country = Ui.row(ctx, p, "🌍", "#1EA7E8", "10.4", "Download a country", "Search a country, choose the detail, confirm")
                country.setOnClickListener { countrySearch() }
                val managed = Ui.row(ctx, p, "🔄", "#1EA7E8", "10.5", "Countries and route areas", "Update or delete what you downloaded")
                managed.setOnClickListener { managedList() }
                val widthRow = Ui.row(ctx, p, "↔", "#1EA7E8", "10.6", "Route update width", "${Prefs.offlineRouteKm(ctx)} km each side of the route")
                widthRow.setOnClickListener {
                    val v = listOf(2, 5, 10)
                    choose("Route update width", v.map { "$it km each side" }, v.indexOf(Prefs.offlineRouteKm(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setOfflineRouteKm(ctx, v[i]); Ui.setSub(widthRow, "${v[i]} km each side of the route")
                    }
                }
                val autoFree = Ui.switchRow(ctx, p, "♻", "#1EA7E8", "10.17", "Free map space automatically (oldest area first)", Prefs.autoFreeMaps(ctx)) { Prefs.setAutoFreeMaps(ctx, it) }
                val space = Ui.row(ctx, p, "📊", "#1EA7E8", "10.7", "Offline map space", if (NovaFlavor.LITE) "Nova Lite has no tile limit. The saved pictures use storage on this device." else "About ${OfflineMaps.packsUsed(ctx)} of ${OfflineMaps.QUOTA} map tiles used")
                space.setOnClickListener {
                    if (NovaFlavor.LITE) { T.toast(ctx, "Nova Lite has no tile limit. The saved pictures use storage on this device.", Toast.LENGTH_LONG).show(); return@setOnClickListener }
                    TBuilder(ctx).setTitle("Offline map space")
                        .setMessage("Mapbox allows ${OfflineMaps.QUOTA} offline map tiles in total. About ${OfflineMaps.packsUsed(ctx)} are used by the areas Nova knows about (an estimate; areas downloaded before build 22 are not counted). One tile covers roughly 100 km², so a whole country usually does not fit. Delete areas in 10.5 or 10.3 to free space.")
                        .setPositiveButton("Close", null).show()
                }
                fun autoSub(): String {
                    val s = AutoMap.state(ctx)
                    return if (s == null) "Not downloaded yet" else "Updated " + java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US).format(java.util.Date(s.at)) + " · centre " + String.format(java.util.Locale.US, "%.2f, %.2f", s.lat, s.lon)
                }
                val autoRow = Ui.row(ctx, p, "🛰", "#1EA7E8", "10.10", "Area status", autoSub())
                autoRow.setOnClickListener { Ui.setSub(autoRow, autoSub()) }
                val netLabels = listOf("Any network", "Wi-Fi only")
                val netRow = Ui.row(ctx, p, "📶", "#1EA7E8", "10.9", "Automatic map: connection", netLabels[if (Prefs.autoMapNet(ctx) == "wifi") 1 else 0])
                netRow.setOnClickListener {
                    choose("Automatic map: connection", netLabels, if (Prefs.autoMapNet(ctx) == "wifi") 1 else 0) { i ->
                        Prefs.setAutoMapNet(ctx, if (i == 1) "wifi" else "any"); Ui.setSub(netRow, netLabels[i])
                    }
                }
                val areaLabels = listOf("Automatic", "Ask me", "Off")
                val areaKeys = listOf("auto", "ask", "off")
                val areaRow = Ui.row(ctx, p, "🛣", "#1EA7E8", "10.11", "Route area update during a trip", areaLabels[areaKeys.indexOf(Prefs.routeAreaMode(ctx)).coerceAtLeast(0)])
                areaRow.setOnClickListener {
                    choose("Route area update during a trip", areaLabels, areaKeys.indexOf(Prefs.routeAreaMode(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setRouteAreaMode(ctx, areaKeys[i]); Ui.setSub(areaRow, areaLabels[i])
                    }
                }
                addCard(listOf(here, home, mine, country, managed, widthRow, space))
                addNote("Downloads the map pictures (streets and night style, up to a close street zoom) so the map still shows with no signal. Use Wi-Fi: a 25 km area is usually tens of MB. Routes, search, traffic and Ask AI still need the internet. Mapbox may remove old areas when the phone is short of space. 10.4 downloads a whole country inside its real border; the size shown before you confirm is only an estimate. 10.5 updates a country (only expired map pieces are fetched again). During navigation, live data is always used first; if the map along your route changed since your download, Nova offers to update a strip around the route (10.6).")
                content.addView(Ui.header(ctx, p, "Saved routes"))
                val savedRow = Ui.row(ctx, p, "🛣", "#1EA7E8", "10.13", "Saved routes", "${SavedRoutes.list(ctx).size}")
                savedRow.setOnClickListener { startActivity(Intent(ctx, SavedRoutesActivity::class.java)) }
                addCard(listOf(
                    Ui.switchRow(ctx, p, "📶", "#1EA7E8", "10.12", "Save routes on Wi-Fi", Prefs.saveRoutes(ctx)) { Prefs.setSaveRoutes(ctx, it) },
                    savedRow,
                    Ui.switchRow(ctx, p, "💾", "#1EA7E8", "10.14", "Save every finished trip automatically", Prefs.autoSaveTrips(ctx)) { Prefs.setAutoSaveTrips(ctx, it) },
                    Ui.switchRow(ctx, p, "👪", "#1EA7E8", "10.15", "Share my finished trips with the room", Prefs.shareTrips(ctx)) { Prefs.setShareTrips(ctx, it) },
                    Ui.row(ctx, p, "📤", "#1EA7E8", "10.16", "Export my saved trips", "One file in Download/NovaNavigation/Trips") {
                        TBuilder(ctx).setTitle("Export the saved trips?")
                            .setMessage("All routes you saved (also the automatic trip saves) are written as one file with their coordinates. The file is not part of the backup.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Export") { _, _ -> Thread { val n = TripShare.exportAll(ctx); runOnUiThread { T.toast(ctx, if (n != null) "Saved: Download/NovaNavigation/Trips/$n" else "The export failed.", Toast.LENGTH_LONG).show() } }.start() }
                            .show()
                    }
                ))
                addNote("10.14 to 10.16 (build 121): at the end of every real trip Nova saves its route by itself (no question, so it cannot be cancelled by mistake) and keeps it for ever in Saved routes (10.13); delete it there when you do not need it. Saved trips are not part of the backup; 10.16 exports them as one file with coordinates. 10.15: each finished trip is also sent to the trusted phones of your room (needs file transfer 16.1 on, both phones); the other phone gets a notification and adds it with one tap.")
                addNote("10.12: every route you start, and the routes to your usual places from Home, are saved on this phone while it is on Wi-Fi (never on mobile data), with the map 2 km each side. With no data you can start them from 10.13 and drive them with voice, lanes, cameras and signals; Nova cannot find a new road with no data and only shows the way back to the route. Saved routes are not in the backup.")
                content.addView(Ui.header(ctx, p, "Automatic map around me"))
                addCard(listOf(
                    Ui.row(ctx, p, "🗺", "#1EA7E8", "10.8", "Automatic map around me", "Removed in build 187: Nova keeps the full country map instead"),
                    netRow, autoRow, areaRow
                ))
                addNote("Build 187: the automatic area around you was removed. When your GPS is inside a country on Wi-Fi, Nova downloads the full country map, its routing pack and its map items by itself (Settings 3.11).")
                addNote("10.11: when the offline map along your route is out of date, Automatic (the default) updates a strip around the route in the background with no question and no message (it follows the connection in 10.9, so Wi-Fi only is respected); Ask me shows the question (Later is the default); Off never updates it. If an update cannot run, Nova tries again 30 minutes later. See Issues & history (OFFLINE lines).")
                content.addView(Ui.header(ctx, p, "Nova maps in Download"))
                val mapsSend = Ui.row(ctx, p, "📡", "#1EA7E8", "10.18", "Send maps to a phone", "Over Wi-Fi to a trusted phone of the room") { sendMapsFlow() }
                val mapsFolderRow = Ui.row(ctx, p, "📂", "#1EA7E8", "10.19", "Take maps from a folder", MapFolder.label(ctx)) {
                    try { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), 80) }
                    catch (e: Throwable) { T.toast(ctx, "This phone cannot choose a folder: ${e.message}", Toast.LENGTH_LONG).show() }
                }
                val mapsScan = Ui.row(ctx, p, "🔄", "#1EA7E8", "10.20", "Look for maps now", "Download/NovaNavigation/Maps and the chosen folder") {
                    T.toast(ctx, "Looking for maps…", Toast.LENGTH_SHORT).show()
                    Thread {
                        val r = try { NovaTiles.migratePrivate(ctx); MapFolder.scan(ctx) } catch (e: Throwable) { e.message ?: "failed" }
                        NovaTiles.invalidate()
                        runOnUiThread { T.toast(ctx, "$r · maps now: ${NovaTiles.list(ctx).size}", Toast.LENGTH_LONG).show() }
                    }.start()
                }
                val dayRow = Ui.switchRow(ctx, p, "☀", "#1EA7E8", "10.21", "Offline map always in day colours", Prefs.offlineDay(ctx)) { Prefs.setOfflineDay(ctx, it); NovaTiles.invalidate(); T.toast(ctx, "Applies at the next map start.", Toast.LENGTH_SHORT).show() }
                val netCheckRow = Ui.row(ctx, p, "📶", "#1EA7E8", "10.22", "Internet check by Nova", if (NetHealth.down) "Down: Nova uses the saved maps" else "Working (Nova tests it by itself)") {
                    android.app.AlertDialog.Builder(ctx).setMessage(T.t("Test the internet now?")).setNegativeButton(T.t("Cancel"), null).setPositiveButton(T.t("Test")) { _, _ ->
                        NetHealth.probe(ctx, true)
                        T.toast(ctx, "Testing… the state is in the next screen refresh.", Toast.LENGTH_SHORT).show()
                    }.show()
                }
                val resumeRow = Ui.row(ctx, p, "⏯", "#1EA7E8", "10.23", "Downloads (waiting, routing packs, map items)", PendingDl.count(ctx).toString() + " " + T.t("waiting") + " · " + T.t("tap to see the list with percentages")) {
                    startActivity(Intent(ctx, DownloadsActivity::class.java))
                }
                val packRow = Ui.row(ctx, p, "\uD83D\uDEE3", "#1EA7E8", "10.24", "Routing pack (offline roads)", RoutePack.status(ctx) + " · " + T.t("tap to choose a country")) {
                    startActivity(Intent(ctx, DownloadsActivity::class.java))
                }
                val kitRow = Ui.row(ctx, p, "\u2B07", "#1EA7E8", "10.25", "Download everything for my country now", OfflineKit.status(ctx) + " · " + T.t("tap to start")) {
                    android.app.AlertDialog.Builder(ctx)
                        .setMessage(T.t("Download the routing pack, the country map and the map items of your country now? It is big and uses your data if the connection is not Wi-Fi only. Nova tries again by itself when something fails and shows a notice when everything is saved."))
                        .setNegativeButton(T.t("Cancel"), null)
                        .setPositiveButton(T.t("Download")) { _, _ ->
                            OfflineKit.runAsync(ctx, true)
                            T.toast(ctx, "Started. A notice tells when everything is saved or why not.", Toast.LENGTH_LONG).show()
                        }.show()
                }
                addCard(listOf(kitRow, mapsSend, mapsFolderRow, mapsScan, dayRow, netCheckRow, resumeRow, packRow))
                addNote("10.25 (build 195): one button for everything an offline trip needs in your country: the routing pack (real roads, one-way streets, banned turns), the country map and the map items. They download one after the other; a part that fails is tried again by itself (up to 6 rounds with waiting time, then again every 10 minutes while Nova is open). A notice tells when everything is saved. If it cannot finish, the notice and the log name the SOURCE of the problem: the connection, the pack list on GitHub, the pack download, the country map or the map items.\nBuild 196: whenever a country map is saved (by search, by hand or by itself) its routing pack and map items follow at once. Map items now also hold traffic lights and are refreshed every 7 days (one full refresh after this update). Speed cameras and traffic lights on a route come from the saved items first, with no internet; the internet is asked only where the saved blocks do not cover the route.")
                addNote("10.24 (build 177): offline roads now come from the Nova Routing Pack, built each month from OpenStreetMap: the real shape of every road, one-way streets, banned turns, speeds and road names, and a list of streets and places for offline search. Routes follow real roads (not the simplified drawn map). If a road is missing from OpenStreetMap it is missing here too, and there is no live traffic offline. Unfinished downloads show their percentage; Continue starts the one with the highest percentage and the others follow by themselves.")
                addNote("10.22 and 10.23 (build 173): Android sometimes says there is internet when nothing loads. Nova counts two failed requests in a row as no internet, uses the saved maps for the map, routes and search at once, tests again every 30 seconds and goes back online by itself. Without internet Nova makes up to 5 routes from the saved map (fastest, main roads, without motorways, shortest, another road; settings in Brain, page 22), keeps navigating and re-routes offline if you leave the route, and finds places by name from the saved maps (streets, towns and places of interest; house numbers are not in the map). Unfinished map downloads are written down and continue by themselves at every start and when Wi-Fi returns; only the missing pieces are fetched.\n10.21 (build 172): when there is no internet and Nova draws its own saved map, it uses day colours even at night (on by default). With no internet Nova also makes the route itself from the saved map: it finds the quickest road by time, with typical speeds per road type, but it has no live traffic and may not know one-way streets or banned turns, so the time is an estimate.\n10.18 to 10.20 (build 170): every Nova map is one file in Download/NovaNavigation/Maps (Nova moves older maps there by itself). 10.18 sends the maps you choose to a trusted phone of your room over the same Wi-Fi, fast and without Bluetooth (needs 16.1 on, on both phones); the other phone checks the file and uses the map at once. 10.19: choose a folder where you or another app put .novamap files; Nova takes the good ones into Maps and removes them from that folder, at every start and when you tap 10.20. The map data is public OpenStreetMap data and is not encrypted on the way; the checksum proves it arrived whole.")
                content.addView(Ui.header(ctx, p, "Free space"))
                addCard(listOf(autoFree))
            }
            "permissions" -> buildPermissions()
            "mapitems" -> buildMapItems()
            "carlink" -> buildCarLink()
            "sharing" -> buildSharing()
            "mapbase" -> buildMapBase()
            "backup" -> {
                val make = Ui.row(ctx, p, "💾", "#D9534F", "11.1", "Create a backup", "Settings, keys, saved places and trips, locked with your password")
                make.setOnClickListener { askPassword(true) { pw -> createBackup(pw) } }
                val share = Ui.row(ctx, p, "📤", "#D9534F", "11.2", "Share the last backup", "Send it with any app")
                share.setOnClickListener { shareLastBackup() }
                val restore = Ui.row(ctx, p, "♻", "#D9534F", "11.3", "Restore from a backup file", "Replaces what is on this phone")
                restore.setOnClickListener { pickBackup.launch(arrayOf("*/*")) }
                val undoRow = Ui.row(ctx, p, "↩", "#D9534F", "11.4", "Undo the last restore", if (Backup.hasUndo(ctx)) "Puts back the settings kept before it" else "Nothing to undo")
                undoRow.setOnClickListener {
                    if (!Backup.hasUndo(ctx)) { T.toast(ctx, "Nothing to undo.", Toast.LENGTH_LONG).show(); return@setOnClickListener }
                    TBuilder(ctx).setTitle("Undo the last restore?")
                        .setMessage("The settings, trips and Brain values kept before the last restore (or before Nova started with default settings) are put back.")
                        .setNegativeButton("No", null)
                        .setPositiveButton("Yes") { _, _ ->
                            val ok = Backup.undo(ctx)
                            T.toast(ctx, if (ok) "Done ✔" else "The undo failed. See Issues & history.", Toast.LENGTH_LONG).show()
                            if (ok) startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
                        }.show()
                }
                val contents = Ui.row(ctx, p, "📋", "#D9534F", "11.5", "What is in my backup", "The list with counts")
                contents.setOnClickListener {
                    thread {
                        val text = try { Backup.describe(Backup.buildJson(ctx)) } catch (e: Throwable) { "Could not read: ${e.message}" }
                        runOnUiThread { TBuilder(ctx).setTitle("What is in my backup").setMessage(text).setPositiveButton("OK", null).show() }
                    }
                }
                val keysMake = Ui.row(ctx, p, "🔑", "#D9534F", "11.6", "Keys-only backup", "Only the map keys, AI keys and the Claude connector key, locked with your password")
                keysMake.setOnClickListener { askPassword(true) { pw -> createBackup(pw, keysOnly = true) } }
                val keysShare = Ui.row(ctx, p, "📤", "#D9534F", "11.7", "Share the last keys-only backup", "Send it with any app, yourself only")
                keysShare.setOnClickListener { shareLastBackup(keysOnly = true) }
                addCard(listOf(make, share, restore, undoRow, contents, keysMake, keysShare))
                addNote("The file is saved in Download/NovaNavigation/Backups and only this app, with your password, can open it. There is no way to recover the password, so keep it safe. A backup is made only when you press the button. Restoring replaces every setting, key, saved place and trip here; saved routes from the backup are added to yours. 11.5 lists what the file holds. Offline map pictures cannot be copied: after a restore Nova offers to download your own map areas again on Wi-Fi.")
            }
            "vehicle" -> buildVehicle()
            "alerts" -> {
                val tol = Ui.row(ctx, p, "⚡", "#E5484D", "7.3", "Allowed over the limit", "+${Prefs.tolerance(ctx)} km/h")
                tol.setOnClickListener {
                    val v = listOf(0, 5, 10)
                    choose("Allowed over the limit", v.map { "+$it km/h" }, v.indexOf(Prefs.tolerance(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setTolerance(ctx, v[i]); Ui.setSub(tol, "+${v[i]} km/h")
                    }
                }
                addCard(listOf(
                    Ui.switchRow(ctx, p, "🚸", "#FF8A00", "7.1", "Show the speed limit sign", Prefs.speedSign(ctx)) { Prefs.setSpeedSign(ctx, it) },
                    Ui.switchRow(ctx, p, "🔔", "#E5484D", "7.2", "Warn me when I go over the limit", Prefs.overspeed(ctx)) { Prefs.setOverspeed(ctx, it) },
                    tol,
                    Ui.switchRow(ctx, p, "📷", "#8E44AD", "7.4", "Warn me about speed cameras", Prefs.cameras(ctx)) { Prefs.setCameras(ctx, it) },
                    Ui.switchRow(ctx, p, "⚠", "#E5484D", "7.5", "Early warning: accidents and jams ahead", Prefs.earlyWarning(ctx)) { Prefs.setEarlyWarning(ctx, it) }
                ))
                addNote("7.5  During a trip Nova looks at the next 30 minutes of the route every 2 minutes. If an accident, a closure or heavy traffic would cost you 5 minutes or more, and a different road leaves before it and saves time, Nova speaks and shows Switch or Keep for 30 seconds (Keep is the default). Accidents and closures need a TomTom key (Settings 17.3); without it Nova uses traffic colours only. There are no reports from other drivers, and it works only while the app is open.")
                addNote("Speed limits come from Mapbox and are missing on some roads or with other providers. Cameras come from OpenStreetMap: some are missing and some are on the other side of the road. Never rely on this alone. Traffic colours: amber = slow, red = heavy, dark red = stopped.")
            }
            "providers" -> buildProviders()
            "gps" -> {
                val fine = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                addCard(listOf(
                    Ui.row(ctx, p, "📡", "#26A69A", "13.1", "GPS status", "Satellites per system, accuracy, speed") {
                        startActivity(Intent(ctx, GpsActivity::class.java))
                    },
                    Ui.row(ctx, p, "📍", "#4C7DF0", "13.2", "Location permission", if (fine) "✓ Allowed" else "✗ Not allowed (tap to open Android settings)") {
                        startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    },
                    Ui.switchRow(ctx, p, "🧭", "#26A69A", "13.9", "Use phone motion sensors when the position is lost", Prefs.motionAssist(ctx)) { Prefs.setMotionAssist(ctx, it) },
                    Ui.switchRow(ctx, p, "🧭", "#26A69A", "13.10", "Compass heading when slow or stopped", Prefs.fuseHeading(ctx)) { Prefs.setFuseHeading(ctx, it) },
                    Ui.switchRow(ctx, p, "🌡", "#26A69A", "13.11", "Barometer: flyovers, ramps and tunnels", Prefs.fuseBaro(ctx)) { Prefs.setFuseBaro(ctx, it) },
                    Ui.switchRow(ctx, p, "🔄", "#26A69A", "13.12", "Gyroscope: steadier arrow in curves", Prefs.fuseGyro(ctx)) { Prefs.setFuseGyro(ctx, it) },
                    Ui.switchRow(ctx, p, "🛰", "#26A69A", "13.5", "Protect against GPS interference", Prefs.gpsGuard(ctx)) { Prefs.setGpsGuard(ctx, it); LocationHub.guardOn = it },
                    Ui.switchRow(ctx, p, "🚪", "#26A69A", "13.4", "Ask before leaving Nova", Prefs.askLeave(ctx)) { Prefs.setAskLeave(ctx, it) },
                    Ui.switchRow(ctx, p, "🐕", "#26A69A", "13.6", "Location watchdog", Prefs.watchdog(ctx)) { Prefs.setWatchdog(ctx, it) },
                    Ui.row(ctx, p, "⏱", "#26A69A", "13.7", "Wait before the first retry", "${Prefs.watchWait(ctx)} s with no position") {
                        val v = listOf(3, 5, 10, 15, 20, 30)
                        choose("Wait before the first retry", v.map { "$it s" }, v.indexOf(Prefs.watchWait(ctx)).coerceAtLeast(0)) { k -> Prefs.setWatchWait(ctx, v[k]); recreate() }
                    },
                    Ui.row(ctx, p, "🔁", "#26A69A", "13.8", "Time between retries", "${Prefs.watchRetry(ctx)} s") {
                        val v = listOf(5, 10, 15, 30, 60)
                        choose("Time between retries", v.map { "$it s" }, v.indexOf(Prefs.watchRetry(ctx)).coerceAtLeast(0)) { k -> Prefs.setWatchRetry(ctx, v[k]); recreate() }
                    },
                    Ui.switchRow(ctx, p, "💡", "#26A69A", "13.13", "Light sensor: tunnel entrances and exits", Prefs.fuseLight(ctx)) { Prefs.setFuseLight(ctx, it) },
                    Ui.row(ctx, p, "⏳", "#26A69A", "13.3", "Keep GPS running after leaving Nova", graceLabel(Prefs.gpsGraceMin(ctx))) {
                        val opts = listOf(1, 5, 30, 0)
                        choose("Keep GPS running after leaving Nova", opts.map { graceLabel(it) }, opts.indexOf(Prefs.gpsGraceMin(ctx)).coerceAtLeast(0)) { i ->
                            Prefs.setGpsGraceMin(ctx, opts[i]); recreate()
                        }
                    }
                ))
                addNote("13.3 (build 139): after you leave Nova a small notification, Nova keeps the GPS ready, holds the satellites open for this time so the position is still locked when you return. Back, then Leave, no longer stops the GPS at once. It stops by itself, when you return, and with Shut off.")
                addNote("13.3  Moving between Nova screens never stops the GPS. After you leave Nova (for Android settings or another app) it keeps running for this time, then stops to save battery. During navigation it never stops. A longer time means fewer slow restarts and more battery use.")
                addNote("13.10 to 13.12 (build 81, need 13.9 on): 13.10 uses the phone's compass, tied to the car's direction that Nova learns while driving, to keep the arrow pointing the right way when GPS gives no heading (slow, stopped, just after a tunnel); the other linked phone's compass is used only when both phones agree. 13.11 watches pressure changes to notice climbing or descending (flyover, ramp, tunnel); in this build it is written to the log and shown in the Sensors window, ready to be tuned after drives. 13.12 uses the gyroscope to turn the arrow smoothly between GPS fixes. Each one writes a log line (HEADING, BARO, GYRO).")
                addNote("13.5 (build 130): GPS jamming and spoofing near the Gulf can show your position kilometres away. With this on, Nova ignores impossible jumps and positions far from the Wi-Fi and mobile-network location, uses the network location or the other phone instead, and shows a GPS warning on the satellite badge. Positions are less exact while it lasts.")
                addNote("13.13 (build 91, needs 13.9 on; switched off by default from build 100 because a bridge or an underpass can look like a tunnel): the light sensor watches for a sudden fall of the light (a possible tunnel entrance) and a sudden rise (a possible exit). It never acts alone: tunnel mode starts only when the GPS is silent as well, a little sooner than without it; at an exit the dark screen returns sooner. A phone in a pocket, a bag or face-down sees no change, and at night the light changes little. Each event is written to the log (LIGHT).")
                addNote("13.9  When the satellites are lost (tunnels, interchanges, tall buildings) Nova keeps your place on the route for up to a minute. With this switch on it also uses the phone's turn sensor, and stops guessing if the phone says you turned away from the route. It works in any mounting position.")
            }
            "connector" -> {
                Prefs.connectorCheckExpiry(ctx)
                var guard = false
                val dfmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US)
                lateinit var swRow: LinearLayout
                swRow = Ui.switchRow(ctx, p, "⏱", "#7E57C2", "20.0", "Connector on / off", Prefs.connectorActive(ctx)) { v ->
                    if (guard) return@switchRow
                    val sw = swRow.getChildAt(swRow.childCount - 1) as androidx.appcompat.widget.SwitchCompat
                    if (v) {
                        Prefs.setConnectorOn(ctx, true)
                        Ui.setSub(swRow, "On until ${dfmt.format(java.util.Date(Prefs.connectorUntil(ctx)))}")
                        T.toast(ctx, "The connector is on for 24 hours, then it switches off by itself.", Toast.LENGTH_LONG).show()
                    } else {
                        guard = true; sw.isChecked = true; guard = false
                        TBuilder(ctx).setTitle("Switch the connector off?")
                            .setMessage("Nova stops sending status reports and stops checking for Claude's requests.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Yes, switch off") { _, _ ->
                                Prefs.setConnectorOn(ctx, false)
                                guard = true; sw.isChecked = false; guard = false
                                Ui.setSub(swRow, "Off")
                            }.show()
                    }
                }
                Ui.setSub(swRow, if (Prefs.connectorActive(ctx)) "On until ${dfmt.format(java.util.Date(Prefs.connectorUntil(ctx)))}" else "Off")
                val sendBusy = java.util.concurrent.atomic.AtomicBoolean(false)
                val pb = android.widget.ProgressBar(ctx).apply { isIndeterminate = true; visibility = View.GONE }
                var sendRow: LinearLayout? = null
                sendRow = Ui.row(ctx, p, "📤", "#7E57C2", "20.3", "Send the log now", "Nova also sends it by itself every 2 minutes while it is open") {
                    if (!sendBusy.compareAndSet(false, true)) return@row
                    val rw = sendRow!!
                    Ui.setSub(rw, T.t("Sending…"))
                    pb.visibility = View.VISIBLE
                    rw.alpha = 0.7f
                    rw.isPressed = true
                    Thread {
                        val t0 = System.currentTimeMillis()
                        val ok = Prefs.relayToken(ctx).isNotEmpty() && Prefs.connectorActive(ctx)
                        var sent = false
                        if (ok) { Relay.lastOk = false; Relay.pushStatus(ctx); sent = Relay.lastOk }
                        val left = 1500L - (System.currentTimeMillis() - t0)
                        if (left > 0) try { Thread.sleep(left) } catch (_: Throwable) {}
                        runOnUiThread {
                            pb.visibility = View.GONE; rw.alpha = 1f; rw.isPressed = false
                            val hm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
                            Ui.setSub(rw, if (!ok) T.t("The connector is off. Switch it on in 20.0 first.") else if (sent) "✓ " + T.t("Sent") + " " + hm else "✗ " + T.t("Could not send. See the Nova log."))
                            T.toast(ctx, if (!ok) "The connector is off. Switch it on in 20.0 first." else if (sent) "Log sent." else "Could not send the log. See the Nova log.", Toast.LENGTH_LONG).show()
                            sendBusy.set(false)
                        }
                    }.start()
                }
                sendRow!!.addView(pb, LinearLayout.LayoutParams(Ui.dp(ctx, 28), Ui.dp(ctx, 28)))
                val sendNow: LinearLayout = sendRow!!
                addCard(listOf(swRow, sendNow))
                addNote("20.0  The connector switches itself off 24 hours after you switch it on. While it is off, Nova sends nothing to the relay and checks nothing.")
                addNote("20.1  Connector token (GitHub, relay repo only)")
                val f = field(Prefs.relayToken(ctx), "github_pat_…", true) { Prefs.setRelayToken(ctx, it) }
                content.addView(f)
                content.addView(keyRow(f, "github", Guides.github.url) { KeyTest.github(it) })
                addNote("20.2  Claude can ask for 3 things only: report, errors, devices. The app asks Accept / No first (no answer = No) and only checks while it is open.")
            }
            "issues" -> addCard(listOf(
                Ui.row(ctx, p, "🧾", "#D9534F", "22.1", "Issues & history", "Everything the app recorded (share it to get help)") {
                    startActivity(Intent(ctx, LogActivity::class.java))
                },
                Ui.row(ctx, p, "📁", "#4C7DF0", "22.2", "Files", "Log, reports and updates are kept in Download/NovaNavigation"),
                Ui.row(ctx, p, "🌐", "#7E57C2", "22.3", "Report a wrong translation", "Writes the wrong text and your correction in Issues & history") {
                    reportTranslation()
                },
                Ui.row(ctx, p, "⏸", "#F57C00", "22.4", "Paused features", pausedText()) { pausedDialog() },
                Ui.switchRow(ctx, p, "🐒", "#8E44AD", "22.5", "Stress test: log every moment the screen is stuck for more than 0.7 s", Prefs.stressTest(ctx)) { Prefs.setStressTest(ctx, it) }
            ))
            "brain" -> buildBrain()
            "recorder" -> buildRecorder()
            "about" -> addCard(listOf(
                Ui.row(ctx, p, "ℹ", "#1CA3DC", "23.1", "Nova Navigation", BuildInfo.footer(ctx)),
                Ui.row(ctx, p, "⬇", "#34A853", "23.2", "Check for updates", "Last check: ${Prefs.lastUpdateCheckText(ctx)} (also once a day)") {
                    UpdateFlow.run(ctx, manual = true)
                },
                Ui.switchRow(ctx, p, "📶", "#34A853", "23.3", "Download updates on Wi-Fi automatically (you still tap Install)", Prefs.autoWifiUpdate(ctx)) { Prefs.setAutoWifiUpdate(ctx, it) }
            ) + (if (NovaFlavor.LITE) listOf(Ui.row(ctx, p, "🔁", "#34A853", "23.4", "Switch back to the normal Nova", "Downloads about 80 MB. Your data and settings stay.") { LiteSwitch.otherDialog(ctx) })
                 else if (LiteSwitch.available(ctx)) listOf(Ui.row(ctx, p, "🔁", "#34A853", "23.4", "Switch to Nova Lite", "A lighter, simpler map. Your data and settings stay.") { LiteSwitch.otherDialog(ctx) })
                 else emptyList()))
        }
    }

    /** Build 203: Settings 22.4. */
    private fun pausedText(): String {
        val l = Feature.list(this@SettingsActivity)
        val slow = Stall.summary()
        return (if (l.isEmpty()) T.t("None. Nova pauses a background feature by itself when it fails 3 times in a row.") else l.joinToString(", ") { it.first }) + (if (slow.isNotEmpty()) "\n" + T.t("Screen stuck moments") + ": " + slow else "")
    }

    private fun pausedDialog() {
        val l = Feature.list(this@SettingsActivity)
        val fmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US)
        val msg = if (l.isEmpty()) T.t("No feature is paused.") else l.joinToString("\n\n") { it.first + "\n" + T.t("comes back at") + " " + fmt.format(java.util.Date(it.second)) + (Feature.reason(this@SettingsActivity, it.first).let { w -> if (w.isEmpty()) "" else "\n" + w }) }
        val b = TBuilder(this@SettingsActivity).setTitle(T.t("Paused features")).setMessage(msg).setNegativeButton(T.t("Close"), null)
        if (l.isNotEmpty()) b.setPositiveButton(T.t("Resume all now")) { _, _ -> Feature.resumeAll(this@SettingsActivity); T.toast(this@SettingsActivity, "Resumed.", Toast.LENGTH_SHORT).show() }
        b.show()
    }

    /** Settings 23 (build 111): files and internet between trusted linked phones, shown below Car link. */
    private val FILES_NOTE = "Files (build 164): put files in Download/NovaNavigation/Transfer/To other phone; what arrives is saved in From other phone and never opened. Only trusted phones of your room, only over the encrypted code link. Path rule: Wi-Fi is checked before every send and used whenever it works; Bluetooth is used only when there is no Wi-Fi path at all. If Wi-Fi stops during a file, Nova waits and tries Wi-Fi again; it does not switch to Bluetooth while Wi-Fi is possible. Bluetooth stays the link for GPS and instructions. 'Share to Nova' in the Android Share menu sends a file or link to a room phone."
    private val NET_NOTE = "Internet (build 164): two buttons and nothing else is needed. On the phone that HAS internet press 'Share my internet' and tick the trusted room phones that may use it. On the phone WITHOUT internet press 'Use internet through Nova'. Both buttons start Off and each phone decides for itself; a member can stop at any time. Path rule: Wi-Fi first, checked before every request; Bluetooth only when there is no Wi-Fi path. Never Bluetooth while Wi-Fi works. Only Nova's own https requests and, in whole-phone mode, the apps of the phone that uses it pass; local-network addresses and port 25 are refused. It uses the data plan of the sharing phone. A phone that already has its own internet does not take any from Nova while 16.11 is on (the default)."
    private val TRUST_NOTE = "Trusted phones: Nova Share works only with phones of your Car link room (14.22) that you trusted with one tap (16.10). 16.7 shows each phone and lets you change trusted and the per-phone internet switches."

    private fun syncShareOn(ctx: android.content.Context) {
        val a = LinkedPhones.all(ctx)
        Prefs.setNetShareOn(ctx, a.any { it.netOut || it.netIn })
    }

    private fun startNovaVpn() {
        val i = try { android.net.VpnService.prepare(this) } catch (_: Throwable) { null }
        if (i != null) { try { startActivityForResult(i, 78) } catch (e: Throwable) { T.toast(this, "VPN: " + e.message, Toast.LENGTH_LONG).show() } }
        else { CarLink.shareWake(); try { startService(Intent(this, NovaVpn::class.java)) } catch (e: Throwable) { T.toast(this, "VPN: " + e.message, Toast.LENGTH_LONG).show() } }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 80) {
            val u = data?.data
            if (resultCode == RESULT_OK && u != null) {
                MapFolder.set(this, u)
                T.toast(this, "Folder chosen. Looking for maps…", Toast.LENGTH_SHORT).show()
                Thread { val r = try { MapFolder.scan(this) } catch (e: Throwable) { e.message ?: "failed" }; runOnUiThread { T.toast(this, r, Toast.LENGTH_LONG).show(); recreate() } }.start()
            }
            return
        }
        if (requestCode == 79) {
            NovaLog.info("CARLINK", "Numbers link: visible by Bluetooth for 2 minutes: " + (if (resultCode == RESULT_CANCELED) "refused" else "allowed"))
            if (resultCode == RESULT_CANCELED) T.toast(this, "Not visible. The other phone can only find this one if the two phones are already paired.", Toast.LENGTH_LONG).show()
            afterVisible?.invoke(); afterVisible = null
            return
        }
        if (requestCode == 78) {
            if (resultCode == RESULT_OK) { CarLink.shareWake(); try { startService(Intent(this, NovaVpn::class.java)) } catch (_: Throwable) {} }
            else { T.toast(this, "Android did not give the permission for the virtual network.", Toast.LENGTH_LONG).show(); Prefs.setUseNova(this, false); LinkedPhones.all(this).forEach { it.netIn = false; LinkedPhones.save(this, it) }; syncShareOn(this); recreate() }
        }
    }

    /** Build 170: 10.18, pick maps, pick a trusted phone, confirm, send over Wi-Fi with a live status. */
    private fun sendMapsFlow() {
        val ctx = this
        val maps = NovaTiles.list(ctx)
        if (maps.isEmpty()) { T.toast(ctx, "There is no saved Nova map yet.", Toast.LENGTH_LONG).show(); return }
        val peers = CarLink.transferPeers().filter { FileTransfer.allowed(ctx, it) }
        if (peers.isEmpty()) { T.toast(ctx, "No trusted phone of the room is linked now. Join the same room, switch 16.1 on and trust the phone (16.10).", Toast.LENGTH_LONG).show(); return }
        val checked = BooleanArray(maps.size)
        val names = maps.map { "${it.name} · ${NovaTiles.mb(it.bytes)}" }.toTypedArray()
        TBuilder(ctx).setTitle("Which maps do you send?")
            .setMultiChoiceItems(T.arr(names), checked) { _, i, on -> checked[i] = on }
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Next") { _, _ ->
                val pick = maps.filterIndexed { i, _ -> checked[i] }
                if (pick.isEmpty()) { T.toast(ctx, "No map chosen.", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                val pn = peers.map { it.name }
                TBuilder(ctx).setTitle("Send to which phone?")
                    .setItems(T.arr(pn.toTypedArray())) { _, w ->
                        val peer = peers[w]
                        val total = pick.sumOf { it.bytes }
                        TBuilder(ctx).setTitle("Send ${pick.size} map(s) to ${peer.name}?")
                            .setMessage(pick.joinToString("\n") { "• ${it.name} (${NovaTiles.mb(it.bytes)})" } + "\n\nTotal ${NovaTiles.mb(total)}, over the Wi-Fi both phones are on. The other phone must have Nova open.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Send") { _, _ -> runMapSend(peer, pick) }
                            .show()
                    }
                    .setNegativeButton("Cancel", null).show()
            }.show()
    }

    private fun runMapSend(peer: CarLink.Peer, pick: List<NovaTiles.MapInfo>) {
        val ctx = this
        MapShare.cancelled = false; MapShare.status = "Starting"
        val dlg = TBuilder(ctx).setTitle("Sending maps").setMessage("Starting").setCancelable(false)
            .setNegativeButton("Stop") { _, _ -> MapShare.cancelled = true }.show()
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        var live = true
        val tick = object : Runnable { override fun run() { if (live) { try { dlg.setMessage(MapShare.status) } catch (_: Throwable) {}; h.postDelayed(this, 700) } } }
        h.post(tick)
        Thread {
            val res = ArrayList<String>()
            for (m in pick) {
                if (MapShare.cancelled) break
                val r = MapShare.send(ctx, peer, m)
                res.add((if (r == null) "✓ " else "✗ ") + m.name + (if (r != null) ": $r" else ""))
                if (r != null) break
            }
            runOnUiThread {
                live = false
                try { dlg.dismiss() } catch (_: Throwable) {}
                TBuilder(ctx).setTitle("Maps send").setMessage(res.joinToString("\n")).setPositiveButton("Close", null).show()
            }
        }.start()
    }

    private fun buildSharing() {
        val sub = intent.getStringExtra("sub")
        if (sub == null) { sectionMenu("sharing"); return }
        val ctx = this
        val room = Room.get(ctx)
        val roomPhones = if (room == null) emptyList() else room.members.mapNotNull { m -> LinkedPhones.get(ctx, m.addr) ?: LinkedPhones.Phone(m.addr, m.name.ifEmpty { m.addr }, "code", 0L, 0L, false, false, false) }
        val untrusted = roomPhones.filter { !it.trusted }
        val trustRow = (Ui.row(ctx, p, "🤝", "#FF6F00", "16.10", "Trust the devices of my room",
            if (room == null) "No room yet. Create or join a room in Car link (14.22) first." else if (roomPhones.isEmpty()) "The room has no other device yet" else if (untrusted.isEmpty()) "All ${roomPhones.size} room devices are trusted (tap to see)" else "${untrusted.size} " + T.t("device(s) not trusted yet (tap to trust)")) {
            if (room == null) { T.toast(ctx, "Create or join a room first (Car link 14.22).", Toast.LENGTH_LONG).show(); return@row }
            if (untrusted.isEmpty()) { T.toast(ctx, "All devices of the room are trusted. Change one in Linked devices.", Toast.LENGTH_LONG).show(); return@row }
            TBuilder(ctx).setTitle("Trust the devices of the room ${room.name}?")
                .setMessage("Nova Share works only with trusted devices of your room: " + untrusted.joinToString(", ") { it.name } + ". They can send you files and, if you allow it per device, use your internet. One tap trusts them all; you can change each device in Linked devices.")
                .setNegativeButton("No", null)
                .setPositiveButton("Yes, trust them") { _, _ -> untrusted.forEach { ph -> ph.trusted = true; LinkedPhones.save(ctx, ph) }; recreate() }
                .show()
        })
        val ftRow = Ui.switchRow(ctx, p, "📂", "#FF6F00", "16.1", "File transfer with trusted devices", Prefs.ftOn(ctx)) { v ->
                if (v) {
                    TBuilder(ctx).setTitle("Switch file transfer on?")
                        .setMessage("Files in Download/NovaNavigation/Transfer/To other device are sent by themselves to every trusted device that is linked by code, and files from a trusted device are saved in From other device. Trust a device in Linked devices.")
                        .setNegativeButton("No") { _, _ -> recreate() }
                        .setPositiveButton("Yes, switch on") { _, _ -> Prefs.setFtOn(ctx, true); Thread { FileTransfer.ensure(ctx) }.start() }
                        .setOnCancelListener { recreate() }
                        .show()
                } else Prefs.setFtOn(ctx, false)
            }
        val tfRow = Ui.row(ctx, p, "🗂️", "#FF6F00", "16.2", "Transfer folder", "Status, Send files, what moved") {
                startActivity(Intent(ctx, TransferActivity::class.java))
            }
        val wfRow = Ui.switchRow(ctx, p, "📶", "#FF6F00", "16.3", "Use Wi-Fi for files when both devices share a network", Prefs.ftWifi(ctx)) { Prefs.setFtWifi(ctx, it) }
        val linkedRow = Ui.row(ctx, p, "📱", "#FF6F00", "16.7", "Linked devices", "Trusted, share my internet (master), use a master's internet (slave), per device") {
                startActivity(Intent(ctx, LinkedPhonesActivity::class.java))
            }
        if (sub == "files") {
            addCard(listOf(ftRow, tfRow, wfRow))
            addNote(FILES_NOTE)
        }
        if (sub == "trusted") {
            addCard(listOf(trustRow, linkedRow))
            addNote(TRUST_NOTE)
        }
        if (sub == "internet") buildInternetSection(roomPhones)
    }

    /** Build 164: Internet section of Nova Share: one button on the phone that has internet, one on the phone that has none, status, advanced (collapsed). */
    private fun buildInternetSection(roomPhones: List<LinkedPhones.Phone>) {
        val ctx = this
        val col = "#FF6F00"
        val trusted = roomPhones.filter { it.trusted }
        val sharing = roomPhones.any { it.netOut } && Prefs.vpnServe(ctx)
        val using = Prefs.useNova(ctx)
        val shareRow = Ui.switchRow(ctx, p, "📤", "#FF6F00", "16.4", "Share my internet: this device is the MASTER (it has internet)", sharing) { on ->
            if (on) {
                if (trusted.isEmpty()) { T.toast(ctx, "No trusted device in the room yet. Trust the room devices first (16.10 in Trusted devices).", Toast.LENGTH_LONG).show(); recreate(); return@switchRow }
                val names = trusted.map { it.name.ifEmpty { it.addr } }.toTypedArray()
                val ticked = BooleanArray(names.size) { trusted[it].netOut }
                TBuilder(ctx).setTitle("Which devices may use my internet?")
                    .setMultiChoiceItems(names, ticked) { _, i, v -> ticked[i] = v }
                    .setNegativeButton("Cancel") { _, _ -> recreate() }
                    .setPositiveButton("Share with the ticked devices") { _, _ ->
                        if (ticked.none { it }) { T.toast(ctx, "No device ticked: nothing is shared.", Toast.LENGTH_LONG).show(); recreate(); return@setPositiveButton }
                        trusted.forEachIndexed { i, ph -> ph.netOut = ticked[i]; LinkedPhones.save(ctx, ph) }
                        Prefs.setVpnServe(ctx, true); syncShareOn(ctx); CarLink.shareWake(); recreate()
                    }
                    .setOnCancelListener { recreate() }
                    .show()
            } else {
                roomPhones.filter { it.netOut }.forEach { it.netOut = false; LinkedPhones.save(ctx, it) }
                Prefs.setVpnServe(ctx, false); syncShareOn(ctx); recreate()
            }
        }
        val useRow = Ui.switchRow(ctx, p, "📥", "#FF6F00", "16.8", "Use internet through Nova: this device is the SLAVE (no internet)", using) { on ->
            if (on) {
                if (trusted.isEmpty()) { T.toast(ctx, "No trusted device in the room yet. Trust the room devices first (16.10 in Trusted devices).", Toast.LENGTH_LONG).show(); recreate(); return@switchRow }
                TBuilder(ctx).setTitle("Use internet through Nova?")
                    .setMessage("This device accepts internet from the trusted devices of your room that share it, over Wi-Fi when there is a Wi-Fi path and over Bluetooth only when there is none. In whole-device mode all apps of this device use it and Android shows a key icon. It uses the data plan of the sharing device. You can stop it here at any time.")
                    .setNegativeButton("No") { _, _ -> recreate() }
                    .setPositiveButton("Yes, use it") { _, _ ->
                        trusted.forEach { it.netIn = true; LinkedPhones.save(ctx, it) }
                        Prefs.setUseNova(ctx, true); syncShareOn(ctx)
                        if (Prefs.useNovaOnlyNoNet(ctx) && NetShare.hasInternet(ctx)) {
                            T.toast(ctx, "This device has its own internet, so Nova does not take any now. It is used only when this device has none (16.11).", Toast.LENGTH_LONG).show()
                            recreate()
                        } else { startNovaVpn(); recreate() }
                    }
                    .setOnCancelListener { recreate() }
                    .show()
            } else {
                roomPhones.filter { it.netIn }.forEach { it.netIn = false; LinkedPhones.save(ctx, it) }
                Prefs.setUseNova(ctx, false); try { NovaVpn.stop() } catch (_: Throwable) {}
                syncShareOn(ctx); recreate()
            }
        }
        addCard(listOf(shareRow, useRow))
        addNote("Path: Wi-Fi first, Bluetooth only when there is no Wi-Fi path. Each device decides for itself; both buttons start Off.")
        addCard(listOf(Ui.row(ctx, p, "🧪", "#FF6F00", "16.5", "Internet sharing: status and test", "Per device: what is missing, test request, hotspot and tethering") {
                startActivity(Intent(ctx, NetShareActivity::class.java))
            }))
        addCard(listOf(
            Ui.row(ctx, p, "⏱", "#1E88E5", "16.12", "Test internet speed now", "KB/s on this device's network and over the Nova link. About 256 KB. Tap to start.") {
                val d = TBuilder(this).setTitle(T.t("Test the internet speed?")).setMessage(T.t("Uses about 256 KB of data. Takes about 20 seconds.")).setNegativeButton("Cancel", null)
                    .setPositiveButton(T.t("Test")) { _, _ ->
                        T.toast(this, T.t("Testing..."), Toast.LENGTH_SHORT).show()
                        LinkStats.speedTest(ctx) { res ->
                            runOnUiThread {
                                val r = TBuilder(this).setTitle(T.t("Speed test")).setMessage(res).setPositiveButton(T.t("Close"), null)
                                    .setNegativeButton(T.t("Send to Claude")) { _, _ -> Thread { val m = Relay.sendLinkStats(ctx); runOnUiThread { T.toast(this, m, Toast.LENGTH_LONG).show() } }.start() }.create()
                                r.show()
                            }
                        }
                    }.create()
                d.show(); d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
            },
            Ui.row(ctx, p, "📈", "#1E88E5", "16.13", "Link and speed record (last 7 days)", LinkStats.sizeText(ctx) + " · " + T.t("Wi-Fi, Bluetooth, internet, sharing") + " · " + T.t("tap to send it")) {
                val d = TBuilder(this).setTitle(T.t("Send the link record?")).setMessage(T.t("The last 7 days as 5-minute averages go to your connector (Settings 20.0 must be on). It has no Wi-Fi name, address or position.")).setNegativeButton("Cancel", null)
                    .setPositiveButton(T.t("Send")) { _, _ -> Thread { val m = Relay.sendLinkStats(ctx); runOnUiThread { T.toast(this, m, Toast.LENGTH_LONG).show() } }.start() }.create()
                d.show(); d.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
            },
            Ui.switchRow(ctx, p, "▼", "#1E88E5", "16.14", "Show the link speed on the navigation screen", Prefs.linkSpeedShow(ctx)) { Prefs.setLinkSpeedShow(ctx, it) }
        ))
        addNote("16.12 to 16.14 (build 189): the record keeps exactly the last 7 days on this device (Download/NovaNavigation/Logs, one file a day) and never holds the Wi-Fi name, addresses or positions. The speed line on the bottom bar of the navigation screen shows only while internet goes through the Nova link.")
        val onlyNoNet = Ui.switchRow(ctx, p, "🛟", "#FF6F00", "16.11", "Take internet from Nova only when this device (slave) has none of its own", Prefs.useNovaOnlyNoNet(ctx)) { Prefs.setUseNovaOnlyNoNet(ctx, it) }
        val adv = Ui.card(ctx, p)
        Ui.fill(ctx, p, adv, listOf(Ui.switchRow(ctx, p, "⚡", "#FF6F00", "16.6", "Use the master's internet first (even when this device has internet)", Prefs.netShareForce(ctx)) { Prefs.setNetShareForce(ctx, it) }, onlyNoNet, Ui.row(ctx, p, "🔵", "#FF6F00", "16.9", "Whole-device internet and Bluetooth tethering helper", "Start or stop the VPN, let Nova switch tethering on") {
                startActivity(Intent(ctx, NetShareActivity::class.java))
            }))
        adv.visibility = if (intent.getStringExtra("focus") in listOf("16.6", "16.9", "16.11")) View.VISIBLE else View.GONE
        addCard(listOf(Ui.row(ctx, p, "⚙️", col, "", "Advanced", "Use the other device's internet first, take internet only when none, tethering helper and VPN") {
            adv.visibility = if (adv.visibility == View.GONE) View.VISIBLE else View.GONE
        }))
        content.addView(adv)
        addNote("Per-device exceptions are in Trusted devices (16.7).")
        addNote(NET_NOTE)
    }

    private fun openRecords(act: androidx.appcompat.app.AppCompatActivity) = Recorder.openList(act)

    /** Settings 21: the trip recorder (build 68). */
    private fun buildRecorder() {
        val ctx = this
        val all = Prefs.recAll(ctx)
        val sel = Prefs.recItems(ctx)
        val rows = ArrayList<View>()
        rows.add(Ui.switchRow(ctx, p, "⏺", "#E53935", "21.1", "Show the Record button", Prefs.recShow(ctx)) { Prefs.setRecShow(ctx, it) })
        rows.add(Ui.switchRow(ctx, p, "✅", "#E53935", "21.2", "Record everything", all) { Prefs.setRecAll(ctx, it); recreate() })
        addCard(rows)
        val chosen = Prefs.recChosen(ctx)
        content.addView(Ui.header(ctx, p, T.t("What to record") + " (" + chosen.size + "/" + Recorder.ITEM_NAMES.size + ")"))
        val items = ArrayList<View>()
        Recorder.ITEM_NAMES.forEachIndexed { i, n ->
            val on = (i + 1) in chosen
            val row = Ui.row(ctx, p, if (on) "☑" else "☐", "#E53935", "21.${i + 3}", n, if (on) "Recording (tap to change)" else "Not recording (tap to change)") {
                var pick = if (on) 0 else 1
                TBuilder(ctx).setTitle(n)
                    .setSingleChoiceItems(T.arr(arrayOf("Record", "Don't record")), pick) { _, w -> pick = w }
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Save") { _, _ ->
                        val cur = Prefs.recChosen(ctx).toMutableSet()
                        if (pick == 0) cur.add(i + 1) else cur.remove(i + 1)
                        Prefs.setRecItems(ctx, cur)
                        Prefs.setRecAll(ctx, cur.size == Recorder.ITEM_NAMES.size)
                        recreate()
                    }
                    .show()
            }
            items.add(row)
        }
        addCard(items)
        content.addView(Ui.header(ctx, p, "Records"))
        val r13 = Ui.switchRow(ctx, p, "📍", "#E53935", "21.13", "Record position details", Prefs.posLog(ctx)) { Prefs.setPosLog(ctx, it) }
        val r14 = Ui.row(ctx, p, "📤", "#E53935", "21.14", "Position log", PositionLog.sizeText(ctx) + ". Tap to send to Claude") {
            TBuilder(ctx).setTitle("Send the position log?")
                .setMessage("It holds every position Nova received today from every source, with the reason when one was refused. It is sent only to your own relay, only now, and only while the connector (20.0) is on. The files stay in Download/NovaNavigation/Position.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Send") { _, _ ->
                    Thread {
                        val msg = Relay.sendPositionLog(ctx)
                        runOnUiThread { T.toast(ctx, msg, android.widget.Toast.LENGTH_LONG).show() }
                    }.start()
                }.show()
        }
        addCard(listOf(Ui.row(ctx, p, "🎞", "#E53935", "21.12", "Trip records", "${Recorder.records(ctx).size} kept (the last ${Recorder.KEEP}); tap to share or delete") { openRecords(this) }, r13, r14))
        addNote("21.13 and 21.14 (build 133): while Nova's location runs, one line is written for every position from every source (satellite, Wi-Fi/mobile, fused, Car link), whether Nova used it or refused it and why, with the satellites used and seen. One file per day in Download/NovaNavigation/Position, kept 14 days. It never leaves the phone unless you tap 21.14.")
        addNote("21.3 to 21.11 (build 101): tap any item and choose Record or Don't record, then Save. If you leave any item out, 21.2 Record everything switches itself off and only the items marked Record are saved; switching 21.2 on again records all items. The title shows how many items are recorded. Keys and tokens are never recorded, whatever you choose.")
        addNote("21.1: with the switch on, a small round Record button appears at the top left of the driving screen, under the lane row (driving screen only). Tap it, confirm Start, and a red REC tag replaces it; tap the tag and confirm to stop. A trip that ends while recording is saved by itself. With the switch on the map is drawn in a way that lets the pictures show it (build 84); the change applies the next time Nova opens.")
        addNote("What is saved (one ZIP per trip in Download/NovaNavigation/TripRecords): a data line every second, screen pictures of Nova's own window (every 5 seconds and at every important change: new manoeuvre, alert, off-route, reroute, tunnel), a contact-sheet PDF of the key moments, the spoken messages, the error and supervisor lines, and the Settings values (never keys or tokens). Nothing is sent by itself: you share the file with the Share button on the end-of-trip card or in Trips & reports. Limit 200 MB per trip (pictures slow down and then stop near the limit); Nova keeps the last 5 records and asks before deleting older ones. Recording uses more battery and storage. It does not record sound or the camera.")
    }

    /** Settings 22: the Brain. The supervisor's rules as numbers you can read, change, undo and reset. */
    private fun buildBrain() {
        val ctx = this
        val rows = ArrayList<View>()
        Brain.RULES.forEachIndexed { i, r ->
            lateinit var row: View
            row = Ui.row(ctx, p, "🧠", "#7E57C2", "22.${i + 1}", r.name, Brain.valueText(ctx, r)) {
                val msg = r.desc + "\n\n" + T.t("Default") + ": " + (if (r.defOn) T.t("On") else T.t("Off")) + (if (r.hasNum) " · ${Brain.fmt(r.defNum)} ${r.unit}" else "") +
                    (if (r.hasNum) "\n" + T.t("Allowed") + ": ${Brain.fmt(r.min)} – ${Brain.fmt(r.max)} ${r.unit}" else "")
                val b = TBuilder(ctx).setTitle(r.name).setMessage(msg).setNegativeButton("Close", null)
                b.setNeutralButton(if (Brain.on(ctx, r.id)) "Turn off" else "Turn on") { _, _ ->
                    val err = Brain.change(ctx, r.id, !Brain.on(ctx, r.id), null, "You", "Switched by hand")
                    if (err != null) T.toast(ctx, err, android.widget.Toast.LENGTH_LONG).show()
                    Ui.setSub(row, Brain.valueText(ctx, r))
                }
                if (r.hasNum) b.setPositiveButton("Change the number") { _, _ ->
                    val et = NEditText(ctx).apply {
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                        setText(Brain.fmt(Brain.num(ctx, r.id))); setSelectAllOnFocus(true)
                    }
                    TBuilder(ctx).setTitle(r.name + " (" + r.unit + ")").setView(et)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save") { _, _ ->
                            val v = et.text.toString().trim().replace(',', '.').toDoubleOrNull()
                            val err = if (v == null) "Type a number." else Brain.change(ctx, r.id, null, v, "You", "Changed by hand")
                            T.toast(ctx, err ?: "Saved. You can undo it with Revert last change.", android.widget.Toast.LENGTH_LONG).show()
                            Ui.setSub(row, Brain.valueText(ctx, r))
                        }.show()
                }
                b.show()
            }
            rows.add(row)
        }
        addCard(rows)
        content.addView(Ui.header(ctx, p, "Changes"))
        addCard(listOf(
            Ui.row(ctx, p, "🕘", "#7E57C2", "22.${Brain.RULES.size + 1}", "History of changes", "What changed, when, by whom, and why") {
                val h = Brain.history(ctx).reversed()
                val text = if (h.isEmpty()) "No change yet." else h.take(30).joinToString("\n\n") { c ->
                    java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US).format(java.util.Date(c.at)) + " · " +
                        (Brain.RULES.firstOrNull { it.id == c.id }?.name ?: c.id) + "\n" + c.what + " · " + c.who + "\n" + c.why
                }
                TBuilder(ctx).setTitle("History of changes").setMessage(text).setNegativeButton("Close", null).show()
            },
            Ui.row(ctx, p, "↩", "#FF8A00", "22.${Brain.RULES.size + 2}", "Revert last change", "Undo the newest change") {
                confirmClear("Undo the last change?", "The newest change goes back to what it was.", "Yes, undo") {
                    val n = Brain.revertLast(ctx)
                    T.toast(ctx, if (n == null) "Nothing to undo." else "Undone: $n", android.widget.Toast.LENGTH_LONG).show()
                    recreate()
                }
            },
            Ui.row(ctx, p, "♻", "#D9534F", "22.${Brain.RULES.size + 3}", "Reset to defaults", "Every rule back to its default") {
                confirmClear("Reset every rule to its default?", "Your changes are kept in the history.", "Yes, reset") { Brain.resetAll(ctx); recreate() }
            }
        ))
        addNote("The Brain holds the rules the live supervisor follows while you drive: it ignores a GPS jump, holds a false off-route, fixes lane arrows that contradict the turn, re-syncs the banner and repairs a map that stops following. It uses fixed rules, not an assistant, and never shows a popup while you drive; the number of corrections is shown in each trip report. After a trip, Review this trip (Trips & reports, or the end-of-trip card) can ask your Ask AI assistant (Settings 14) to read Nova's log lines for that trip and propose number or on/off changes to these rules; each proposal needs your Apply (Cancel is the default). Nothing else changes. The Brain is part of the password-locked backup and is also saved as a text file in Download/NovaNavigation/Brain.")
    }

    private fun buildVehicle() {
        val ctx = this
        class V(val id: String, val emoji: String, val name: String, val text: String)
        val vs = listOf(
            V("private", "🚗", "Private", "Normal car routing"),
            V("taxi", "🚕", "Taxi", "Routed like a private car for now"),
            V("motorcycle", "🏍", "Motorcycle", "Routed like a private car for now")
        )
        val desc = NTextView(ctx).apply {
            textSize = 16f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(0, Ui.dp(ctx, 12), 0, Ui.dp(ctx, 12))
            text = vs.first { it.id == Prefs.vehicle(ctx) }.text
            background = Ui.round(p.chip, Ui.dp(ctx, 22).toFloat())
        }
        val cards = ArrayList<Pair<V, LinearLayout>>()
        fun paint() {
            cards.forEach { (v, c) ->
                val on = v.id == Prefs.vehicle(ctx)
                c.background = Ui.round(p.card, Ui.dp(ctx, 18).toFloat(), if (on) p.accent else p.line, Ui.dp(ctx, if (on) 4 else 1))
            }
        }
        val hs = HorizontalScrollView(ctx)
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(Ui.dp(ctx, 4), Ui.dp(ctx, 16), Ui.dp(ctx, 4), Ui.dp(ctx, 16)) }
        vs.forEach { v ->
            val c = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(Ui.dp(ctx, 28), Ui.dp(ctx, 28), Ui.dp(ctx, 28), Ui.dp(ctx, 20))
                addView(NTextView(ctx).apply { text = v.emoji; textSize = 64f; gravity = Gravity.CENTER })
                addView(NTextView(ctx).apply { text = v.name; textSize = 20f; setTextColor(p.sub); gravity = Gravity.CENTER; setPadding(0, Ui.dp(ctx, 8), 0, 0) })
                setOnClickListener { Prefs.setVehicle(ctx, v.id); desc.text = v.text; paint() }
            }
            cards.add(v to c)
            row.addView(c, LinearLayout.LayoutParams(Ui.dp(ctx, 190), -2).apply { setMargins(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6), 0) })
        }
        hs.addView(row)
        content.addView(hs)
        paint()
        content.addView(desc)
        addNote("8.1  Vehicle type. The map providers used here route cars only, so Taxi and Motorcycle give the same routes as Private for now. The choice is kept for when a provider supports it.")
    }

    private fun buildProviders() {
        val ctx = this
        val cur = providers.indexOfFirst { it.first == Prefs.provider(ctx) }.coerceAtLeast(0)
        val prov = Ui.row(ctx, p, "🧭", "#8E44AD", "17.1", "Search & route provider", providers[cur].second)
        prov.setOnClickListener {
            choose("Search & route provider", providers.map { it.second }, providers.indexOfFirst { it.first == Prefs.provider(ctx) }.coerceAtLeast(0)) { i ->
                Prefs.setProvider(ctx, providers[i].first)
                Ui.setSub(prov, providers[i].second)
            }
        }
        addCard(listOf(prov))
        addNote("The map picture is always Mapbox. If the chosen provider fails, Nova tries the others that have a key, and OpenStreetMap last.")

        providerKeys(Prefs.MAPBOX, "17.2  Mapbox public tokens (start with pk.), used in this order", "mapbox", Guides.mapbox.url, "pk.…") { KeyTest.mapbox(it) }
        providerKeys(Prefs.TOMTOM, "17.3  TomTom keys, used in this order", "tomtom", Guides.tomtom.url, "TomTom key") { KeyTest.tomtom(it) }
        providerKeys(Prefs.GOOGLE, "17.4  Google keys (Places API New + Routes API), used in this order", "google", Guides.google.url, "Google key") { KeyTest.google(it) }
        addNote("Key lists (build 102): add as many keys as you like for each provider. Nova uses key 1 first. When a key has no credits, reaches its limit or is refused, Nova rests it until tomorrow, tells you, and uses the next key; the search and route calls try the next key at once, and the TomTom map layers switch to it too. If Mapbox refuses the map pictures (for example its limit is reached), the map moves to the next key within a few seconds. Use ↑ ↓ to change the order. Keys are kept encrypted on this phone and are part of the password-locked backup. Most providers count the free allowance per account, so keys from the same account share one allowance: a backup key helps only if it comes from another account.")

        addNote("17.5  OpenStreetMap needs no key. It has no live traffic or speed limits, and its free servers are for light use.")
        content.addView(NButton(ctx).apply {
            text = "OpenStreetMap guide"
            setOnClickListener { startActivity(Intent(ctx, GuideActivity::class.java).putExtra("guide", "osm")) }
        })
    }

    // ------------------------------------------------------------------ Ask AI provider page

    private fun fmtMb(b: Long): String = if (b >= 1_000_000_000L) String.format(java.util.Locale.US, "%.1f GB", b / 1e9) else "${b / 1_000_000} MB"

    /** 15.4: search a country, choose the detail, confirm, download inside the border. */
    private fun countrySearch() {
        val ctx = this
        if (Prefs.mapboxToken(ctx).isBlank()) { T.toast(ctx, "Add the Mapbox token first (Settings 17).", Toast.LENGTH_LONG).show(); return }
        val field = NEditText(ctx).apply { hint = "Country (for example Oman, UAE, Tunisia, Saudi)"; setSingleLine(true) }
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0); addView(field) }
        TBuilder(ctx).setTitle("Download a country").setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Search") { _, _ ->
                val q = field.text.toString().trim()
                if (q.length < 2) return@setPositiveButton
                val wait = TBuilder(ctx).setTitle("Searching…").setMessage("Reading the border").setCancelable(false).show()
                OfflineMaps.searchCountry(q, T.cur) { list, err ->
                    runOnUiThread {
                        wait.dismiss()
                        if (err != null) { T.toast(ctx, err, Toast.LENGTH_LONG).show(); return@runOnUiThread }
                        if (list.isEmpty()) { T.toast(ctx, "No country found.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                        TBuilder(ctx).setTitle("Choose the country")
                            .setItems(list.map { it.name }.toTypedArray()) { _, i -> countryDetail(list[i]) }
                            .setNegativeButton("Cancel", null).show()
                    }
                }
            }.show()
    }

    private fun countryDetail(c: OfflineMaps.Country) {
        val ctx = this
        val need = OfflineMaps.packsFor(c.areaKm2)
        if (need + OfflineMaps.packsUsed(ctx) > OfflineMaps.QUOTA) {
            TBuilder(ctx).setTitle("Too big for the Mapbox limit")
                .setMessage("${c.name} needs about $need of the ${OfflineMaps.QUOTA} offline map tiles Mapbox allows, and about ${OfflineMaps.packsUsed(ctx)} are already used. Delete an old area (10.5) or use 10.1 and 10.2 for the area around you or Home. Roads-only detail does not save tiles.")
                .setPositiveButton("Close", null).show()
            return
        }
        val lat = (c.s + c.n) / 2
        val roads = OfflineMaps.estimateBytes(c.areaKm2, lat, 12)
        val streets = OfflineMaps.estimateBytes(c.areaKm2, lat, 14)
        val labels = arrayOf("Roads only (zoom 12)  ·  about ${fmtMb(roads)}", "Streets (zoom 14)  ·  about ${fmtMb(streets)}")
        TBuilder(ctx).setTitle("Detail for ${c.name}")
            .setItems(labels) { _, i ->
                val z = if (i == 0) 12 else 14
                val size = if (i == 0) roads else streets
                val free = OfflineMaps.freeBytes(ctx)
                if (size > free) {
                    TBuilder(ctx).setTitle("Not enough space")
                        .setMessage("${c.name} needs about ${fmtMb(size)} but the phone has ${fmtMb(free)} free.")
                        .setPositiveButton("Close", null).show()
                    return@setItems
                }
                TBuilder(ctx).setTitle("Download ${c.name}?")
                    .setMessage("Detail: ${if (z == 12) "roads only" else "streets"}\nEstimated size: ${fmtMb(size)} (a guess)\nFree space: ${fmtMb(free)}\nMap tiles used: about $need of ${OfflineMaps.QUOTA} (Mapbox limit)\nUse Wi-Fi if you can.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Download") { _, _ -> runCountryDownload(c, z) }
                    .show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun runCountryDownload(c: OfflineMaps.Country, z: Int) {
        val ctx = this
        var handle: com.mapbox.common.Cancelable? = null
        var id = ""
        var cancelled = false
        val dlg = TBuilder(ctx).setTitle("Downloading ${c.name}").setMessage("0 %").setCancelable(false)
            .setNegativeButton("Cancel download") { _, _ ->
                cancelled = true
                try { handle?.cancel() } catch (_: Throwable) {}
                if (id.isNotEmpty()) OfflineMaps.remove(ctx, id)
                T.toast(ctx, "Download cancelled.", Toast.LENGTH_SHORT).show()
            }.show()
        id = OfflineMaps.downloadCountry(ctx, c, z, { pc -> runOnUiThread { dlg.setMessage("$pc %") } }, { h -> handle = h; h }) { err ->
            runOnUiThread {
                if (cancelled) return@runOnUiThread
                dlg.dismiss()
                T.toast(ctx, err ?: "Area saved for offline use ✔", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 15.5: countries and route areas with Update and Delete. */
    private fun managedList() {
        val ctx = this
        val ms = OfflineMaps.metas(ctx).filter { it.kind != "area" || it.released > 0L }.filter { !it.name.startsWith("Saved ") }.sortedByDescending { it.created }
        if (ms.isEmpty()) { T.toast(ctx, "No offline areas yet.", Toast.LENGTH_LONG).show(); return }
        val df = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.US)
        OfflineMaps.list(ctx) { areas ->
            runOnUiThread {
                val labels = ms.map { m ->
                    val bytes = areas.firstOrNull { it.id == m.id }?.bytes ?: 0L
                    val kind = when (m.kind) { "country" -> if (m.maxZoom == 12) "roads" else "streets"; else -> "route" }
                    if (m.released > 0L) "${CountryNames.display(ctx, m.name)}  ·  " + T.t("removed to free space, record only") + "  ·  ${df.format(java.util.Date(m.updated))}"
                    else "${CountryNames.display(ctx, m.name)}  ·  $kind  ·  ${fmtMb(bytes)}  ·  ${df.format(java.util.Date(m.updated))}"
                }.toTypedArray()
                TBuilder(ctx).setTitle("Countries and route areas")
                    .setItems(labels) { _, i -> managedOne(ms[i]) }
                    .setNegativeButton("Close", null).show()
            }
        }
    }

    private fun managedOne(m: OfflineMaps.Meta) {
        val ctx = this
        val b = TBuilder(ctx).setTitle(CountryNames.display(ctx, m.name))
            .setNegativeButton("Close", null)
            .setNeutralButton("Delete") { _, _ ->
                TBuilder(ctx).setTitle("Delete ${CountryNames.display(ctx, m.name)}?")
                    .setMessage("The map is removed from this phone. This cannot be undone.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Yes, delete") { _, _ -> OfflineMaps.remove(ctx, m.id); T.toast(ctx, "Deleted", Toast.LENGTH_SHORT).show() }
                    .show()
            }
        if (m.released > 0L) b.setPositiveButton("Download again") { _, _ -> runUpdate(m) }
        else if (m.kind == "country") b.setPositiveButton("Update") { _, _ -> runUpdate(m) }
        b.show()
    }

    fun runUpdate(m: OfflineMaps.Meta) {
        val ctx = this
        var handle: com.mapbox.common.Cancelable? = null
        var cancelled = false
        val dlg = TBuilder(ctx).setTitle("Updating ${m.name}").setMessage("0 %").setCancelable(false)
            .setNegativeButton("Cancel download") { _, _ -> cancelled = true; try { handle?.cancel() } catch (_: Throwable) {} }.show()
        AutoGate.manual(ctx, "mb:" + m.name)
        OfflineMaps.update(ctx, m, { pc -> runOnUiThread { dlg.setMessage("$pc %") } }, { h -> handle = h; h }) { err ->
            runOnUiThread {
                if (cancelled) return@runOnUiThread
                dlg.dismiss()
                T.toast(ctx, err ?: "Area saved for offline use ✔", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 10.3: the person writes the text that is wrong and the correct text; it goes into the log so it can be fixed in the next build. */
    private fun reportTranslation() {
        val ctx = this
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 16, 48, 0) }
        val wrong = NEditText(ctx).apply { hint = "The text that is wrong"; setSingleLine(false) }
        val right = NEditText(ctx).apply { hint = "The correct text"; setSingleLine(false) }
        box.addView(wrong); box.addView(right)
        TBuilder(ctx).setTitle("Report a wrong translation").setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send to log") { _, _ ->
                val w = wrong.text.toString().trim(); val r = right.text.toString().trim()
                if (w.isEmpty()) { T.toast(ctx, "Write the wrong text first.", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                NovaLog.info("TRANSLATION", "lang=${T.cur} wrong=[$w] correct=[$r]")
                T.toast(ctx, "Saved in Issues & history.", Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun buildAiProvider(pid: String) {
        val ctx = this
        val name = Ai.label(pid)
        val keysBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val modelBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val dp = { v: Int -> Ui.dp(ctx, v) }

        fun small(t: String, f: () -> Unit) = NButton(ctx).apply {
            text = t; textSize = 12f; isAllCaps = false; minWidth = 0; minimumWidth = 0
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener { f() }
        }

        fun renderModel() {
            modelBox.removeAllViews()
            val list = Prefs.aiModelList(ctx, pid)
            val chosen = Prefs.aiModel(ctx, pid)
            val auto = Ai.autoModel(ctx, pid)
            val row = Ui.row(ctx, p, "🧠", "#7E57C2", "12.2", "Model",
                if (chosen.isBlank() || !(list.isEmpty() || list.contains(chosen))) "Auto (recommended): $auto" else chosen)
            row.setOnClickListener {
                if (list.isEmpty()) { T.toast(ctx, "Add and test a key first: Nova reads the model list from $name.", Toast.LENGTH_LONG).show(); return@setOnClickListener }
                val items = listOf("Auto (recommended): $auto") + list
                choose("Model", items, if (chosen.isBlank()) 0 else (list.indexOf(chosen) + 1).coerceAtLeast(0)) { i ->
                    Prefs.setAiModel(ctx, pid, if (i == 0) "" else list[i - 1])
                    renderModel()
                }
            }
            val card = Ui.card(ctx, p)
            Ui.fill(ctx, p, card, listOf(row))
            modelBox.addView(card)
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
            line.addView(NTextView(ctx).apply {
                text = if (list.isEmpty()) "No model list yet" else "${list.size} chat models found"
                textSize = 13f; setTextColor(p.sub)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(small("⟳ Refresh list") {
                val k = Prefs.aiKeys(ctx, pid).firstOrNull { !it.refused }
                if (k == null) { T.toast(ctx, "Add a key first.", Toast.LENGTH_LONG).show(); return@small }
                T.toast(ctx, "Reading the list…", Toast.LENGTH_SHORT).show()
                thread {
                    val r = Ai.testKey(ctx, pid, k.key)
                    runOnUiThread { T.toast(ctx, r.message, Toast.LENGTH_LONG).show(); renderModel() }
                }
            })
            modelBox.addView(line)
        }

        lateinit var renderKeys: () -> Unit

        fun mask(k: String) = k.take(4) + "••••••••" + k.takeLast(4)

        fun status(k: Prefs.AiKey, first: Boolean): Pair<String, String> {
            val now = System.currentTimeMillis()
            return when {
                k.refused -> "Refused" to "#E5484D"
                k.coolUntil > now -> "Limit until ${Ai.timeText(k.coolUntil)}" to "#FF8A00"
                first -> "In use" to "#3DBE6E"
                else -> "Ready" to "#6B7076"
            }
        }

        renderKeys = {
            keysBox.removeAllViews()
            val keys = Prefs.aiKeys(ctx, pid)
            keysBox.addView(Ui.header(ctx, p, "12.2.1  Keys, used in this order (${keys.size} of ${Ai.MAX_KEYS})"))
            if (keys.isEmpty()) keysBox.addView(Ui.note(ctx, p, "No key yet. Add the first one below."))
            val firstUsable = keys.indexOfFirst { !it.refused && it.coolUntil <= System.currentTimeMillis() }
            keys.forEachIndexed { i, k ->
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = Ui.round(p.card, dp(14).toFloat())
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                }
                val (st, col) = status(k, i == firstUsable)
                val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                top.addView(NTextView(ctx).apply {
                    text = "${i + 1}"; textSize = 13f; gravity = Gravity.CENTER; setTextColor(p.text)
                    background = Ui.round(p.chip, dp(12).toFloat())
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) })
                top.addView(NTextView(ctx).apply { text = k.name; textSize = 16f; setTextColor(p.text); setTypeface(typeface, android.graphics.Typeface.BOLD) },
                    LinearLayout.LayoutParams(0, -2, 1f))
                top.addView(NTextView(ctx).apply {
                    text = st; textSize = 12f; setTextColor(android.graphics.Color.parseColor(col))
                })
                card.addView(top)
                card.addView(NTextView(ctx).apply {
                    text = mask(k.key); textSize = 13f; setTextColor(p.sub); typeface = android.graphics.Typeface.MONOSPACE
                    setPadding(dp(34), dp(4), 0, dp(8))
                })
                val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(28), 0, 0, 0) }
                val lp = { LinearLayout.LayoutParams(-2, dp(38)).apply { marginEnd = dp(6) } }
                btns.addView(small("✔ Test") {
                    T.toast(ctx, "Testing…", Toast.LENGTH_SHORT).show()
                    thread {
                        val r = Ai.testKey(ctx, pid, k.key)
                        if (r.refused) Prefs.setAiKeys(ctx, pid, Prefs.aiKeys(ctx, pid).map { x -> if (x.key == k.key) Prefs.AiKey(x.name, x.key, 0L, true) else x })
                        else if (r.ok) Ai.clearMarks(ctx, pid, k.key)
                        runOnUiThread { TBuilder(ctx).setMessage(r.message).setPositiveButton("OK", null).show(); renderKeys(); renderModel() }
                    }
                }, lp())
                if (i > 0) btns.addView(small("↑") {
                    val l = Prefs.aiKeys(ctx, pid).toMutableList(); java.util.Collections.swap(l, i, i - 1); Prefs.setAiKeys(ctx, pid, l); renderKeys()
                }, lp())
                if (i < keys.size - 1) btns.addView(small("↓") {
                    val l = Prefs.aiKeys(ctx, pid).toMutableList(); java.util.Collections.swap(l, i, i + 1); Prefs.setAiKeys(ctx, pid, l); renderKeys()
                }, lp())
                btns.addView(small("✎") {
                    val input = NEditText(ctx).apply { setSingleLine(); setText(k.name) }
                    TBuilder(ctx).setTitle("Name of this key").setView(input)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save") { _, _ ->
                            val n = input.text.toString().trim().ifEmpty { k.name }
                            Prefs.setAiKeys(ctx, pid, Prefs.aiKeys(ctx, pid).map { x -> if (x.key == k.key) Prefs.AiKey(n, x.key, x.coolUntil, x.refused) else x })
                            renderKeys()
                        }.show()
                }, lp())
                btns.addView(small("🗑") {
                    TBuilder(ctx).setTitle("Delete the key \"${k.name}\"?")
                        .setMessage("It is removed from this phone. This cannot be undone.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Yes, delete") { _, _ ->
                            Prefs.setAiKeys(ctx, pid, Prefs.aiKeys(ctx, pid).filter { x -> x.key != k.key })
                            renderKeys()
                        }.show()
                }, lp())
                card.addView(btns)
                keysBox.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })
            }
        }

        content.addView(keysBox)

        // add a key
        content.addView(Ui.header(ctx, p, "12.2.2  Add a key"))
        val input = field("", "Paste the $name key here", true) { }
        content.addView(input)
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        fun slot(t: String, f: () -> Unit) = NButton(ctx).apply {
            text = t; textSize = 11f; isAllCaps = false; setOnClickListener { f() }
        }
        val lp = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        row.addView(slot("🔗 Get key") { openUrl(Ai.keyUrl(pid)) }, lp())
        row.addView(slot("📋 Paste") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (t.isEmpty()) T.toast(this, "Clipboard is empty", Toast.LENGTH_SHORT).show() else input.setText(t)
        }, lp())
        row.addView(slot("❓ How-to") { startActivity(Intent(this, GuideActivity::class.java).putExtra("guide", pid)) }, lp())
        row.addView(slot("➕ Test and add") {
            val k = input.text.toString().trim()
            val have = Prefs.aiKeys(ctx, pid)
            when {
                k.isEmpty() -> T.toast(ctx, "Paste the $name key first.", Toast.LENGTH_LONG).show()
                have.size >= Ai.MAX_KEYS -> T.toast(ctx, "Up to ${Ai.MAX_KEYS} keys for each assistant. Delete one first.", Toast.LENGTH_LONG).show()
                have.any { it.key == k } -> T.toast(ctx, "This key is already in the list.", Toast.LENGTH_LONG).show()
                else -> {
                    T.toast(ctx, "Testing…", Toast.LENGTH_SHORT).show()
                    thread {
                        val r = Ai.testKey(ctx, pid, k)
                        runOnUiThread {
                            if (r.ok) {
                                var n = have.size + 1
                                while (have.any { it.name == "Key $n" }) n++
                                Prefs.setAiKeys(ctx, pid, have + Prefs.AiKey("Key $n", k))
                                input.setText("")
                                renderKeys(); renderModel()
                            }
                            TBuilder(ctx).setMessage(r.message + if (r.ok) "\nThe key was added." else "\nThe key was not added.").setPositiveButton("OK", null).show()
                        }
                    }
                }
            }
        }, lp())
        content.addView(row)

        content.addView(Ui.header(ctx, p, "12.2.3  Model"))
        content.addView(modelBox)
        addNote("Nova starts with key 1. When it reaches its limit, is overloaded or is refused, Nova moves to the next key and rests the first one until its limit ends. Before moving on, Nova also tries another model of the same key. Use ↑ ↓ to change the order. The keys are kept encrypted on this phone and are part of the password-locked backup. Check the how-to: some providers share one limit between all keys of the same account or project, so a backup key should come from another one.")
        renderKeys()
        renderModel()
    }

    // ------------------------------------------------------------------ helpers

    /** A text field that saves itself as you type. */
    private fun field(initial: String, hint: String, secret: Boolean, onChange: (String) -> Unit) = NEditText(this).apply {
        setText(initial)
        this.hint = hint
        isSingleLine = true
        textSize = 16f
        setTextColor(p.text)
        setHintTextColor(p.sub)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0)
        background = Ui.round(p.card, Ui.dp(this@SettingsActivity, 12).toFloat())
        setPadding(Ui.dp(this@SettingsActivity, 16), Ui.dp(this@SettingsActivity, 14), Ui.dp(this@SettingsActivity, 16), Ui.dp(this@SettingsActivity, 14))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { onChange(s?.toString().orEmpty()) }
        })
    }

    /** Get key · Paste · How-to · Test key, under a key field. */
    private fun keyRow(field: EditText, guide: String, url: String, test: (String) -> String): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val status = NTextView(this).apply { textSize = 13f; setPadding(Ui.dp(this@SettingsActivity, 6), Ui.dp(this@SettingsActivity, 4), 0, Ui.dp(this@SettingsActivity, 6)) }
        val fmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US)
        fun showStatus() {
            val st = Prefs.keyStatus(this, guide)
            if (st == null) { status.text = "○ " + T.t("Not tested"); status.setTextColor(p.sub) }
            else if (st.first) { status.text = "✓ " + T.t("Working") + " · " + fmt.format(java.util.Date(st.second)); status.setTextColor(0xFF2E9E4F.toInt()) }
            else { status.text = "✗ " + st.third + " · " + fmt.format(java.util.Date(st.second)); status.setTextColor(0xFFC62828.toInt()) }
        }
        showStatus()
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { Prefs.clearKeyStatus(this@SettingsActivity, guide); showStatus() }
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun small(t: String, f: () -> Unit) = NButton(this).apply {
            text = t
            textSize = 11f
            isAllCaps = false
            setOnClickListener { f() }
        }
        val lp = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        row.addView(small("🔗 Get key") { openUrl(url) }, lp())
        row.addView(small("📋 Paste") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (t.isEmpty()) T.toast(this, "Clipboard is empty", Toast.LENGTH_SHORT).show() else field.setText(t)
        }, lp())
        row.addView(small("❓ How-to") {
            startActivity(Intent(this, GuideActivity::class.java).putExtra("guide", guide))
        }, lp())
        row.addView(small("✔ Test key") {
            val v = field.text.toString()
            T.toast(this, "Testing…", Toast.LENGTH_SHORT).show()
            thread {
                val msg = test(v)
                val ok = msg.startsWith("✓")
                if (v.trim().isNotEmpty() && (ok || msg.startsWith("✗"))) Prefs.setKeyStatus(this, guide, ok, msg.removePrefix("✗").removePrefix("✓").trim().substringBefore(". ").take(90))
                runOnUiThread { showStatus(); TBuilder(this).setMessage(msg).setPositiveButton("OK", null).show() }
            }
        }, lp())
        box.addView(row)
        box.addView(status)
        return box
    }

    /** Build 102: the key list of one provider: cards with Test, order, name and delete; then an add row. */
    private fun providerKeys(prov: String, titleText: String, guide: String, url: String, hintText: String, test: (String) -> String) {
        val ctx = this
        val dp = { v: Int -> Ui.dp(ctx, v) }
        addNote(titleText)
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        content.addView(box)
        fun mask(k: String) = if (k.length <= 10) "••••" else k.take(4) + "…" + k.takeLast(4)
        fun small(t: String, f: () -> Unit) = NButton(ctx).apply { text = t; textSize = 11f; isAllCaps = false; setOnClickListener { f() } }
        val hm = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.US)
        /** Build 163: one icon and one title, the real rotation order of this provider, and what happens when a limit is reached. */
        fun rotationPanel(seq: List<Keys.Seq>): LinearLayout {
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = Ui.round(p.card, dp(14).toFloat())
                setPadding(dp(14), dp(10), dp(14), dp(10))
            }
            val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(NTextView(ctx).apply { text = "🔄"; textSize = 20f }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10) })
            top.addView(NTextView(ctx).apply { text = T.t("Rotation order"); textSize = 16f; setTextColor(p.text); setTypeface(typeface, android.graphics.Typeface.BOLD) })
            card.addView(top)
            val inRot = seq.filter { it.pos > 0 }
            val out = seq.filter { it.pos == 0 }
            val line = inRot.joinToString("  →  ") { x ->
                "${x.pos} · ${x.key.name}" + (if (x.state == "In use") " (" + T.t("in use") + ")" else if (x.state == "Next") " (" + T.t("next") + ")" else "")
            }
            card.addView(NTextView(ctx).apply { text = line; textSize = 14f; setTextColor(p.text); setPadding(0, dp(6), 0, dp(2)) })
            if (out.isNotEmpty()) card.addView(NTextView(ctx).apply {
                text = T.t("Out of rotation") + ": " + out.joinToString(", ") { x ->
                    x.key.name + (if (x.state == "Resting") " (" + T.t("Resting until") + " " + hm.format(java.util.Date(x.key.coolUntil)) + ")" else "")
                }
                textSize = 13f; setTextColor(android.graphics.Color.parseColor("#E5484D")); setPadding(0, dp(2), 0, dp(2))
            })
            card.addView(NTextView(ctx).apply {
                text = T.t(if (prov == Prefs.GOOGLE) "When a limit is reached or a key is refused, Nova passes to the next key by itself (search and routes). A resting key is tested again by itself and goes back into the order when it works. Keys that passed a test go first, untested keys follow, failed keys are left out."
                    else "When a limit is reached or a key is refused, Nova passes to the next key by itself (search, routes, map pictures and traffic layers). A resting key is tested again by itself and goes back into the order when it works. Keys that passed a test go first, untested keys follow, failed keys are left out.")
                textSize = 12f; setTextColor(p.sub); setPadding(0, dp(4), 0, 0)
            })
            return card
        }
        lateinit var render: () -> Unit
        render = {
            box.removeAllViews()
            val keys = Keys.list(ctx, prov)
            if (keys.isEmpty()) box.addView(Ui.note(ctx, p, "No key yet. Add the first one below."))
            val now = System.currentTimeMillis()
            val seq = Keys.sequence(ctx, prov)
            if (keys.isNotEmpty()) box.addView(rotationPanel(seq), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })
            keys.forEachIndexed { i, k ->
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    background = Ui.round(p.card, dp(14).toFloat())
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                }
                val resting = k.coolUntil > now
                val sq = seq.firstOrNull { it.key.key == k.key }
                val st = when {
                    resting -> T.t("Resting until") + " " + hm.format(java.util.Date(k.coolUntil))
                    sq == null || sq.pos == 0 -> T.t("Out of rotation")
                    sq?.state == "In use" -> T.t("In use")
                    sq?.state == "Next" -> T.t("Next")
                    else -> T.t("Ready")
                }
                val col = when {
                    resting -> "#E5484D"
                    sq == null || sq.pos == 0 -> "#C77D00"
                    sq?.state == "In use" -> "#3DBE6E"
                    sq?.state == "Next" -> "#3B82F6"
                    else -> "#6B7076"
                }
                val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                top.addView(NTextView(ctx).apply {
                    text = "${i + 1}"; textSize = 13f; gravity = Gravity.CENTER; setTextColor(p.text)
                    background = Ui.round(p.chip, dp(12).toFloat())
                }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(10) })
                top.addView(NTextView(ctx).apply { text = k.name; textSize = 16f; setTextColor(p.text); setTypeface(typeface, android.graphics.Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
                top.addView(NTextView(ctx).apply { text = st; textSize = 12f; setTextColor(android.graphics.Color.parseColor(col)) })
                card.addView(top)
                card.addView(NTextView(ctx).apply { text = mask(k.key); textSize = 13f; setTextColor(p.sub); typeface = android.graphics.Typeface.MONOSPACE; setPadding(dp(34), dp(2), 0, dp(4)) })
                val sid = "pk_${prov}_${k.key.hashCode()}"
                val stt = Prefs.keyStatus(ctx, sid)
                if (stt != null) card.addView(NTextView(ctx).apply {
                    text = (if (stt.first) "✓ " + T.t("Working") else "✗ " + stt.third) + " · " + hm.format(java.util.Date(stt.second))
                    textSize = 12f; setTextColor(if (stt.first) 0xFF2E9E4F.toInt() else 0xFFC62828.toInt()); setPadding(dp(34), 0, 0, dp(6))
                })
                val doTest = {
                    T.toast(ctx, "Testing…", Toast.LENGTH_SHORT).show()
                    thread {
                        val msg = test(k.key)
                        val ok = msg.startsWith("✓")
                        if (ok || msg.startsWith("✗")) { Prefs.setKeyStatus(ctx, sid, ok, msg.removePrefix("✗").removePrefix("✓").trim().substringBefore(". ").take(90)); KeyGuard.setValid(ctx, k.key, ok, msg.take(100)) }
                        runOnUiThread { render(); TBuilder(ctx).setMessage(msg).setPositiveButton("OK", null).show() }
                    }
                    Unit
                }
                val ren = KeyGuard.renew(ctx, k.key)
                if (ren.isNotEmpty()) card.addView(NTextView(ctx).apply { text = "📅 " + T.t("Renewal date") + ": " + ren; textSize = 12f; setTextColor(p.sub); setPadding(dp(34), 0, 0, dp(6)) })
                val doRenew = {
                    val input = NEditText(ctx).apply { setSingleLine(); setText(KeyGuard.renew(ctx, k.key)); hint = "2027-01-05" }
                    TBuilder(ctx).setTitle("Renewal date of this key").setMessage("A remark for you, shown on the key. Nova tests the key by itself every few minutes while it is blocked.").setView(input)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save") { _, _ -> KeyGuard.setRenew(ctx, k.key, input.text.toString()); render() }.show()
                    Unit
                }
                val doAgain = {
                    Keys.save(ctx, prov, Keys.list(ctx, prov).map { x -> if (x.key == k.key) Prefs.AiKey(x.name, x.key, 0L, false) else x }); render()
                }
                val doMove = { d: Int ->
                    val l = Keys.list(ctx, prov).toMutableList(); val j = l.indexOfFirst { x -> x.key == k.key }
                    if (j >= 0 && j + d in l.indices) { java.util.Collections.swap(l, j, j + d); Keys.save(ctx, prov, l); render() }
                }
                val doRename = {
                    val input = NEditText(ctx).apply { setSingleLine(); setText(k.name) }
                    TBuilder(ctx).setTitle("Name of this key").setView(input)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save") { _, _ ->
                            val n = input.text.toString().trim().ifEmpty { k.name }
                            Keys.save(ctx, prov, Keys.list(ctx, prov).map { x -> if (x.key == k.key) Prefs.AiKey(n, x.key, x.coolUntil, false) else x }); render()
                        }.show()
                    Unit
                }
                val doDelete = {
                    val d = TBuilder(ctx).setTitle("Delete the key \"${k.name}\"?")
                        .setMessage("It is removed from this phone. This cannot be undone.")
                        .setNegativeButton("No", null)
                        .setPositiveButton("Yes, delete") { _, _ ->
                            Keys.save(ctx, prov, Keys.list(ctx, prov).filter { x -> x.key != k.key }); Prefs.clearKeyStatus(ctx, sid); render()
                        }.create()
                    d.show()
                    d.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
                }
                val lp = { LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(6) } }
                val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(28), 0, 0, 0) }
                btns.addView(small("✔ Test") { doTest() }, lp())
                if (resting) btns.addView(small("↻ Use again") { doAgain() }, lp())
                if (i > 0) btns.addView(small("↑") { doMove(-1) }, lp())
                if (i < keys.size - 1) btns.addView(small("↓") { doMove(1) }, lp())
                card.addView(btns)
                val btns2 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(28), dp(6), 0, 0) }
                btns2.addView(small("✎ Rename") { doRename() }, lp())
                btns2.addView(small("🗑 Delete") { doDelete() }, lp())
                card.addView(btns2)
                card.setOnLongClickListener {
                    val names = ArrayList<String>()
                    val acts = ArrayList<() -> Unit>()
                    names.add(T.t("✔ Test")); acts.add { doTest() }
                    if (resting) { names.add(T.t("↻ Use again")); acts.add { doAgain() } }
                    names.add(T.t("✎ Rename")); acts.add { doRename() }
                    names.add(T.t("📅 Renewal date")); acts.add { doRenew() }
                    if (i > 0) { names.add(T.t("↑ Move up")); acts.add { doMove(-1) } }
                    if (i < keys.size - 1) { names.add(T.t("↓ Move down")); acts.add { doMove(1) } }
                    names.add(T.t("🗑 Delete")); acts.add { doDelete() }
                    TBuilder(ctx).setTitle(k.name).setItems(names.toTypedArray()) { _, w -> acts[w]() }
                        .setNegativeButton("Cancel", null).show()
                    true
                }
                box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, dp(4)) })
            }
        }
        val input = field("", hintText, false) { }
        content.addView(input)
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val lp2 = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
        row.addView(small("🔗 Get key") { openUrl(url) }, lp2())
        row.addView(small("📋 Paste") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val t = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (t.isEmpty()) T.toast(this, "Clipboard is empty", Toast.LENGTH_SHORT).show() else input.setText(t)
        }, lp2())
        row.addView(small("❓ How-to") { startActivity(Intent(this, GuideActivity::class.java).putExtra("guide", guide)) }, lp2())
        row.addView(small("➕ Test and add") {
            val k = input.text.toString().trim()
            when {
                k.isEmpty() -> T.toast(ctx, "Paste the key first.", Toast.LENGTH_LONG).show()
                Keys.list(ctx, prov).any { it.key == k } -> T.toast(ctx, "This key is already in the list.", Toast.LENGTH_LONG).show()
                else -> {
                    T.toast(ctx, "Testing…", Toast.LENGTH_SHORT).show()
                    thread {
                        val msg = test(k)
                        val ok = msg.startsWith("✓")
                        val noCredit = msg.contains("no credits", true)
                        runOnUiThread {
                            if (ok || noCredit) {
                                Keys.add(ctx, prov, k)
                                if (noCredit) Keys.markFailed(ctx, prov, k, "no credits")
                                input.setText("")
                                render()
                            }
                            TBuilder(ctx).setMessage(msg + if (ok || noCredit) "\n" + T.t("The key was added.") else "\n" + T.t("The key was not added.")).setPositiveButton("OK", null).show()
                        }
                    }
                }
            }
        }, lp2())
        content.addView(row)
        render()
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Throwable) { NovaLog.warn("SETTINGS", "Could not open $url: ${e.message}") }
    }
}
