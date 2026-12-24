package com.nova.navigation

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.widget.SwitchCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Linked phones (build 81, Settings 11.17): every phone that linked over the Car link, with its switches and Forget. */
class LinkedPhonesActivity : NovaActivity() {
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
        bar.addView(NTextView(this).apply { text = "Linked phones"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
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
    }

    override fun onStart() { super.onStart(); render() }

    private fun sw(label: String, sub: String, on: Boolean, f: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(NTextView(context).apply { text = label; textSize = 15f; setTextColor(p.text) })
            addView(NTextView(context).apply { text = sub; textSize = 12f; setTextColor(p.sub) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(SwitchCompat(context).apply { isChecked = on; setOnCheckedChangeListener { _, v -> f(v) } })
    }

    private fun render() {
        content.removeAllViews()
        val list = LinkedPhones.all(this)
        content.addView(NTextView(this).apply {
            text = "Phones that linked with this one over the Car link. A code link is encrypted by Nova; a paired link is not. Switches apply to each phone."
            textSize = 13f; setTextColor(p.sub); setPadding(dp(4), dp(2), dp(4), dp(6))
        })
        if (list.isEmpty()) content.addView(NTextView(this).apply { text = "No phone has linked yet."; textSize = 16f; setTextColor(p.text); setPadding(dp(8), dp(10), dp(8), dp(10)) })
        val df = SimpleDateFormat("d MMM yyyy HH:mm", Locale.US)
        for (ph in list) {
            val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
            c.addView(NTextView(this).apply { text = ph.name; textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
            val linkedNow = CarLink.columns(this).any { r -> CarLink.isLinked(r) && (r.key == ph.addr || r.name == ph.name) }
            val exp = if (LinkedPhones.expired(this, ph.addr)) " · " + T.t("expired") else ""
            c.addView(NTextView(this).apply {
                text = T.t(if (ph.via == "code") "Linked by code (encrypted)" else "Paired link (not encrypted by Nova)") + " · " +
                    T.t("last used") + " " + (if (ph.lastAt > 0) df.format(Date(ph.lastAt)) else "–") + (if (linkedNow) " · " + T.t("linked now") else "") + exp
                textSize = 12f; setTextColor(p.sub)
            })
            c.addView(sw(T.t("Trusted: files in both ways"), T.t("Files move both ways without asking, only over the encrypted code link. Trust only your own phones."), ph.trusted) { v ->
                if (v && ph.via != "code") {
                    T.toast(this, "Link this phone by code first (Settings 11.6 and 11.7, or 11.20 and 11.21).", android.widget.Toast.LENGTH_LONG).show(); render()
                } else if (v) {
                    TBuilder(this).setTitle("Trust this phone?")
                        .setMessage(ph.name + ": " + T.t("it can send you files and receive yours without asking, in both ways, over the encrypted link (Settings 11.22 must be on). Received files are only saved, never opened. Trust only a phone that is yours."))
                        .setNegativeButton("No") { _, _ -> render() }
                        .setPositiveButton("Yes, trust it") { _, _ -> ph.trusted = true; LinkedPhones.save(this, ph); render() }
                        .setOnCancelListener { render() }
                        .show()
                } else { ph.trusted = false; LinkedPhones.save(this, ph) }
            })
            c.addView(sw(T.t("Share my internet with this phone"), T.t("This phone may use my internet for Nova's own requests (search, routes, traffic, AI). Needs Trusted, Settings 11.25 on, and the encrypted code link. Off by default."), ph.netOut) { v ->
                if (v && !ph.trusted) {
                    T.toast(this, "Trust this phone first (switch above).", android.widget.Toast.LENGTH_LONG).show(); render()
                } else if (v) {
                    TBuilder(this).setTitle("Share your internet with this phone?")
                        .setMessage(ph.name + ": " + T.t("it can send Nova's own web requests (search, routes, traffic, AI) through this phone's internet. This uses this phone's data plan. Nothing else on that phone gets internet."))
                        .setNegativeButton("No") { _, _ -> render() }
                        .setPositiveButton("Yes, share") { _, _ -> ph.netOut = true; LinkedPhones.save(this, ph); render() }
                        .setOnCancelListener { render() }
                        .show()
                } else { ph.netOut = false; LinkedPhones.save(this, ph) }
            })
            c.addView(sw(T.t("Use this phone's internet"), T.t("When this phone has no internet, Nova's own requests go through this phone (it must share with me). Needs Trusted and Settings 11.25 on."), ph.netIn) { v ->
                if (v && !ph.trusted) {
                    T.toast(this, "Trust this phone first (switch above).", android.widget.Toast.LENGTH_LONG).show(); render()
                } else { ph.netIn = v; LinkedPhones.save(this, ph) }
            })
            c.addView(sw(T.t("Permanent"), T.t("Never expires, even when the 90-day expiry is on"), ph.permanent) { ph.permanent = it; LinkedPhones.save(this, ph) })
            c.addView(sw(T.t("Allowed on the paired link"), T.t("Exception to Secure links only (for a car box that cannot use the code)"), ph.paired) { ph.paired = it; LinkedPhones.save(this, ph) })
            c.addView(sw(T.t("Accept commands from this phone"), T.t(if (Prefs.carCmdOn(this)) "Map download, trip, stop, shut off (each asks first)" else "Needs Settings 11.13 switched on"), ph.cmd) { ph.cmd = it; LinkedPhones.save(this, ph) })
            c.addView(NTextView(this).apply {
                text = "Forget this phone"; textSize = 15f; setTextColor(0xFFE53935.toInt()); setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(10), 0, dp(4))
                setOnClickListener {
                    TBuilder(this@LinkedPhonesActivity).setTitle("Forget this phone?")
                        .setMessage("${ph.name} is removed from this list and its code is deleted. To use it again, link it by code (Settings 11.6 and 11.7).")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Forget") { _, _ -> LinkedPhones.forget(this@LinkedPhonesActivity, ph.addr); render() }
                        .show()
                }
            })
            c.setOnLongClickListener { LinkedPhones.askUnlink(this, ph.addr, ph.name) { render() }; true }
            content.addView(c)
        }
    }
}
