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
class LogActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Issues & history"

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 96, 32, 32)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val share = Button(this).apply {
            text = "Share log"
            setOnClickListener {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Nova Navigation log ${BuildInfo.label(context)}")
                    putExtra(Intent.EXTRA_TEXT, NovaLog.read())
                }
                startActivity(Intent.createChooser(send, "Share log"))
            }
        }
        val clear = Button(this).apply {
            text = "Clear"
            setOnClickListener {
                // Cancel is the default so a mistaken tap cannot erase the history.
                AlertDialog.Builder(context)
                    .setTitle("Clear the whole log?")
                    .setMessage("This cannot be undone.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Yes, clear") { _, _ ->
                        NovaLog.clear()
                        Toast.makeText(context, "Cleared", Toast.LENGTH_SHORT).show()
                        recreate()
                    }
                    .show()
            }
        }
        row.addView(share, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(clear, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(row)

        val tv = TextView(this).apply {
            text = NovaLog.read().ifEmpty { "Nothing recorded yet." }
            textSize = 11f
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        val sv = ScrollView(this)
        sv.addView(tv)
        col.addView(sv, LinearLayout.LayoutParams(-1, 0, 1f))

        col.addView(TextView(this).apply {
            text = BuildInfo.footer(context)
            textSize = 12f
            gravity = android.view.Gravity.CENTER
            setPadding(0, 16, 0, 0)
        })
        setContentView(col)
    }
}
