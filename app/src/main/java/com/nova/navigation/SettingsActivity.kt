package com.nova.navigation

import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/** Settings: Map provider and the Mapbox public token. Stored on this phone only. */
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

        col.addView(label("Map provider"))
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, providers.map { it.second })
        spinner.setSelection(providers.indexOfFirst { it.first == Prefs.provider(this) }.coerceAtLeast(0))
        col.addView(spinner)

        col.addView(label("Mapbox public token (starts with pk.)"))
        val token = EditText(this).apply {
            setText(Prefs.mapboxToken(this@SettingsActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = "pk.…"
            isSingleLine = true
        }
        col.addView(token)

        col.addView(label("Claude connector token (GitHub, relay repo only)"))
        val relay = EditText(this).apply {
            setText(Prefs.relayToken(this@SettingsActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "github_pat_…"
            isSingleLine = true
        }
        col.addView(relay)

        val save = Button(this).apply {
            text = "Save"
            setOnClickListener {
                val chosen = providers[spinner.selectedItemPosition].first
                if (chosen != Prefs.MAPBOX) {
                    Toast.makeText(context, "Only Mapbox works in stage 1", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                Prefs.setProvider(context, chosen)
                Prefs.setMapboxToken(context, token.text.toString())
                Prefs.setRelayToken(context, relay.text.toString())
                NovaLog.info("SETTINGS", "Saved (provider $chosen)")
                Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
        col.addView(save, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val upd = Button(this).apply {
            text = "Check for updates"
            setOnClickListener { UpdateFlow.run(this@SettingsActivity, manual = true) }
        }
        col.addView(upd, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val log = Button(this).apply {
            text = "Issues & history"
            setOnClickListener { startActivity(android.content.Intent(context, LogActivity::class.java)) }
        }
        col.addView(log, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        col.addView(TextView(this).apply {
            text = BuildInfo.footer(context)
            textSize = 12f
            gravity = android.view.Gravity.CENTER
            setPadding(0, 48, 0, 0)
        })

        setContentView(col)
    }

    private fun label(t: String) = TextView(this).apply {
        text = t
        textSize = 16f
        setPadding(0, 32, 0, 8)
    }
}
