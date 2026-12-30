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

/** Linked devices (build 81, wording build 200): every device that linked over the Car link, with its switches and Forget. MASTER and SLAVE are always written with the device name. */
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
        bar.addView(NTextView(this).apply { text = "Linked devices"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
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

    private fun tn(key: String, n: String, me: String = ""): String = T.t(key).replace("{n}", n).replace("{me}", me)

    private fun chip(text: String, color: Int) = NTextView(this).apply {
        this.text = text; textSize = 10f; setTextColor(0xFFFFFFFF.toInt()); setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(6), dp(1), dp(6), dp(1))
        background = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = dp(6).toFloat() }
    }

    private fun sw(label: String, sub: String, on: Boolean, tag: String = "", f: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            if (tag.isNotEmpty()) addView(chip(tag, if (tag == "MASTER") 0xFF1E88E5.toInt() else 0xFFFF6F00.toInt()), LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(2) })
            addView(NTextView(context).apply { text = label; textSize = 15f; setTextColor(p.text) })
            addView(NTextView(context).apply { text = sub; textSize = 12f; setTextColor(p.sub) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(SwitchCompat(context).apply { isChecked = on; setOnCheckedChangeListener { _, v -> f(v) } })
    }

    private fun render() {
        content.removeAllViews()
        val list = LinkedPhones.all(this)
        val me = try { CarLink.myDeviceName() } catch (_: Throwable) { android.os.Build.MODEL }
        content.addView(NTextView(this).apply {
            text = tn("Devices that linked with {me} over the Car link. A code link is encrypted by Nova; a paired link is not. MASTER is the device that shares its internet or gives commands; SLAVE is the device that uses the internet or follows commands.", "", me)
            textSize = 13f; setTextColor(p.sub); setPadding(dp(4), dp(2), dp(4), dp(6))
        })
        if (list.isEmpty()) content.addView(NTextView(this).apply { text = T.t("No device has linked yet."); textSize = 16f; setTextColor(p.text); setPadding(dp(8), dp(10), dp(8), dp(10)) })
        val df = SimpleDateFormat("d MMM yyyy HH:mm", Locale.US)
        for (ph in list) {
            val n = ph.name
            val c = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
            c.addView(NTextView(this).apply { text = n; textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) })
            val linkedNow = CarLink.columns(this).any { r -> CarLink.isLinked(r) && (r.key == ph.addr || r.name == ph.name) }
            val exp = if (LinkedPhones.expired(this, ph.addr)) " · " + T.t("expired") else ""
            c.addView(NTextView(this).apply {
                text = T.t(if (ph.via == "code") "Linked by code (encrypted)" else "Paired link (not encrypted by Nova)") + " · " +
                    T.t("last used") + " " + (if (ph.lastAt > 0) df.format(Date(ph.lastAt)) else "–") + (if (linkedNow) " · " + T.t("linked now") else "") + exp
                textSize = 12f; setTextColor(p.sub)
            })
            // who is master and who is slave, from this device's side
            val roles = ArrayList<String>()
            if (ph.netOut) roles.add(tn("Internet: {me} = MASTER, {n} = SLAVE", n, me))
            if (ph.netIn) roles.add(tn("Internet: {me} = SLAVE, {n} = MASTER", n, me))
            if (ph.cmd && Prefs.carCmdOn(this)) roles.add(tn("Control: {n} = MASTER, {me} = SLAVE", n, me))
            c.addView(NTextView(this).apply {
                text = if (roles.isEmpty()) T.t("No master or slave role set yet.") else roles.joinToString("\n")
                textSize = 13f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(6), 0, dp(4))
            })
            c.addView(sw(T.t("Trusted: files in both ways"), T.t("Files move both ways without asking, only over the encrypted code link. Trust only your own devices."), ph.trusted) { v ->
                if (v && ph.via != "code") {
                    T.toast(this, "Link this device by code first (Settings 14.6 and 14.7, or 14.20 and 14.21).", android.widget.Toast.LENGTH_LONG).show(); render()
                } else if (v) {
                    TBuilder(this).setTitle(tn("Trust {n}?", n))
                        .setMessage(tn("{n}: it can send you files and receive yours without asking, in both ways, over the encrypted link (Settings 16.1 must be on). Received files are only saved, never opened. Trust only a device that is yours.", n))
                        .setNegativeButton("No") { _, _ -> render() }
                        .setPositiveButton("Yes, trust it") { _, _ -> ph.trusted = true; LinkedPhones.save(this, ph); render() }
                        .setOnCancelListener { render() }
                        .show()
                } else { ph.trusted = false; LinkedPhones.save(this, ph) }
            })
            c.addView(sw(tn("Share my internet with {n} (slave)", n), T.t("I am the MASTER: it may use my internet for Nova's own requests (search, routes, traffic, AI). Needs Trusted, Settings 16.4 on, and the encrypted code link. Off by default."), ph.netOut, "MASTER") { v ->
                if (v && !ph.trusted) {
                    T.toast(this, "Trust this device first (switch above).", android.widget.Toast.LENGTH_LONG).show(); render()
                } else if (v) {
                    TBuilder(this).setTitle(tn("Share your internet with {n}?", n))
                        .setMessage(tn("{n} (slave) can send Nova's own web requests (search, routes, traffic, AI) through my internet (master). This uses my data plan. Nothing else on that device gets internet.", n))
                        .setNegativeButton("No") { _, _ -> render() }
                        .setPositiveButton("Yes, share") { _, _ -> ph.netOut = true; LinkedPhones.save(this, ph); render() }
                        .setOnCancelListener { render() }
                        .show()
                } else { ph.netOut = false; LinkedPhones.save(this, ph); render() }
            })
            c.addView(sw(tn("Use the internet of {n} (master)", n), T.t("I am the SLAVE: when I have no internet, Nova's own requests go through that device (it must share with me). Needs Trusted and Settings 16.4 on."), ph.netIn, "SLAVE") { v ->
                if (v && !ph.trusted) {
                    T.toast(this, "Trust this device first (switch above).", android.widget.Toast.LENGTH_LONG).show(); render()
                } else { ph.netIn = v; LinkedPhones.save(this, ph); render() }
            })
            c.addView(sw(T.t("Permanent"), T.t("Never expires, even when the 90-day expiry is on"), ph.permanent) { ph.permanent = it; LinkedPhones.save(this, ph) })
            c.addView(sw(T.t("Allowed on the paired link"), T.t("Exception to Secure links only (for a car box that cannot use the code)"), ph.paired) { ph.paired = it; LinkedPhones.save(this, ph) })
            c.addView(sw(tn("Let {n} (master) control me (slave)", n),
                T.t(if (Prefs.carCmdOn(this)) "Map download, trip, stop, shut off (each asks first)" else "Needs Settings 14.13 switched on"), ph.cmd, "SLAVE") { ph.cmd = it; LinkedPhones.save(this, ph); render() }) 
            c.addView(NTextView(this).apply {
                text = tn("Forget {n}", n); textSize = 15f; setTextColor(0xFFE53935.toInt()); setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(10), 0, dp(4))
                setOnClickListener {
                    TBuilder(this@LinkedPhonesActivity).setTitle(tn("Forget {n}?", n))
                        .setMessage(tn("{n} is removed from this list and its code is deleted. To use it again, link it by code (Settings 14.6 and 14.7).", n))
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
