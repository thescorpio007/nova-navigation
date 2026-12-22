package com.nova.navigation

import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.mapbox.geojson.Point
import kotlin.concurrent.thread

/**
 * Full-screen place search used on the main screen, the route overview and the driving screen.
 * Shows Home, Work, saved places and recent places first, then search results.
 */
object PlacePicker {
    private val handler = Handler(Looper.getMainLooper())

    /** onPick(null) means "Your location". Returns the view; remove it from the parent to close it. */
    fun show(
        act: AppCompatActivity, parent: FrameLayout, pal: Theme.Pal, title: String, allowMyLocation: Boolean,
        near: Point?, onPick: (Routing.Place?) -> Unit, onClose: () -> Unit, mapPick: (() -> Unit)? = null
    ): View {
        fun dp(v: Int) = Ui.dp(act, v)
        val lay = FrameLayout(act).apply { setBackgroundColor(pal.bg); isClickable = true; elevation = dp(40).toFloat() }
        fun close() {
            try { (act.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(lay.windowToken, 0) } catch (_: Throwable) {}
            (lay.parent as? FrameLayout)?.removeView(lay)
            onClose()
        }
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(40), dp(14), dp(10)) }
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        bar.addView(NTextView(act).apply {
            text = "‹"; textSize = 36f; setTextColor(pal.text); gravity = Gravity.CENTER
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        bar.addView(NTextView(act).apply { text = title; textSize = 20f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) })
        // build 65: a big round X at the top right closes the window at once (no question) and returns to the screen below it
        bar.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(NTextView(act).apply {
            text = "✕"; textSize = 22f; setTextColor(android.graphics.Color.WHITE); gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            background = Ui.round(android.graphics.Color.parseColor("#C62828"), dp(24).toFloat())
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        col.addView(bar)
        val box = NEditText(act).apply {
            hint = "Search a place"
            isSingleLine = true
            textSize = 18f
            setTextColor(pal.text)
            setHintTextColor(pal.sub)
            background = Ui.round(pal.chip, dp(26).toFloat())
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        col.addView(box, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(8)) })
        val list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(act)
        scroll.addView(list)
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        lay.addView(col, FrameLayout.LayoutParams(-1, -1))
        parent.addView(lay, FrameLayout.LayoutParams(-1, -1))

        fun row(icon: String, name: String, detail: String, onClick: () -> Unit) {
            val r = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(12), dp(4), dp(12))
                setOnClickListener { onClick() }
            }
            r.addView(NTextView(act).apply { text = icon; textSize = 22f; setTextColor(pal.sub) }, LinearLayout.LayoutParams(dp(44), -2))
            val c = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            c.addView(NTextView(act).apply { text = name; textSize = 18f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD) })
            if (detail.isNotEmpty()) c.addView(NTextView(act).apply { text = detail; textSize = 14f; setTextColor(pal.sub); maxLines = 1 })
            r.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
            list.addView(r)
        }
        fun pick(p: Routing.Place?) {
            if (p != null) Recents.add(act, p)
            close()
            onPick(p)
        }

        fun showStart() {
            list.removeAllViews()
            if (mapPick != null) row("📍", "Choose on map", "Pan the map and confirm") { close(); mapPick() }
            if (allowMyLocation) row("◎", "Your location", "Use where you are now") { pick(null) }
            Saved.home(act)?.let { h -> row("🏠", "Home", h.name) { pick(h.place()) } }
            Saved.work(act)?.let { w -> row("💼", "Work", w.name) { pick(w.place()) } }
            Saved.favourites(act).forEach { f -> row("⭐", f.name, f.detail) { pick(f.place()) } }
            Recents.list(act).forEach { p -> row("🕘", p.name, p.detail) { pick(p) } }
        }
        showStart()

        var pending: Runnable? = null
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                pending?.let { handler.removeCallbacks(it) }
                val q = s?.toString()?.trim().orEmpty()
                if (q.length < 3) { showStart(); return }
                val r = Runnable {
                    val lang = Prefs.guideLang(act)
                    thread {
                        val (places, fail) = Providers.search(act, q, near, lang)
                        act.runOnUiThread {
                            if (lay.parent == null || box.text.toString().trim() != q) return@runOnUiThread
                            list.removeAllViews()
                            if (fail != null) { row("⚠", fail.message, "") {}; return@runOnUiThread }
                            if (places.isNullOrEmpty()) { row("⚠", "No place found.", "") {}; return@runOnUiThread }
                            places.forEach { p -> row("📍", p.name, p.detail) { pick(p) } }
                        }
                    }
                }
                pending = r
                handler.postDelayed(r, 600)
            }
        })
        box.requestFocus()
        try { (act.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(box, 0) } catch (_: Throwable) {}
        return lay
    }
}
