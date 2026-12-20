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
class SettingsActivity : AppCompatActivity() {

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
        Group("1", "general", "General", "⚙", "#29B6D6", "language units name help tutorial"),
        Group("2", "map", "Map display", "🗺", "#34A853", "map day night dark light colour theme"),
        Group("3", "voice", "Voice and sound", "🔊", "#1E9BFF", "voice sound speak directions test"),
        Group("4", "navigation", "Navigation", "🧭", "#4C7DF0", "navigation avoid toll ferry freeway motorway unpaved roundabout screen faster"),
        Group("5", "vehicle", "Vehicle details", "🚗", "#1EA7E8", "vehicle car taxi motorcycle type"),
        Group("6", "alerts", "Alerts and reports", "📣", "#FF8A00", "alerts speed limit camera radar over-speed"),
        Group("7", "providers", "Map provider & keys", "🔑", "#8E44AD", "provider mapbox tomtom google openstreetmap key token"),
        Group("8", "gps", "Location & GPS", "📡", "#26A69A", "location gps satellite accuracy permission"),
        Group("9", "connector", "Claude connector", "🤖", "#7E57C2", "claude connector github token relay"),
        Group("10", "issues", "Issues & history", "🧾", "#D9534F", "issues history log error crash files"),
        Group("11", "about", "About", "ℹ", "#1CA3DC", "about build version update"),
        Group("12", "simulation", "Simulation", "🎬", "#FF8A00", "simulation simulate drive test speed demo"),
        Group("13", "trips", "Saved places & trips", "🕘", "#3DBE6E", "saved places home work favourite trips history report record simulated totals"),
        Group("14", "ai", "Ask AI", "🤖", "#7E57C2", "ai ask claude chatgpt openai gemini key model assistant speak"),
        Group("15", "offline", "Offline maps", "🗺", "#1EA7E8", "offline maps download area region storage delete"),
        Group("16", "backup", "Backup & restore", "🔒", "#D9534F", "backup restore password share export import lock")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        page = intent.getStringExtra("page")
        val g = groups.firstOrNull { it.id == page }

