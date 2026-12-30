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
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import kotlin.concurrent.thread

/** Ask AI: short questions about the trip or the road; answers can be spoken. */
class AskActivity : NovaActivity() {
    private lateinit var p: Theme.Pal
    private lateinit var chat: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private var voice: VoiceGuide? = null
    private var busy = false
    private var micBtn: NTextView? = null
    private var cancelBtn: NTextView? = null
    private val tick = android.os.Handler(android.os.Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (!VoiceRec.recording) return
            val s = VoiceRec.seconds()
            input.hint = T.t("Recording") + " " + (s / 60) + ":" + "%02d".format(s % 60) + " · " + T.t("tap ⏹ to send")
            if (s >= 120) { finishRecording(true); return }
            tick.postDelayed(this, 500)
        }
    }
    private val micPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) beginRecording() else T.toast(this, "The microphone is not allowed. See Settings 15.5.", Toast.LENGTH_LONG).show()
    }

    private fun spoken(t: String) {
        if (intent.getBooleanExtra("fromMain", false) && TripPlanner.looksLikePlan(t) && !RouteSearch.wantsList(t)) {
            startActivity(Intent(this, MainActivity::class.java).putExtra("plan", t)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        } else { input.setText(t); send() }
    }

    /** Build 121: the heard text is shown first so a misheard word is fixed before anything runs. */
    private fun heard(t: String) {
        input.setText(t)
        TBuilder(this).setTitle("I heard")
            .setMessage(t)
            .setPositiveButton("Send") { _, _ -> spoken(t) }
            .setNegativeButton("Edit") { _, _ -> input.requestFocus(); input.setSelection(input.text.length) }
            .setNeutralButton("Try again") { _, _ -> input.setText(""); listen() }
            .show()
    }

    private fun beginRecording() {
        if (!VoiceRec.start(this)) { T.toast(this, "The microphone could not start. Using the Google voice box.", Toast.LENGTH_LONG).show(); listenGoogle(); return }
        micBtn?.text = "⏹"; micBtn?.setTextColor(Color.RED); cancelBtn?.visibility = View.VISIBLE
        tick.post(ticker)
    }

    private fun resetMic() {
        micBtn?.text = "🎤"; micBtn?.setTextColor(p.text); cancelBtn?.visibility = View.GONE; input.hint = T.t("Ask a question")
    }

    private fun finishRecording(send: Boolean) {
        tick.removeCallbacks(ticker)
        if (!send) { VoiceRec.cancel(); resetMic(); return }
        val f = VoiceRec.stop()
        resetMic()
        if (f == null) { T.toast(this, "Nothing was recorded. Hold the phone closer and try again.", Toast.LENGTH_LONG).show(); return }
        input.hint = T.t("Understanding your voice…")
        val lang = when (Prefs.guideLang(this)) { "ar" -> "ar"; "fr" -> "fr"; else -> "en" }
        val app = applicationContext
        Thread {
            val o = VoiceRec.transcribe(app, f, lang)
            try { f.delete() } catch (_: Throwable) {}
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                input.hint = T.t("Ask a question")
                if (!o.text.isNullOrBlank()) heard(o.text)
                else {
                    T.toast(this, (o.error ?: "The voice was not understood.") + " " + T.t("Using the Google voice box."), Toast.LENGTH_LONG).show()
                    listenGoogle()
                }
            }
        }.start()
    }

    private fun listen() {
        if (!Prefs.voiceAi(this)) { listenGoogle(); return }
        if (VoiceRec.recording) { finishRecording(true); return }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) { micPerm.launch(android.Manifest.permission.RECORD_AUDIO); return }
        beginRecording()
    }

    override fun onPause() { super.onPause(); if (VoiceRec.recording) finishRecording(false) }

    private fun dp(v: Int) = Ui.dp(this, v)

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val t = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!t.isNullOrBlank()) {
            if (intent.getBooleanExtra("fromMain", false) && TripPlanner.looksLikePlan(t) && !RouteSearch.wantsList(t)) {
                startActivity(Intent(this, MainActivity::class.java).putExtra("plan", t)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                finish()
            } else { input.setText(t); send() }
        }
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
        bar.addView(NTextView(this).apply {
            text = "←"; textSize = 24f; setTextColor(p.text); setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() }
        })
        bar.addView(NTextView(this).apply {
            text = "Ask AI · ${Ai.label(Prefs.aiProvider(this@AskActivity))}"; textSize = 20f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        speaker = NTextView(this).apply {
            textSize = 22f; gravity = Gravity.CENTER
            background = Ui.round(p.chip, dp(20).toFloat())
            setOnClickListener { toggleVoice() }
        }
        bar.addView(speaker, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(8) })
        paintSpeaker()
        col.addView(bar)

        chat = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        scroll = ScrollView(this)
        scroll.addView(chat)
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(4), dp(8), dp(4)) }
        listOf("How long to arrive?" to "How long until I arrive, and what time?", "Next turn?" to "What is my next turn?", "Where am I?" to "Which area or road am I on?")
            .forEach { (l, q) ->
                chips.addView(NTextView(this).apply {
                    text = l; textSize = 14f; setTextColor(p.text); background = Ui.round(p.chip, dp(16).toFloat())
                    setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { input.setText(q); send() }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
            }
        col.addView(android.widget.HorizontalScrollView(this).apply { addView(chips) })

        val tasks = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8), dp(2), dp(8), dp(4)) }
        listOf("Route second opinion" to AiSupport.SECOND, "What is ahead?" to AiSupport.AHEAD, "Health check" to AiSupport.HEALTH, "Drive debrief" to AiSupport.DEBRIEF)
            .forEach { (l, t) ->
                tasks.addView(NTextView(this).apply {
                    text = l; textSize = 14f; setTextColor(Color.BLACK); background = Ui.round(p.accent, dp(16).toFloat())
                    setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { go(T.t(l), t) }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
            }
        tasks.addView(NTextView(this).apply {
            text = T.t("Search the web"); textSize = 14f; setTextColor(Color.BLACK); background = Ui.round(p.accent, dp(16).toFloat())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener {
                val wq = input.text.toString().trim()
                if (wq.isEmpty()) Toast.makeText(this@AskActivity, T.t("Type your question first, then tap Search the web."), Toast.LENGTH_LONG).show()
                else { input.setText(""); go(wq, null, true) }
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        col.addView(android.widget.HorizontalScrollView(this).apply { addView(tasks) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(6), dp(10), dp(10)) }
        input = (try { layoutInflater.inflate(R.layout.nova_ask_input, null) as NEditText } catch (_: Throwable) { NEditText(this) }).apply {
            hint = "Ask a question"; textSize = 17f; setTextColor(p.text); setHintTextColor(p.sub)
            background = Ui.round(p.chip, dp(24).toFloat()); setPadding(dp(16), dp(10), dp(16), dp(10))
            val short = resources.configuration.screenHeightDp < 520
            minLines = if (short) 2 else 5; maxLines = if (short) 4 else 10
            gravity = Gravity.TOP or Gravity.START
            overScrollMode = View.OVER_SCROLL_ALWAYS
            movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
            setOnTouchListener { v, ev ->
                v.parent?.requestDisallowInterceptTouchEvent(true)
                if (ev.action == android.view.MotionEvent.ACTION_UP) v.parent?.requestDisallowInterceptTouchEvent(false)
                false
            }
        }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(NTextView(this).apply {
            text = "🎤"; textSize = 24f; gravity = Gravity.CENTER; setPadding(dp(10), dp(6), dp(10), dp(6)); setOnClickListener { listen() }
            micBtn = this
        })
        row.addView(NTextView(this).apply {
            text = "✖"; textSize = 20f; gravity = Gravity.CENTER; setPadding(dp(8), dp(6), dp(8), dp(6)); visibility = View.GONE
            setOnClickListener { finishRecording(false) }
            cancelBtn = this
        })
        row.addView(NTextView(this).apply {
            text = "Send"; textSize = 16f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.BLACK)
            background = Ui.round(p.accent, dp(22).toFloat()); setPadding(dp(16), dp(10), dp(16), dp(10)); setOnClickListener { send() }
        })
        col.addView(row)
        col.addView(NTextView(this).apply {
            text = "Answers can be wrong. Live facts (traffic, weather, prayer times) come only from the sources named in the answer. Cameras and queues are not known. " + BuildInfo.footer(context)
            textSize = 11f; setTextColor(p.sub); gravity = Gravity.CENTER; setPadding(dp(12), 0, dp(12), dp(10))
        })
        setContentView(col)
        if (Prefs.aiSpeak(this) && Prefs.voiceOn(this)) voice = VoiceGuide(this, Prefs.guideLang(this))
        bubble("Ask about your trip or the road. Keep it short while driving.", false)
        intent.getStringExtra("task")?.let { t ->
            val l = when (t) { AiSupport.SECOND -> "Route second opinion"; AiSupport.AHEAD -> "What is ahead?"; AiSupport.HEALTH -> "Health check"; else -> "Drive debrief" }
            go(T.t(l), t)
        }
    }

    private var speaker: TextView? = null

    private fun voiceIsOn() = Prefs.aiSpeak(this) && Prefs.voiceOn(this)

    private fun paintSpeaker() { speaker?.text = if (voiceIsOn()) "🔊" else "🔇" }

    /** One switch for every Nova voice: off stops the answer being read now and silences navigation too. */
    private fun toggleVoice() {
        if (voiceIsOn()) {
            Prefs.setVoiceOn(this, false)
            voice?.silence()
        } else {
            Prefs.setVoiceOn(this, true)
            Prefs.setAiSpeak(this, true)
            if (voice == null) voice = VoiceGuide(this, Prefs.guideLang(this))
        }
        paintSpeaker()
    }

    private fun bubble(t: String, mine: Boolean) {
        chat.addView(NTextView(this).apply {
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

    private fun listenGoogle() {
        val tag = when (Prefs.guideLang(this)) { "ar" -> "ar"; "fr" -> "fr-FR"; else -> "en-US" }
        try {
            speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag))
        } catch (e: ActivityNotFoundException) {
            T.toast(this, "Voice input is not available on this phone.", Toast.LENGTH_LONG).show()
        }
    }

    private fun send() {
        val q = input.text.toString().trim()
        if (q.isEmpty() || busy) return
        input.setText("")
        go(q, null)
    }

    /** A typed or spoken question, or one of the four ready tasks (facts are collected first). */
    private fun go(shown: String, task: String?, webMode: Boolean = false) {
        if (busy) return
        busy = true
        bubble(shown, true)
        chat.addView(NTextView(this).apply {
            text = "↻ " + T.t("Retry"); textSize = 14f; setTextColor(Color.BLACK); setTypeface(typeface, Typeface.BOLD)
            background = Ui.round(Color.parseColor("#FFB300"), dp(14).toFloat()); setPadding(dp(14), dp(5), dp(14), dp(5))
            setOnClickListener { if (!busy) go(shown, task, webMode) else Toast.makeText(this@AskActivity, T.t("Wait for the answer first."), Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4); gravity = Gravity.END })
        bubble("…", false)
        val waiting = chat.getChildAt(chat.childCount - 1)
        val prov = Prefs.aiProvider(this)
        thread {
            var q = shown
            val out: Ai.Outcome
            var along: AlongMap.Found? = null
            var plan: TripPlan.Plan? = null
            var planRes: TripPlan.Result? = null
            var by: String? = null
            RouteSearch.onNote = { m -> runOnUiThread { (waiting as? TextView)?.text = m } }
            var web: WebReader.Answer? = null
            if (task != null) {
                val pr = AiSupport.prepare(this, task)
                if (pr.question == null) out = Ai.Outcome(pr.problem, null)
                else { q = pr.question; val au = Ai.askAuto(this, q, prov); by = au.by; out = au.out }
            } else if (webMode || Regex("^\\s*(web|search|google)\\s*:", RegexOption.IGNORE_CASE).containsMatchIn(q)) {
                val wq = q.replace(Regex("^\\s*(web|search|google)\\s*:", RegexOption.IGNORE_CASE), "").trim()
                val wa = try { WebReader.ask(this, wq) } catch (e: Throwable) { NovaLog.error("WEB", "Web answer failed", e); WebReader.Answer(null, "The web search failed: " + (e.message ?: e.javaClass.simpleName), emptyList()) }
                web = wa
                out = Ai.Outcome(wa.text, wa.error, wa.allFailed)
            } else if (TripPlan.wantsPlan(q) && run {
                    val tr = try { TripPlan.plan(this, q) } catch (e: Throwable) { NovaLog.error("TRIPPLAN", "Trip plan failed", e); TripPlan.Result(null, "The trip plan failed: " + (e.message ?: e.javaClass.simpleName)) }
                    if (tr.fallback) false else { plan = tr.plan; planRes = tr; true }
                }) {
                out = Ai.Outcome(null, planRes?.error, planRes?.allFailed ?: false)
            } else if (RouteSearch.looksLike(q)) {
                val rr = try { RouteSearch.find(this, q) } catch (e: Throwable) { NovaLog.error("ROUTESEARCH", "Search along the route failed", e); RouteSearch.Result(null, "The search along the route failed: " + (e.message ?: e.javaClass.simpleName)) }
                along = rr.found
                out = Ai.Outcome(null, rr.error, rr.allFailed)
            }
            else if (LiveFacts.wants(q)) {
                val sh = try { LiveFacts.sheet(this) } catch (e: Throwable) { NovaLog.warn("LIVE", "Live facts failed: ${e.javaClass.simpleName}"); null }
                val au = Ai.askAuto(this, q, prov, sh); by = au.by; out = au.out
            }
            else { val au = Ai.askAuto(this, q, prov); by = au.by; out = au.out }
            runOnUiThread {
                busy = false
                RouteSearch.onNote = null
                chat.removeView(waiting)
                val af = along
                val pl = plan
                val wb = web
                if (pl != null) {
                    planCard(pl)
                } else if (af != null) {
                    AlongMap.set(af)
                    alongCard(af)
                } else if (out.answer != null) {
                    bubble(out.answer + (if (by != null) "\n(" + T.t("Answered by") + " " + Ai.label(by!!) + ")" else ""), false)
                    if (wb != null) sourcesCard(wb.sources)
                    if (voiceIsOn()) voice?.speak(out.answer)
                } else {
                    bubble(out.error ?: "No answer.", false)
                    val alts = if (out.allFailed && Prefs.aiAskSwitch(this)) Ai.alternatives(this, prov) else emptyList()
                    if (alts.isNotEmpty()) switchCard(q, alts)
                }
            }
        }
    }

    // ---- Build 140: the result of "all the mosques on my way from A to B": a list with distance and time, and the map
    private var alongRows = ArrayList<NTextView>()
    private var alongShown = 0
    private var alongBox: LinearLayout? = null
    private var alongMore: NTextView? = null
    private var alongPlanBtn: NTextView? = null

    private fun alongRowText(i: Int, h: AlongMap.Hit): String =
        (if (AlongMap.chosen.contains(h)) "✓ " else "") + "${i + 1}. ${h.name}\n" + AlongMap.lineFor(h)

    private fun alongRepaint() {
        val f = AlongMap.found ?: return
        alongRows.forEachIndexed { i, tv -> tv.text = alongRowText(i, f.hits[i]) }
        alongPlanBtn?.visibility = if (AlongMap.chosen.isEmpty()) View.GONE else View.VISIBLE
        alongPlanBtn?.text = T.t("Plan with my stops") + " (" + AlongMap.chosen.size + ")"
    }

    private fun alongOpenMain(what: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra("along", what)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun alongMoreRows(f: AlongMap.Found) {
        val box = alongBox ?: return
        val to = minOf(f.hits.size, alongShown + 20)
        for (i in alongShown until to) {
            val h = f.hits[i]
            val tv = NTextView(this).apply {
                text = alongRowText(i, h); textSize = 15f; setTextColor(p.text)
                background = Ui.round(p.chip, dp(12).toFloat()); setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { AlongMap.card(this@AskActivity, h, { alongOpenMain("plan") }, { alongRepaint() }) }
            }
            alongRows.add(tv)
            box.addView(tv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        alongShown = to
        val more = alongMore
        if (more != null) {
            if (alongShown >= f.hits.size) more.visibility = View.GONE
            else { more.visibility = View.VISIBLE; more.text = T.t("Show more") + " (" + (f.hits.size - alongShown) + ")" }
        }
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    // ---- Build 209: the trip plan card (stops chosen from Nova's map data and calculated prayer times)
    private var planBox: LinearLayout? = null

    private fun hmText(ms: Long) = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(ms))

    private fun planFill(box: LinearLayout, pl: TripPlan.Plan) {
        box.removeAllViews()
        val now = System.currentTimeMillis()
        val drive = Math.round(pl.route.durationS / 60.0).toInt()
        val stay = pl.stops.sumOf { it.stayMin }
        box.addView(NTextView(this).apply {
            text = (if (pl.understood.isNotBlank()) T.t("I understood") + ": " + pl.understood + "\n" else "") +
                (pl.origin?.name ?: T.t("Your position")) + " → " + pl.dest.name + "\n" +
                AlongMap.km(pl.route.distanceM / 1000.0) + " " + T.t("km") + " · " + T.t("driving") + " " + AlongMap.timeText(drive) +
                " + " + T.t("stops") + " " + AlongMap.timeText(stay) + " = " + AlongMap.timeText(drive + stay) + " · " + T.t("arrive about") + " " + hmText(now + (drive + stay) * 60000L)
            textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD)
        })
        pl.stops.forEachIndexed { i, s ->
            val h = s.current
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; background = Ui.round(p.chip, dp(12).toFloat()); setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            row.addView(NTextView(this).apply {
                text = (i + 1).toString() + ". " + s.cat.emoji + " " + T.t(s.cat.title) + " · " + h.name + "\n" + AlongMap.lineFor(h) +
                    "\n" + (if (h === s.pick) s.note else T.t("Chosen by you") + " · " + (if (h.hours == null) T.t("hours not known") else T.t("hours") + ": " + h.hours))
                textSize = 15f; setTextColor(p.text)
            })
            if (s.alts.isNotEmpty()) row.addView(NTextView(this).apply {
                text = T.t("Other") + " (" + s.alts.size + ")"; textSize = 14f; setTextColor(Color.BLACK); gravity = Gravity.CENTER
                background = Ui.round(p.accent, dp(14).toFloat()); setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener {
                    val names = (listOf(s.pick) + s.alts).map { a -> a.name + " · " + AlongMap.km(a.alongKm) + " " + T.t("km") + " · " + "%.1f".format(java.util.Locale.US, a.offKm) + " " + T.t("km") + " " + T.t("off the road") }
                    android.app.AlertDialog.Builder(this@AskActivity).setTitle(T.t(s.cat.title))
                        .setItems(names.toTypedArray()) { _, which -> s.current = (listOf(s.pick) + s.alts)[which]; planBox?.let { planFill(it, pl) } }
                        .setNegativeButton(T.t("Cancel"), null).show()
                }
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
            box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        if (pl.missing.isNotEmpty()) box.addView(NTextView(this).apply {
            text = T.t("Not found in the map data") + ": " + pl.missing.joinToString(", ") { T.t(it) }; textSize = 14f; setTextColor(p.sub); setPadding(0, dp(6), 0, 0)
        })
        pl.extra?.let { ex -> box.addView(NTextView(this).apply { text = ex; textSize = 14f; setTextColor(p.text); setPadding(0, dp(8), 0, 0) }) }
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, dp(4)) }
        btns.addView(NButton(this).apply {
            text = "Show on the map"; isAllCaps = false
            setOnClickListener { val f = TripPlan.toFound(pl); AlongMap.set(f); alongOpenMain("show") }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(btns)
        box.addView(NTextView(this).apply {
            text = T.t("Plan with my stops") + " (" + pl.stops.size + ")"; textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.BLACK); setTypeface(typeface, Typeface.BOLD)
            background = Ui.round(p.accent, dp(16).toFloat()); setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { val f = TripPlan.toFound(pl); AlongMap.set(f); AlongMap.chosen.addAll(f.hits); alongOpenMain("plan") }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        box.addView(NTextView(this).apply {
            text = T.t("Stops are chosen from the map data (OpenStreetMap) and prayer times calculated in Nova. Queues and crowds are not known. Check the stops before you go.")
            textSize = 12f; setTextColor(p.sub); setPadding(0, dp(6), 0, 0)
        })
    }

    private fun planCard(pl: TripPlan.Plan) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.round(p.card, dp(16).toFloat()); setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        planBox = card
        planFill(card, pl)
        chat.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        if (voiceIsOn()) voice?.speak(pl.understood.ifBlank { pl.dest.name } + ". " + pl.stops.joinToString(", ") { T.t(it.cat.title) + " " + it.current.name })
    }

    /** Build 210: the pages the web answer was read from; tap to open in the browser. */
    private fun sourcesCard(srcs: List<WebReader.Src>) {
        if (srcs.isEmpty()) return
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = Ui.round(p.card, dp(16).toFloat()); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        card.addView(NTextView(this).apply { text = T.t("Read from"); textSize = 13f; setTextColor(p.sub) })
        srcs.forEachIndexed { i, s ->
            card.addView(NTextView(this).apply {
                text = "[" + (i + 1) + "] " + s.title; textSize = 14f; setTextColor(p.text); setPadding(0, dp(6), 0, dp(2))
                setOnClickListener { try { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(s.url))) } catch (_: Throwable) { } }
            })
        }
        chat.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    private fun alongCard(f: AlongMap.Found) {
        alongRows = ArrayList(); alongShown = 0
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(p.card, dp(16).toFloat())
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        card.addView(NTextView(this).apply {
            text = f.cat.emoji + " " + T.t(f.cat.title) + "\n" + (f.origin?.name ?: T.t("Your position")) + " → " + f.dest.name + "\n" +
                AlongMap.km(f.totalKm) + " " + T.t("km") + " · " + AlongMap.timeText(f.totalMin) + "\n" +
                f.hits.size + " " + T.t("found") + " · " + (f.widthM / 1000.0) + " " + T.t("km") + " " + T.t("each side of the road")
            textSize = 16f; setTextColor(p.text); setTypeface(typeface, Typeface.BOLD)
        })
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(4)) }
        btns.addView(NButton(this).apply {
            text = "Show on the map"; isAllCaps = false; setOnClickListener { alongOpenMain("show") }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(btns)
        alongPlanBtn = NTextView(this).apply {
            text = T.t("Plan with my stops") + " (0)"; textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.BLACK); setTypeface(typeface, Typeface.BOLD)
            background = Ui.round(p.accent, dp(16).toFloat()); setPadding(dp(12), dp(10), dp(12), dp(10)); visibility = View.GONE
            setOnClickListener { alongOpenMain("plan") }
        }
        card.addView(alongPlanBtn, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        card.addView(NTextView(this).apply {
            text = "Tap a place to see it, add it as a stop, or plan the route through your stops."
            textSize = 13f; setTextColor(p.sub)
        })
        alongBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        card.addView(alongBox)
        alongMore = NTextView(this).apply {
            textSize = 15f; gravity = Gravity.CENTER; setTextColor(p.text)
            background = Ui.round(p.chip, dp(12).toFloat()); setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { AlongMap.found?.let { alongMoreRows(it) } }
        }
        card.addView(alongMore, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        card.addView(NTextView(this).apply {
            text = "From the map data (OpenStreetMap). Some places may be missing. Times are estimates along the planned route."
            textSize = 12f; setTextColor(p.sub); setPadding(0, dp(6), 0, 0)
        })
        chat.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        alongMoreRows(f)
        if (voiceIsOn()) voice?.speak(f.hits.size.toString() + " " + T.t(f.cat.title) + ", " + AlongMap.km(f.totalKm) + " km")
    }

    /** No key of the chosen assistant works: ask before using another one. Keep is the default and does nothing. */
    private fun switchCard(q: String, alts: List<String>) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(p.card, dp(16).toFloat(), p.accent, dp(2))
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        card.addView(NTextView(this).apply {
            text = "Use another assistant for this question?"; textSize = 16f; setTextColor(p.text)
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
        row.addView(NButton(this).apply {
            text = "Keep"; isAllCaps = false; setOnClickListener { chat.removeView(card) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        alts.forEach { a ->
            row.addView(NButton(this).apply {
                text = "Switch to ${Ai.label(a)}"; isAllCaps = false
                setOnClickListener {
                    chat.removeView(card)
                    busy = true
                    bubble("…", false)
                    val waiting = chat.getChildAt(chat.childCount - 1)
                    thread {
                        val out = Ai.ask(this@AskActivity, q, a)
                        runOnUiThread {
                            busy = false
                            chat.removeView(waiting)
                            if (out.answer != null) {
                                bubble(out.answer + "\n(" + T.t("Answered by") + " " + Ai.label(a) + ")", false)
                                if (voiceIsOn()) voice?.speak(out.answer)
                            } else bubble(out.error ?: "No answer.", false)
                        }
                    }
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        card.addView(row)
        chat.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        voice?.shutdown()
        super.onDestroy()
    }
}
