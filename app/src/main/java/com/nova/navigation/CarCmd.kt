package com.nova.navigation

import android.app.Activity
import android.util.Base64
import android.widget.Toast
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Instructions from this phone to the other Nova device in the car (the car box), sent over Car link only. */
object CarCmd {
    fun gz(s: String): String {
        val bo = ByteArrayOutputStream()
        GZIPOutputStream(bo).use { it.write(s.toByteArray(Charsets.UTF_8)) }
        return Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP)
    }

    fun ungz(b: String): String =
        GZIPInputStream(ByteArrayInputStream(Base64.decode(b, Base64.NO_WRAP))).readBytes().toString(Charsets.UTF_8)

    fun linked(): String? = CarLink.connectedNames().firstOrNull()

    /** Sends the instruction and shows a window that follows the answers of the other device. */
    fun send(a: Activity, title: String, j: JSONObject) {
        val cid = java.lang.Long.toString(System.nanoTime(), 36)
        j.put("cid", cid)
        if (!CarLink.sendCommand(j)) {
            T.toast(a, "No other Nova device is linked now. Check Settings 11.", Toast.LENGTH_LONG).show()
            return
        }
        NovaLog.info("CARLINK", "Instruction ${j.optString("cmd")} sent")
        val dlg = TBuilder(a).setTitle(title).setMessage("Sent. Waiting for the other device…").setNegativeButton("Close", null).show()
        CarLink.ackHandler = { r ->
            if (r.optString("ack") == cid) a.runOnUiThread {
                val m = r.optString("msg")
                val text = when (r.optString("st")) {
                    "asked" -> "Waiting for approval on the other device…"
                    "progress" -> "Downloading on the other device: ${r.optInt("p")} %"
                    "done" -> "Done. $m"
                    "no" -> "Declined. $m"
                    else -> "Failed. $m"
                }
                try { dlg.setMessage(text) } catch (_: Throwable) {}
            }
        }
    }
}
