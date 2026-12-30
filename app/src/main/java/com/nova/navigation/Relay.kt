package com.nova.navigation

import android.content.Context
import android.os.Build
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Claude test connector, same design as Nova Glucose and Nova IPTV.
 * Relay repo: thescorpio007/nova-test-relay, folder navigation/
 *   navigation/<device>/status.md   written by the app (cleaned report, no personal data)
 *   navigation/requests/<id>.json   written by Claude: {"tool":"report"|"errors"|"devices","args":{}}
 *   navigation/responses/<id>.md    written by the app after the user pressed Accept
 * Requests are only checked while the app is open. Nothing is answered without Accept.
 */
object Relay {
    private const val REPO = "thescorpio007/nova-test-relay"
    private const val API = "https://api.github.com/repos/$REPO/contents"
    private val JSON = "application/json".toMediaType()
    private val http = OkHttpClient.Builder().addInterceptor(NetShare.interceptor)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    class PendingRequest(val id: String, val sha: String, val tool: String)

    fun device(): String = (Build.MODEL ?: "phone").replace(Regex("[^A-Za-z0-9_-]"), "-").lowercase()

    private fun req(c: Context, url: String) = Request.Builder().url(url)
        .header("Authorization", "Bearer ${Prefs.relayToken(c)}")
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", "NovaNavigation")

