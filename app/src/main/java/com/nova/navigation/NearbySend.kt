package com.nova.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Build 200: send files between two Nova devices on the same Wi-Fi, without a room.
 * The receiver (master of nothing: it only decides) shows a popup with the file name, the size and a fresh 6-digit code that works once and for 2 minutes.
 * The sender types that code. Both sides turn the code into the same keys (PBKDF2, 120000 rounds, fresh random salts from both devices);
 * the sender proves it knows the code, then the file travels in AES-256-GCM chunks. Wrong code: 3 tries, then the code is dead.
 * The file is only saved in Download/NovaNavigation/Received, never opened or installed. Declining, 3 bad requests or a flood of requests
 * blocks the sender for 15 minutes. The code is never written to the log; no address or file name goes to the log.
 */
object NearbySend {
    const val PORT = 48732
    private const val MAGIC = 0x4E564E31
    private const val CHUNK = 64 * 1024
    private const val MAX_TOTAL = 2_000_000_000L
    private const val WAIT_MS = 120_000L
    private val rnd = SecureRandom()
    private val ui = Handler(Looper.getMainLooper())

    @Volatile var status = ""

    class Target(val name: String, val ip: String, val build: String)
    class Out(val name: String, val file: File)
    interface Cb {
        fun status(t: String)
        /** Blocking (worker thread). Returns the typed code, or null when the person cancelled. */
        fun askCode(triesLeft: Int, name: String): String?
    }

    class Pending(val from: String, val names: List<String>, val sizes: List<Long>, val code: String) {
        @Volatile var dialog: android.app.Dialog? = null
        @Volatile var shown = false
        @Volatile var notified = false
        @Volatile var done = false
        @Volatile var declined = false
        @Volatile var sock: Socket? = null
        @Volatile var out: DataOutputStream? = null
        val total: Long get() = sizes.sum()
    }

    @Volatile var pending: Pending? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var gen = 0
    private val busy = AtomicBoolean(false)
    private val recentReq = ConcurrentHashMap<String, MutableList<Long>>()
    private val blockedUntil = ConcurrentHashMap<String, Long>()
    private val badTries = ConcurrentHashMap<String, Int>()

    // ---------------------------------------------------------------- shared helpers

    private fun derive(code: String, salt: ByteArray): ByteArray {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return f.generateSecret(PBEKeySpec(code.toCharArray(), salt, 120_000, 512)).encoded
    }

