package com.nova.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import kotlin.concurrent.thread

/**
 * Build 195: "Download everything for my country".
 * The routing pack, the country map and the map items are fetched one after the other. A step that fails is tried again by itself
 * (several rounds with waiting time), every failure names its SOURCE, and when everything is saved one notice says so.
 */
object OfflineKit {
    @Volatile var running = false
    @Volatile var report: String = ""
    @Volatile private var lastAuto = 0L

    private fun sp(c: Context) = c.getSharedPreferences("offline_kit", Context.MODE_PRIVATE)

    /** The country code: from the GPS / home country, else from a saved country map. */
    fun country(c: Context): String? {
        val a = try { CountryGuard.home(c, null) } catch (_: Throwable) { null }
        if (a != null) return a
        return try { NovaTiles.list(c).firstOrNull { it.kind == "country" }?.let { CountryNames.isoOf(it.name) } } catch (_: Throwable) { null }
    }

    fun packOk(c: Context, code: String): Boolean = try { RoutePack.installed(c).any { CountryNames.isosOfPack(it.name).contains(code) } } catch (_: Throwable) { false }
    fun mapOk(c: Context, code: String): Boolean = try { NovaTiles.list(c).any { it.kind == "country" && CountryNames.isoOf(it.name) == code } } catch (_: Throwable) { false }

    /** What the Settings row shows. */
    fun status(c: Context): String {
        if (running) return T.t("downloading") + "…"
        val code = country(c) ?: return T.t("country not known yet")
        val shown = CountryNames.name(code)
        val items = if (PoiStore.isBusy && PoiStore.progress.isNotEmpty()) PoiStore.progress + " …" else if (PoiStore.needs(c)) "…" else "✔"
        return shown + ": " + T.t("routing pack") + " " + (if (packOk(c, code)) "✔" else "✘") + " · " + T.t("map") + " " + (if (mapOk(c, code)) "✔" else "✘") + " · " + T.t("map items") + " " + items
    }

    private fun packStep(c: Context, code: String, byPlace: Boolean): String? {
        if (packOk(c, code)) return null
        val loc = if (byPlace) LocationHub.lastLoc else null
        val idx = RoutePack.fetchIndex() ?: return "Source: the routing pack list on GitHub (releases/routepacks): " + (RoutePack.lastIndexError ?: "not reachable")
        val e = RoutePack.pickFor(idx, code, loc?.longitude, loc?.latitude)
            ?: return "Source: the routing pack list on GitHub has ${idx.size} packs but none for ${CountryNames.name(code)} (the pack is still being built)"
        val r = RoutePack.download(c, e.id) ?: return null
        return "Source: download of the routing pack ${e.name}: $r"
    }

    private fun mapStep(c: Context, code: String): String? {
        if (mapOk(c, code)) return null
        NovaAuto.lastErr = null
        NovaAuto.ensureCountry(c, true)
        if (mapOk(c, code)) return null
        return "Source: download of the country map: " + (NovaAuto.lastErr ?: "not saved (see the NOVAAUTO lines of the log)")
    }

    /** True while the map items still have blocks to download (they download in the background, one block after the other). */
    @Volatile var itemsPending = false

    private fun itemsStep(c: Context): String? {
        if (NovaTiles.list(c).none { it.kind != "route" }) { itemsPending = false; return null }
        if (!PoiStore.needs(c)) { itemsPending = false; return null }
        itemsPending = true
        if (!PoiStore.isBusy) PoiStore.runAsync(c, false)
        return null
    }

    /** Called by the map items download when it is complete: now everything is really downloaded. */
    fun itemsDone(c: Context) {
        itemsPending = false
        val code = country(c) ?: return
        if (packOk(c, code) && mapOk(c, code) && !PoiStore.needs(c)) {
            val text = CountryNames.name(code) + ": " + T.t("everything is downloaded") + " (" + T.t("routing pack") + " ✔, " + T.t("map") + " ✔, " + T.t("map items") + " ✔). " + T.t("Offline navigation is ready.")
            NovaLog.info("OFFKIT", text)
            sp(c).edit().putLong("done_$code", System.currentTimeMillis()).apply()
            notice(c, 85, T.t("Nova offline data"), text)
        }
    }

