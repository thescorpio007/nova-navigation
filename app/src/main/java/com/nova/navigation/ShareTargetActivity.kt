package com.nova.navigation

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast

/**
 * Build 162: "Nova Navigation" in the Share menu of any app. After tapping it the room members are listed;
 * tapping one starts the send at once (Wi-Fi first, Bluetooth when Wi-Fi is not possible).
 */
class ShareTargetActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { render(); h.postDelayed(this, 2000) } }
    private var uris: List<Uri> = emptyList()
    private var text: String? = null

    private fun dp(v: Int) = Ui.dp(this, v)

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        val i = intent
        val list = ArrayList<Uri>()
        try {
            if (i.action == Intent.ACTION_SEND_MULTIPLE) {
                val l = if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (l != null) list.addAll(l)
            } else if (i.action == Intent.ACTION_SEND) {
                val u = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (u != null) list.add(u)
            }
        } catch (_: Throwable) {}
        uris = list
        if (list.isEmpty()) text = i.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }

        val rootCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.card); setPadding(dp(8), dp(14), dp(8), dp(14))
        }
        bar.addView(NTextView(this).apply {
            text = "←"; textSize = 24f; setTextColor(p.text); gravity = Gravity.CENTER
            setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() }
        })
        bar.addView(NTextView(this).apply { text = "Send to a phone of the room"; textSize = 20f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(0, -2, 1f))
        rootCol.addView(bar)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(16)) }
        val sv = ScrollView(this)
        sv.addView(content)
        rootCol.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(rootCol)
    }

    override fun onStart() { super.onStart(); h.post(tick) }
    override fun onStop() { super.onStop(); h.removeCallbacks(tick) }

    private fun what(): String = when {
        uris.size > 1 -> "${uris.size} files"
        uris.size == 1 -> try {
            contentResolver.query(uris[0], arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "1 file"
        } catch (_: Throwable) { "1 file" }
        text != null -> "the shared text"
        else -> ""
    }

    private fun send(addr: String, name: String) {
        val app = applicationContext
        val u = uris
        val t = text
        val label = what()
        Thread {
            try {
                FileTransfer.ensure(app)
                for (x in u) FileTransfer.queueUri(app, x, addr)
                if (u.isEmpty() && t != null) FileTransfer.queueText(app, t, addr)
                FileTransfer.kick(app)
            } catch (e: Throwable) { NovaLog.warn("TRANSFER", "Share to Nova failed: ${e.message}") }
        }.start()
        T.toast(this, T.t("Sending") + " " + label + " → " + name, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun render() {
        content.removeAllViews()
        val nothing = uris.isEmpty() && text == null
        content.addView(NTextView(this).apply {
            text = if (nothing) T.t("Nothing to send was shared.") else T.t("Sending") + ": " + what()
            textSize = 15f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD); setPadding(dp(4), dp(6), dp(4), dp(10))
        })
        if (nothing) return
        if (!Prefs.ftOn(this)) {
            content.addView(NTextView(this).apply {
                text = T.t("File transfer (switch 16.1) is off. Tap here to switch it on."); textSize = 15f; setTextColor(0xFFE5484D.toInt()); setPadding(dp(4), dp(6), dp(4), dp(10))
                setOnClickListener { Prefs.setFtOn(this@ShareTargetActivity, true); try { CarLink.shareWake() } catch (_: Throwable) {}; render() }
            })
            return
        }
        val room = Room.get(this)
        val phones = LinkedPhones.all(this)
        val here = CarLink.transferPeers()
        val members = (room?.members ?: mutableListOf()).filter { m -> m.addr != "" }
        if (members.isEmpty()) {
            content.addView(NTextView(this).apply { text = T.t("No phone in the room yet (Car link, Settings 14)."); textSize = 14f; setTextColor(p.sub); setPadding(dp(4), dp(6), dp(4), dp(6)) })
            return
        }
        val card = Ui.card(this, p)
        val rows = members.map { m ->
            val ph = phones.firstOrNull { it.addr == m.addr }
            val peer = here.firstOrNull { it.addr == m.addr }
            val name = (ph?.name?.takeIf { it.isNotBlank() } ?: m.name.ifBlank { m.addr })
            val trusted = ph?.trusted == true
            val sub = when {
                !trusted -> T.t("not trusted yet (Linked phones, Settings 14.17)")
                peer != null -> T.t("connected") + " · " + CarLink.pathOf(peer)
                else -> T.t("not connected now: it is sent as soon as the phone connects")
            }
            Ui.row(this, p, "📱", "#FF6F00", "", name, sub) {
                if (!trusted) T.toast(this, "This phone is not trusted yet: Linked phones, Settings 14.17.", Toast.LENGTH_LONG).show()
                else send(m.addr, name)
            }
        }
        Ui.fill(this, p, card, rows)
        content.addView(card)
        content.addView(NTextView(this).apply {
            text = T.t("Wi-Fi is used when both phones are on the same Wi-Fi or hotspot; if not, Bluetooth."); textSize = 12f; setTextColor(p.sub); setPadding(dp(4), dp(10), dp(4), dp(4))
        })
    }
}
