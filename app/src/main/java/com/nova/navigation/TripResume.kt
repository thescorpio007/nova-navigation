package com.nova.navigation

import android.content.Context
import android.util.AtomicFile
import com.mapbox.geojson.Point
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The trip being driven, kept on the phone so it can be resumed after a crash or a close. Written as a whole
 * (AtomicFile), removed on arrival or when the person ends the trip.
 */
object TripResume {
    /** Interrupted less than this long ago: resume by itself (the person can still cancel). */
    const val AUTO_MS = 10 * 60_000L

    class Trip(val destName: String, val dest: Point, val vias: List<Point>, val savedAt: Long, val attempts: Int)

    private fun file(c: Context) = AtomicFile(File(c.filesDir, "resume-trip.json"))

    private fun write(c: Context, o: JSONObject) {
        val f = file(c)
        try {
            val out = f.startWrite()
            try { out.write(o.toString().toByteArray()); f.finishWrite(out) } catch (e: Throwable) { f.failWrite(out); throw e }
        } catch (e: Throwable) { NovaLog.warn("RESUME", "Could not save the trip: ${e.message}") }
    }

    private fun read(c: Context): JSONObject? = try { JSONObject(String(file(c).readFully())) } catch (_: Throwable) { null }

    /** [stable]: the trip has run long enough to forget earlier failed resumes. */
    fun save(c: Context, destName: String, dest: Point, vias: List<Point>, stable: Boolean) {
        Recovery.navActive = true
        val v = JSONArray()
        vias.forEach { v.put(JSONArray().put(it.longitude()).put(it.latitude())) }
        write(c, JSONObject().put("name", destName).put("lon", dest.longitude()).put("lat", dest.latitude())
            .put("vias", v).put("at", System.currentTimeMillis()).put("attempts", if (stable) 0 else read(c)?.optInt("attempts") ?: 0))
    }

    fun attempt(c: Context) { read(c)?.let { write(c, it.put("attempts", it.optInt("attempts") + 1)) } }

    fun reset(c: Context) { read(c)?.let { write(c, it.put("attempts", 0)) } }

    /** null when there is nothing to resume; a damaged file is removed. */
    fun load(c: Context): Trip? {
        if (!file(c).baseFile.exists()) return null
        return try {
            val o = read(c)!!
            val v = o.getJSONArray("vias")
            val vias = (0 until v.length()).map { Point.fromLngLat(v.getJSONArray(it).getDouble(0), v.getJSONArray(it).getDouble(1)) }
            Trip(o.getString("name"), Point.fromLngLat(o.getDouble("lon"), o.getDouble("lat")), vias, o.getLong("at"), o.optInt("attempts"))
        } catch (e: Throwable) { clear(c); null }
    }

    fun clear(c: Context) { Recovery.navActive = false; file(c).delete() }
}
