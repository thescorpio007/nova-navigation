package com.nova.navigation

import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.result.contract.ActivityResultContracts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Build 107, Settings 23.2: the Transfer folder between trusted linked phones: status, Send files, what moved. */
class TransferActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var content: LinearLayout
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { render(); h.postDelayed(this, 2000) } }

    private fun dp(v: Int) = Ui.dp(this, v)

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@registerForActivityResult
        Thread { uris.forEach { FileTransfer.queueUri(this, it) }; h.post { render() } }.start()
    }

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
        bar.addView(NTextView(this).apply { text = "File transfer"; textSize = 22f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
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
        Thread { FileTransfer.ensure(this) }.start()
    }

    override fun onStart() { super.onStart(); h.post(tick) }
    override fun onStop() { super.onStop(); h.removeCallbacks(tick) }

    private fun line(t: String, size: Float = 14f, color: Int = p.text, bold: Boolean = false) = NTextView(this).apply {
        text = t; textSize = size; setTextColor(color); setPadding(dp(4), dp(3), dp(4), dp(3))
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun render() {
        content.removeAllViews()
        val on = Prefs.ftOn(this)
        val peers = CarLink.transferPeers()
        val ready = peers.filter { FileTransfer.allowed(this, it) }
        val card = Ui.card(this, p).apply { setPadding(dp(14), dp(10), dp(14), dp(10)) }
        card.addView(line(T.t(if (on) "Switch 23.1: on" else "Switch 23.1: off. Nothing is sent or received."), 15f, if (on) 0xFF2E9E4F.toInt() else 0xFFE5484D.toInt(), true))
        card.addView(line(
            if (peers.isEmpty() && LinkedPhones.all(this).isEmpty()) T.t("No phone is linked now (Car link, Settings 11).")
            else (LinkedPhones.all(this).filter { ph -> peers.none { it.addr == ph.addr } }.joinToString("\n") { ph -> ph.name + " · " + T.t("not connected now (Nova open on it, Car link on, Bluetooth on)") } +
                (if (peers.isNotEmpty() && LinkedPhones.all(this).any { ph -> peers.none { it.addr == ph.addr } }) "\n" else "")).let { off -> off + peers.joinToString("\n") { q ->
                q.name + " · " + T.t(when {
                    q.key == null -> "plain paired link: files refused (link it by code)"
                    LinkedPhones.get(this, q.addr)?.trusted != true -> "not trusted yet (Linked phones, Settings 11.17)"
                    !on -> "waiting for switch 23.1"
                    else -> "ready"
                }) + " · " + CarLink.pathOf(q)
            } },13f, p.sub))
        if (LinkedPhones.all(this).any { ph -> peers.none { it.addr == ph.addr } })
            card.addView(NButton(this).apply { text = "🔄 " + T.t("Connect now"); isAllCaps = false; setOnClickListener { CarLink.shareWake(); T.toast(this@TransferActivity, "Searching for the other phone…", android.widget.Toast.LENGTH_SHORT).show() } },
                LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
        if (FileTransfer.busy.isNotEmpty()) card.addView(line(FileTransfer.busy, 14f, p.accent, true))
        val waiting = FileTransfer.waitingCount(this)
        if (ready.isNotEmpty()) card.addView(line(T.t("Waiting to be sent") + ": " + waiting, 13f, p.sub))
        content.addView(card)

        content.addView(line(T.t("Folder on every phone") + ":\nDownload/NovaNavigation/Transfer/\n  • " + T.t("To other phone") + " → " + T.t("sent by itself") + "\n  • " + T.t("From other phone") + " → " + T.t("files that arrive"), 13f, p.sub))
        if (Build.VERSION.SDK_INT in 30..99 && !android.os.Environment.isExternalStorageManager())
            content.addView(line(T.t("Files you copy into the folder with a file manager are seen by Nova only with All files access (Settings 12.6). Files chosen with the button below always work."), 12f, 0xFFE0A100.toInt()))

        content.addView(NButton(this).apply {
            text = "📤 Send files…"; isAllCaps = false
            setOnClickListener {
                if (!on) { T.toast(this@TransferActivity, "Switch on 23.1 first.", android.widget.Toast.LENGTH_LONG).show(); return@setOnClickListener }
                pick.launch(arrayOf("*/*"))
            }
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        content.addView(NButton(this).apply {
            text = "📱 Linked phones"; isAllCaps = false
            setOnClickListener { startActivity(android.content.Intent(this@TransferActivity, LinkedPhonesActivity::class.java)) }
        }, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(6) })

        content.addView(line(T.t("What moved"), 16f, p.text, true).apply { setPadding(dp(4), dp(14), dp(4), dp(4)) })
        val df = SimpleDateFormat("d MMM HH:mm:ss", Locale.US)
        val ev = FileTransfer.events.toList().reversed()
        if (ev.isEmpty()) content.addView(line(T.t("Nothing yet."), 13f, p.sub))
        ev.forEach { content.addView(line(df.format(Date(it.at)) + "  " + it.text, 12f, p.sub)) }
    }
}
