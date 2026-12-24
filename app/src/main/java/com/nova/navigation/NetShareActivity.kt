package com.nova.navigation

import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Build 111, Settings 23.5: internet sharing status and test. */
class NetShareActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { render(); h.postDelayed(this, 2000) } }

    private fun dp(v: Int) = Ui.dp(this, v)

    private var result = ""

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
        bar.addView(NTextView(this).apply { text = "Internet sharing"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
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

    override fun onStart() { super.onStart(); h.post(tick) }
    override fun onStop() { super.onStop(); h.removeCallbacks(tick) }

    private fun line(t: String, size: Float = 14f, color: Int = p.text, bold: Boolean = false) = NTextView(this).apply {
        text = t; textSize = size; setTextColor(color); setPadding(dp(4), dp(3), dp(4), dp(3))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun button(t: String, f: () -> Unit) = NButton(this).apply { text = t; isAllCaps = false; setOnClickListener { f() } }

    private fun render() {
        content.removeAllViews()
        val on = Prefs.netShareOn(this)
        val peers = CarLink.transferPeers()
        val top = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
        top.addView(line(T.t(if (on) "Switch 23.4: on" else "Switch 23.4: off. Nothing is shared."), 15f, if (on) 0xFF2E9E4F.toInt() else 0xFFE5484D.toInt(), true))
        top.addView(line(T.t("Internet now") + ": " + T.t(if (NetShare.hasInternet(this)) "this phone has internet" else "this phone has NO internet (it will borrow from a linked phone)"), 13f, p.sub))
        top.addView(line(T.t("Used from another phone") + ": " + NetShare.usedCount + " · " + T.t("Served to another phone") + ": " + NetShare.servedCount, 13f, p.sub))
        if (NetShare.lastNote.isNotEmpty()) top.addView(line(NetShare.lastNote, 12f, p.sub))
        if (NetShare.lastServed.isNotEmpty()) top.addView(line(NetShare.lastServed, 12f, p.sub))
        content.addView(top)

        val linked = LinkedPhones.all(this)
        if (linked.isEmpty()) content.addView(line(T.t("No phone has been linked yet (Car link, Settings 11)."), 14f, 0xFFE5484D.toInt()))
        for (ph in linked) {
            val q = peers.firstOrNull { it.addr == ph.addr }
            val card = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
            card.addView(line(ph.name, 16f, p.text, true))
            for ((ok, t) in NetShare.readinessFor(this, ph, q)) card.addView(line((if (ok) "✓ " else "✗ ") + T.t(t), 13f, if (ok) p.sub else 0xFFE5484D.toInt()))
            card.addView(line((if (ph.netOut) "✓ " else "✗ ") + T.t("\"Share my internet with this phone\" is on here (so this phone can borrow mine)"), 13f, p.sub))
            if (q == null) card.addView(button("🔄 " + T.t("Connect now")) {
                CarLink.wake(); result = T.t("Searching for") + " " + ph.name + "…"; render()
            }, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(6) })
            card.addView(button("🧪 " + T.t("Test the internet of") + " " + ph.name) {
                result = T.t("Testing…"); render()
                NetShare.test(this, q, ph) { r -> h.post { result = r; render() } }
            }, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(6) })
            card.addView(button("📱 " + T.t("Trusted and internet switches")) { startActivity(android.content.Intent(this, LinkedPhonesActivity::class.java)) },
                LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(6) })
            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        if (result.isNotEmpty()) {
            val rc = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
            rc.addView(line(result, 13f, p.text))
            content.addView(rc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        content.addView(button("📱 " + T.t("Linked phones (Trusted and internet switches)")) { startActivity(android.content.Intent(this, LinkedPhonesActivity::class.java)) },
            LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        content.addView(line(T.t("For the whole phone (browser, other apps): turn on Hotspot or Bluetooth tethering on the phone that has internet and connect to it. Nova cannot switch that on, but these buttons open the Android screens."), 12f, p.sub).apply { setPadding(dp(4), dp(12), dp(4), dp(4)) })
        content.addView(button("📶 " + T.t("Hotspot and tethering settings")) {
            try { startActivity(android.content.Intent("android.settings.TETHER_SETTINGS")) } catch (_: Throwable) {
                try { startActivity(android.content.Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS)) } catch (_: Throwable) {} }
        }, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(4) })
        content.addView(button("🔵 " + T.t("Bluetooth settings")) { try { startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) } catch (_: Throwable) {} },
            LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(4) })
    }
}