    private fun proof(macKey: ByteArray, sN: ByteArray, rN: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(macKey, "HmacSHA256"))
        m.update("NVN1proof".toByteArray(Charsets.UTF_8)); m.update(sN); m.update(rN)
        return m.doFinal()
    }

    private fun iv(n: Long): ByteArray {
        val b = ByteArray(12)
        for (i in 0 until 8) b[11 - i] = (n shr (8 * i)).toByte()
        return b
    }

    private fun cipher(mode: Int, key: ByteArray, n: Long): Cipher {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv(n)))
        return c
    }

    fun safeName(n: String): String {
        var x = n.substringAfterLast('/').substringAfterLast('\\').trim()
        x = x.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").trimStart('.')
        if (x.length > 90) {
            val dot = x.lastIndexOf('.')
            x = if (dot > 0 && x.length - dot <= 10) x.take(80) + x.substring(dot) else x.take(90)
        }
        return if (x.isBlank()) "file" else x
    }

    private fun clean(t: String) = t.replace(Regex("[\\u0000-\\u001f]"), " ").take(40)

    private fun size(b: Long): String = when {
        b >= 1_000_000_000L -> "%.1f GB".format(b / 1e9)
        b >= 1_000_000L -> "%.1f MB".format(b / 1e6)
        else -> "${(b + 999) / 1000} KB"
    }

    // ---------------------------------------------------------------- notifications

    private fun nm(c: Context): NotificationManager {
        val m = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) m.createNotificationChannel(NotificationChannel("nearbysend", "Nova nearby files", NotificationManager.IMPORTANCE_HIGH))
        return m
    }

    private fun notice(c: Context, id: Int, title: String, text: String, openApp: Boolean = true) {
        try {
            val b = Notification.Builder(c, "nearbysend").setSmallIcon(c.applicationInfo.icon)
                .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true)
            if (openApp) {
                val i = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                b.setContentIntent(PendingIntent.getActivity(c, id, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            nm(c).notify(id, b.build())
        } catch (_: Throwable) {}
    }

    private fun progress(c: Context, title: String, pc: Int) {
        try {
            val b = Notification.Builder(c, "nearbysend").setSmallIcon(c.applicationInfo.icon)
                .setContentTitle(title).setOnlyAlertOnce(true).setOngoing(pc in 0..99).setProgress(100, pc.coerceIn(0, 100), false)
            nm(c).notify(89, b.build())
        } catch (_: Throwable) {}
    }

    // ---------------------------------------------------------------- receiver

    fun startServer(c: Context) {
        val cx = c.applicationContext
        if (server != null) return
        val g = ++gen
        thread(name = "nova-nearby-recv") {
            val s = try { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(PORT)) } } catch (e: Throwable) {
                NovaLog.warn("NEARBYSEND", "Receiving from nearby devices could not start: ${e.message}")
                return@thread
            }
            server = s
            while (g == gen) {
                val x = try { s.accept() } catch (_: Throwable) { break }
                thread(name = "nova-nearby-in") {
                    try { handle(cx, x) } catch (e: Throwable) { NovaLog.warn("NEARBYSEND", "A nearby request ended: ${e.javaClass.simpleName}") }
                    finally { try { x.close() } catch (_: Throwable) {} }
                }
            }
            try { s.close() } catch (_: Throwable) {}
            if (server === s) server = null
        }
    }

    fun stopServer() {
        gen++
        try { server?.close() } catch (_: Throwable) {}
        server = null
        pending?.let { p -> p.declined = true; try { p.sock?.close() } catch (_: Throwable) {}; closeDialog(p) }
    }

    private fun closeDialog(p: Pending) { ui.post { try { p.dialog?.dismiss() } catch (_: Throwable) {} } }

    private fun block(ip: String) {
        val n = (badTries[ip] ?: 0) + 1
        badTries[ip] = n
        if (n >= 3) { blockedUntil[ip] = System.currentTimeMillis() + 900_000L; badTries[ip] = 0 }
    }

    private fun handle(c: Context, x: Socket) {
        if (!Prefs.linkData(c)) { try { x.close() } catch (_: Throwable) {}; return }   // build 201: data switched off in the Link panel
        val ip = x.inetAddress?.hostAddress ?: ""
        x.soTimeout = 15_000
        x.tcpNoDelay = true
        val din = DataInputStream(BufferedInputStream(x.getInputStream()))
        val dout = DataOutputStream(BufferedOutputStream(x.getOutputStream()))
        fun end(b: Int) { try { synchronized(dout) { dout.writeByte(b); dout.flush() } } catch (_: Throwable) {} }
        if (din.readInt() != MAGIC) return
        val now = System.currentTimeMillis()
        if (!Prefs.carLinkOn(c) || !Prefs.nearbyRecv(c)) { end(4); return }
        if (now < (blockedUntil[ip] ?: 0L)) { end(5); return }
        val list = recentReq.getOrPut(ip) { java.util.Collections.synchronizedList(ArrayList<Long>()) }
        var flood = false
        synchronized(list) {
            list.removeAll { now - it > 600_000L }
            if (list.size >= 4) flood = true else list.add(now)
        }
        if (flood) { blockedUntil[ip] = now + 900_000L; end(5); return }
        val count = din.readInt()
        if (count < 1 || count > 20) { end(5); return }
        val names = ArrayList<String>(); val sizes = ArrayList<Long>()
        var total = 0L
        for (i in 0 until count) {
            val n = safeName(din.readUTF()); val sz = din.readLong()
            if (sz < 0 || sz > MAX_TOTAL) { end(5); return }
            names.add(n); sizes.add(sz); total += sz
        }
        if (total > MAX_TOTAL) { end(5); return }
        val from = clean(din.readUTF())
        val sN = ByteArray(16); din.readFully(sN)
        val dir = File(c.cacheDir, "nearby_in"); dir.mkdirs()
        if (dir.usableSpace < total + 50L * 1024 * 1024) { end(7); return }
        if (!busy.compareAndSet(false, true)) { end(6); return }
        var p: Pending? = null
        try {
            val code = "%06d".format(rnd.nextInt(1_000_000))
            val rN = ByteArray(16); rnd.nextBytes(rN)
            val pp = Pending(from, names, sizes, code); p = pp
            pp.sock = x; pp.out = dout
            pending = pp
            showLater(c, pp)
            NovaLog.info("NEARBYSEND", "$from asks to send ${names.size} file(s), ${size(total)}; waiting for the code")
            synchronized(dout) { dout.writeByte(1); dout.write(rN); dout.flush() }
            val keys = derive(code, sN + rN)
            val aes = keys.copyOfRange(0, 32)
            val expect = proof(keys.copyOfRange(32, 64), sN, rN)
            val deadline = System.currentTimeMillis() + WAIT_MS
            var tries = 0
            var ok = false
            while (!pp.declined) {
                val left = deadline - System.currentTimeMillis()
                if (left < 1000) break
                x.soTimeout = left.toInt()
                val got = ByteArray(32)
                try { din.readFully(got) } catch (_: Throwable) { break }
                if (MessageDigest.isEqual(got, expect)) { ok = true; break }
                tries++
                NovaLog.warn("NEARBYSEND", "Wrong code from $from (try $tries of 3)")
                if (tries >= 3) { end(2); break }
                end(0)
            }
            closeDialog(pp)
            if (!ok) {
                block(ip)
                if (!pp.declined) end(3)
                NovaLog.info("NEARBYSEND", "Request from $from ended without a file (declined, wrong code or no answer)")
                return
            }
            badTries[ip] = 0
            end(1)
            x.soTimeout = 60_000
            var ctr = 0L
            var got = 0L
            val saved = ArrayList<String>()
            var lastP = 0L
            for (i in 0 until count) {
                val part = File(dir, "in-$i.part"); part.delete()
                var have = 0L
                java.io.FileOutputStream(part).use { o ->
                    while (true) {
                        val len = din.readInt()
                        if (len == 0) break
                        if (len < 16 || len > CHUNK + 16) throw IOException("bad chunk")
                        val buf = ByteArray(len); din.readFully(buf)
                        val pl = cipher(Cipher.DECRYPT_MODE, aes, ctr++).doFinal(buf)
                        have += pl.size; got += pl.size
                        if (have > sizes[i]) throw IOException("too long")
                        o.write(pl)
                        val t = System.currentTimeMillis()
                        if (t - lastP > 1000) { lastP = t; progress(c, "Receiving from $from", (got * 100 / total.coerceAtLeast(1)).toInt()) }
                    }
                }
                if (have != sizes[i]) { part.delete(); throw IOException("incomplete") }
                val okSave = DownloadStore.copyFile(c, "Received", names[i], part, "application/octet-stream")
                part.delete()
                if (!okSave) throw IOException("could not save in Download/NovaNavigation/Received")
                saved.add(names[i])
            }
            end(1)
            nm(c).cancel(89)
            NovaLog.info("NEARBYSEND", "Received ${saved.size} file(s) from $from (${size(total)})")
            notice(c, 88, T.t("Received from") + " " + from,
                (if (saved.size == 1) saved[0] else saved.size.toString() + " " + T.t("files")) + "\n" +
                    T.t("Saved in Download/NovaNavigation/Received. Nova does not open it or install it."), openApp = false)
        } catch (e: Throwable) {
            NovaLog.warn("NEARBYSEND", "Receiving failed: ${e.message}")
            try { nm(c).cancel(89) } catch (_: Throwable) {}
            end(0)
        } finally {
            p?.done = true
            if (pending === p) pending = null
            if (p != null) closeDialog(p)
            busy.set(false)
        }
    }

    private fun showLater(c: Context, p: Pending) {
        val t = object : Runnable {
            override fun run() {
                if (p.done) return
                if (!p.shown) {
                    val a = UpdateWatcher.foreground as? androidx.appcompat.app.AppCompatActivity
                    if (a != null && !a.isFinishing && !a.isDestroyed) { p.shown = true; show(a, p) }
                    else if (!p.notified) {
                        p.notified = true
                        notice(c, 87, p.from + " " + T.t("wants to send you a file"), T.t("Open Nova to see the code. It works for 2 minutes."))
                    }
                }
                ui.postDelayed(this, 1000)
            }
        }
        ui.post(t)
    }

    private fun show(a: androidx.appcompat.app.AppCompatActivity, p: Pending) {
        try {
            val pal = Theme.pal(a)
            val code = p.code.substring(0, 3) + " " + p.code.substring(3)
            val what = (if (p.names.size == 1) p.names[0] else p.names.size.toString() + " " + T.t("files")) + " (" + size(p.total) + ")"
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(a, 22), Ui.dp(a, 8), Ui.dp(a, 22), Ui.dp(a, 4)) }
            box.addView(NTextView(a).apply { text = what; textSize = 15f; setTextColor(pal.text); gravity = Gravity.CENTER })
            box.addView(NTextView(a).apply {
                text = T.t("If you know this device and expect the file, tell it this code. The code works once and for 2 minutes.")
                textSize = 13f; setTextColor(pal.sub); gravity = Gravity.CENTER; setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 8))
            })
            box.addView(NTextView(a).apply {
                text = code; textSize = 38f; setTextColor(pal.text); gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD); setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 10))
            })
            box.addView(NTextView(a).apply {
                text = T.t("The file is only saved in Download/NovaNavigation/Received. Nova never opens it or installs it. If you do not know this device, tap Decline.")
                textSize = 12f; setTextColor(pal.sub); gravity = Gravity.CENTER
            })
            val dlg = TBuilder(a).setTitle(p.from + " " + T.t("wants to send you a file")).setView(box)
                .setNegativeButton("Decline") { _, _ -> decline(p) }
                .create()
            dlg.setCanceledOnTouchOutside(false)
            dlg.setOnCancelListener { decline(p) }
            p.dialog = dlg
            dlg.show()
        } catch (e: Throwable) { NovaLog.warn("NEARBYSEND", "Could not show the code: ${e.message}") }
    }

    private fun decline(p: Pending) {
        p.declined = true
        thread(name = "nova-nearby-decline") {
            try { val o = p.out; if (o != null) synchronized(o) { o.writeByte(3); o.flush() } } catch (_: Throwable) {}
            try { p.sock?.close() } catch (_: Throwable) {}
        }
    }

    // ---------------------------------------------------------------- sender

    /** Blocking: call from a worker thread. Returns null when the file arrived, else the reason in plain words. */
    fun send(c: Context, t: Target, outs: List<Out>, cb: Cb): String? {
        var x: Socket? = null
        try {
            val s = Socket(); x = s
            try { s.connect(InetSocketAddress(t.ip, PORT), 4000) } catch (e: Throwable) {
                return "Could not reach ${t.name} on this Wi-Fi. It needs Nova open with Car link on (14.1) and 'Receive files from nearby devices' (14.36) on, and a Wi-Fi that lets devices talk to each other (guest networks often block it)."
            }
            s.tcpNoDelay = true; s.soTimeout = 15_000
            val dout = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            val din = DataInputStream(BufferedInputStream(s.getInputStream()))
            val sN = ByteArray(16); rnd.nextBytes(sN)
            dout.writeInt(MAGIC); dout.writeInt(outs.size)
            for (o in outs) { dout.writeUTF(o.name); dout.writeLong(o.file.length()) }
            dout.writeUTF(clean(try { CarLink.myDeviceName() } catch (_: Throwable) { Build.MODEL })); dout.write(sN); dout.flush()
            when (din.readByte().toInt()) {
                1 -> {}
                4 -> return "${t.name} does not receive from nearby devices now (its 14.36 or Car link is off)."
                5 -> return "${t.name} refused this request (too many requests or this device is blocked for 15 minutes)."
                6 -> return "${t.name} is busy with another request. Try again in a minute."
                7 -> return "${t.name} has not enough free space."
                else -> return "${t.name} did not accept the request."
            }
            val rN = ByteArray(16); din.readFully(rN)
            cb.status(T.t("Waiting for the code shown on") + " " + t.name)
            val salt = sN + rN
            var left = 3
            var keys: ByteArray? = null
            while (keys == null) {
                val code = cb.askCode(left, t.name)
                if (code == null) { return "Cancelled. The other device can decline the code." }
                if (!Regex("\\d{6}").matches(code)) continue
                cb.status(T.t("Checking the code…"))
                val k = derive(code, salt)
                dout.write(proof(k.copyOfRange(32, 64), sN, rN)); dout.flush()
                s.soTimeout = 30_000
                when (din.readByte().toInt()) {
                    1 -> keys = k
                    0 -> { left--; if (left <= 0) return "Wrong code. Ask ${t.name} for a new code." }
                    2 -> return "Too many wrong codes. Ask ${t.name} for a new code."
                    3 -> return "${t.name} declined the file."
                    else -> return "${t.name} closed the link."
                }
            }
            val aes = keys!!.copyOfRange(0, 32)
            var ctr = 0L
            val total = outs.sumOf { it.file.length() }.coerceAtLeast(1)
            var sent = 0L
            val t0 = System.currentTimeMillis()
            var lastP = 0L
            s.soTimeout = 60_000
            for (o in outs) {
                o.file.inputStream().use { ins ->
                    val buf = ByteArray(CHUNK)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        val ct = cipher(Cipher.ENCRYPT_MODE, aes, ctr++).doFinal(buf, 0, n)
                        dout.writeInt(ct.size); dout.write(ct)
                        sent += n
                        val now = System.currentTimeMillis()
                        if (now - lastP > 500) {
                            lastP = now
                            val mbs = sent / 1048576.0 / ((now - t0) / 1000.0 + 0.5)
                            cb.status(T.t("Sending to") + " " + t.name + " " + (sent * 100 / total) + " % · " + "%.1f".format(mbs) + " MB/s")
                        }
                    }
                }
                dout.writeInt(0)
            }
            dout.flush()
            cb.status(T.t("Waiting for") + " " + t.name + " " + T.t("to save it"))
            return if (din.readByte().toInt() == 1) null else "${t.name} could not save the file."
        } catch (e: Throwable) {
            return e.message ?: e.javaClass.simpleName
        } finally {
            try { x?.close() } catch (_: Throwable) {}
        }
    }
}
