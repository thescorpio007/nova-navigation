package com.nova.navigation

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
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

/** Settings: Map provider, keys with Get key / Paste / How-to / Test, updates, issues. Stored on this phone only. */
class SettingsActivity : AppCompatActivity() {

    private val providers = listOf(
        Prefs.MAPBOX to "Mapbox",
        Prefs.TOMTOM to "TomTom (stage 5)",
        Prefs.GOOGLE to "Google (stage 5)",
        Prefs.OSM to "OpenStreetMap (stage 5)"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Settings"

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        col.addView(btn("📖 Help & tutorials (how it all works)") {
            startActivity(Intent(this, GuideActivity::class.java).putExtra("guide", "overview"))
        })

        col.addView(label("Map provider"))
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, providers.map { it.second })
        spinner.setSelection(providers.indexOfFirst { it.first == Prefs.provider(this) }.coerceAtLeast(0))
        col.addView(spinner)

        // Mapbox key
        col.addView(label("Mapbox public token (starts with pk.)"))
        val token = EditText(this).apply {
            setText(Prefs.mapboxToken(this@SettingsActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = "pk.…"
            isSingleLine = true
        }
        col.addView(token)
        col.addView(keyRow(token, "mapbox", Guides.mapbox.url) { KeyTest.mapbox(it) })

        // GitHub connector key
        col.addView(label("Claude connector token (GitHub, relay repo only)"))
        val relay = EditText(this).apply {
            setText(Prefs.relayToken(this@SettingsActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "github_pat_…"
            isSingleLine = true
        }
        col.addView(relay)
        col.addView(keyRow(relay, "github", Guides.github.url) { KeyTest.github(it) })

        // Other providers: guides only, until stage 5
        col.addView(label("Other providers (available in stage 5)"))
        col.addView(linkRow("TomTom", "tomtom", Guides.tomtom.url))
        col.addView(linkRow("Google Maps", "google", Guides.google.url))
        col.addView(linkRow("OpenStreetMap (no key needed)", "osm", Guides.osm.url))

        col.addView(btn("Save") {
            val chosen = providers[spinner.selectedItemPosition].first
            if (chosen != Prefs.MAPBOX) {
                Toast.makeText(this, "Only Mapbox works in this build", Toast.LENGTH_LONG).show()
                return@btn
            }
            Prefs.setProvider(this, chosen)
            Prefs.setMapboxToken(this, token.text.toString())
            Prefs.setRelayToken(this, relay.text.toString())
            NovaLog.info("SETTINGS", "Saved (provider $chosen)")
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            finish()
        })
        col.addView(btn("Check for updates") { UpdateFlow.run(this, manual = true) })
        col.addView(btn("Issues & history") { startActivity(Intent(this, LogActivity::class.java)) })

        col.addView(TextView(this).apply {
            text = BuildInfo.footer(context)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 48, 0, 0)
        })

        val sv = ScrollView(this)
        sv.addView(col)
        setContentView(sv)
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

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 16f
        setPadding(0, 32, 0, 8)
    }
}
