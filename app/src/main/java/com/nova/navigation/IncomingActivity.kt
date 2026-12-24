package com.nova.navigation

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/**
 * Build 89: the door for things sent to Nova from other apps.
 *  - a .novanav backup opened from a file manager (or shared): asks the password, then the safe restore;
 *  - a map link, geo: link, coordinates or an address shared from Google Maps, Waze and others: the place is opened in Nova.
 * It has no screen of its own: it shows dialogs over the previous app and hands the place on to MainActivity.
 */
class IncomingActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val i = intent
        try {
            val uri: Uri? = i?.data ?: i?.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            val scheme = uri?.scheme ?: ""
            val text = i?.getStringExtra(Intent.EXTRA_TEXT)
            when {
                uri != null && (scheme == "content" || scheme == "file") -> backup(uri)
                text != null -> link(text)
                uri != null && uri.scheme == "geo" -> link(uri.toString())
                uri != null -> link(uri.toString())
                else -> finish()
            }
        } catch (e: Throwable) {
            NovaLog.error("INCOMING", "Could not open what was sent to Nova", e)
            T.toast(this, "Nova could not open that.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    // ---------------------------------------------------------------- backup file

    private fun backup(uri: Uri) {
        val bytes = try { contentResolver.openInputStream(uri)?.use { it.readBytes() } } catch (e: Throwable) { null }
        val magic = "NOVANAV1".toByteArray()
        if (bytes == null || bytes.size < 40 || !bytes.copyOfRange(0, 8).contentEquals(magic)) {
            T.toast(this, "That file is not a Nova Navigation backup.", Toast.LENGTH_LONG).show()
            finish(); return
        }
        NovaLog.info("BACKUP", "A backup file was opened from outside Nova (${bytes.size} bytes)")
        askPw(bytes)
    }

    private fun askPw(bytes: ByteArray) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(Ui.dp(this@IncomingActivity, 20), Ui.dp(this@IncomingActivity, 8), Ui.dp(this@IncomingActivity, 20), 0) }
        val a = NEditText(this).apply {
            hint = "Password"; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(a)
        TBuilder(this)
            .setTitle("Backup password")
            .setMessage("This is a Nova Navigation backup. Enter its password to see what it holds.")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setPositiveButton("OK") { _, _ ->
                val j = Backup.open(bytes, a.text.toString())
                if (j == null) {
                    T.toast(this, "Wrong password, or not a Nova Navigation backup.", Toast.LENGTH_LONG).show()
                    askPw(bytes)
                } else confirm(j)
            }
            .show()
    }

    private fun confirm(j: org.json.JSONObject) {
        Backup.restoreNow(this, j, { finish() }) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
    }

    // ---------------------------------------------------------------- map link or address

    private fun link(text: String) {
        T.toast(this, "Reading the place…", Toast.LENGTH_SHORT).show()
        thread {
            val f = try { LinkReader.read(text) } catch (e: Throwable) { NovaLog.error("LINK", "Link not read", e); null }
            runOnUiThread {
                if (f == null || (!f.hasPoint && f.query.isNullOrBlank())) {
                    T.toast(this, "Nova could not find a place in that link.", Toast.LENGTH_LONG).show()
                    NovaLog.warn("LINK", "No place found in the shared text")
                } else {
                    NovaLog.info("LINK", if (f.hasPoint) "Shared place read: coordinates found" else "Shared place read: address text, searched by name")
                    val go = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (f.hasPoint) { go.putExtra("link_lat", f.lat!!); go.putExtra("link_lon", f.lon!!); go.putExtra("link_name", f.name ?: "") }
                    else go.putExtra("link_q", f.query)
                    startActivity(go)
                }
                finish()
            }
        }
    }
}
