package com.nova.navigation

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Help and tutorials: overview and one page per provider, in English, Arabic or French. */
class GuideActivity : AppCompatActivity() {
    private lateinit var holder: LinearLayout
    private var current = "overview"
    private var lang = "en"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Help & tutorials"
        current = intent.getStringExtra("guide") ?: "overview"
        lang = Prefs.guideLang(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 96, 40, 32)
        }

        val langSpinner = Spinner(this)
        langSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Guides.langs.map { it.second })
        langSpinner.setSelection(Guides.langs.indexOfFirst { it.first == lang }.coerceAtLeast(0))
        langSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val l = Guides.langs[pos].first
                if (l != lang) { lang = l; Prefs.setGuideLang(this@GuideActivity, l); render() }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        col.addView(langSpinner)

        val pick = Spinner(this)
        pick.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Guides.all.map { it.title.en })
        pick.setSelection(Guides.all.indexOfFirst { it.id == current }.coerceAtLeast(0))
        pick.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                val g = Guides.all[pos].id
                if (g != current) { current = g; render() }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        col.addView(pick)

        holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sv = ScrollView(this)
        sv.addView(holder)
        col.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))

        col.addView(TextView(this).apply {
            text = BuildInfo.footer(context)
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 0)
        })
        setContentView(col)
        render()
    }

    private fun render() {
        holder.removeAllViews()
        val g = Guides.byId(current)
        val rtl = lang == "ar"
        val dir = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        holder.layoutDirection = dir

        fun tv(text: String, size: Float, bold: Boolean = false) = TextView(this).apply {
            this.text = text
            textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, 16, 0, 8)
            textDirection = if (rtl) View.TEXT_DIRECTION_RTL else View.TEXT_DIRECTION_LTR
            textAlignment = View.TEXT_ALIGNMENT_VIEW_START
        }

        holder.addView(tv(g.title.get(lang), 22f, true))
        g.steps.forEachIndexed { i, s ->
            val prefix = if (g.id == "overview") "" else "${i + 1}. "
            holder.addView(tv(prefix + s.get(lang), 16f))
        }
        val note = g.note.get(lang)
        if (note.isNotEmpty()) holder.addView(tv("ℹ $note", 15f, true))

        if (g.url.isNotEmpty()) {
            holder.addView(Button(this).apply {
                text = g.urlLabel.get(lang)
                setOnClickListener {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(g.url))) }
                    catch (e: Throwable) { NovaLog.warn("GUIDE", "Could not open ${g.url}: ${e.message}") }
                }
            })
        }
    }
}