        val rootCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.bg)
        }
        rootCol.addView(topBar(if (g != null) "${g.num} · ${g.title}" else "Settings", g != null))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@SettingsActivity, 12), Ui.dp(this@SettingsActivity, 4), Ui.dp(this@SettingsActivity, 12), Ui.dp(this@SettingsActivity, 32))
        }
        val sv = ScrollView(this)
        sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(rootCol)

        try {
            if (g == null) buildRoot() else buildPage(g.id)
        } catch (e: Throwable) {
            NovaLog.error("SETTINGS", "Could not build page $page", e)
            content.addView(Ui.note(this, p, "This page could not open. The problem was recorded in Issues & history."))
        }
        content.addView(TextView(this).apply {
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
        fun icon(t: String, f: () -> Unit) = TextView(this).apply {
            text = t; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(Ui.dp(this@SettingsActivity, 14), 0, Ui.dp(this@SettingsActivity, 14), 0)
            setOnClickListener { f() }
        }
        bar.addView(icon("←") { finish() })
        bar.addView(TextView(this).apply { text = title; textSize = 22f; setTextColor(p.text); setTypeface(typeface, android.graphics.Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(icon("✕") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        })
        return bar
    }

    private fun open(id: String) = startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", id))

    private fun addCard(rows: List<View>): LinearLayout {
        val c = Ui.card(this, p)
        Ui.fill(this, p, c, rows)
        content.addView(c)
        return c
    }

    private fun addNote(t: String) = content.addView(Ui.note(this, p, t))

    // ------------------------------------------------------------------ root list

    private fun buildRoot() {
        val search = EditText(this).apply {
            hint = "🔍 Search settings"
            isSingleLine = true
            textSize = 16f
            setTextColor(p.text)
            setHintTextColor(p.sub)
            background = Ui.round(p.chip, Ui.dp(this@SettingsActivity, 24).toFloat())
            setPadding(Ui.dp(this@SettingsActivity, 18), Ui.dp(this@SettingsActivity, 12), Ui.dp(this@SettingsActivity, 18), Ui.dp(this@SettingsActivity, 12))
        }
        content.addView(search, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, Ui.dp(this@SettingsActivity, 8), 0, Ui.dp(this@SettingsActivity, 4)) })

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
            if (hv != null) content.addView(hv)
            content.addView(card)
        }
        block(null, listOf("general", "map", "voice"))
        block("Driving preferences", listOf("navigation", "vehicle", "alerts", "providers"))
        block("Nova", listOf("gps", "connector", "issues", "simulation", "about"))

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                for (g in groups) {
                    val hit = q.isEmpty() || "${g.num} ${g.title} ${g.keywords}".lowercase().contains(q)
                    rowsById[g.id]?.visibility = if (hit) View.VISIBLE else View.GONE
                }
            }
        })
    }

    // ------------------------------------------------------------------ pages

    /** Confirmation with Cancel as the default (the safe button). */
    private fun confirmClear(title: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("This cannot be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Yes, clear") { _, _ -> onYes() }
            .show()
    }

    private fun choose(title: String, items: List<String>, current: Int, onPick: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(items.toTypedArray(), current) { d, which -> d.dismiss(); onPick(which) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val pickBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val bytes = try { contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (e: Throwable) { null }
        if (bytes == null) { Toast.makeText(this, "Could not read that file.", Toast.LENGTH_LONG).show(); return@registerForActivityResult }
        askPassword(false) { pw ->
            val j = Backup.open(bytes, pw)
            if (j == null) { Toast.makeText(this, "Wrong password, or not a Nova Navigation backup.", Toast.LENGTH_LONG).show(); return@askPassword }
            AlertDialog.Builder(this)
                .setTitle("Restore this backup?")
                .setMessage("Made with build ${j.optString("build")}. Everything on this phone is replaced.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Yes, restore") { _, _ ->
                    try {
                        Backup.restore(this, j)
                        Toast.makeText(this, "Restored ✔", Toast.LENGTH_LONG).show()
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    } catch (e: Throwable) {
                        NovaLog.error("BACKUP", "Restore failed", e)
                        Toast.makeText(this, "The restore failed. See Issues & history.", Toast.LENGTH_LONG).show()
                    }
                }
                .show()
        }
    }

    private var lastBackup: java.io.File? = null

    private fun askPassword(confirm: Boolean, then: (String) -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(this@SettingsActivity, 20), Ui.dp(this@SettingsActivity, 8), Ui.dp(this@SettingsActivity, 20), 0) }
        fun field(h: String) = android.widget.EditText(this).apply {
            hint = h; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val a = field("Password"); val b = field("Repeat the password")
        box.addView(a); if (confirm) box.addView(b)
        AlertDialog.Builder(this)
            .setTitle(if (confirm) "Choose a backup password" else "Backup password")
            .setView(box)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("OK") { _, _ ->
                val pw = a.text.toString()
                when {
                    pw.length < 6 -> Toast.makeText(this, "Use at least 6 characters.", Toast.LENGTH_LONG).show()
                    confirm && pw != b.text.toString() -> Toast.makeText(this, "The two passwords differ.", Toast.LENGTH_LONG).show()
                    else -> then(pw)
                }
            }
            .show()
    }

    private fun createBackup(pw: String) {
        try {
            val bytes = Backup.build(this, pw)
            val name = Backup.fileName()
            val dir = java.io.File(getExternalFilesDir(null), "backups").apply { mkdirs() }
            val f = java.io.File(dir, name)
            f.writeBytes(bytes)
            lastBackup = f
            val ok = DownloadStore.write(this, "Backups", name, bytes, "application/octet-stream")
            NovaLog.info("BACKUP", "Backup created")
            Toast.makeText(this, if (ok) "Saved in Download/NovaNavigation/Backups ✔" else "Could not save to Downloads. Use Share.", Toast.LENGTH_LONG).show()
        } catch (e: Throwable) {
            NovaLog.error("BACKUP", "Backup failed", e)
            Toast.makeText(this, "The backup failed. See Issues & history.", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareLastBackup() {
        val f = lastBackup ?: java.io.File(getExternalFilesDir(null), "backups").listFiles()?.maxByOrNull { it.lastModified() }
        if (f == null) { Toast.makeText(this, "Create a backup first.", Toast.LENGTH_LONG).show(); return }
        try {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }, "Share backup"))
        } catch (e: Throwable) {
            NovaLog.error("BACKUP", "Share failed", e)
            Toast.makeText(this, "Could not share the file.", Toast.LENGTH_LONG).show()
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

    private fun buildPage(id: String) {
        val ctx = this
        when (id) {
            "general" -> {
                val langRow = Ui.row(ctx, p, "🌐", "#29B6D6", "1.1", "Language", Guides.langs.first { it.first == Prefs.guideLang(ctx) }.second)
                langRow.setOnClickListener {
                    choose("Language", Guides.langs.map { it.second }, Guides.langs.indexOfFirst { it.first == Prefs.guideLang(ctx) }.coerceAtLeast(0)) { i ->
                        Prefs.setGuideLang(ctx, Guides.langs[i].first)
                        Ui.setSub(langRow, Guides.langs[i].second)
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
                addNote("Language is used for search results, routes, the tutorials and the spoken directions.")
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
            }
            "voice" -> {
                val test = Ui.row(ctx, p, "🔊", "#1E9BFF", "3.2", "Test the voice", "Plays a short sentence in your language") {
                    val l = Prefs.guideLang(ctx)
                    val vg = VoiceGuide(ctx, l)
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        if (!vg.languageOk) {
                            Toast.makeText(ctx, "No voice installed for this language. Install it in Android settings › Text-to-speech.", Toast.LENGTH_LONG).show()
                        }
                        vg.speak(VoiceGuide.phrase(l, "test"))
                    }, 1200)
                }
                addCard(listOf(
                    Ui.switchRow(ctx, p, "🗣", "#1E9BFF", "3.1", "Speak the directions", Prefs.voiceOn(ctx)) { Prefs.setVoiceOn(ctx, it) },
                    test,
                    Ui.switchRow(ctx, p, "🧭", "#34A853", "3.4", "Say the compass direction", Prefs.compassVoice(ctx)) { Prefs.setCompassVoice(ctx, it) }
                ))
                addNote("3.3  The spoken language is the language in 1.1. 3.4: when the map is North up, the voice adds the direction after each instruction, for example: turn left, heading east.")
            }
            "navigation" -> {
                val autoVals = listOf(0, 10, 15, 30, 60)
                fun autoLabel(v: Int) = if (v == 0) "Off" else "$v seconds"
                val autoRow = Ui.row(ctx, p, "↩", "#4C7DF0", "4.9", "Return to navigation automatically", autoLabel(Prefs.autoReturn(ctx)))
                autoRow.setOnClickListener {
                    choose("After no touch for", autoVals.map { autoLabel(it) }, autoVals.indexOf(Prefs.autoReturn(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setAutoReturn(ctx, autoVals[i])
                        Ui.setSub(autoRow, autoLabel(autoVals[i]))
                    }
                }
                val unpaved = Ui.row(ctx, p, "🛞", "#C0651E", "4.4", "Unpaved roads", if (Prefs.allowUnpaved(ctx)) "Allow" else "Don't allow")
                unpaved.setOnClickListener {
                    choose("Unpaved roads", listOf("Don't allow", "Allow"), if (Prefs.allowUnpaved(ctx)) 1 else 0) { i ->
                        Prefs.setAllowUnpaved(ctx, i == 1)
                        Ui.setSub(unpaved, if (i == 1) "Allow" else "Don't allow")
                    }
                }
                content.addView(Ui.header(ctx, p, "Preferences"))
                addCard(listOf(
                    Ui.switchRow(ctx, p, "🚧", "#F25C5C", "4.1", "Avoid toll roads", Prefs.avoidToll(ctx)) { Prefs.setAvoidToll(ctx, it) },
                    Ui.switchRow(ctx, p, "⛴", "#1EB5F0", "4.2", "Avoid ferries", Prefs.avoidFerry(ctx)) { Prefs.setAvoidFerry(ctx, it) },
                    Ui.switchRow(ctx, p, "🛣", "#3DBE6E", "4.3", "Avoid freeways", Prefs.avoidMotorway(ctx)) { Prefs.setAvoidMotorway(ctx, it) },
                    unpaved
                ))
                addNote("Applied to the next route you search. Unpaved roads: Mapbox and TomTom only. OpenStreetMap may ignore these choices.")
                content.addView(Ui.header(ctx, p, "While driving"))
                addCard(listOf(
                    Ui.switchRow(ctx, p, "⟳", "#4C7DF0", "4.5", "Roundabout diagram", Prefs.roundaboutOn(ctx)) { Prefs.setRoundaboutOn(ctx, it) },
                    Ui.switchRow(ctx, p, "📱", "#26A69A", "4.6", "Keep the screen on", Prefs.keepScreen(ctx)) { Prefs.setKeepScreen(ctx, it) },
                    Ui.switchRow(ctx, p, "⏱", "#FF8A00", "4.7", "Suggest a faster route", Prefs.fasterRoute(ctx)) { Prefs.setFasterRoute(ctx, it) },
                    Ui.row(ctx, p, "🚗", "#1EA7E8", "4.8", "Vehicle details", "Open page 5") { open("vehicle") },
                    autoRow
                ))
                addNote("Navigation works while the app is open on screen. Use a car holder and charger.")
            }
            "simulation" -> {
                val speeds = listOf(1, 2, 5, 10)
                val row = Ui.row(ctx, p, "⏩", "#FF8A00", "12.1", "Start speed", "×${Prefs.simSpeed(ctx)}")
                row.setOnClickListener {
                    choose("Start speed", speeds.map { "×$it" }, speeds.indexOf(Prefs.simSpeed(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setSimSpeed(ctx, speeds[i])
                        Ui.setSub(row, "×${speeds[i]}")
                    }
                }
                addCard(listOf(
                    Ui.row(ctx, p, "🎬", "#FF8A00", "12.2", "How to use", "Menu › Simulation: pick the start and the end, then Simulate"),
                    row
                ))
                addNote("The car drives the chosen route at the posted speed limit, with the same screens, voice, cameras, roundabout view and traffic colours as a real drive. Where no limit is known it uses the road's average speed. The voice is silent at ×5 and ×10. Simulated drives are marked in Issues & history.")
            }
            "trips" -> {
                val count = Trips.list(ctx).size
                addCard(listOf(
                    Ui.switchRow(ctx, p, "⏺", "#3DBE6E", "13.1", "Record trips", Prefs.recordTrips(ctx)) { Prefs.setRecordTrips(ctx, it) },
                    Ui.row(ctx, p, "🕘", "#3DBE6E", "13.2", "Open trips & reports", "$count saved") {
                        startActivity(Intent(ctx, TripsActivity::class.java))
                    },
                    Ui.switchRow(ctx, p, "🎬", "#FF8A00", "13.3", "Count simulated drives in the totals", Prefs.simInTotals(ctx)) { Prefs.setSimInTotals(ctx, it) },
                    Ui.row(ctx, p, "🧹", "#3DBE6E", "13.4", "Clear destination history", "${Recents.entries(ctx).size} saved (last ${Recents.MAX} plus pinned)") {
                        confirmClear("Clear the destination history?") { Recents.clear(ctx); Toast.makeText(ctx, "Cleared.", Toast.LENGTH_SHORT).show() }
                    },
                    Ui.row(ctx, p, "🧹", "#FF8A00", "13.5", "Clear simulation history", "${SimHistory.list(ctx).size} saved (last ${SimHistory.MAX} plus pinned)") {
                        confirmClear("Clear the simulation history?") { SimHistory.clear(ctx); Toast.makeText(ctx, "Cleared.", Toast.LENGTH_SHORT).show() }
                    },
                    Ui.row(ctx, p, "📤", "#7E57C2", "13.6", "Share the roundabout test log", "${RoundLog.list(ctx).size} roundabouts recorded") {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Nova Navigation roundabout test log")
                            putExtra(Intent.EXTRA_TEXT, RoundLog.text(ctx))
                        }
                        startActivity(Intent.createChooser(send, "Share the test log"))
                    },
                    Ui.row(ctx, p, "🧹", "#7E57C2", "13.7", "Clear the roundabout test log", "") {
                        confirmClear("Clear the roundabout test log?") { RoundLog.clear(ctx); Toast.makeText(ctx, "Cleared.", Toast.LENGTH_SHORT).show() }
                    }
                ))
                val saved = Saved.list(ctx).size
                addNote("Saved places: $saved. On the main screen tap Home or Work to go there, or to set it the first time; hold to change it. ＋ New saves any place with your own name; hold a saved place in the list to rename it or make it Home or Work. Trips are kept on this phone only (up to 500). Simulated drives are always listed with 🎬.")
            }
            "ai" -> {
                val provRow = Ui.row(ctx, p, "🤖", "#7E57C2", "14.1", "Assistant", Ai.label(Prefs.aiProvider(ctx)))
                provRow.setOnClickListener {
                    val keys = Ai.providers.map { it.first }
                    choose("Assistant", Ai.providers.map { it.second }, keys.indexOf(Prefs.aiProvider(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setAiProvider(ctx, keys[i]); Ui.setSub(provRow, Ai.label(keys[i]))
                    }
                }
                fun mask(k: String) = if (k.isBlank()) "Not set" else "Saved ••••" + k.takeLast(4)
                val rows = ArrayList<android.view.View>()
                rows.add(provRow)
                Ai.providers.forEachIndexed { n, (id, name) ->
                    val keyRow = Ui.row(ctx, p, "🔑", "#7E57C2", "14.${n + 2}", "$name key", mask(Prefs.aiKey(ctx, id)))
                    keyRow.setOnClickListener {
                        val input = android.widget.EditText(ctx).apply { setSingleLine(); hint = "Paste the $name key"; setText(Prefs.aiKey(ctx, id)) }
                        AlertDialog.Builder(ctx)
                            .setTitle("$name key")
                            .setMessage("Get a key at ${Ai.keyUrl(id)} (open it in Chrome). The key stays on this phone, encrypted.")
                            .setView(input)
                            .setNegativeButton("Cancel", null)
                            .setNeutralButton("Save and test") { _, _ ->
                                Prefs.setAiKey(ctx, id, input.text.toString())
                                Ui.setSub(keyRow, mask(Prefs.aiKey(ctx, id)))
                                Toast.makeText(ctx, "Testing…", Toast.LENGTH_SHORT).show()
                                Thread {
                                    val (a, e) = Ai.ask(ctx, "Reply with the single word OK.", id)
                                    runOnUiThread { Toast.makeText(ctx, if (a != null) "$name works ✔" else (e ?: "Failed"), Toast.LENGTH_LONG).show() }
                                }.start()
                            }
                            .setPositiveButton("Save") { _, _ ->
                                Prefs.setAiKey(ctx, id, input.text.toString())
                                Ui.setSub(keyRow, mask(Prefs.aiKey(ctx, id)))
                            }
                            .show()
                    }
                    rows.add(keyRow)
                }
                Ai.providers.forEachIndexed { n, (id, name) ->
                    val mRow = Ui.row(ctx, p, "🧠", "#7E57C2", "14.${n + 5}", "$name model", Prefs.aiModel(ctx, id))
                    mRow.setOnClickListener {
                        val input = android.widget.EditText(ctx).apply { setSingleLine(); setText(Prefs.aiModel(ctx, id)) }
                        AlertDialog.Builder(ctx).setTitle("$name model").setMessage("Leave empty for the default (${Ai.defaultModel(id)}).").setView(input)
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Save") { _, _ -> Prefs.setAiModel(ctx, id, input.text.toString()); Ui.setSub(mRow, Prefs.aiModel(ctx, id)) }
                            .show()
                    }
                    rows.add(mRow)
                }
                rows.add(Ui.switchRow(ctx, p, "🔊", "#7E57C2", "14.8", "Speak the answers", Prefs.aiSpeak(ctx)) { Prefs.setAiSpeak(ctx, it) })
                addCard(rows)
                addNote("Open it from the menu (Ask AI) or the 🤖 button on the driving screen. It knows your position and your trip (arrival time, next turn, speed). It cannot see live traffic, cameras or opening hours, and answers can be wrong. Questions are sent to the company whose assistant you chose.")
            }
            "offline" -> {
                val kms = listOf(10, 25, 50)
                fun startDownload(label: String, centre: com.mapbox.geojson.Point?) {
                    if (centre == null) { Toast.makeText(ctx, "No position yet. Open the map first.", Toast.LENGTH_LONG).show(); return }
                    if (Prefs.mapboxToken(ctx).isBlank()) { Toast.makeText(ctx, "Add the Mapbox token first (Settings 7).", Toast.LENGTH_LONG).show(); return }
                    choose("Radius around $label", kms.map { "$it km" }, 1) { i ->
                        val dlg = AlertDialog.Builder(ctx).setTitle("Downloading $label").setMessage("0 %").setCancelable(false).show()
                        OfflineMaps.download(ctx, label, centre, kms[i].toDouble(), { pc ->
                            runOnUiThread { dlg.setMessage("$pc %") }
                        }) { err ->
                            runOnUiThread {
                                dlg.dismiss()
                                Toast.makeText(ctx, err ?: "Area saved for offline use ✔", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                val here = Ui.row(ctx, p, "📍", "#1EA7E8", "15.1", "Download around me", "Map of the area where you are now")
                here.setOnClickListener { startDownload("my position", lastKnown()) }
                val home = Ui.row(ctx, p, "🏠", "#1EA7E8", "15.2", "Download around Home", Saved.home(ctx)?.name ?: "Set Home first")
                home.setOnClickListener {
                    val h = Saved.home(ctx)
                    if (h == null) Toast.makeText(ctx, "Set Home on the main screen first.", Toast.LENGTH_LONG).show()
                    else startDownload("Home", com.mapbox.geojson.Point.fromLngLat(h.lon, h.lat))
                }
                val mine = Ui.row(ctx, p, "🗂", "#1EA7E8", "15.3", "Downloaded areas", "Tap to see, tap an area to delete")
                mine.setOnClickListener {
                    OfflineMaps.list(ctx) { areas ->
                        runOnUiThread {
                            if (areas.isEmpty()) { Toast.makeText(ctx, "No offline areas yet.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                            AlertDialog.Builder(ctx).setTitle("Downloaded areas")
                                .setItems(areas.map { "${it.label}  ·  ${it.bytes / 1_000_000} MB" }.toTypedArray()) { _, i ->
                                    AlertDialog.Builder(ctx).setTitle("Delete ${areas[i].label}?")
                                        .setNegativeButton("Cancel", null)
                                        .setPositiveButton("Yes, delete") { _, _ -> OfflineMaps.remove(areas[i].id); Toast.makeText(ctx, "Deleted", Toast.LENGTH_SHORT).show() }
                                        .show()
                                }
                                .setNegativeButton("Close", null).show()
                        }
                    }
                }
                addCard(listOf(here, home, mine))
                addNote("Downloads the map pictures (streets and night style, up to a close street zoom) so the map still shows with no signal. Use Wi-Fi: a 25 km area is usually tens of MB. Routes, search, traffic and Ask AI still need the internet. Mapbox may remove old areas when the phone is short of space.")
            }
            "backup" -> {
                val make = Ui.row(ctx, p, "💾", "#D9534F", "16.1", "Create a backup", "Settings, keys, saved places and trips, locked with your password")
                make.setOnClickListener { askPassword(true) { pw -> createBackup(pw) } }
                val share = Ui.row(ctx, p, "📤", "#D9534F", "16.2", "Share the last backup", "Send it with any app")
                share.setOnClickListener { shareLastBackup() }
                val restore = Ui.row(ctx, p, "♻", "#D9534F", "16.3", "Restore from a backup file", "Replaces what is on this phone")
                restore.setOnClickListener { pickBackup.launch(arrayOf("*/*")) }
                addCard(listOf(make, share, restore))
                addNote("The file is saved in Download/NovaNavigation/Backups and only this app, with your password, can open it. There is no way to recover the password, so keep it safe. A backup is made only when you press the button. Restoring replaces every setting, key, saved place and trip here.")
            }
            "vehicle" -> buildVehicle()
            "alerts" -> {
                val tol = Ui.row(ctx, p, "⚡", "#E5484D", "6.3", "Allowed over the limit", "+${Prefs.tolerance(ctx)} km/h")
                tol.setOnClickListener {
                    val v = listOf(0, 5, 10)
                    choose("Allowed over the limit", v.map { "+$it km/h" }, v.indexOf(Prefs.tolerance(ctx)).coerceAtLeast(0)) { i ->
                        Prefs.setTolerance(ctx, v[i]); Ui.setSub(tol, "+${v[i]} km/h")
                    }
                }
                addCard(listOf(
                    Ui.switchRow(ctx, p, "🚸", "#FF8A00", "6.1", "Show the speed limit sign", Prefs.speedSign(ctx)) { Prefs.setSpeedSign(ctx, it) },
                    Ui.switchRow(ctx, p, "🔔", "#E5484D", "6.2", "Warn me when I go over the limit", Prefs.overspeed(ctx)) { Prefs.setOverspeed(ctx, it) },
                    tol,
                    Ui.switchRow(ctx, p, "📷", "#8E44AD", "6.4", "Warn me about speed cameras", Prefs.cameras(ctx)) { Prefs.setCameras(ctx, it) }
                ))
                addNote("Speed limits come from Mapbox and are missing on some roads or with other providers. Cameras come from OpenStreetMap: some are missing and some are on the other side of the road. Never rely on this alone. Traffic colours: amber = slow, red = heavy, dark red = stopped.")
            }
            "providers" -> buildProviders()
            "gps" -> {
                val fine = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                addCard(listOf(
                    Ui.row(ctx, p, "📡", "#26A69A", "8.1", "GPS status", "Satellites per system, accuracy, speed") {
                        startActivity(Intent(ctx, GpsActivity::class.java))
                    },
                    Ui.row(ctx, p, "📍", "#4C7DF0", "8.2", "Location permission", if (fine) "✓ Allowed" else "✗ Not allowed (tap to open Android settings)") {
                        startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                ))
            }
            "connector" -> {
                addNote("9.1  Connector token (GitHub, relay repo only)")
                val f = field(Prefs.relayToken(ctx), "github_pat_…", true) { Prefs.setRelayToken(ctx, it) }
                content.addView(f)
                content.addView(keyRow(f, "github", Guides.github.url) { KeyTest.github(it) })
                addNote("9.2  Claude can ask for 3 things only: report, errors, devices. The app asks Accept / No first (no answer = No) and only checks while it is open.")
            }
            "issues" -> addCard(listOf(
                Ui.row(ctx, p, "🧾", "#D9534F", "10.1", "Issues & history", "Everything the app recorded (share it to get help)") {
                    startActivity(Intent(ctx, LogActivity::class.java))
                },
                Ui.row(ctx, p, "📁", "#4C7DF0", "10.2", "Files", "Log, reports and updates are kept in Download/NovaNavigation")
            ))
            "about" -> addCard(listOf(
                Ui.row(ctx, p, "ℹ", "#1CA3DC", "11.1", "Nova Navigation", BuildInfo.footer(ctx)),
                Ui.row(ctx, p, "⬇", "#34A853", "11.2", "Check for updates", "Last check: ${Prefs.lastUpdateCheckText(ctx)} (also once a day)") {
                    UpdateFlow.run(ctx, manual = true)
                }
            ))
        }
    }

    private fun buildVehicle() {
        val ctx = this
        class V(val id: String, val emoji: String, val name: String, val text: String)
        val vs = listOf(
            V("private", "🚗", "Private", "Normal car routing"),
            V("taxi", "🚕", "Taxi", "Routed like a private car for now"),
            V("motorcycle", "🏍", "Motorcycle", "Routed like a private car for now")
        )
        val desc = TextView(ctx).apply {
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
                addView(TextView(ctx).apply { text = v.emoji; textSize = 64f; gravity = Gravity.CENTER })
                addView(TextView(ctx).apply { text = v.name; textSize = 20f; setTextColor(p.sub); gravity = Gravity.CENTER; setPadding(0, Ui.dp(ctx, 8), 0, 0) })
                setOnClickListener { Prefs.setVehicle(ctx, v.id); desc.text = v.text; paint() }
            }
            cards.add(v to c)
            row.addView(c, LinearLayout.LayoutParams(Ui.dp(ctx, 190), -2).apply { setMargins(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6), 0) })
        }
        hs.addView(row)
        content.addView(hs)
        paint()
        content.addView(desc)
        addNote("5.1  Vehicle type. The map providers used here route cars only, so Taxi and Motorcycle give the same routes as Private for now. The choice is kept for when a provider supports it.")
    }

    private fun buildProviders() {
        val ctx = this
        val cur = providers.indexOfFirst { it.first == Prefs.provider(ctx) }.coerceAtLeast(0)
        val prov = Ui.row(ctx, p, "🧭", "#8E44AD", "7.1", "Search & route provider", providers[cur].second)
        prov.setOnClickListener {
            choose("Search & route provider", providers.map { it.second }, providers.indexOfFirst { it.first == Prefs.provider(ctx) }.coerceAtLeast(0)) { i ->
                Prefs.setProvider(ctx, providers[i].first)
                Ui.setSub(prov, providers[i].second)
            }
        }
        addCard(listOf(prov))
        addNote("The map picture is always Mapbox. If the chosen provider fails, Nova tries the others that have a key, and OpenStreetMap last.")

        addNote("7.2  Mapbox public token (starts with pk.)")
        val mb = field(Prefs.mapboxToken(ctx), "pk.…", false) { Prefs.setMapboxToken(ctx, it) }
        content.addView(mb)
        content.addView(keyRow(mb, "mapbox", Guides.mapbox.url) { KeyTest.mapbox(it) })

        addNote("7.3  TomTom key")
        val tt = field(Prefs.tomtomKey(ctx), "TomTom key", false) { Prefs.setTomtomKey(ctx, it) }
        content.addView(tt)
        content.addView(keyRow(tt, "tomtom", Guides.tomtom.url) { KeyTest.tomtom(it) })

        addNote("7.4  Google key (Places API New + Routes API)")
        val gg = field(Prefs.googleKey(ctx), "Google key", false) { Prefs.setGoogleKey(ctx, it) }
        content.addView(gg)
        content.addView(keyRow(gg, "google", Guides.google.url) { KeyTest.google(it) })

        addNote("7.5  OpenStreetMap needs no key. It has no live traffic or speed limits, and its free servers are for light use.")
        content.addView(Button(ctx).apply {
            text = "OpenStreetMap guide"
            setOnClickListener { startActivity(Intent(ctx, GuideActivity::class.java).putExtra("guide", "osm")) }
        })
    }

    // ------------------------------------------------------------------ helpers

    /** A text field that saves itself as you type. */
    private fun field(initial: String, hint: String, secret: Boolean, onChange: (String) -> Unit) = EditText(this).apply {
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
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun small(t: String, f: () -> Unit) = Button(this).apply {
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
            if (t.isEmpty()) Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show() else field.setText(t)
        }, lp())
        row.addView(small("❓ How-to") {
            startActivity(Intent(this, GuideActivity::class.java).putExtra("guide", guide))
        }, lp())
        row.addView(small("✔ Test key") {
            val v = field.text.toString()
            Toast.makeText(this, "Testing…", Toast.LENGTH_SHORT).show()
            thread {
                val msg = test(v)
                runOnUiThread { AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show() }
            }
        }, lp())
        return row
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Throwable) { NovaLog.warn("SETTINGS", "Could not open $url: ${e.message}") }
    }
}
