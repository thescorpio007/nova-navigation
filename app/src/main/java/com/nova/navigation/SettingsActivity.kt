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
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/**
 * Settings, numbered and sorted like Nova Glucose, with a search box. Numbers never move or get reused.
 *  1 Help & tutorials          5 Claude connector        9 Navigation
 *                                                       10 Alerts & traffic
 *  2 Map provider & keys       6 Updates
 *  3 Units & language          7 Issues & history
 *  4 Location & GPS            8 About
 */
class SettingsActivity : AppCompatActivity() {

    private val providers = listOf(
        Prefs.MAPBOX to "Mapbox",
        Prefs.TOMTOM to "TomTom",
        Prefs.GOOGLE to "Google",
        Prefs.OSM to "OpenStreetMap (no key)"
    )

    private class Section(val view: LinearLayout, val keywords: String)
    private val sections = ArrayList<Section>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Settings"

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        val search = EditText(this).apply {
            hint = "🔍 Search settings"
            isSingleLine = true
        }
        col.addView(search)

        // 1 · Help & tutorials
        col.addView(section("1", "Help & tutorials", "help tutorial guide how overview learn") { s ->
            s.addView(sub("1.1", "How it all works, and a guide for each provider"))
            s.addView(btn("📖 Open help & tutorials") {
                startActivity(Intent(this, GuideActivity::class.java).putExtra("guide", "overview"))
            })
        })

