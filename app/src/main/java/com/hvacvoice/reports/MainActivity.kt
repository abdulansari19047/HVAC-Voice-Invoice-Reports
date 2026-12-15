package com.hvacvoice.reports

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale

/**
 * HVAC Voice Invoice & Reports — v1 test build.
 * One voice note -> Estimate + Invoice + Service Report PDFs.
 * No account, no backend, everything stored on the phone.
 * UI is built in code (framework widgets only, zero dependencies) and
 * matches the approved design sample: navy/sky, light screens, big
 * buttons and text for gloved hands, mic on the FIRST screen.
 */
class MainActivity : Activity() {

    private lateinit var store: Store
    private var screen: String = SCREEN_JOBS
    private var currentJob: Job? = null
    private var spokenTotal: Double = -1.0
    private var clientFilter: String? = null

    // Recording state
    private var recognizer: SpeechRecognizer? = null
    private var listeningWanted = false
    private var paused = false
    private var accumulatedText = ""
    private var partialText = ""
    private var recordStartedAt = 0L
    private var recordElapsedBeforePause = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var timerView: TextView? = null
    private var transcriptView: TextView? = null
    private var recordStatusView: TextView? = null
    private var pauseButton: Button? = null
    private val waveBars = mutableListOf<View>()

    // Confirm-screen field references
    private var customerInput: EditText? = null
    private var problemInput: EditText? = null
    private var workInput: EditText? = null
    private var notesInput: EditText? = null
    private var taxInput: EditText? = null
    private var totalsView: TextView? = null
    private val itemNameInputs = mutableListOf<EditText>()
    private val itemPriceInputs = mutableListOf<EditText>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        showJobs()
    }

    override fun onResume() {
        super.onResume()
        // Refresh status after returning from a share/preview sheet.
        if (screen == SCREEN_DOCUMENTS) {
            currentJob?.let { showDocuments(it) }
        }
    }

    override fun onDestroy() {
        stopListening()
        recognizer?.destroy()
        recognizer = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen != SCREEN_JOBS) {
            stopListening()
            showJobs()
        } else {
            super.onBackPressed()
        }
    }

    // ------------------------------------------------------------ UI helpers

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(color)
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    private fun text(
        value: String, sizeSp: Float, color: Int = INK, bold: Boolean = false,
        gravity: Int = Gravity.START
    ): TextView = TextView(this).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        this.gravity = gravity
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(0f, 1.15f)
    }

    private fun button(label: String, primary: Boolean = true, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 16f
            isAllCaps = false
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (primary) Color.WHITE else NAVY)
            background = if (primary) roundedBg(SKY, 14)
            else roundedBg(Color.WHITE, 14, Color.rgb(186, 230, 253))
            minHeight = dp(56)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
            setOnClickListener { onClick() }
        }

    private fun input(
        hint: String, value: String, multiLine: Boolean = false,
        numeric: Boolean = false, decimal: Boolean = false
    ): EditText = EditText(this).apply {
        this.hint = hint
        setText(value)
        textSize = 16f
        setTextColor(INK)
        setHintTextColor(MUTED)
        background = roundedBg(Color.WHITE, 12, Color.rgb(203, 213, 225))
        setPadding(dp(14), dp(12), dp(14), dp(12))
        if (multiLine) {
            minLines = 2
            gravity = Gravity.TOP or Gravity.START
        }
        if (numeric) {
            inputType = InputType.TYPE_CLASS_NUMBER or
                    if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundedBg(Color.WHITE, 16, Color.rgb(226, 232, 240))
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
    }

    private fun chip(label: String, bg: Int, fg: Int): TextView = TextView(this).apply {
        text = label
        textSize = 12.5f
        setTextColor(fg)
        setTypeface(typeface, Typeface.BOLD)
        background = roundedBg(bg, 999)
        setPadding(dp(12), dp(6), dp(12), dp(6))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    /** Navy header + scrollable body + bottom nav, like the approved sample. */
    private fun scaffold(
        title: String, subtitle: String, selectedNav: String,
        buildBody: (LinearLayout) -> Unit
    ) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(NAVY, Color.rgb(7, 89, 133))
            )
            setPadding(dp(20), dp(20), dp(20), dp(18))
        }
        header.addView(text(title, 24f, Color.WHITE, bold = true))
        if (subtitle.isNotEmpty()) {
            header.addView(text(subtitle, 14.5f, Color.rgb(205, 239, 253)).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }
        root.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(24))
        }
        buildBody(body)
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(body)
        }
        root.addView(scroll)
        root.addView(bottomNav(selectedNav))
        setContentView(root)
    }

    private fun bottomNav(selected: String): LinearLayout {
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(4), dp(8), dp(4), dp(10))
        }
        val items = listOf(
            SCREEN_JOBS to "🧰 Jobs",
            SCREEN_CLIENTS to "👥 Clients",
            SCREEN_RATES to "💲 My Rates",
            SCREEN_SETTINGS to "⚙ Settings"
        )
        for ((key, label) in items) {
            val item = TextView(this).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                setTextColor(if (key == selected) SKY else MUTED)
                if (key == selected) setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(4), dp(8), dp(4), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    if (key != screen) {
                        stopListening()
                        clientFilter = null
                        when (key) {
                            SCREEN_JOBS -> showJobs()
                            SCREEN_CLIENTS -> showClients()
                            SCREEN_RATES -> showRates()
                            else -> showSettings()
                        }
                    }
                }
            }
            nav.addView(item)
        }
        return nav
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------ Jobs

    private fun showJobs() {
        screen = SCREEN_JOBS
        val filter = clientFilter
        scaffold(
            "HVAC Voice Invoice & Reports",
            "Speak the job. Send the paperwork.",
            SCREEN_JOBS
        ) { body ->
            body.gravity = Gravity.CENTER_HORIZONTAL
            val chipText = when {
                store.testUnlocked -> "Pro unlocked (test build)"
                else -> "${store.freeRemaining()} of ${Store.FREE_PER_MONTH} free document sets left this month"
            }
            body.addView(chip(chipText, Color.rgb(220, 252, 231), Color.rgb(22, 101, 52)))

            val mic = Button(this).apply {
                text = "🎙"
                textSize = 54f
                setTextColor(Color.WHITE)
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(SKY, Color.rgb(34, 211, 238))
                ).apply { shape = GradientDrawable.OVAL }
                layoutParams = LinearLayout.LayoutParams(dp(140), dp(140)).apply {
                    topMargin = dp(26)
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                setOnClickListener { startRecordingFlow() }
            }
            body.addView(mic)
            body.addView(text("Record the job", 23f, INK, bold = true, gravity = Gravity.CENTER).apply {
                setPadding(0, dp(14), 0, 0)
            })
            body.addView(
                text(
                    "Customer, problem, repair, parts and prices — just say it " +
                            "like you would tell a helper. No account needed.",
                    15f, MUTED, gravity = Gravity.CENTER
                ).apply { setPadding(dp(8), dp(8), dp(8), 0) }
            )
            body.addView(button("⌨  Type instead", primary = false) { showTypeScreen("") })
            body.addView(button("▶  Try sample job", primary = false) {
                openConfirmFromTranscript(HvacParser.SAMPLE_TRANSCRIPT)
            })

            val jobs = store.jobs
                .filter { filter == null || it.customer.equals(filter, true) }
                .sortedByDescending { it.createdAt }
            body.addView(text(
                if (filter == null) "Recent jobs" else "Jobs for $filter",
                18f, INK, bold = true
            ).apply {
                setPadding(0, dp(22), 0, 0)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })
            if (filter != null) {
                body.addView(button("← All jobs", primary = false) {
                    clientFilter = null
                    showJobs()
                })
            }
            if (jobs.isEmpty()) {
                body.addView(text(
                    "No jobs yet. Tap the mic and speak your first job.",
                    15f, MUTED
                ).apply { setPadding(0, dp(10), 0, 0) })
            }
            for (job in jobs) {
                body.addView(jobCard(job))
            }
        }
    }

    private fun jobCard(job: Job): LinearLayout {
        val card = card()
        val topRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        topRow.addView(text(job.title(), 16.5f, INK, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val (chipBg, chipFg) = when (job.status) {
            Job.STATUS_PAID -> Color.rgb(220, 252, 231) to Color.rgb(22, 101, 52)
            Job.STATUS_SENT -> Color.rgb(224, 242, 254) to Color.rgb(3, 105, 161)
            else -> Color.rgb(241, 245, 249) to MUTED
        }
        topRow.addView(chip(job.status.lowercase(Locale.US).replaceFirstChar { it.uppercase() }, chipBg, chipFg))
        card.addView(topRow)
        card.addView(text(
            "${PdfMaker.dateText(job.createdAt)}  •  ${PdfMaker.money(job.total())}" +
                    if (job.documentsCreated) "  •  Estimate + Invoice + Report" else "  •  Draft, not counted",
            13.5f, MUTED
        ).apply { setPadding(0, dp(6), 0, 0) })
        card.setOnClickListener {
            currentJob = job
            spokenTotal = -1.0
            if (job.documentsCreated) showDocuments(job) else showConfirm(job)
        }
        if (!job.documentsCreated) {
            card.addView(button("Delete draft (never counts)", primary = false) {
                AlertDialog.Builder(this)
                    .setTitle("Delete this draft?")
                    .setMessage("Empty and deleted drafts never use your free documents.")
                    .setPositiveButton("Delete") { _, _ ->
                        store.jobs.remove(job)
                        store.save()
                        showJobs()
                    }
                    .setNegativeButton("Keep", null)
                    .show()
            })
        }
        return card
    }

    // ------------------------------------------------------------- Recording

    private fun startRecordingFlow() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            showRecording()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                showRecording()
            } else {
                toast("Mic permission is off. You can type the job instead.")
                showTypeScreen("")
            }
        }
    }

    private fun showRecording() {
        screen = SCREEN_RECORD
        accumulatedText = ""
        partialText = ""
        paused = false
        recordElapsedBeforePause = 0L
        waveBars.clear()

        scaffold("Listening…", "Speak naturally. HVAC words are understood.", SCREEN_JOBS) { body ->
            body.gravity = Gravity.CENTER_HORIZONTAL
            val wave = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(76)
                ).apply { topMargin = dp(10) }
            }
            val heights = intArrayOf(22, 44, 64, 36, 58, 28, 48, 20, 40)
            for (h in heights) {
                val bar = View(this).apply {
                    background = roundedBg(SKY, 99)
                    layoutParams = LinearLayout.LayoutParams(dp(7), dp(h)).apply {
                        leftMargin = dp(3)
                        rightMargin = dp(3)
                        gravity = Gravity.CENTER_VERTICAL
                    }
                }
                waveBars.add(bar)
                wave.addView(bar)
            }
            body.addView(wave)

            timerView = text("0:00", 26f, INK, bold = true, gravity = Gravity.CENTER)
            body.addView(timerView)
            recordStatusView = text(
                "Say the customer, problem, repair, parts and prices.",
                14.5f, MUTED, gravity = Gravity.CENTER
            ).apply { setPadding(dp(8), dp(6), dp(8), 0) }
            body.addView(recordStatusView)

            val transcriptCard = card()
            transcriptCard.addView(text("What you said", 14f, MUTED, bold = true))
            transcriptView = text("…", 16f, INK).apply { setPadding(0, dp(8), 0, 0) }
            transcriptCard.addView(transcriptView)
            body.addView(transcriptCard)

            body.addView(button("✓  Done — make my documents") { finishRecording() })
            pauseButton = button("⏸  Pause", primary = false) { togglePause() }
            body.addView(pauseButton)
            body.addView(button("⌨  Type instead", primary = false) {
                stopListening()
                showTypeScreen(fullTranscript())
            })
            body.addView(button("✕  Cancel", primary = false) {
                stopListening()
                showJobs()
            })
        }
        startListening()
        handler.post(timerRunnable)
    }

    private val timerRunnable = object : Runnable {
        override fun run() {
            if (screen != SCREEN_RECORD) return
            val elapsed = recordElapsedBeforePause +
                    if (paused || recordStartedAt == 0L) 0L
                    else System.currentTimeMillis() - recordStartedAt
            val seconds = (elapsed / 1000).toInt()
            timerView?.text = String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
            handler.postDelayed(this, 500)
        }
    }

    private fun fullTranscript(): String =
        (accumulatedText + " " + partialText).trim().replace(Regex("\\s+"), " ")

    private fun updateTranscriptView() {
        val shown = fullTranscript()
        transcriptView?.text = if (shown.isEmpty()) "…" else shown
    }

    private fun togglePause() {
        if (paused) {
            paused = false
            pauseButton?.text = "⏸  Pause"
            recordStatusView?.text = "Listening again…"
            startListening()
        } else {
            paused = true
            if (recordStartedAt != 0L) {
                recordElapsedBeforePause += System.currentTimeMillis() - recordStartedAt
                recordStartedAt = 0L
            }
            listeningWanted = false
            recognizer?.stopListening()
            pauseButton?.text = "▶  Resume"
            recordStatusView?.text = "Paused. Tap Resume to keep talking."
        }
    }

    private fun finishRecording() {
        val transcript = fullTranscript()
        stopListening()
        if (transcript.isBlank()) {
            toast("Nothing was heard yet. Speak again, or type the job.")
            showTypeScreen("")
            return
        }
        openConfirmFromTranscript(transcript)
    }

    private fun stopListening() {
        listeningWanted = false
        try {
            recognizer?.cancel()
        } catch (e: Exception) {
            // Recognizer may already be stopped; nothing to clean up.
        }
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            recordStatusView?.text =
                "Speech recognition is not available on this phone. Tap Type instead."
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(recognitionListener)
        }
        listeningWanted = true
        recordStartedAt = System.currentTimeMillis()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            recordStatusView?.text = "Mic could not start. Tap Type instead."
        }
    }

    private fun restartListeningSoon() {
        handler.postDelayed({
            if (listeningWanted && !paused && screen == SCREEN_RECORD) {
                startListening()
            }
        }, 350)
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            recordStatusView?.text = "Listening… speak now."
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            val level = ((rmsdB + 2f) / 12f).coerceIn(0.15f, 1f)
            waveBars.forEachIndexed { index, bar ->
                val base = intArrayOf(22, 44, 64, 36, 58, 28, 48, 20, 40)[index]
                val params = bar.layoutParams
                params.height = dp(maxOf(10, (base * level).toInt()))
                bar.layoutParams = params
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
            if (!listeningWanted || paused) return
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> restartListeningSoon()
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    listeningWanted = false
                    recordStatusView?.text = "Mic permission is off. Tap Type instead."
                }
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    listeningWanted = false
                    recordStatusView?.text =
                        "Speech needs internet on this phone and it failed. " +
                                "Check connection, or tap Type instead."
                }
                else -> restartListeningSoon()
            }
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = matches?.firstOrNull()?.trim().orEmpty()
            if (best.isNotEmpty()) {
                accumulatedText = (accumulatedText + " " + best).trim()
            }
            partialText = ""
            updateTranscriptView()
            if (listeningWanted && !paused) {
                restartListeningSoon()
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            partialText = matches?.firstOrNull()?.trim().orEmpty()
            updateTranscriptView()
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    // ------------------------------------------------------------ Type entry

    private fun showTypeScreen(prefill: String) {
        screen = SCREEN_TYPE
        scaffold("Type the job", "Same words you would say out loud.", SCREEN_JOBS) { body ->
            body.addView(text(
                "Example: Customer is Mrs. Johnson. Her air conditioner was not cooling. " +
                        "I replaced the capacitor and cleaned the condenser coil. " +
                        "Service call is 89 dollars, capacitor is 145 dollars, " +
                        "coil cleaning is 75 dollars, and labor is 120 dollars.",
                14.5f, MUTED
            ))
            val typeInput = input("Type the job here…", prefill, multiLine = true).apply {
                minLines = 7
                gravity = Gravity.TOP or Gravity.START
            }
            body.addView(typeInput)
            body.addView(button("✓  Make my documents") {
                val transcript = typeInput.text.toString().trim()
                if (transcript.isBlank()) {
                    toast("Type the job first, or tap Try sample job.")
                } else {
                    openConfirmFromTranscript(transcript)
                }
            })
            body.addView(button("▶  Fill sample job", primary = false) {
                typeInput.setText(HvacParser.SAMPLE_TRANSCRIPT)
            })
            body.addView(button("← Back", primary = false) { showJobs() })
        }
    }

    // --------------------------------------------------------------- Confirm

    private fun openConfirmFromTranscript(transcript: String) {
        val parsed = HvacParser.parse(transcript, store.rates)
        spokenTotal = parsed.spokenTotal
        val job = Job(
            id = System.currentTimeMillis(),
            createdAt = System.currentTimeMillis(),
            customer = parsed.customer,
            problem = parsed.problem,
            workSummary = parsed.workSummary,
            reportNotes = parsed.reportNotes,
            paymentTerms = parsed.paymentTerms.ifBlank { store.settings.paymentTerms },
            transcript = transcript,
            items = parsed.items.map { LineItem(it.name, it.price, it.fromRates) }.toMutableList(),
            taxRatePercent = store.settings.defaultTaxRatePercent
        )
        if (job.items.isEmpty()) {
            job.items.add(LineItem("Service call", store.rates["Service call"] ?: 0.0, true))
        }
        // Save as a draft right away so nothing is lost. Drafts never count
        // against the free documents (the SayQuote trap).
        store.jobs.add(job)
        store.save()
        currentJob = job
        showConfirm(job)
    }

    private fun showConfirm(job: Job) {
        screen = SCREEN_CONFIRM
        currentJob = job
        itemNameInputs.clear()
        itemPriceInputs.clear()
        scaffold("Check & confirm", "Nothing is sent until you approve this.", SCREEN_JOBS) { body ->
            if (spokenTotal >= 0 && kotlin.math.abs(spokenTotal - job.subtotal()) > 0.51) {
                val warn = card().apply {
                    background = roundedBg(Color.rgb(255, 247, 237), 16, Color.rgb(254, 215, 170))
                }
                warn.addView(text("⚠ Check the total", 16f, Color.rgb(154, 52, 18), bold = true))
                warn.addView(text(
                    "You said total ${PdfMaker.money(spokenTotal)}, but the items add up to " +
                            "${PdfMaker.money(job.subtotal())} before tax. Fix any wrong price below.",
                    14.5f, INK
                ).apply { setPadding(0, dp(6), 0, 0) })
                body.addView(warn)
            }

            body.addView(text("Customer", 15f, MUTED, bold = true).apply {
                setPadding(0, dp(14), 0, 0)
            })
            customerInput = input("Customer name", job.customer)
            body.addView(customerInput)
            if (job.customer.isNotBlank()) {
                body.addView(chip("Client saved automatically",
                    Color.rgb(220, 252, 231), Color.rgb(22, 101, 52)).apply {
                    val params = layoutParams as LinearLayout.LayoutParams
                    params.topMargin = dp(8)
                })
            }

            body.addView(text("Problem found", 15f, MUTED, bold = true).apply {
                setPadding(0, dp(16), 0, 0)
            })
            problemInput = input("What was wrong?", job.problem, multiLine = true)
            body.addView(problemInput)

            body.addView(text("Work completed", 15f, MUTED, bold = true).apply {
                setPadding(0, dp(16), 0, 0)
            })
            workInput = input("What did you do?", job.workSummary, multiLine = true)
            body.addView(workInput)

            body.addView(text("Items & prices", 17f, INK, bold = true).apply {
                setPadding(0, dp(20), 0, 0)
            })
            job.items.forEachIndexed { index, item ->
                body.addView(itemRow(job, index, item))
            }
            body.addView(button("＋  Add item", primary = false) {
                readConfirmFields(job)
                job.items.add(LineItem("", 0.0, false))
                store.save()
                showConfirm(job)
            })

            body.addView(text("Tax rate % (0 = no tax)", 15f, MUTED, bold = true).apply {
                setPadding(0, dp(16), 0, 0)
            })
            taxInput = input("0", trimNumber(job.taxRatePercent), numeric = true, decimal = true)
            body.addView(taxInput)

            val totalsCard = card()
            totalsView = text("", 17f, INK, bold = true)
            totalsCard.addView(totalsView)
            body.addView(totalsCard)
            updateTotalsView(job)

            body.addView(text("Service report notes", 15f, MUTED, bold = true).apply {
                setPadding(0, dp(16), 0, 0)
            })
            body.addView(text(
                "Checks, readings and recommendations. These go on the service " +
                        "report and never block your bill.",
                13.5f, MUTED
            ))
            notesInput = input("Checked… readings… recommendations…", job.reportNotes, multiLine = true)
            body.addView(notesInput)

            body.addView(button("✓  Create Estimate + Invoice + Report") {
                readConfirmFields(job)
                store.save()
                createDocuments(job)
            })
            body.addView(button("Save draft (does not count)", primary = false) {
                readConfirmFields(job)
                store.save()
                toast("Draft saved. It does not use a free document.")
                showJobs()
            })
            body.addView(button("← Back to jobs", primary = false) {
                readConfirmFields(job)
                store.save()
                showJobs()
            })
        }
        // Live totals while prices/tax are edited.
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                readConfirmFields(job, save = false)
                updateTotalsView(job)
            }
        }
        itemPriceInputs.forEach { it.addTextChangedListener(watcher) }
        taxInput?.addTextChangedListener(watcher)
    }

    private fun itemRow(job: Job, index: Int, item: LineItem): LinearLayout {
        val rowCard = card()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val nameInput = input("Item name", item.name).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { topMargin = 0 }
        }
        val priceInput = input("0.00", trimNumber(item.price), numeric = true, decimal = true).apply {
            layoutParams = LinearLayout.LayoutParams(dp(118), ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = 0; leftMargin = dp(10) }
        }
        itemNameInputs.add(nameInput)
        itemPriceInputs.add(priceInput)
        row.addView(nameInput)
        row.addView(priceInput)
        rowCard.addView(row)
        val under = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        if (item.fromRates) {
            under.addView(chip("Price from My Rates — tap to change",
                Color.rgb(224, 242, 254), Color.rgb(3, 105, 161)))
        }
        under.addView(text("   Remove", 14f, Color.rgb(185, 28, 28), bold = true).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                readConfirmFields(job)
                if (index in job.items.indices) job.items.removeAt(index)
                store.save()
                showConfirm(job)
            }
        })
        rowCard.addView(under)
        return rowCard
    }

    private fun readConfirmFields(job: Job, save: Boolean = true) {
        customerInput?.let { job.customer = it.text.toString().trim() }
        problemInput?.let { job.problem = it.text.toString().trim() }
        workInput?.let { job.workSummary = it.text.toString().trim() }
        notesInput?.let { job.reportNotes = it.text.toString().trim() }
        taxInput?.let { job.taxRatePercent = it.text.toString().toDoubleOrNull() ?: 0.0 }
        val count = minOf(job.items.size, itemNameInputs.size)
        for (i in 0 until count) {
            job.items[i].name = itemNameInputs[i].text.toString().trim()
            job.items[i].price = itemPriceInputs[i].text.toString().toDoubleOrNull() ?: 0.0
        }
        if (save) store.save()
    }

    private fun updateTotalsView(job: Job) {
        val taxLine = if (job.taxRatePercent > 0)
            "\nTax (${trimNumber(job.taxRatePercent)}%):  ${PdfMaker.money(job.taxAmount())}"
        else ""
        totalsView?.text = "Subtotal:  ${PdfMaker.money(job.subtotal())}$taxLine\n" +
                "Total${if (job.taxRatePercent > 0) "" else " before tax"}:  ${PdfMaker.money(job.total())}"
    }

    private fun createDocuments(job: Job) {
        if (job.customer.isBlank()) {
            toast("Add the customer name first.")
            return
        }
        job.items.removeAll { it.name.isBlank() }
        if (job.items.isEmpty()) {
            toast("Add at least one item with a price.")
            showConfirm(job)
            return
        }
        if (!job.documentsCreated && !store.canCreateDocuments()) {
            showPro(job)
            return
        }
        try {
            val (estimate, invoice, report) = PdfMaker.createAll(this, job, store.settings)
            job.estimatePath = estimate.absolutePath
            job.invoicePath = invoice.absolutePath
            job.reportPath = report.absolutePath
            if (!job.documentsCreated) {
                job.documentsCreated = true
                store.countDocumentSet()
            }
            store.save()
            showDocuments(job)
        } catch (e: Exception) {
            toast("PDF could not be created: ${e.message}")
        }
    }

    // -------------------------------------------------------------- Documents

    private fun showDocuments(job: Job) {
        screen = SCREEN_DOCUMENTS
        currentJob = job
        scaffold(
            "Ready to send",
            "${job.customer}  •  ${PdfMaker.money(job.total())}  •  " +
                    job.paymentTerms.ifBlank { store.settings.paymentTerms },
            SCREEN_JOBS
        ) { body ->
            body.addView(chip(
                "Status: ${job.status.lowercase(Locale.US).replaceFirstChar { it.uppercase() }}",
                Color.rgb(224, 242, 254), Color.rgb(3, 105, 161)
            ))
            body.addView(documentCard("🧾", "Invoice PDF",
                "With payment details", job.invoicePath, job))
            body.addView(documentCard("📋", "Estimate PDF",
                "For approval before work", job.estimatePath, job))
            body.addView(documentCard("🔧", "Service Report PDF",
                "What was found, fixed and checked", job.reportPath, job))

            body.addView(button("📩  Send invoice by text / email / WhatsApp") {
                sharePdf(File(job.invoicePath), "Invoice for ${job.customer}", job)
            })
            if (job.status != Job.STATUS_PAID) {
                body.addView(button("✓  Mark as paid") {
                    job.status = Job.STATUS_PAID
                    store.save()
                    toast("Marked as paid.")
                    showDocuments(job)
                })
            } else {
                body.addView(button("Mark as sent (not paid yet)", primary = false) {
                    job.status = Job.STATUS_SENT
                    store.save()
                    showDocuments(job)
                })
            }
            body.addView(button("✎  Edit job (re-creating PDFs is free)", primary = false) {
                spokenTotal = -1.0
                showConfirm(job)
            })
            body.addView(button("← Back to jobs", primary = false) { showJobs() })
        }
    }

    private fun documentCard(
        icon: String, title: String, subtitle: String, path: String, job: Job
    ): LinearLayout {
        val card = card()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(text(icon, 26f).apply {
            background = roundedBg(Color.rgb(224, 242, 254), 12)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        })
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        labels.addView(text(title, 17f, INK, bold = true))
        labels.addView(text(subtitle, 13.5f, MUTED))
        row.addView(labels)
        card.addView(row)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button("Preview", primary = false) { previewPdf(File(path)) }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { topMargin = dp(12); rightMargin = dp(6) }
        })
        actions.addView(button("Share") {
            sharePdf(File(path), "$title for ${job.customer}", job)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { topMargin = dp(12); leftMargin = dp(6) }
        })
        card.addView(actions)
        return card
    }

    private fun previewPdf(file: File) {
        if (!file.exists()) {
            toast("PDF file is missing. Edit the job and create documents again.")
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(PdfProvider.uriFor(file), "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            toast("No PDF viewer found on this phone. Use Share instead.")
        }
    }

    private fun sharePdf(file: File, subject: String, job: Job) {
        if (!file.exists()) {
            toast("PDF file is missing. Edit the job and create documents again.")
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, PdfProvider.uriFor(file))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(
                Intent.EXTRA_TEXT,
                "Hi ${job.customer}, here is your document from " +
                        "${store.settings.businessName}. Total: ${PdfMaker.money(job.total())}. " +
                        job.paymentTerms.ifBlank { store.settings.paymentTerms } + "."
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(Intent.createChooser(intent, "Send PDF"))
            if (job.status == Job.STATUS_DRAFT) {
                job.status = Job.STATUS_SENT
                store.save()
            }
        } catch (e: Exception) {
            toast("No app found to send the PDF.")
        }
    }

    // ---------------------------------------------------------------- Clients

    private fun showClients() {
        screen = SCREEN_CLIENTS
        scaffold("Clients", "Saved automatically from your jobs.", SCREEN_CLIENTS) { body ->
            val clients = store.clients()
            if (clients.isEmpty()) {
                body.addView(text(
                    "No clients yet. Speak a job with the customer name and " +
                            "the client is saved automatically.",
                    15.5f, MUTED
                ).apply { setPadding(0, dp(12), 0, 0) })
            }
            for (client in clients) {
                val clientJobs = store.jobs.filter { it.customer.equals(client, true) }
                val paidTotal = clientJobs.filter { it.status == Job.STATUS_PAID }
                    .sumOf { it.total() }
                val card = card()
                card.addView(text(client, 17f, INK, bold = true))
                card.addView(text(
                    "${clientJobs.size} job(s)" +
                            if (paidTotal > 0) "  •  ${PdfMaker.money(paidTotal)} paid" else "",
                    13.5f, MUTED
                ).apply { setPadding(0, dp(6), 0, 0) })
                card.setOnClickListener {
                    clientFilter = client
                    showJobs()
                }
                body.addView(card)
            }
        }
    }

    // ------------------------------------------------------------------ Rates

    private fun showRates() {
        screen = SCREEN_RATES
        scaffold("My Rates", "Your HVAC price book, saved on this phone.", SCREEN_RATES) { body ->
            body.addView(text(
                "When you speak an item without a price, the app fills it from " +
                        "here and marks it “from My Rates” so you can change it " +
                        "before sending.",
                14.5f, MUTED
            ))
            val rateInputs = LinkedHashMap<String, EditText>()
            for ((name, price) in store.rates) {
                val card = card()
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(text(name, 15.5f, INK, bold = true).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                val priceInput = input("0.00", trimNumber(price), numeric = true, decimal = true).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(118), ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = 0; leftMargin = dp(10) }
                }
                rateInputs[name] = priceInput
                row.addView(priceInput)
                card.addView(row)
                body.addView(card)
            }
            body.addView(button("✓  Save my rates") {
                for ((name, priceInput) in rateInputs) {
                    store.rates[name] = priceInput.text.toString().toDoubleOrNull() ?: 0.0
                }
                store.save()
                toast("Rates saved.")
                showJobs()
            })
        }
    }

    // --------------------------------------------------------------- Settings

    private fun showSettings() {
        screen = SCREEN_SETTINGS
        val settings = store.settings
        scaffold("Settings", "Business details shown on your PDFs.", SCREEN_SETTINGS) { body ->
            fun labelled(label: String, field: EditText) {
                body.addView(text(label, 15f, MUTED, bold = true).apply {
                    setPadding(0, dp(16), 0, 0)
                })
                body.addView(field)
            }
            val businessInput = input("Business name", settings.businessName)
            val phoneInput = input("Phone", settings.phone)
            val emailInput = input("Email", settings.email)
            val addressInput = input("Address", settings.address)
            val taxInput = input("0", trimNumber(settings.defaultTaxRatePercent),
                numeric = true, decimal = true)
            val paymentInput = input("Cash, check, Zelle…", settings.paymentDetails, multiLine = true)
            val termsInput = input("Due on completion", settings.paymentTerms)

            labelled("Business name", businessInput)
            labelled("Phone", phoneInput)
            labelled("Email", emailInput)
            labelled("Address", addressInput)
            labelled("Default tax rate % (0 = no tax)", taxInput)
            labelled("Payment details (shown on invoice)", paymentInput)
            labelled("Payment terms", termsInput)

            body.addView(button("✓  Save settings") {
                settings.businessName = businessInput.text.toString().trim()
                    .ifBlank { "Your HVAC Company" }
                settings.phone = phoneInput.text.toString().trim()
                settings.email = emailInput.text.toString().trim()
                settings.address = addressInput.text.toString().trim()
                settings.defaultTaxRatePercent =
                    taxInput.text.toString().toDoubleOrNull() ?: 0.0
                settings.paymentDetails = paymentInput.text.toString().trim()
                settings.paymentTerms = termsInput.text.toString().trim()
                    .ifBlank { "Due on completion" }
                store.save()
                toast("Settings saved.")
                showJobs()
            })

            val planCard = card()
            planCard.addView(text("Your plan", 16f, INK, bold = true))
            planCard.addView(text(
                when {
                    store.testUnlocked ->
                        "Pro unlocked for testing (test build, no payment taken)."
                    else ->
                        "Free: ${store.freeRemaining()} of ${Store.FREE_PER_MONTH} document " +
                                "sets left this month. Empty and deleted drafts never count. " +
                                "Pro is $19.99/month or $149/year."
                },
                14.5f, MUTED
            ).apply { setPadding(0, dp(6), 0, 0) })
            body.addView(planCard)
            body.addView(text(
                "HVAC Voice Invoice & Reports v1.0 (test build). " +
                        "Everything is stored on this phone. No account.",
                13f, MUTED
            ).apply { setPadding(0, dp(18), 0, 0) })
        }
    }

    // -------------------------------------------------------------------- Pro

    private fun showPro(job: Job?) {
        screen = SCREEN_PRO
        scaffold("Go Pro", "First ${Store.FREE_PER_MONTH} document sets free every month.", SCREEN_JOBS) { body ->
            body.gravity = Gravity.CENTER_HORIZONTAL
            body.addView(text("⭐", 52f, gravity = Gravity.CENTER).apply {
                setPadding(0, dp(18), 0, 0)
            })
            body.addView(text(
                "You used your ${Store.FREE_PER_MONTH} free document sets this month.",
                18f, INK, bold = true, gravity = Gravity.CENTER
            ).apply { setPadding(dp(8), dp(12), dp(8), 0) })
            body.addView(text(
                "Pro gives unlimited Estimate + Invoice + Service Report PDFs, " +
                        "made by voice, only for HVAC.",
                15f, MUTED, gravity = Gravity.CENTER
            ).apply { setPadding(dp(8), dp(10), dp(8), 0) })

            val monthly = card()
            monthly.addView(text("$19.99 / month", 22f, INK, bold = true, gravity = Gravity.CENTER))
            monthly.addView(text("Cancel anytime", 13.5f, MUTED, gravity = Gravity.CENTER))
            body.addView(monthly)
            val yearly = card()
            yearly.addView(text("$149 / year", 22f, INK, bold = true, gravity = Gravity.CENTER))
            yearly.addView(text("Best value — about $12.42/month", 13.5f, MUTED,
                gravity = Gravity.CENTER))
            body.addView(yearly)

            body.addView(text(
                "Test build: real payment is not connected yet, so testing " +
                        "is never blocked.",
                13.5f, MUTED, gravity = Gravity.CENTER
            ).apply { setPadding(dp(8), dp(16), dp(8), 0) })
            body.addView(button("🔓  Test build: unlock Pro for testing (no payment)") {
                store.testUnlocked = true
                store.save()
                toast("Pro unlocked for testing.")
                if (job != null) createDocuments(job) else showJobs()
            })
            body.addView(button("← Back", primary = false) {
                if (job != null) showConfirm(job) else showJobs()
            })
        }
    }

    // ------------------------------------------------------------------ utils

    private fun trimNumber(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString()
        else String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')

    companion object {
        private const val REQ_MIC = 1001
        private const val SCREEN_JOBS = "jobs"
        private const val SCREEN_CLIENTS = "clients"
        private const val SCREEN_RATES = "rates"
        private const val SCREEN_SETTINGS = "settings"
        private const val SCREEN_RECORD = "record"
        private const val SCREEN_TYPE = "type"
        private const val SCREEN_CONFIRM = "confirm"
        private const val SCREEN_DOCUMENTS = "documents"
        private const val SCREEN_PRO = "pro"

        private val NAVY = Color.rgb(11, 42, 68)
        private val SKY = Color.rgb(2, 132, 199)
        private val INK = Color.rgb(18, 35, 52)
        private val MUTED = Color.rgb(100, 116, 139)
        private val BG = Color.rgb(247, 250, 252)
    }
}
