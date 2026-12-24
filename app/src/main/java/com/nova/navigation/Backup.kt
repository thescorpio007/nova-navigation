package com.nova.navigation

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Password-locked backup of everything: settings, keys, saved places, trips. Only this app opens it. */
object Backup {
    private val MAGIC = "NOVANAV1".toByteArray()
    private const val ITER = 150_000

    private fun key(pw: String, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(f.generateSecret(PBEKeySpec(pw.toCharArray(), salt, ITER, 256)).encoded, "AES")
    }

    fun fileName(): String = "NovaNavigation-Backup-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date()) + ".novanav"

    fun build(c: Context, pw: String): ByteArray {
        val j = JSONObject().put("app", "nova-navigation").put("build", BuildInfo.label(c))
            .put("data", Prefs.exportAll(c)).put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL)
        val tf = File(c.filesDir, "trips.json")
        j.put("trips", if (tf.exists()) tf.readText() else "[]")
        j.put("brain", Brain.export(c))
        NovaLog.info("BACKUP", "Backup made: screen layout ${if (Prefs.layoutJson(c).isNotEmpty()) "included" else "not edited (default)"}")
        val raw = ByteArrayOutputStream()
        GZIPOutputStream(raw).use { it.write(j.toString().toByteArray()) }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val ci = Cipher.getInstance("AES/GCM/NoPadding")
        ci.init(Cipher.ENCRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv))
        return MAGIC + salt + iv + ci.doFinal(raw.toByteArray())
    }

    /** Returns null when the password is wrong or the file is not a Nova Navigation backup. */
    fun open(bytes: ByteArray, pw: String): JSONObject? {
        try {
            if (bytes.size < 40 || !bytes.copyOfRange(0, 8).contentEquals(MAGIC)) return null
            val salt = bytes.copyOfRange(8, 24)
            val iv = bytes.copyOfRange(24, 36)
            val ci = Cipher.getInstance("AES/GCM/NoPadding")
            ci.init(Cipher.DECRYPT_MODE, key(pw, salt), GCMParameterSpec(128, iv))
            val plain = ci.doFinal(bytes.copyOfRange(36, bytes.size))
            val text = GZIPInputStream(ByteArrayInputStream(plain)).use { String(it.readBytes()) }
            return JSONObject(text)
        } catch (e: Throwable) {
            return null
        }
    }

    private fun undoFile(c: Context) = File(c.filesDir, "pre_restore.json")

    /** Build 88: a copy of this device's settings, trips and Brain, kept before every restore (Settings 15.4 puts it back). */
    fun snapshot(c: Context) {
        try {
            val tf = File(c.filesDir, "trips.json")
            val s = JSONObject().put("at", System.currentTimeMillis()).put("data", Prefs.exportAll(c))
                .put("trips", if (tf.exists()) tf.readText() else "[]").put("brain", Brain.export(c))
            undoFile(c).writeText(s.toString())
        } catch (e: Throwable) { NovaLog.warn("BACKUP", "Could not keep a copy before the restore: ${e.message}") }
    }

    fun hasUndo(c: Context) = undoFile(c).exists()

    fun undo(c: Context): Boolean = try {
        val s = JSONObject(undoFile(c).readText())
        Prefs.importAll(c, s.getJSONObject("data"))
        Prefs.sanitize(c)
        File(c.filesDir, "trips.json").writeText(s.optString("trips", "[]"))
        if (s.has("brain")) Brain.import(c, s.optString("brain"))
        undoFile(c).delete()
        NovaLog.info("BACKUP", "The settings kept before the last restore were put back")
        true
    } catch (e: Throwable) { NovaLog.error("BACKUP", "Undo failed", e); false }

    /** Returns how many values were skipped. [withDevice]: also take the settings that belong to the device that made the backup. */
    fun restore(c: Context, j: JSONObject, withDevice: Boolean = false): Int {
        snapshot(c)
        val skipped = Prefs.importSafe(c, j.getJSONObject("data"), withDevice)
        File(c.filesDir, "trips.json").writeText(j.optString("trips", "[]"))
        if (j.has("brain")) Brain.import(c, j.optString("brain"))
        NovaLog.info("BACKUP", "Restored from a backup made with build ${j.optString("build")} on ${j.optString("device", "?")}; device settings ${if (withDevice) "taken from the backup" else "kept as on this device"}; $skipped value(s) skipped")
        return skipped
    }
}
