package com.nova.navigation

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapView
import kotlin.concurrent.thread

/**
 * "Choose on map": a crosshair in the middle of the map. Pan and zoom the map under it, the card shows the
 * place name, then confirm. Can also save the point as Home, Work or a favourite.
 */
class MapPicker(
    private val act: AppCompatActivity,
    private val root: FrameLayout,
    private val mv: MapView,
    private val pal: Theme.Pal
) {
    private val handler = Handler(Looper.getMainLooper())
    private var lay: FrameLayout? = null
    private var poll: Runnable? = null
    private var lastCentre: Point? = null
    private var lastMoveAt = 0L
    private var resolvedFor: Point? = null
    private var place: Routing.Place? = null
    private lateinit var nameView: TextView
    private lateinit var detailView: TextView

    private fun dp(v: Int) = Ui.dp(act, v)

    val isOpen get() = lay != null

    fun show(title: String, confirm: String, fixed: Point?, onPick: (Routing.Place) -> Unit, onClose: () -> Unit) {
        close()
        try {
            val cam = CameraOptions.Builder().padding(EdgeInsets(0.0, 0.0, 0.0, 0.0)).pitch(0.0).bearing(0.0)
            if (fixed != null) cam.center(fixed).zoom(Math.max(mv.mapboxMap.cameraState.zoom, 15.0))
            mv.mapboxMap.setCamera(cam.build())
        } catch (e: Throwable) {
            NovaLog.warn("MAP", "Picker camera failed: ${e.message}")
        }
        val l = FrameLayout(act).apply { elevation = dp(40).toFloat() }   // above every other control; empty parts pass touches to the map
        lay = l

        val top = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(pal.card, dp(28).toFloat())
            elevation = dp(8).toFloat()
        }
        top.addView(NTextView(act).apply {
            text = "‹"; textSize = 32f; setTextColor(pal.text); gravity = Gravity.CENTER
            setOnClickListener { close(); onClose() }
        }, LinearLayout.LayoutParams(dp(52), dp(52)))
        top.addView(NTextView(act).apply {
            text = title; textSize = 19f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        l.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(12), dp(40), dp(12), 0) })

        l.addView(object : View(act) {
            private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(4).toFloat(); color = pal.accent }
            private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(7).toFloat(); color = Color.WHITE }
            private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = pal.accent }
            override fun onDraw(c: Canvas) {
                val cx = width / 2f; val cy = height / 2f; val r = dp(16).toFloat()
                c.drawCircle(cx, cy, r, edge); c.drawCircle(cx, cy, r, ring); c.drawCircle(cx, cy, dp(4).toFloat(), dot)
                c.drawLine(cx, cy - r - dp(8), cx, cy - r + dp(2), ring); c.drawLine(cx, cy + r - dp(2), cx, cy + r + dp(8), ring)
                c.drawLine(cx - r - dp(8), cy, cx - r + dp(2), cy, ring); c.drawLine(cx + r - dp(2), cy, cx + r + dp(8), cy, ring)
            }
        }, FrameLayout.LayoutParams(-1, -1))

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.topRound(pal.card, dp(24).toFloat())
            setPadding(dp(18), dp(14), dp(18), dp(18))
            elevation = dp(8).toFloat()
            isClickable = true
        }
        nameView = NTextView(act).apply { text = "Move the map"; textSize = 21f; setTextColor(pal.text); setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        detailView = NTextView(act).apply { text = ""; textSize = 15f; setTextColor(pal.sub); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        // Build 208: the name and the close button share one header row (no negative margins)
        val pickHead = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        pickHead.addView(nameView, LinearLayout.LayoutParams(0, -2, 1f))
        pickHead.addView(Ui.closeX(act, pal) { close(); onClose() }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = -dp(8) })
        card.addView(pickHead, LinearLayout.LayoutParams(-1, -2)); card.addView(detailView)
        card.addView(NTextView(act).apply {
            text = confirm; textSize = 20f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.BLACK); background = Ui.round(pal.accent, dp(28).toFloat())
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { current()?.let { p -> close(); onClose(); onPick(p) } }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val saves = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        fun saveBtn(t: String, f: () -> Unit) = NTextView(act).apply {
            text = t; textSize = 16f; gravity = Gravity.CENTER; setTextColor(pal.text)
            background = Ui.round(pal.chip, dp(20).toFloat()); setPadding(dp(8), dp(11), dp(8), dp(11)); setOnClickListener { f() }
        }
        saves.addView(saveBtn("🏠 Home") { saveKind("home", "Home") }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        saves.addView(saveBtn("💼 Work") { saveKind("work", "Work") }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        saves.addView(saveBtn("⭐ Save") { saveFav() }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(saves, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        card.addView(NTextView(act).apply {
            text = "↗ Share this place"; textSize = 16f; gravity = Gravity.CENTER; setTextColor(pal.text)
            background = Ui.round(pal.chip, dp(20).toFloat()); setPadding(dp(8), dp(11), dp(8), dp(11))
            setOnClickListener { current()?.let { p -> Share.place(act, p) } }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        l.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(l, FrameLayout.LayoutParams(-1, -1))

        lastCentre = null
        resolvedFor = null
        place = null
        val r = object : Runnable {
            override fun run() {
                if (lay == null) return
                tick()
                handler.postDelayed(this, 300)
            }
        }
        poll = r
        handler.post(r)
    }

    private fun centre(): Point? = try { mv.mapboxMap.cameraState.center } catch (_: Throwable) { null }

    private fun current(): Routing.Place? {
        val c = centre() ?: return null
        val p = place
        if (p != null && resolvedFor != null && Routing.distM(resolvedFor!!, c) < 3.0) return p
        return Routing.Place(String.format(java.util.Locale.US, "%.5f, %.5f", c.latitude(), c.longitude()), "Point on the map", c)
    }

    private fun tick() {
        val c = centre() ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        val prev = lastCentre
        if (prev == null || Routing.distM(prev, c) > 2.0) {
            lastCentre = c
            lastMoveAt = now
            nameView.text = "Move the map, then confirm"
            detailView.text = String.format(java.util.Locale.US, "%.5f, %.5f", c.latitude(), c.longitude())
            return
        }
        if (now - lastMoveAt > 600 && (resolvedFor == null || Routing.distM(resolvedFor!!, c) > 2.0)) {
            resolvedFor = c
            val token = Prefs.mapboxToken(act)
            val lang = Prefs.guideLang(act)
            thread {
                val p = try { Routing.reverse(token, c, lang) } catch (_: Throwable) { null }
                act.runOnUiThread {
                    if (lay == null || resolvedFor !== c) return@runOnUiThread
                    place = p
                    if (p != null) { nameView.text = p.name; detailView.text = p.detail }
                    else { nameView.text = "Point on the map"; detailView.text = "No name found (offline?). The point can still be used." }
                }
            }
        }
    }

    private fun saveKind(kind: String, label: String) {
        val p = current() ?: return
        fun doSave() {
            Saved.setKind(act, kind, p)
            T.toast(act, "$label saved: ${p.name}", Toast.LENGTH_SHORT).show()
        }
        val old = if (kind == "home") Saved.home(act) else Saved.work(act)
        if (old == null) { doSave(); return }
        TBuilder(act).setTitle("Replace $label?").setMessage("${old.name} will be replaced by ${p.name}.")
            .setNegativeButton("Cancel", null).setPositiveButton("Yes, replace") { _, _ -> doSave() }.show()
    }

    private fun saveFav() {
        val p = current() ?: return
        Saved.addFav(act, p, p.name)
        T.toast(act, "Saved as a favourite. Hold it in the list to rename it.", Toast.LENGTH_LONG).show()
    }

    fun close() {
        poll?.let { handler.removeCallbacks(it) }
        poll = null
        lay?.let { (it.parent as? FrameLayout)?.removeView(it) }
        lay = null
    }
}