        // 2 · Map provider & keys
        val spinner = Spinner(this)
        val token = EditText(this)
        val relay = EditText(this)
        val tomtom = EditText(this)
        val google = EditText(this)
        col.addView(section("2", "Map provider & keys", "map provider mapbox tomtom google openstreetmap key token") { s ->
            s.addView(sub("2.1", "Search & route provider (the map picture stays Mapbox)"))
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, providers.map { it.second })
            spinner.setSelection(providers.indexOfFirst { it.first == Prefs.provider(this) }.coerceAtLeast(0))
            s.addView(spinner)

            s.addView(sub("2.2", "Mapbox public token (starts with pk.)"))
            token.apply {
                setText(Prefs.mapboxToken(this@SettingsActivity))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                hint = "pk.…"
                isSingleLine = true
            }
            s.addView(token)
            s.addView(keyRow(token, "mapbox", Guides.mapbox.url) { KeyTest.mapbox(it) })

            s.addView(sub("2.3", "TomTom key"))
            tomtom.apply { setText(Prefs.tomtomKey(this@SettingsActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; isSingleLine = true }
            s.addView(tomtom)
            s.addView(keyRow(tomtom, "tomtom", Guides.tomtom.url) { KeyTest.tomtom(it) })
            s.addView(sub("2.4", "Google key (Places API New + Routes API)"))
            google.apply { setText(Prefs.googleKey(this@SettingsActivity)); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; isSingleLine = true }
            s.addView(google)
            s.addView(keyRow(google, "google", Guides.google.url) { KeyTest.google(it) })
            s.addView(sub("2.5", "OpenStreetMap"))
            s.addView(linkRow("OpenStreetMap (no key needed)", "osm", Guides.osm.url))
            s.addView(note("If the chosen provider fails, Nova tries the others that have a key, and OpenStreetMap last. OpenStreetMap has no live traffic or speed limits, and its free servers are for light use."))
        })

        // 3 · Units & language
        col.addView(section("3", "Units & language", "units km hours speed language arabic french english") { s ->
            s.addView(sub("3.1", "Units"))
            s.addView(note("Distance in km · speed in km/h · time in hours and minutes (24-hour clock). These are fixed."))
            s.addView(sub("3.2", "Language (search results, routes, tutorials; voice in stage 3)"))
            val lang = Spinner(this)
            lang.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Guides.langs.map { it.second })
            lang.setSelection(Guides.langs.indexOfFirst { it.first == Prefs.guideLang(this) }.coerceAtLeast(0))
            lang.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                    Prefs.setGuideLang(this@SettingsActivity, Guides.langs[pos].first)
                }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            s.addView(lang)
        })

        // 4 · Location & GPS
        col.addView(section("4", "Location & GPS", "location gps satellite accuracy permission glonass galileo beidou") { s ->
            s.addView(sub("4.1", "GPS status (satellites per system, accuracy, speed)"))
            s.addView(btn("📡 Open GPS status") { startActivity(Intent(this, GpsActivity::class.java)) })
            s.addView(sub("4.2", "Location permission"))
            val fine = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            s.addView(note(if (fine) "✓ Allowed" else "✗ Not allowed. Open the map screen once and allow Location."))
            s.addView(btn("Open Android app settings") {
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            })
        })

        // 5 · Claude connector
        col.addView(section("5", "Claude connector", "claude connector github token relay test") { s ->
            s.addView(sub("5.1", "Connector token (GitHub, relay repo only)"))
            relay.apply {
                setText(Prefs.relayToken(this@SettingsActivity))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                hint = "github_pat_…"
                isSingleLine = true
            }
            s.addView(relay)
            s.addView(keyRow(relay, "github", Guides.github.url) { KeyTest.github(it) })
            s.addView(sub("5.2", "How it works"))
            s.addView(note("Claude can ask for 3 things only: report, errors, devices. The app asks Accept / No first (no answer = No) and only checks while it is open."))
        })

        // 6 · Updates
        col.addView(section("6", "Updates", "update check upgrade release version") { s ->
            s.addView(sub("6.1", "Check for updates (also checked once a day)"))
            s.addView(note("Last check: ${Prefs.lastUpdateCheckText(this)}"))
            s.addView(btn("Check for updates") { UpdateFlow.run(this, manual = true) })
        })

        // 7 · Issues & history
        col.addView(section("7", "Issues & history", "issues history log error crash files folder download") { s ->
            s.addView(sub("7.1", "Everything the app recorded (share it to get help)"))
            s.addView(btn("Issues & history") { startActivity(Intent(this, LogActivity::class.java)) })
            s.addView(sub("7.2", "Files"))
            s.addView(note("Log, reports and updates are kept in Download/NovaNavigation."))
        })

        // 8 · About
        col.addView(section("8", "About", "about build version signature") { s ->
            s.addView(sub("8.1", "Nova Navigation"))
            s.addView(note(BuildInfo.footer(this)))
        })

        // 9 · Navigation
        col.addView(section("9", "Navigation", "navigation voice guidance roundabout screen on test") { s ->
            fun check(label: String, get: Boolean, set: (Boolean) -> Unit) = android.widget.CheckBox(this).apply {
                text = label
                isChecked = get
                setOnCheckedChangeListener { _, v -> set(v) }
            }
            s.addView(sub("9.1", "Voice guidance"))
            s.addView(check("Speak the directions", Prefs.voiceOn(this)) { Prefs.setVoiceOn(this, it) })
            s.addView(btn("🔊 Test the voice") {
                val l = Prefs.guideLang(this)
                val vg = VoiceGuide(this, l)
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (!vg.languageOk) {
                        Toast.makeText(this, "No voice installed for this language. Install it in Android settings › Text-to-speech.", Toast.LENGTH_LONG).show()
                    }
                    vg.speak(VoiceGuide.phrase(l, "test"))
                }, 1200)
            })
            s.addView(sub("9.2", "Roundabout view"))
            s.addView(check("Show the roundabout diagram before a roundabout", Prefs.roundaboutOn(this)) { Prefs.setRoundaboutOn(this, it) })
            s.addView(sub("9.3", "Screen"))
            s.addView(check("Keep the screen on while navigating", Prefs.keepScreen(this)) { Prefs.setKeepScreen(this, it) })
            s.addView(note("Navigation works while the app is open on screen. Use a car holder and charger."))
        })

        // 10 · Alerts & traffic
        col.addView(section("10", "Alerts & traffic", "speed limit sign over-speed alert tolerance camera radar traffic faster route") { s ->
            fun check(label: String, get: Boolean, set: (Boolean) -> Unit) = android.widget.CheckBox(this).apply {
                text = label
                isChecked = get
                setOnCheckedChangeListener { _, v -> set(v) }
            }
            s.addView(sub("10.1", "Speed limit"))
            s.addView(check("Show the speed limit sign", Prefs.speedSign(this)) { Prefs.setSpeedSign(this, it) })
            s.addView(sub("10.2", "Over-speed alert"))
            s.addView(check("Warn me when I go over the limit", Prefs.overspeed(this)) { Prefs.setOverspeed(this, it) })
            val tb = btn("") {}
            tb.text = "Allowed over the limit: +${Prefs.tolerance(this)} km/h (tap to change)"
            tb.setOnClickListener {
                val next = when (Prefs.tolerance(this)) { 0 -> 5; 5 -> 10; else -> 0 }
                Prefs.setTolerance(this, next)
                tb.text = "Allowed over the limit: +$next km/h (tap to change)"
            }
            s.addView(tb)
            s.addView(sub("10.3", "Speed cameras"))
            s.addView(check("Warn me about speed cameras ahead", Prefs.cameras(this)) { Prefs.setCameras(this, it) })
            s.addView(note("Cameras come from OpenStreetMap. Some are missing and some are not on your side of the road. Never rely on this alone."))
            s.addView(sub("10.4", "Live traffic"))
            s.addView(check("Suggest a faster route when traffic changes", Prefs.fasterRoute(this)) { Prefs.setFasterRoute(this, it) })
            s.addView(note("Traffic colours on the route: amber = slow, red = heavy, dark red = stopped. Speed limits come from Mapbox and are missing on some roads."))
        })

        col.addView(btn("Save") {
            val chosen = providers[spinner.selectedItemPosition].first
            Prefs.setProvider(this, chosen)
            Prefs.setTomtomKey(this, tomtom.text.toString())
            Prefs.setGoogleKey(this, google.text.toString())
            Prefs.setMapboxToken(this, token.text.toString())
            Prefs.setRelayToken(this, relay.text.toString())
            NovaLog.info("SETTINGS", "Saved (provider $chosen)")
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            finish()
        })

        col.addView(TextView(this).apply {
            text = BuildInfo.footer(context)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 48, 0, 0)
        })

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                for (sec in sections) {
                    sec.view.visibility = if (q.isEmpty() || sec.keywords.contains(q)) View.VISIBLE else View.GONE
                }
            }
        })

        val sv = ScrollView(this)
        sv.addView(col)
        setContentView(sv)
    }

    /** A numbered group: "3 · Units & language". */
    private fun section(num: String, name: String, keywords: String, fill: (LinearLayout) -> Unit): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = "$num · $name"
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 48, 0, 8)
        })
        fill(box)
        sections.add(Section(box, ("$num $name $keywords").lowercase()))
        return box
    }

    private fun sub(num: String, t: String) = TextView(this).apply {
        text = "$num  $t"
        textSize = 15f
        setPadding(0, 24, 0, 8)
    }

    private fun note(t: String) = TextView(this).apply {
        text = t
        textSize = 14f
        setTextColor(android.graphics.Color.GRAY)
        setPadding(0, 4, 0, 8)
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

    private fun linkRow(name: String, guide: String, url: String): LinearLayout {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(TextView(this).apply { text = name; textSize = 15f; gravity = Gravity.CENTER_VERTICAL },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        row.addView(Button(this).apply {
            text = "🔗"; setOnClickListener { openUrl(url) }
        })
        row.addView(Button(this).apply {
            text = "❓"; setOnClickListener {
                startActivity(Intent(context, GuideActivity::class.java).putExtra("guide", guide))
            }
        })
        return row
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Throwable) { NovaLog.warn("SETTINGS", "Could not open $url: ${e.message}") }
    }

    private fun btn(text: String, f: () -> Unit) = Button(this).apply {
        this.text = text
        setOnClickListener { f() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
}