    /** Lists waiting requests. Returns an empty list on any problem (and logs it). */
    fun pending(c: Context): List<PendingRequest> {
        if (Prefs.relayToken(c).isEmpty() || !Prefs.connectorActive(c)) return emptyList()
        return try {
            http.newCall(req(c, "$API/navigation/requests").get().build()).execute().use { r ->
                if (r.code == 404) return emptyList()
                if (!r.isSuccessful) {
                    NovaLog.warn("RELAY", "List requests: HTTP ${r.code}")
                    return emptyList()
                }
                val arr = JSONArray(r.body?.string() ?: "[]")
                val out = ArrayList<PendingRequest>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val name = o.getString("name")
                    if (!name.endsWith(".json")) continue
                    val body = http.newCall(req(c, o.getString("url")).get().build()).execute().use { rr ->
                        JSONObject(rr.body?.string() ?: "{}")
                    }
                    val text = String(Base64.decode(body.getString("content"), Base64.DEFAULT))
                    val tool = try { JSONObject(text).optString("tool", "") } catch (_: Exception) { "" }
                    val target = try { JSONObject(text).optString("device", "") } catch (_: Exception) { "" }
                    if (target.isNotEmpty() && target != device()) continue
                    out.add(PendingRequest(name.removeSuffix(".json"), o.getString("sha"), tool))
                }
                out
            }
        } catch (e: Throwable) {
            NovaLog.warn("RELAY", "Check failed: ${e.javaClass.simpleName} ${e.message}")
            emptyList()
        }
    }

    /** Builds the answer for one of the only three commands that exist. */
    fun answer(c: Context, tool: String): String = when (tool) {
        "report" -> Report.status(c)
        "errors" -> Report.errors()
        "devices" -> "${device()} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · build ${BuildInfo.label(c)}"
        else -> "Refused: unknown command."
    }

    fun respond(c: Context, p: PendingRequest, accepted: Boolean) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        val body = if (accepted) answer(c, p.tool) else "Declined by the user (No)."
        val md = "# ${p.id} · ${p.tool} · answered $ts · Nova Navigation build ${BuildInfo.label(c)}\n\n$body\n"
        if (put(c, "navigation/responses/${p.id}.md", md, "Answer ${p.id}")) {
            delete(c, "navigation/requests/${p.id}.json", p.sha, "Done ${p.id}")
        }
    }

    /** Hourly and on a problem: cleaned records for Claude to read. */
    @Volatile var lastOk: Boolean = false

    /** Build 213: the linked device writes a file for a device without internet (Bluetooth service logp). */
    fun putVia(c: Context, path: String, text: String, msg: String): Boolean = put(c, path, text, msg)

    fun pushStatus(c: Context) {
        if (!Prefs.connectorActive(c)) return
        // build 213: no internet here: the log goes through the linked device over Bluetooth
        if (!NovaTiles.online(c) && BtService.hasPeer() && BtService.pushLogs(c)) { lastOk = true; return }
        if (Prefs.relayToken(c).isEmpty()) return
        val d = device()
        put(c, "navigation/$d/status.md", Report.status(c), "Status $d")
        lastOk = put(c, "navigation/$d/record.log", Report.nameLine(c) + "\n" + Report.errors(300), "Log $d")
        // Build 164: the owner of the room asks the room phones for their link logs and sends one combined file (no keys, tokens, positions or place names)
        try {
            if (Room.isOwner(c)) {
                CarLink.requestLinkReports(c)
                put(c, "navigation/$d/link-report.txt", LinkLog.combined(c), "Link report $d")
            } else if (Room.get(c) != null) {
                put(c, "navigation/$d/link-log.txt", Report.nameLine(c) + "\n" + LinkLog.reportText(c), "Link log $d")
            }
        } catch (_: Throwable) {}
        // Build 152: every setting and every change of a setting (no keys, tokens, passwords, positions or trips)
        try {
            put(c, "navigation/$d/settings.csv", SettingsDump.csv(c), "Settings $d")
            SettingsDump.changesCsv(c)?.let { put(c, "navigation/$d/settings-changes.csv", it, "Setting changes $d") }
            put(c, "navigation/$d/summary.csv", SummaryFile.csv(c), "Summary $d")
        } catch (_: Throwable) {}
        // Build 189: link and speed record, last day in 5-minute averages, every 10 minutes (no Wi-Fi name, MAC, IP or positions)
        try { if (LinkStats.relayDue()) put(c, "navigation/$d/link-stats.csv", LinkStats.relayCsv(c, 1), "Link stats $d") } catch (_: Throwable) {}
        // Build 106: after a crash, the crash note and the whole log go up once while the connector is on
        val crash = NovaLog.pendingCrash()
        if (crash != null) {
            val ok1 = put(c, "navigation/$d/last-crash.txt", Report.nameLine(c) + "\n" + crash, "Crash $d")
            val ok2 = put(c, "navigation/$d/full.log", Report.nameLine(c) + "\n" + NovaLog.read().takeLast(600_000), "Full log $d")
            if (ok1 && ok2) { NovaLog.clearPendingCrash(); NovaLog.info("RELAY", "Crash note and full log sent") }
        }
    }

    /** Build 189: on request only (Settings 16.13), with the connector on: the whole 7 days in 5-minute averages. */
    fun sendLinkStats(c: Context): String {
        if (Prefs.relayToken(c).isEmpty() || !Prefs.connectorActive(c)) return "The connector is off. Switch it on in Settings 20.0 first."
        val t = LinkStats.relayCsv(c, 7)
        val ok = put(c, "navigation/${device()}/link-stats.csv", t, "Link stats 7 days ${device()}")
        return if (ok) "Link record sent (${t.length / 1024} KB)." else "Could not send the link record. See the Nova log."
    }

    /** Build 133: on request only (Settings 21.14), with the connector on. */
    fun sendPositionLog(c: Context): String {
        if (Prefs.relayToken(c).isEmpty() || !Prefs.connectorActive(c)) return "The connector is off. Switch it on in Settings 20.0 first."
        val t = PositionLog.tailForRelay(c) ?: return "There is no position log yet."
        val ok = put(c, "navigation/${device()}/position.csv", t, "Position log ${device()}")
        return if (ok) "Position log sent (${t.length / 1024} KB)." else "Could not send the position log. See the Nova log."
    }

    /** Build 162: GitHub answers 409 when two phones (or two files) write at the same moment: it waits a little and tries again (up to 3 times). */
    private fun put(c: Context, path: String, text: String, msg: String): Boolean {
        for (attempt in 1..3) {
            try {
                // The file may already exist: GitHub needs its current sha to replace it.
                val sha = http.newCall(req(c, "$API/$path").get().build()).execute().use { r ->
                    if (r.isSuccessful) JSONObject(r.body?.string() ?: "{}").optString("sha", "") else ""
                }
                val j = JSONObject()
                    .put("message", msg)
                    .put("content", Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP))
                if (sha.isNotEmpty()) j.put("sha", sha)
                var code = 0
                val ok = http.newCall(req(c, "$API/$path").put(j.toString().toRequestBody(JSON)).build()).execute().use { r ->
                    code = r.code
                    r.isSuccessful
                }
                if (ok) return true
                if ((code == 409 || code == 422) && attempt < 3) { try { Thread.sleep(1500L + (Math.random() * 2500).toLong()) } catch (_: Throwable) {}; continue }
                NovaLog.warn("RELAY", "Write $path: HTTP $code")
                return false
            } catch (e: Throwable) {
                NovaLog.warn("RELAY", "Write $path failed: ${e.javaClass.simpleName} ${e.message}")
                return false
            }
        }
        return false
    }

    private fun delete(c: Context, path: String, sha: String, msg: String) {
        try {
            val j = JSONObject().put("message", msg).put("sha", sha)
            http.newCall(req(c, "$API/$path").delete(j.toString().toRequestBody(JSON)).build()).execute().close()
        } catch (e: Throwable) {
            NovaLog.warn("RELAY", "Delete $path failed: ${e.message}")
        }
    }
}
