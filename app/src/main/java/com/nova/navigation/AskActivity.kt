package com.nova.navigation

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.speech.RecognizerIntent
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/** Ask AI: short questions about the trip or the road; answers can be spoken. */
class AskActivity : AppCompatActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private var voice: VoiceGuide? = null
    private var busy = false

    private fun dp(v: Int) = Ui.dp(this, v)

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val t = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!t.isNullOrBlank()) { input.setText(t); send() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Theme.apply(this)
        p = Theme.pal(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(p.bg) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(p.card); setPadding(dp(8), dp(14), dp(8), dp(14))
        }
        bar.addView(TextView(this).apply {
            text = "←"; textSize = 24f; setTextColor(p.text); setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() }
        })
        bar.addView(TextView(this).apply {
            text = "Ask AI · ${Ai.label(Prefs.aiProvider(this@AskActivity))}"; textSize = 20f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(bar)

        chat = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        scroll = ScrollView(this)
        scroll.addView(chat)
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        listOf("How long to arrive?" to "How long until I arrive, and what time?", "Next turn?" to "What is my next turn?", "Where am I?" to "Which area or road am I on?")
            .forEach { (l, q) ->
                chips.addView(TextView(this).apply {
                    text = l; textSize = 14f; setTextColor(p.text); background = Ui.round(p.chip, dp(16).toFloat())
                    setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { input.setText(q); send() }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
            }
        col.addView(android.widget.HorizontalScrollView(this).apply { addView(chips) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(10)) }
        input = EditText(this).apply {
            hint = "Ask a question"; textSize = 17f; setTextColor(p.text); setHintTextColor(p.sub)
            background = Ui.round(p.chip, dp(24).toFloat()); setPadding(dp(16), dp(10), dp(16), dp(10))
            maxLines = 3
        }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(TextView(this).apply {
            text = "🎤"; textSize = 24f; gravity = Gravity.CENTER; setPadding(dp(10), dp(6), dp(10), dp(6)); setOnClickListener { listen() }
        })
        row.addView(TextView(this).apply {
            text = "Send"; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.BLACK)
            background = Ui.round(p.accent, dp(22).toFloat()); setPadding(dp(16), dp(10), dp(16), dp(10)); setOnClickListener { send() }
        })
        col.addView(row)
        col.addView(TextView(this).apply {
            text = "Answers can be wrong. No live traffic, cameras or opening hours. " + BuildInfo.footer(context)
            textSize = 11f; setTextColor(p.sub); gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), dp(10))
        })
        setContentView(col)
        if (Prefs.aiSpeak(this)) voice = VoiceGuide(this, Prefs.guideLang(this))
        bubble("Ask about your trip or the road. Keep it short while driving.", false)
    }

    private fun bubble(t: String, mine: Boolean) {
        chat.addView(TextView(this).apply {
            text = t; textSize = 17f
            setTextColor(if (mine) Color.BLACK else p.text)
            background = Ui.round(if (mine) p.accent else p.card, dp(16).toFloat())
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }, LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = dp(8); gravity = if (mine) Gravity.END else Gravity.START
            if (mine) marginStart = dp(48) else marginEnd = dp(48)
        })
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun listen() {
        val tag = when (Prefs.guideLang(this)) { "ar" -> "ar"; "fr" -> "fr-FR"; else -> "en-US" }
        try {
            speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Voice input is not available on this phone.", Toast.LENGTH_LONG).show()
        }
    }

    private fun send() {
        val q = input.text.toString().trim()
        if (q.isEmpty() || busy) return
        busy = true
        input.setText("")
        bubble(q, true)
        bubble("…", false)
        val waiting = chat.getChildAt(chat.childCount - 1)
        thread {
            val (ans, err) = Ai.ask(this, q)
            runOnUiThread {
                busy = false
                chat.removeView(waiting)
                bubble(ans ?: err ?: "No answer.", false)
                if (ans != null) voice?.speak(ans)
            }
        }
    }

    override fun onDestroy() {
        voice?.shutdown()
        super.onDestroy()
    }
}
