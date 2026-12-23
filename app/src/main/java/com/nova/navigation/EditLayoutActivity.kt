package com.nova.navigation

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/** Build 72, Settings 6.21: a sample driving screen where every element can be moved, resized, recoloured or hidden. */
class EditLayoutActivity : NovaActivity() {
    private lateinit var pal: Theme.Pal
    private lateinit var holder: FrameLayout
    private val views = HashMap<String, MutableList<View>>()
    private var cur: String? = null
    private var scale = 0.62f
    private lateinit var nameTv: TextView
    private lateinit var showCb: CheckBox
    private lateinit var sizeBar: SeekBar
    private lateinit var sizeTv: TextView
    private lateinit var thickRow: LinearLayout
    private lateinit var thickBar: SeekBar
    private lateinit var snapCb: CheckBox
    private var dirty = false
    private var laneBox: LinearLayout? = null

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun ent(id: String) = LayoutStore.get(this, id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Edit layout"
        pal = Theme.pal(this)
        val sw = resources.displayMetrics.widthPixels
        val sh = resources.displayMetrics.heightPixels
        val panelH = dp(290)
        scale = ((sh - panelH).toFloat() / sh).coerceIn(0.45f, 0.8f)
        val root = FrameLayout(this).apply { setBackgroundColor(pal.bg) }
        holder = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#D9E3C8"))
            pivotX = 0f; pivotY = 0f
            scaleX = scale; scaleY = scale
            translationX = (sw - sw * scale) / 2f
            clipChildren = true
        }
        root.addView(holder, FrameLayout.LayoutParams(sw, sh))
        buildPreview(sw, sh)
        root.addView(buildPanel(), FrameLayout.LayoutParams(-1, panelH, Gravity.BOTTOM))
        setContentView(root)
        select("arrow")
    }

    // ------------------------------------------------------------------ preview

    private fun place(id: String, v: View, w: Int, h: Int, left: Int, top: Int, gravity: Int = Gravity.TOP or Gravity.START, right: Int = 0, movable: Boolean = true): View {
        val lp = FrameLayout.LayoutParams(w, h, gravity)
        lp.leftMargin = left; lp.topMargin = top; lp.rightMargin = right
        holder.addView(v, lp)
        views.getOrPut(id) { ArrayList() }.add(v)
        v.setOnTouchListener(Touch(id, movable))
        return v
    }

    private fun circle(text: String, bg: Int, ink: Int = pal.text) = NTextView(this).apply {
        this.text = text; textSize = 20f; gravity = Gravity.CENTER; setTextColor(ink)
        background = Ui.round(bg, dp(25).toFloat()); elevation = dp(3).toFloat()
    }

    private fun buildPreview(sw: Int, sh: Int) {
        val green = Color.parseColor("#0B5D4A")
        val dark = Color.parseColor("#06443A")
        // bars (fixed, behind everything)
        holder.addView(View(this).apply { setBackgroundColor(green) }, FrameLayout.LayoutParams(-1, dp(112), Gravity.TOP))
        holder.addView(View(this).apply { setBackgroundColor(dark) }, FrameLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(112) })
        holder.addView(View(this).apply { background = Ui.topRound(pal.card, dp(24).toFloat()) }, FrameLayout.LayoutParams(-1, dp(96), Gravity.BOTTOM))
        // top bar elements
        place("signal", SignalSignView(this).apply { setDistance("150 m") }, dp(34), dp(74), dp(10), dp(28))
        place("arrow", ArrowView(this).apply { color = Color.WHITE; weight = 1.4f; outline = true; set("turn", "right") }, dp(72), dp(72), dp(46), dp(28))
        place("dist", NTextView(this).apply { text = "500 m"; textSize = 28f; setTextColor(Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD) }, -2, -2, dp(126), dp(26))
        place("chips", NTextView(this).apply {
            text = "E35"; textSize = 15f; setTextColor(Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = Ui.round(Color.parseColor("#2E9E55"), dp(6).toFloat()); setPadding(dp(7), dp(1), dp(7), dp(1))
        }, -2, -2, dp(126), dp(72))
        place("street", NTextView(this).apply { text = "Eindhoven / Utrecht"; textSize = 17f; setTextColor(Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD) }, -2, -2, dp(176), dp(72))
        place("then", LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = Ui.round(0x40000000, dp(16).toFloat()); setPadding(dp(10), dp(3), dp(12), dp(3))
            addView(NTextView(context).apply { text = "Then ↱ 40 m"; textSize = 13f; setTextColor(Color.WHITE); setTypeface(typeface, android.graphics.Typeface.BOLD) })
        }, -2, -2, 0, dp(32), Gravity.TOP or Gravity.END, dp(12))
        // lane strip (fixed place; style per kind)
        laneBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        holder.addView(laneBox, FrameLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(112) })
        buildLanes()
        // right buttons
        val top0 = dp(172)
        val avail = sh - top0 - dp(150)
        val step = minOf(dp(60), avail / 9)
        var y = top0
        fun btn(id: String, t: String, bg: Int = pal.card, ink: Int = pal.text, size: Int = 50) {
            place(id, circle(t, bg, ink), dp(size), dp(size), 0, y, Gravity.TOP or Gravity.END, dp(12))
            y += step
        }
        btn("sat", "10", size = 50)
        btn("ai", "AI"); btn("zin", "＋"); btn("zout", "－"); btn("items", "🗂"); btn("compass", "N"); btn("sound", "🔊")
        btn("end", "✕", Color.parseColor("#C62828"), Color.WHITE); btn("menu", "☰")
        // bottom: speed signs, bar
        val lift = dp(96) + dp(6)
        place("spd", NTextView(this).apply {
            text = "26\nkm/h"; textSize = 20f; gravity = Gravity.CENTER; setTextColor(pal.text); setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = Ui.round(pal.card, dp(33).toFloat(), Color.parseColor("#34A853"), dp(3))
        }, dp(66), dp(66), dp(16), sh - lift - dp(66))
        place("lim", NTextView(this).apply {
            text = "100"; textSize = 22f; gravity = Gravity.CENTER; setTextColor(Color.BLACK); setTypeface(typeface, android.graphics.Typeface.BOLD)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(dp(5), Color.parseColor("#C62828")) }
        }, dp(66), dp(66), dp(90), sh - lift - dp(66))
        val by = sh - dp(96)
        place("ret", TargetView(this).apply { ring = Color.WHITE; ink = Color.parseColor("#202124") }, dp(54), dp(54), dp(16), by + dp(14))
        place("eta", NTextView(this).apply { text = "14:52\n29 min · 34 km"; textSize = 17f; setTextColor(pal.text); setTypeface(typeface, android.graphics.Typeface.BOLD) }, -2, -2, dp(84), by + dp(14))
        place("ovw", NTextView(this).apply {
            text = "Overview"; textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD); gravity = Gravity.CENTER; setTextColor(pal.accent)
            background = Ui.round(pal.chip, dp(28).toFloat()); setPadding(dp(18), dp(12), dp(18), dp(12))
        }, -2, -2, 0, by + dp(20), Gravity.TOP or Gravity.END, dp(16))
        for (it in LayoutStore.ITEMS) paint(it.first)
    }

    private fun buildLanes() {
        val box = laneBox ?: return
        box.removeAllViews()
        views.remove("lane_straight"); views.remove("lane_turn")
        val kinds = listOf(true, true, true, true, false, false)
        kinds.forEachIndexed { i, straight ->
            val id = if (straight) "lane_straight" else "lane_turn"
            val e = ent(id)
            val s = (dp(30) * e.scale / 100f).toInt()
            val hi = !straight
            val a = ArrowView(this).apply {
                set("turn", if (straight) "straight" else "right")
                color = if (e.col != 0) e.col else Color.WHITE
                alpha = if (hi) 1f else 0.5f
                weight = 1.3f * e.thick / 6f
            }
            box.addView(a, LinearLayout.LayoutParams(s, s).apply { setMargins(dp(8), 0, dp(8), 0) })
            views.getOrPut(id) { ArrayList() }.add(a)
            a.setOnTouchListener(Touch(id, false))
        }
        for (id in listOf("lane_straight", "lane_turn")) paint(id)
    }

    /** Shows the saved state of one element in the preview. */
    private fun paint(id: String) {
        val e = ent(id)
        val d = resources.displayMetrics.density
        val list = views[id] ?: return
        for (v in list) {
            if (!id.startsWith("lane_")) {
                v.translationX = e.dx * d; v.translationY = e.dy * d
                v.scaleX = e.scale / 100f; v.scaleY = e.scale / 100f
                v.alpha = if (e.show) 1f else 0.25f
                if (e.col != 0) {
                    when {
                        v is ArrowView -> v.color = e.col
                        v is TextView && id in setOf("dist", "street", "eta", "ovw") -> v.setTextColor(e.col)
                        else -> v.backgroundTintList = android.content.res.ColorStateList.valueOf(e.col)
                    }
                } else if (v !is ArrowView) v.backgroundTintList = null
            } else if (!e.show) v.alpha = 0.25f
            v.foreground = if (id == cur) GradientDrawable().apply { setColor(0); setStroke(dp(2), Color.parseColor("#FFB300")); cornerRadius = dp(6).toFloat() } else null
        }
    }

    private inner class Touch(val id: String, val movable: Boolean) : View.OnTouchListener {
        var sx = 0f; var sy = 0f; var ox = 0f; var oy = 0f
        override fun onTouch(v: View, ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    sx = ev.rawX; sy = ev.rawY
                    val e = ent(id); ox = e.dx; oy = e.dy
                    select(id); v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> if (movable) {
                    val e = ent(id)
                    val k = resources.displayMetrics.density * scale
                    var nx = ox + (ev.rawX - sx) / k
                    var ny = oy + (ev.rawY - sy) / k
                    if (snapCb.isChecked) { nx = Math.round(nx / 4f) * 4f; ny = Math.round(ny / 4f) * 4f }
                    e.dx = nx; e.dy = ny
                    dirty = true
                    paint(id)
                }
            }
            return true
        }
    }

    // ------------------------------------------------------------------ panel

    private fun label(t: String, sp: Float = 14f) = NTextView(this).apply { text = t; textSize = sp; setTextColor(pal.text) }

    private fun buildPanel(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.topRound(pal.card, dp(22).toFloat())
            setPadding(dp(16), dp(12), dp(16), dp(10)); elevation = dp(12).toFloat()
        }
        nameTv = NTextView(this).apply { textSize = 18f; setTextColor(pal.text); setTypeface(typeface, android.graphics.Typeface.BOLD) }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(nameTv, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(pill("Elements") { pickDialog() })
        col.addView(head)
        showCb = CheckBox(this).apply {
            text = T.t("Show"); setTextColor(pal.text)
            setOnCheckedChangeListener { _, on -> val id = cur; if (id != null && ent(id).show != on) { ent(id).show = on; dirty = true; paint(id) } }
        }
        col.addView(showCb)
        sizeTv = label("Size 100 %", 13f)
        sizeBar = SeekBar(this).apply {
            max = 160
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) {
                    if (!user) return
                    val id = cur ?: return
                    ent(id).scale = ((p + 60) / 10) * 10; dirty = true
                    sizeTv.text = T.t("Size") + " " + ent(id).scale + " %"
                    if (id.startsWith("lane_")) buildLanes() else paint(id)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        col.addView(sizeTv); col.addView(sizeBar)
        thickRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val thickTv = label("Thickness", 13f)
        thickBar = SeekBar(this).apply {
            max = 7
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) {
                    if (!user) return
                    val id = cur ?: return
                    ent(id).thick = p + 3; dirty = true
                    thickTv.text = T.t("Thickness") + " " + (p + 3)
                    buildLanes()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        thickRow.addView(thickTv); thickRow.addView(thickBar)
        col.addView(thickRow)
        val cols = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        cols.addView(label("Colour", 13f), LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
        listOf(0, 0xFFFFFFFF.toInt(), 0xFF1F1F1F.toInt(), 0xFF0B5D4A.toInt(), 0xFF1CA3DC.toInt(), 0xFF34A853.toInt(), 0xFFE53935.toInt(), 0xFFFFB300.toInt()).forEach { c ->
            cols.addView(View(this).apply {
                background = if (c == 0) GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(pal.chip); setStroke(dp(2), pal.sub) } else GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(dp(1), pal.sub) }
                setOnClickListener { val id = cur ?: return@setOnClickListener; ent(id).col = c; dirty = true; if (id.startsWith("lane_")) buildLanes() else paint(id) }
            }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(8) })
        }
        col.addView(cols, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        snapCb = CheckBox(this).apply { text = T.t("Snap to grid"); setTextColor(pal.text); isChecked = true }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(snapCb, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(pill("Reset this") { resetThis() })
        row.addView(pill("Reset all") { confirmResetAll() })
        row.addView(pill("Save") { save() })
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        return col
    }

    private fun pill(t: String, f: () -> Unit) = NTextView(this).apply {
        text = t; textSize = 14f; setTextColor(pal.accent); gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD)
        background = Ui.round(pal.chip, dp(18).toFloat()); setPadding(dp(12), dp(7), dp(12), dp(7))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) }
        setOnClickListener { f() }
    }

    private fun select(id: String) {
        val old = cur
        cur = id
        if (old != null && old != id) paint(old)
        paint(id)
        val e = ent(id)
        nameTv.text = T.t(LayoutStore.ITEMS.first { it.first == id }.second)
        showCb.setOnCheckedChangeListener(null)
        showCb.isChecked = e.show
        showCb.setOnCheckedChangeListener { _, on -> val c = cur; if (c != null && ent(c).show != on) { ent(c).show = on; dirty = true; paint(c) } }
        sizeBar.progress = (e.scale - 60).coerceIn(0, 160)
        sizeTv.text = T.t("Size") + " " + e.scale + " %"
        thickRow.visibility = if (id.startsWith("lane_")) View.VISIBLE else View.GONE
        thickBar.progress = e.thick - 3
    }

    private fun resetThis() {
        val id = cur ?: return
        LayoutStore.all(this)[id] = LayoutStore.Item()
        dirty = true
        if (id.startsWith("lane_")) buildLanes() else paint(id)
        select(id)
    }

    private fun confirmResetAll() {
        AlertDialog.Builder(this).setTitle(T.t("Reset the whole layout?"))
            .setMessage(T.t("Every element goes back to its normal place, size and colour."))
            .setNegativeButton(T.t("No")) { _, _ -> }
            .setPositiveButton(T.t("Reset all")) { _, _ ->
                LayoutStore.resetAll(this); dirty = true
                buildLanes()
                for (i in LayoutStore.ITEMS) paint(i.first)
                cur?.let { select(it) }
            }.show()
    }

    private fun save() {
        LayoutStore.save(this)
        dirty = false
        T.toast(this, "Saved. It applies from the next trip.", Toast.LENGTH_LONG).show()
        finish()
    }

    private fun pickDialog() {
        val items = LayoutStore.ITEMS
        AlertDialog.Builder(this).setTitle(T.t("Elements"))
            .setItems(items.map { "${T.t(it.third)}: ${T.t(it.second)}" }.toTypedArray()) { _, i -> select(items[i].first) }
            .show()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!dirty) { super.onBackPressed(); return }
        AlertDialog.Builder(this).setTitle(T.t("Leave without saving?"))
            .setNegativeButton(T.t("Stay")) { _, _ -> }
            .setPositiveButton(T.t("Leave")) { _, _ -> LayoutStore.resetCache(); finish() }.show()
    }
}
