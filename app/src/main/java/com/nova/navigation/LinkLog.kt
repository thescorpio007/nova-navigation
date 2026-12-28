package com.nova.navigation

import android.content.Context
import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Build 164: a separate link log on each phone. The Nova log is flooded by the 20-second GPS lines (link events scroll out within
 * about 15 minutes); this one keeps only link events: room members, the connection path, every connect and drop with its reason,
 * file and internet requests with their results, Wi-Fi attempts. It never holds keys, tokens, positions or place names.
 * The owner of the room asks every member for its link log over the encrypted room link and its connector (20.0) sends one combined
 * file (link-report.txt) to the relay.
 */
object LinkLog {
    private const val FILE = "nova-link.log"
    private const val MAX_BYTES = 256 * 1024
    private const val REPORT_LINES = 160
    private lateinit var app: Context
    private var lastSnapshot = ""

    /** Reports received from the members (owner phone only): address -> (name, received at, text). */
    class Rep(val name: String, val at: Long, val text: String)
    private val reports = ConcurrentHashMap<String, Rep>()

    private val TAGS = listOf("CARLINK:", "ROOM:", "SHARE:", "WIFI:", "NETSHARE:", "TRANSFER:", "NET:", "VPN:", "RELAYLINK:")
    private val EXT = "gpx|kml|kmz|json|txt|csv|jpg|jpeg|png|pdf|apk|zip|novanav|mp4|mp3|m4a|doc|docx|xls|xlsx|geojson"

    fun init(c: Context) { app = c.applicationContext }

    fun isLinkLine(msg: String) = TAGS.any { msg.startsWith(it) }

    /** Keys, tokens, long codes, URL query strings and file names (they can hold place names) are removed. */
    fun clean(t: String): String {
        var s = t
        s = Regex("[?&][A-Za-z_]+=[^\\s&]+").replace(s, "?…")
        s = Regex("[A-Za-z0-9+/_=-]{24,}").replace(s, "…")
        s = Regex("(?i)(token|key|password)\\s*[:=]\\s*\\S+").replace(s, "$1=…")
        s = Regex("[^\\s/\\\\:\"']+\\.($EXT)\\b", RegexOption.IGNORE_CASE).replace(s) { m -> "file." + m.groupValues[1].lowercase() }
        return s
    }

    @Synchronized
    fun add(tag: String, msg: String, level: String = "INFO") {
        try {
            if (!::app.isInitialized) return
            val f = File(app.filesDir, FILE)
            if (f.exists() && f.length() > MAX_BYTES) f.writeText(f.readText().takeLast(MAX_BYTES / 2).substringAfter('\n'))
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$ts [$level] $tag: ${clean(msg)}\n")
        } catch (_: Throwable) {}
    }

    /** Called by NovaLog for every line; only link lines are kept here. */
    fun fromNovaLog(level: String, msg: String) {
        if (!isLinkLine(msg)) return
        val tag = msg.substringBefore(':')
        add(tag, msg.substringAfter(':').trim(), level)
    }

    @Synchronized
    fun tail(n: Int): String = try { File(app.filesDir, FILE).readLines().takeLast(n).joinToString("\n") } catch (_: Throwable) { "" }

    /** One line per room member (connected or not, path), written when it changes. */
    fun snapshot(c: Context) {
        try {
            val r = Room.get(c) ?: return
            val st = CarLink.roomState(c)
            val line = st.joinToString(" | ") { it.name + ": " + (if (it.connected) it.path else "not connected") }
            if (line == lastSnapshot) return
            lastSnapshot = line
            add("ROOM", "Members (" + (if (r.mine) "owner" else "member") + "): " + line)
        } catch (_: Throwable) {}
    }

    /** What this phone sends to the owner (or keeps for itself). */
    fun reportText(c: Context): String {
        snapshot(c)
        val sb = StringBuilder()
        sb.append("Phone: ").append(try { CarLink.myDeviceName() } catch (_: Throwable) { "phone" })
            .append(" · build ").append(BuildInfo.label(c)).append(" · ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
        try {
            val st = CarLink.roomState(c)
            if (st.isEmpty()) sb.append("Room: none\n")
            for (m in st) sb.append("Now: ").append(m.name).append(" — ").append(if (m.connected) m.path + (if (m.build.isNotEmpty()) " · build " + m.build else "") else "not connected" + (if (m.ageMs >= 0) " · last heard " + (m.ageMs / 1000) + " s ago" else "")).append('\n')
        } catch (_: Throwable) {}
        sb.append("Wi-Fi first for files and internet: ").append(if (Prefs.ftWifi(c)) "on" else "off")
            .append(" · Share my internet: ").append(if (Prefs.vpnServe(c)) "on" else "off")
            .append(" · Use internet through Nova: ").append(if (Prefs.useNova(c)) "on" else "off").append('\n')
        sb.append(tail(REPORT_LINES))
        return sb.toString()
    }

    fun pack(t: String): String {
        val bo = ByteArrayOutputStream()
        GZIPOutputStream(bo).use { it.write(t.toByteArray()) }
        return Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)
    }

    fun unpack(b: String): String = try {
        GZIPInputStream(ByteArrayInputStream(Base64.decode(b, Base64.NO_WRAP))).use { String(it.readBytes()) }
    } catch (_: Throwable) { "" }

    fun putReport(addr: String, name: String, text: String) {
        if (text.isEmpty()) return
        reports[addr] = Rep(name, System.currentTimeMillis(), clean(text).take(40_000))
        add("ROOM", "Link report received from $name (${text.length / 1024} KB)")
    }

    /** The owner's combined file: this phone first, then the latest report of each member. */
    fun combined(c: Context): String {
        val sb = StringBuilder()
        sb.append(Report.nameLine(c)).append('\n').append("Link report (events of the links between the room phones; no keys, tokens, positions or place names)\n\n")
        sb.append("=== OWNER (this phone) ===\n").append(reportText(c)).append("\n\n")
        val now = System.currentTimeMillis()
        val r = Room.get(c)
        val members = r?.members ?: emptyList()
        for (m in members) {
            val rep = reports[m.addr]
            if (rep == null) sb.append("=== MEMBER ").append(m.name.ifEmpty { "phone" }).append(" — no report received yet (not connected or Nova closed) ===\n\n")
            else sb.append("=== MEMBER ").append(rep.name).append(" — report received ").append((now - rep.at) / 1000).append(" s ago ===\n").append(rep.text).append("\n\n")
        }
        return sb.toString()
    }
}
