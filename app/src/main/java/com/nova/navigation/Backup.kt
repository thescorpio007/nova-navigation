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
            .put("data", Prefs.exportAll(c))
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

    fun restore(c: Context, j: JSONObject) {
        Prefs.importAll(c, j.getJSONObject("data"))
        File(c.filesDir, "trips.json").writeText(j.optString("trips", "[]"))
        if (j.has("brain")) Brain.import(c, j.optString("brain"))
        NovaLog.info("BACKUP", "Restored from a backup made with build ${j.optString("build")}")
    }
}
