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
import android.text.InputType
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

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
    @Volatile private var nearBusy = false
    @Volatile private var nearStatus = ""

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
        bar.addView(NTextView(this).apply { text = "Send to a Nova device"; textSize = 20f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD) },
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
        if (nearStatus.isNotEmpty()) content.addView(NTextView(this).apply {
            text = nearStatus; textSize = 14f; setTextColor(p.text); setPadding(dp(8), dp(4), dp(8), dp(10))
        })
        content.addView(Ui.header(this, p, T.t("Devices of my room")))
        roomSection()
        content.addView(Ui.header(this, p, T.t("Nearby Nova devices on this Wi-Fi")))
        nearbySection()
    }

    private fun roomSection() {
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
            content.addView(NTextView(this).apply { text = T.t("No device in the room yet (Car link, Settings 14)."); textSize = 14f; setTextColor(p.sub); setPadding(dp(4), dp(6), dp(4), dp(6)) })
            return
        }
        val card = Ui.card(this, p)
        val rows = members.map { m ->
            val ph = phones.firstOrNull { it.addr == m.addr }
            val peer = here.firstOrNull { it.addr == m.addr }
            val name = (ph?.name?.takeIf { it.isNotBlank() } ?: m.name.ifBlank { m.addr })
            val trusted = ph?.trusted == true
            val sub = when {
                !trusted -> T.t("not trusted yet (Linked devices, Settings 16.7)")
                peer != null -> T.t("connected") + " · " + CarLink.pathOf(peer)
                else -> T.t("not connected now: it is sent as soon as the device connects")
            }
            Ui.row(this, p, "📱", "#FF6F00", "", name, sub) {
                if (!trusted) T.toast(this, "This device is not trusted yet: Linked devices, Settings 16.7.", Toast.LENGTH_LONG).show()
                else send(m.addr, name)
            }
        }
        Ui.fill(this, p, card, rows)
        content.addView(card)
        content.addView(NTextView(this).apply {
            text = T.t("Files go over Wi-Fi: both devices must be on the same Wi-Fi or hotspot."); textSize = 12f; setTextColor(p.sub); setPadding(dp(4), dp(10), dp(4), dp(4))
        })
    }

    // ------------------------------------------------------------ build 200: nearby devices on the same Wi-Fi

    private fun nearbySection() {
        if (!Prefs.carLinkOn(this)) {
            content.addView(NTextView(this).apply { text = T.t("Link is off. Switch it on (the Link button on the map or Settings 14.1) to find nearby Nova devices."); textSize = 14f; setTextColor(p.sub); setPadding(dp(4), dp(6), dp(4), dp(6)) })
            return
        }
        val ts = NearbyNova.sendTargets(this)
        if (ts.isEmpty()) {
            content.addView(NTextView(this).apply {
                text = T.t("No nearby Nova device found yet. The other device needs Nova open with this build, Link on, 'Receive files from nearby devices' (14.36) on, and the same Wi-Fi.")
                textSize = 14f; setTextColor(p.sub); setPadding(dp(4), dp(6), dp(4), dp(6))
            })
            return
        }
        val card = Ui.card(this, p)
        val rows = ts.map { t ->
            Ui.row(this, p, "📡", "#1E88E5", "", t.name, T.t("Nearby on Wi-Fi") + (if (t.build.isNotEmpty()) " · build " + t.build else "") + " · " + T.t("needs a code")) { askSend(t) }
        }
        Ui.fill(this, p, card, rows)
        content.addView(card)
        content.addView(NTextView(this).apply {
            text = T.t("The other device shows a 6-digit code and you type it here. The file is encrypted and only saved there, never opened.")
            textSize = 12f; setTextColor(p.sub); setPadding(dp(4), dp(10), dp(4), dp(4))
        })
    }

    private fun askSend(t: NearbySend.Target) {
        if (nearBusy) { T.toast(this, "A nearby send is already running.", Toast.LENGTH_SHORT).show(); return }
        TBuilder(this).setTitle("Send to " + t.name + "?")
            .setMessage(what() + "\n\n" + T.t("The other device will show a 6-digit code. Type it here to send. The file is only saved there; Nova never opens it."))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send") { _, _ -> startNearby(t) }
            .show()
    }

    private fun startNearby(t: NearbySend.Target) {
        nearBusy = true
        nearStatus = T.t("Preparing") + " " + what()
        render()
        val act = this
        val app = applicationContext
        val u = uris
        val txt = text
        Thread {
            val outs = ArrayList<NearbySend.Out>()
            var err: String? = null
            try {
                val dir = File(app.cacheDir, "nearby_out"); dir.mkdirs()
                dir.listFiles()?.forEach { try { it.delete() } catch (_: Throwable) {} }
                var i = 0
                for (x in u) {
                    var nm = "file"
                    try { contentResolver.query(x, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) nm = c.getString(0) ?: "file" } } catch (_: Throwable) {}
                    val f = File(dir, "o" + (i++))
                    val ins = contentResolver.openInputStream(x) ?: throw java.io.IOException("cannot read the file")
                    ins.use { a -> f.outputStream().use { o -> a.copyTo(o) } }
                    outs.add(NearbySend.Out(NearbySend.safeName(nm), f))
                }
                if (u.isEmpty() && txt != null) {
                    val f = File(dir, "o0"); f.writeText(txt)
                    outs.add(NearbySend.Out("Shared-text.txt", f))
                }
            } catch (e: Throwable) { err = "Could not read the file: " + (e.message ?: "") }
            if (err == null) {
                err = NearbySend.send(app, t, outs, object : NearbySend.Cb {
                    override fun status(t2: String) { nearStatus = t2; runOnUiThread { try { render() } catch (_: Throwable) {} } }
                    override fun askCode(triesLeft: Int, name: String): String? {
                        val q = ArrayBlockingQueue<String>(1)
                        runOnUiThread {
                            val et = NEditText(act).apply {
                                inputType = InputType.TYPE_CLASS_NUMBER
                                filters = arrayOf(android.text.InputFilter.LengthFilter(6))
                                gravity = Gravity.CENTER; textSize = 30f; hint = "000000"
                            }
                            val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0) }
                            box.addView(et)
                            val dlg = TBuilder(act).setTitle(T.t("Type the 6-digit code shown on") + " " + name + (if (triesLeft < 3) " (" + triesLeft + " " + T.t("tries left") + ")" else ""))
                                .setView(box)
                                .setNegativeButton("Cancel") { _, _ -> q.offer("") }
                                .setPositiveButton("Send") { _, _ -> q.offer(et.text.toString()) }
                                .create()
                            dlg.setCanceledOnTouchOutside(false)
                            dlg.setOnCancelListener { q.offer("") }
                            try { dlg.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN) } catch (_: Throwable) {}
                            dlg.show()
                        }
                        val r = q.poll(125, TimeUnit.SECONDS) ?: return null
                        return if (r.isEmpty()) null else r
                    }
                })
            }
            try { File(app.cacheDir, "nearby_out").listFiles()?.forEach { it.delete() } } catch (_: Throwable) {}
            nearBusy = false
            val msg = err
            runOnUiThread {
                if (msg == null) {
                    T.toast(act, T.t("Sent to") + " " + t.name + ". " + T.t("It is saved in its Download/NovaNavigation/Received folder."), Toast.LENGTH_LONG).show()
                    finish()
                } else {
                    nearStatus = msg
                    T.toast(act, msg, Toast.LENGTH_LONG).show()
                    render()
                }
            }
        }.start()
    }
}
