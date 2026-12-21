package com.nova.navigation

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Issues and history: everything the app recorded. Share it to get help with a problem. */
class LogActivity : NovaActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Issues & history"

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 96, 32, 32)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val share = NButton(this).apply {
            text = "Share log"
            setOnClickListener {
                try {
                    val text = NovaLog.read().takeLast(300 * 1024)
                    val dir = java.io.File(getExternalFilesDir(null), "logs").apply { mkdirs() }
                    val f = java.io.File(dir, "nova-navigation-log.txt")
                    f.writeText("Nova Navigation log ${BuildInfo.label(context)}\n\n" + text)
                    DownloadStore.write(context, "Logs", "nova-navigation-log.txt", f.readBytes())
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "$packageName.files", f)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Nova Navigation log ${BuildInfo.label(context)}")
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(send, "Share log"))
                } catch (e: Throwable) {
                    NovaLog.error("SHARE", "Could not share the log", e)
                    T.toast(context, "Could not share the log. A copy is in Download/NovaNavigation/Logs.", Toast.LENGTH_LONG).show()
                }
            }
        }
        val clear = NButton(this).apply {
            text = "Clear"
            setOnClickListener {
                // Cancel is the default so a mistaken tap cannot erase the history.
                TBuilder(context)
                    .setTitle("Clear the whole log?")
                    .setMessage("This cannot be undone.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Yes, clear") { _, _ ->
                        NovaLog.clear()
                        T.toast(context, "Cleared", Toast.LENGTH_SHORT).show()
                        recreate()
                    }
                    .show()
            }
        }
        row.addView(share, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(clear, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(row)

        val tv = NTextView(this).apply {
            text = NovaLog.read().ifEmpty { "Nothing recorded yet." }
            textSize = 11f
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val sv = ScrollView(this)
        sv.addView(tv)
        col.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))

        col.addView(NTextView(this).apply {
            text = BuildInfo.footer(context)
            textSize = 12f
            gravity = android.view.Gravity.CENTER
            setPadding(0, 16, 0, 0)
        })
        setContentView(col)
    }
}