    private fun channel(c: Context): NotificationManager {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("offkit", "Nova offline data", NotificationManager.IMPORTANCE_DEFAULT))
        return nm
    }

    private fun notice(c: Context, id: Int, title: String, text: String) {
        try {
            val n = Notification.Builder(c, "offkit").setSmallIcon(c.applicationInfo.icon)
                .setContentTitle(title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).setOnlyAlertOnce(true).build()
            channel(c).notify(id, n)
        } catch (_: Throwable) {}
    }

    /** Starts the download of everything for this country. [manual] = the person tapped the row (the notice comes every time). */
    fun runAsync(c: Context, manual: Boolean, forCode: String? = null, done: ((String) -> Unit)? = null, withMap: Boolean = true) {
        val app = c.applicationContext
        if (running) { done?.invoke("Already running"); return }
        running = true
        thread(name = "OfflineKit") {
            var text = ""
            try {
                val waits = longArrayOf(0, 30_000, 60_000, 120_000, 300_000, 600_000)
                var code: String? = null
                var errs = ArrayList<String>()
                for ((round, w) in waits.withIndex()) {
                    if (w > 0) try { Thread.sleep(w) } catch (_: Throwable) {}
                    if (SimNet.any) { errs = arrayListOf("Source: the connection is switched off by the simulation (Settings 18)"); continue }
                    if (!RoutePack.netOk(app)) { errs = arrayListOf("Source: the connection - " + (if (Prefs.dlNet(app) == "wifi") "no Wi-Fi now (Settings 14.12 says Wi-Fi only)" else "no internet now")); continue }
                    code = forCode ?: country(app)
                    if (code == null) { errs = arrayListOf("Source: the country is not known (no GPS position yet and no saved country map). Open the map outdoors or search for a place first."); continue }
                    errs = ArrayList()
                    NovaLog.info("OFFKIT", "Round ${round + 1}: ${CountryNames.name(code)}")
                    val e1 = packStep(app, code, forCode == null); if (e1 != null) { errs.add("Routing pack - $e1"); NovaLog.warn("OFFKIT", "Routing pack: $e1") }
                    val e2 = if (withMap) mapStep(app, code) else null; if (e2 != null) { errs.add("Country map - $e2"); NovaLog.warn("OFFKIT", "Country map: $e2") }
                    val e3 = itemsStep(app); if (e3 != null) { NovaLog.info("OFFKIT", "Map items: $e3") }
                    if (errs.isEmpty()) break
                }
                val c2 = code
                if (errs.isEmpty() && c2 != null) {
                    val shown = CountryNames.name(c2)
                    if (!withMap) {
                        text = "$shown: " + T.t("routing pack") + " ✔. " + T.t("The map items follow by themselves.")
                        NovaLog.info("OFFKIT", text)
                    } else if (itemsPending) {
                        text = "$shown: " + T.t("routing pack") + " ✔, " + T.t("map") + " ✔. " + T.t("Offline navigation is ready.") + " " + T.t("The map items (cameras, petrol stations, mosques, traffic lights) are still downloading; a notice comes when they are done.")
                        NovaLog.info("OFFKIT", text)
                        notice(app, 85, T.t("Nova offline data"), text)
                    } else {
                        text = "$shown: " + T.t("everything is downloaded") + " (" + T.t("routing pack") + " ✔, " + T.t("map") + " ✔, " + T.t("map items") + " ✔). " + T.t("Offline navigation is ready.")
                        NovaLog.info("OFFKIT", text)
                        sp(app).edit().putLong("done_$c2", System.currentTimeMillis()).apply()
                        notice(app, 85, T.t("Nova offline data"), text)
                    }
                    try { CountryBundle.writeManifest(app, c2) } catch (_: Throwable) {}
                    try { DownloadMirror.run(app) } catch (_: Throwable) {}
                } else {
                    text = (if (c2 != null) CountryNames.name(c2) + ": " else "") + T.t("not complete yet") + ".\n" + errs.joinToString("\n") + "\n" + T.t("Nova tries again by itself.")
                    NovaLog.warn("OFFKIT", text.replace("\n", " | "))
                    val nowT = System.currentTimeMillis()
                    if (manual || nowT - sp(app).getLong("err_note", 0L) > 6L * 3600_000L) {
                        sp(app).edit().putLong("err_note", nowT).apply()
                        notice(app, 86, T.t("Nova offline data: not complete"), text)
                    }
                }
            } catch (e: Throwable) {
                text = "Source: the download engine itself: " + (e.message ?: e.javaClass.simpleName)
                NovaLog.error("OFFKIT", "Offline kit failed", e)
                notice(app, 86, T.t("Nova offline data: not complete"), text)
            } finally { running = false; report = text }
            done?.invoke(text)
        }
    }

    /** Build 196: a country map was saved (by search, by hand or by itself): its routing pack and map items follow at once. */
    fun afterMap(c: Context, mapName: String) {
        if (!Prefs.autoRelated(c)) { NovaLog.info("OFFKIT", "Country map saved ($mapName): related data is off (Settings 10.3)"); return }
        val code = CountryNames.isoOf(mapName) ?: return
        NovaLog.info("OFFKIT", "Country map saved ($mapName): now its routing pack and map items")
        runAsync(c, false, code)
    }

    /** Build 205, Settings 10.3: a city, area, around-me or saved-place map was saved: the routing pack of its country and the map items of its box follow (never the whole country map). */
    fun afterOther(c: Context, name: String, kind: String, lat: Double, lon: Double) {
        if (!Prefs.autoRelated(c)) { NovaLog.info("OFFKIT", "Map saved ($name, $kind): related data is off (Settings 10.3)"); return }
        val app = c.applicationContext
        thread(name = "OfflineKitRelated") {
            val code = try { CountryGuard.codeAt(app, lat, lon) } catch (_: Throwable) { null } ?: try { CountryGuard.home(app, null) } catch (_: Throwable) { null }
            if (code == null) {
                NovaLog.info("OFFKIT", "Map saved ($name, $kind): country not known, only the map items follow")
                if (!PoiStore.isBusy) PoiStore.runAsync(app, false)
                return@thread
            }
            NovaLog.info("OFFKIT", "Map saved ($name, $kind): now the routing pack of ${CountryNames.name(code)} and the map items")
            var waited = 0
            while (running && waited < 600) { try { Thread.sleep(1000) } catch (_: Throwable) {}; waited++ }
            runAsync(app, false, code, null, false)
        }
    }

    /** Called while Nova is open (every few minutes): if the country is not complete, it starts by itself; complete = nothing happens. */
    fun autoAsync(c: Context) {
        val app = c.applicationContext
        if (running || SimNet.any) return
        val now = System.currentTimeMillis()
        if (now - lastAuto < 10 * 60_000L) return
        val code = country(app)
        if (code != null && packOk(app, code) && mapOk(app, code)) {
            // complete: once a week the map items are refreshed too (the pack and the map have their own weekly check)
            if (now - sp(app).getLong("done_$code", 0L) < 7L * 86_400_000L) return
        }
        lastAuto = now
        runAsync(app, false)
    }
}
