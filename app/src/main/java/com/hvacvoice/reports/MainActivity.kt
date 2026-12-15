package com.hvacvoice.reports

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.Locale

/**
 * HVAC Voice Invoice & Reports — v2 test build.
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
    private var userStopped = true
    private var paused = false
    private var sessionActive = false
    private var restartPending = false
    private var consecutiveErrors = 0
    private var instantFailures = 0
    private var sessionStartedAt = 0L
    private var lowRmsSince = 0L
    private var closeHintShown = false
    private val mutedStreams = mutableSetOf<Int>()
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
    private var stickyTotalsView: TextView? = null
    private val previewBitmaps = mutableListOf<Bitmap>()
    private val itemNameInputs = mutableListOf<EditText>()
    private val itemPriceInputs = mutableListOf<EditText>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        applyPalette()
        showJobs()
    }

    override fun onResume() {
        super.onResume()
        if (screen == SCREEN_RECORD && listeningWanted && !paused && !userStopped) {
            muteRecognizerBeeps()
        }
        // Refresh status after returning from a share/preview sheet.
        if (screen == SCREEN_DOCUMENTS) {
            currentJob?.let { showDocuments(it) }
        }
    }

    override fun onPause() {
        // Never leave the phone muted if the user leaves the app.
        restoreRecognizerBeeps()
        super.onPause()
    }

    override fun onDestroy() {
        stopListening()
        recyclePreviewBitmaps()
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

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_LOGO && resultCode == RESULT_OK) {
            val uri = data?.data
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: Exception) {
                    // Permission may already be held; the URI still works now.
                }
                store.settings.logoUri = uri.toString()
                store.save()
                toast("Logo saved. It will appear on your PDFs.")
            }
            showSettings()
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
            setTextColor(if (primary) Color.WHITE else if (isDark()) SKY else NAVY)
            background = if (primary) roundedBg(SKY, 14)
            else roundedBg(CARD, 14, Color.rgb(186, 230, 253))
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
        background = roundedBg(CARD, 12, BORDER)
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
        background = roundedBg(CARD, 16, BORDER)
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
        stickyBottom: View? = null,
        themeToggle: Boolean = false,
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
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(text(title, 24f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (themeToggle) {
            titleRow.addView(TextView(this).apply {
                text = if (isDark()) "☀ Light" else "🌙 Dark"
                textSize = 13f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                background = roundedBg(Color.rgb(7, 89, 133), 999,
                    Color.rgb(56, 189, 248))
                setPadding(dp(14), dp(8), dp(14), dp(8))
                setOnClickListener { toggleDarkMode() }
            })
        }
        header.addView(titleRow)
        if (subtitle.isNotEmpty()) {
            header.addView(text(subtitle, 14.5f, Color.rgb(205, 239, 253)).apply {
                setPadding(0, dp(4), 0, 0)
            })
        }
        root.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(18), dp(16), dp(18), dp(24))
        }
        buildBody(body)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(body)
        }
        root.addView(scroll)
        if (stickyBottom != null) root.addView(stickyBottom)
        root.addView(bottomNav(selectedNav))
        setContentView(root)
    }

    /**
     * Polished bottom navigation: icon above a single-line label, the
     * selected tab sits on a light-sky pill, subtle divider on top.
     * Same on every screen; comfortable 64dp touch targets.
     */
    private fun bottomNav(selected: String): LinearLayout {
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(CARD)
            elevation = dp(8).toFloat()
        }
        wrapper.addView(View(this).apply {
            setBackgroundColor(BORDER)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
            )
        })
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(CARD)
            setPadding(dp(10), dp(8), dp(10), dp(10))
        }
        val items = listOf(
            Triple(SCREEN_JOBS, "🧰", "Jobs"),
            Triple(SCREEN_CLIENTS, "👥", "Clients"),
            Triple(SCREEN_RATES, "💲", "My Rates"),
            Triple(SCREEN_SETTINGS, "⚙", "Settings")
        )
        for ((key, icon, label) in items) {
            val isSelected = key == selected
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(56)
                setPadding(dp(4), dp(6), dp(4), dp(6))
                if (isSelected) {
                    background = roundedBg(
                        if (isDark()) Color.rgb(12, 74, 110)
                        else Color.rgb(224, 242, 254), 999)
                }
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply { leftMargin = dp(3); rightMargin = dp(3) }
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
            item.addView(TextView(this).apply {
                text = icon
                textSize = 20f
                gravity = Gravity.CENTER
                includeFontPadding = false
            })
            item.addView(TextView(this).apply {
                text = label
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                gravity = Gravity.CENTER
                setTextColor(if (isSelected) (if (isDark()) Color.WHITE else NAVY) else MUTED)
                if (isSelected) setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(3), 0, 0)
            })
            nav.addView(item)
        }
        wrapper.addView(nav)
        return wrapper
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
            SCREEN_JOBS, themeToggle = true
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
            body.addView(button("▶  Try sample job (free, never counts)", primary = false) {
                openSampleJob()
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
            Job.STATUS_SENT, Job.STATUS_READY ->
                Color.rgb(224, 242, 254) to Color.rgb(3, 105, 161)
            else -> (if (isDark()) Color.rgb(30, 58, 88) else Color.rgb(241, 245, 249)) to MUTED
        }
        topRow.addView(chip(job.status.lowercase(Locale.US).replaceFirstChar { it.uppercase() }, chipBg, chipFg))
        card.addView(topRow)
        card.addView(text(
            "${PdfMaker.dateText(job.createdAt)}  •  ${PdfMaker.money(job.total())}" +
                    (if (job.isSample) "  •  Sample" else "") +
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
        userStopped = false
        consecutiveErrors = 0
        instantFailures = 0
        recordStartedAt = 0L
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

    private fun fullTranscript(): String = mergeTexts(accumulatedText, partialText)

    /**
     * Join two transcript pieces without losing or doubling words.
     * A restarted session often re-hears the last words of the previous
     * one, so the longest word overlap between the end of [base] and
     * the start of [addition] is kept only once.
     */
    private fun mergeTexts(base: String, addition: String): String {
        val left = base.trim().replace(Regex("\\s+"), " ")
        val right = addition.trim().replace(Regex("\\s+"), " ")
        if (right.isEmpty()) return left
        if (left.isEmpty()) return right
        if (left.equals(right, ignoreCase = true)) return left
        if (right.startsWith(left, ignoreCase = true)) return right
        val leftWords = left.split(" ")
        val rightWords = right.split(" ")
        fun norm(word: String): String =
            word.lowercase(Locale.US).trim('.', ',', '!', '?', ';', ':')
        val maxOverlap = minOf(leftWords.size, rightWords.size)
        for (k in maxOverlap downTo 1) {
            val tail = leftWords.takeLast(k).map { norm(it) }
            val head = rightWords.take(k).map { norm(it) }
            if (tail == head) {
                val rest = rightWords.drop(k)
                return if (rest.isEmpty()) left
                else left + " " + rest.joinToString(" ")
            }
        }
        return left + " " + right
    }

    /** Keep the best partial words before a session ends/restarts. */
    private fun commitPartial() {
        if (partialText.isNotBlank()) {
            accumulatedText = mergeTexts(accumulatedText, partialText)
            partialText = ""
            updateTranscriptView()
        }
    }

    /**
     * The Google recognizer beeps on every session start, and sessions
     * restart every ~10 seconds, so the user heard the mic turn off/on.
     * Mute the streams that beep plays on while recording; restore the
     * exact previous state on Done/Cancel/Pause/onPause/onDestroy.
     * Streams already muted by the user are left untouched.
     */
    private fun muteRecognizerBeeps() {
        try {
            val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return
            for (stream in intArrayOf(
                AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_MUSIC
            )) {
                if (!audio.isStreamMute(stream)) {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                    mutedStreams.add(stream)
                }
            }
        } catch (e: Exception) {
            // Beep muting is best-effort; recording must still work.
        }
    }

    private fun restoreRecognizerBeeps() {
        if (mutedStreams.isEmpty()) return
        try {
            val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audio != null) {
                for (stream in mutedStreams) {
                    audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                }
            }
        } catch (e: Exception) {
            // Nothing else we can do; do not crash on exit paths.
        }
        mutedStreams.clear()
    }

    private fun updateTranscriptView() {
        val shown = fullTranscript()
        transcriptView?.text = if (shown.isEmpty()) "…" else shown
    }

    private fun togglePause() {
        if (paused) {
            paused = false
            userStopped = false
            pauseButton?.text = "⏸  Pause"
            recordStatusView?.text = "Listening… speak now. Tap Done when finished."
            recordStartedAt = System.currentTimeMillis()
            startListening()
        } else {
            paused = true
            if (recordStartedAt != 0L) {
                recordElapsedBeforePause += System.currentTimeMillis() - recordStartedAt
                recordStartedAt = 0L
            }
            commitPartial()
            listeningWanted = false
            sessionActive = false
            restoreRecognizerBeeps()
            try {
                recognizer?.stopListening()
            } catch (e: Exception) {
                // Already stopped.
            }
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
        restoreRecognizerBeeps()
        userStopped = true
        listeningWanted = false
        sessionActive = false
        restartPending = false
        try {
            recognizer?.cancel()
        } catch (e: Exception) {
            // Recognizer may already be stopped; nothing to clean up.
        }
    }

    /**
     * Continuous listening until the user taps Done/Pause/Cancel.
     *
     * v1 bug: the recognizer session ended after 3-5 seconds (short
     * silence timeout, no silence extras) and the restart then hit
     * ERROR_RECOGNIZER_BUSY because the old session was still alive,
     * so listening died. v2: long silence extras, a guarded single
     * pending restart, cancel-before-start, and destroy+recreate when
     * the recognizer is busy/stuck. v3: the Google service still ends
     * sessions itself every ~10s and ignores the silence extras, so
     * restarts are made seamless instead: beep streams muted, status
     * and timer continuous, partial words committed with overlap
     * dedupe, restart in ~150ms. Listening ends only on Done.
     */
    private fun startListening() {
        if (userStopped || paused || screen != SCREEN_RECORD) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            listeningWanted = false
            recordStatusView?.text =
                "Speech recognition is not available on this phone. Tap Type instead."
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer?.setRecognitionListener(recognitionListener)
        }
        listeningWanted = true
        muteRecognizerBeeps()
        sessionStartedAt = System.currentTimeMillis()
        if (recordStartedAt == 0L) recordStartedAt = System.currentTimeMillis()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-US")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // 5 alternatives: best-match scoring picks the most HVAC-plausible
            // one instead of blindly trusting the first guess.
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            // Online model is far more accurate than the offline one; the
            // network-error path already falls back to Type instead.
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            // Android 13+: bias recognition toward HVAC vocabulary, the
            // user's own My Rates items and known client names, so trade
            // words ("capacitor", "refrigerant") beat sound-alike guesses.
            if (Build.VERSION.SDK_INT >= 33) {
                putStringArrayListExtra(
                    RecognizerIntent.EXTRA_BIASING_STRINGS,
                    ArrayList(hvacBiasingStrings())
                )
                putExtra(RecognizerIntent.EXTRA_ENABLE_BIASING_DEVICE_CONTEXT, true)
            }
            // Do not cut the user off mid-job: tolerate long pauses
            // between sentences. The session only ends on Done.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 15000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 15000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 60000L)
        }
        try {
            // Cancel a half-dead previous session first, otherwise
            // startListening fails with ERROR_RECOGNIZER_BUSY. Only when
            // a session was active, so no spurious error kills the new one.
            if (sessionActive) recognizer?.cancel()
            sessionActive = true
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            sessionActive = false
            scheduleRestart(600, recreate = true)
        }
    }

    /** HVAC vocabulary the recognizer should prefer (API 33+ biasing). */
    private fun hvacBiasingStrings(): List<String> {
        val words = mutableListOf(
            "HVAC", "service call", "diagnostic fee", "trip charge",
            "capacitor", "condenser coil", "evaporator coil", "coil cleaning",
            "refrigerant", "refrigerant recharge", "freon", "contactor",
            "compressor", "blower motor", "condenser fan motor", "fan motor",
            "igniter", "flame sensor", "thermostat", "furnace",
            "air conditioner", "heat pump", "tune-up", "maintenance",
            "filter replacement", "drain cleaning", "condensate pump",
            "control board", "transformer", "hard start kit",
            "surge protector", "float switch", "pressure switch",
            "defrost board", "reversing valve", "expansion valve",
            "duct cleaning", "disconnect", "breaker", "labor",
            "not cooling", "not heating", "no heat", "freezing up",
            "replaced", "cleaned", "checked", "dollars", "total before tax",
            "due on completion", "customer is", "Mrs.", "Mr.", "Ms.", "Dr."
        )
        // The user's own price-book items and known clients, so custom
        // items and repeat customer names are heard correctly too.
        words.addAll(store.rates.keys)
        words.addAll(store.clients())
        return words.distinct()
    }

    private val hvacKeywords = listOf(
        "service call", "diagnostic", "capacitor", "condenser", "evaporator",
        "coil", "refrigerant", "freon", "contactor", "compressor", "blower",
        "fan motor", "igniter", "ignitor", "flame sensor", "thermostat",
        "furnace", "air conditioner", "heat pump", "tune-up", "tune up",
        "filter", "drain", "condensate", "control board", "transformer",
        "hard start", "surge", "float switch", "pressure switch", "defrost",
        "reversing valve", "expansion valve", "duct", "disconnect",
        "breaker", "labor", "cooling", "heating", "customer", "dollars"
    )

    private fun hvacKeywordHits(text: String): Int {
        val lower = text.lowercase(Locale.US)
        return hvacKeywords.count { lower.contains(it) }
    }

    /**
     * Pick the most plausible of the recognizer's alternatives: recognizer
     * confidence + HVAC keyword hits + money/number presence. The first
     * guess often mishears trade words; a lower-ranked alternative with
     * "capacitor ... 145 dollars" is almost always the right one.
     */
    private fun bestMatch(matches: List<String>?, confidences: FloatArray?): String {
        if (matches.isNullOrEmpty()) return ""
        var best = matches[0].trim()
        var bestScore = Double.NEGATIVE_INFINITY
        matches.forEachIndexed { index, raw ->
            val candidate = raw.trim()
            if (candidate.isEmpty()) return@forEachIndexed
            var score = 0.0
            val confidence = confidences?.getOrNull(index) ?: -1f
            if (confidence >= 0f) score += confidence * 10.0
            score += hvacKeywordHits(candidate) * 3.0
            val lower = candidate.lowercase(Locale.US)
            if (lower.contains("dollar") || lower.contains("$")) score += 2.0
            if (candidate.any { it.isDigit() }) score += 1.0
            // Tiny tie-break toward the recognizer's own ranking.
            score -= index * 0.01
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }

    /** One guarded restart at a time; never after Done/Pause/Cancel. */
    private fun scheduleRestart(delayMs: Long, recreate: Boolean = false) {
        if (userStopped || paused || !listeningWanted || screen != SCREEN_RECORD) return
        if (restartPending) return
        restartPending = true
        handler.postDelayed({
            restartPending = false
            if (userStopped || paused || !listeningWanted || screen != SCREEN_RECORD) {
                return@postDelayed
            }
            if (recreate) {
                try {
                    recognizer?.destroy()
                } catch (e: Exception) {
                    // Already destroyed.
                }
                recognizer = null
                sessionActive = false
            }
            startListening()
        }, delayMs)
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            consecutiveErrors = 0
            val status = "Listening… speak now. Tap Done when finished."
            if (recordStatusView?.text?.toString() != status) {
                recordStatusView?.text = status
            }
        }

        override fun onBeginningOfSpeech() {}

        override fun onRmsChanged(rmsdB: Float) {
            // Quiet voice = worse recognition. After ~4s of very low level
            // show one calm hint; clear it as soon as the voice is strong.
            // Hysteresis + time gate keep it from flickering.
            val now = System.currentTimeMillis()
            if (rmsdB < -0.5f) {
                if (lowRmsSince == 0L) lowRmsSince = now
                if (!closeHintShown && now - lowRmsSince > 4000
                    && !paused && !userStopped
                ) {
                    closeHintShown = true
                    recordStatusView?.text =
                        "Listening… speak a little closer to the phone for best results."
                }
            } else if (rmsdB > 2f) {
                lowRmsSince = 0L
                if (closeHintShown) {
                    closeHintShown = false
                    recordStatusView?.text =
                        "Listening… speak now. Tap Done when finished."
                }
            }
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
            sessionActive = false
            commitPartial()
            if (userStopped || paused || !listeningWanted || screen != SCREEN_RECORD) return
            when (error) {
                // Silence / session ended by the service: restart fast and
                // seamlessly. Only repeated INSTANT failures (session dies
                // in under 1.5s again and again) back off and eventually
                // suggest typing; normal ~10s sessions never count.
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    val livedMs = System.currentTimeMillis() - sessionStartedAt
                    if (livedMs < 1500) instantFailures += 1 else instantFailures = 0
                    if (instantFailures >= 10) {
                        listeningWanted = false
                        userStopped = true
                        restoreRecognizerBeeps()
                        recordStatusView?.text =
                            "The mic keeps stopping on this phone. " +
                                    "Tap Pause and Resume to try again, or Type instead."
                    } else {
                        val backoff = if (instantFailures <= 2) 150L
                        else minOf(2000L, 150L * (1L shl minOf(instantFailures, 4)))
                        scheduleRestart(backoff)
                    }
                }
                // Stuck recognizer: destroy and recreate it.
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_CLIENT -> scheduleRestart(300, recreate = true)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    listeningWanted = false
                    userStopped = true
                    restoreRecognizerBeeps()
                    recordStatusView?.text = "Mic permission is off. Tap Type instead."
                }
                SpeechRecognizer.ERROR_AUDIO -> {
                    listeningWanted = false
                    userStopped = true
                    restoreRecognizerBeeps()
                    recordStatusView?.text =
                        "Mic problem on this phone. Tap Type instead."
                }
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= 4) {
                        listeningWanted = false
                        userStopped = true
                        restoreRecognizerBeeps()
                        recordStatusView?.text =
                            "Speech needs internet on this phone and it keeps failing. " +
                                    "Check connection, then tap Pause and Resume, or Type instead."
                    } else {
                        recordStatusView?.text = "Connection hiccup — still listening…"
                        scheduleRestart(900, recreate = true)
                    }
                }
                else -> scheduleRestart(500, recreate = true)
            }
        }

        override fun onResults(results: Bundle?) {
            sessionActive = false
            consecutiveErrors = 0
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val confidences = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
            val best = bestMatch(matches, confidences)
            if (best.isNotEmpty()) {
                accumulatedText = mergeTexts(accumulatedText, best)
            } else {
                commitPartial()
            }
            partialText = ""
            instantFailures = 0
            updateTranscriptView()
            // A finished sentence is NOT the end: keep listening until Done.
            if (!userStopped && !paused && listeningWanted) {
                scheduleRestart(120)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val first = matches?.firstOrNull()?.trim().orEmpty()
            val best = bestMatch(matches, null)
            // Live text stays stable on the first guess unless another
            // alternative is clearly more HVAC (2+ extra trade words).
            partialText =
                if (hvacKeywordHits(best) >= hvacKeywordHits(first) + 2) best else first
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

    /** Sample job: one reusable draft, never counts, never duplicates. */
    private fun openSampleJob() {
        val existing = store.jobs.firstOrNull { it.isSample }
        if (existing != null) {
            val parsed = HvacParser.parse(HvacParser.SAMPLE_TRANSCRIPT, store.rates)
            spokenTotal = parsed.spokenTotal
            existing.customer = parsed.customer
            existing.problem = parsed.problem
            existing.workSummary = parsed.workSummary
            existing.reportNotes = parsed.reportNotes
            existing.paymentTerms =
                parsed.paymentTerms.ifBlank { store.settings.paymentTerms }
            existing.transcript = HvacParser.SAMPLE_TRANSCRIPT
            existing.items =
                parsed.items.map { LineItem(it.name, it.price, it.fromRates) }.toMutableList()
            existing.taxRatePercent = store.settings.defaultTaxRatePercent
            existing.status = Job.STATUS_DRAFT
            existing.documentsCreated = false
            existing.estimatePath = ""
            existing.invoicePath = ""
            existing.reportPath = ""
            store.save()
            currentJob = existing
            showConfirm(existing)
            return
        }
        openConfirmFromTranscript(HvacParser.SAMPLE_TRANSCRIPT, isSample = true)
    }

    private fun openConfirmFromTranscript(transcript: String, isSample: Boolean = false) {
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
            taxRatePercent = store.settings.defaultTaxRatePercent,
            isSample = isSample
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
        val stickyBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(CARD)
            elevation = dp(8).toFloat()
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        stickyTotalsView = text("", 17f, INK, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        stickyBar.addView(stickyTotalsView)
        stickyBar.addView(button("✓ Create PDFs") {
            readConfirmFields(job)
            store.save()
            createDocuments(job)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            minHeight = dp(50)
        })
        scaffold(
            "Check & confirm", "Nothing is sent until you approve this.",
            SCREEN_JOBS, stickyBottom = stickyBar
        ) { body ->
            if (spokenTotal >= 0 && kotlin.math.abs(spokenTotal - job.subtotal()) > 0.51) {
                val warn = card().apply {
                    background = roundedBg(Color.rgb(255, 247, 237), 16, Color.rgb(254, 215, 170))
                }
                warn.addView(text("⚠ Check the total", 16f, Color.rgb(154, 52, 18), bold = true))
                warn.addView(text(
                    "You said total ${PdfMaker.money(spokenTotal)}, but the items add up to " +
                            "${PdfMaker.money(job.subtotal())} before tax. Fix any wrong price below.",
                    14.5f, Color.rgb(18, 35, 52)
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
            layoutParams = LinearLayout.LayoutParams(dp(104), ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = 0; leftMargin = dp(4) }
        }
        itemNameInputs.add(nameInput)
        itemPriceInputs.add(priceInput)
        row.addView(nameInput)
        row.addView(text("$", 16f, MUTED, bold = true).apply {
            setPadding(dp(10), dp(12), 0, 0)
        })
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
        under.addView(text("Remove", 13f, DANGER, bold = true).apply {
            setPadding(dp(12), dp(4), dp(8), dp(4))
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
        stickyTotalsView?.text = "Total  ${PdfMaker.money(job.total())}"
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
        if (!job.isSample && !job.documentsCreated && !store.canCreateDocuments()) {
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
                if (!job.isSample) store.countDocumentSet()
            }
            if (job.status == Job.STATUS_DRAFT) job.status = Job.STATUS_READY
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
        val stickyBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(CARD)
            elevation = dp(8).toFloat()
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        stickyBar.addView(button("📩 Send invoice") {
            sharePdf(File(job.invoicePath), "Invoice for ${job.customer}", job)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
                .apply { topMargin = 0; rightMargin = dp(6) }
            minHeight = dp(52)
        })
        if (job.status != Job.STATUS_PAID) {
            stickyBar.addView(button("✓ Mark paid", primary = false) {
                job.status = Job.STATUS_PAID
                store.save()
                toast("Marked as paid.")
                showDocuments(job)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { topMargin = 0; leftMargin = dp(6) }
                minHeight = dp(52)
            })
        }
        scaffold(
            "Ready to send",
            "${job.customer}  •  ${PdfMaker.money(job.total())}  •  " +
                    job.paymentTerms.ifBlank { store.settings.paymentTerms },
            SCREEN_JOBS, stickyBottom = stickyBar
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

            if (job.status == Job.STATUS_PAID) {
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
        actions.addView(button("Preview", primary = false) {
            showPdfPreview(File(path), title, job)
        }.apply {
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

    private fun recyclePreviewBitmaps() {
        previewBitmaps.forEach { if (!it.isRecycled) it.recycle() }
        previewBitmaps.clear()
    }

    /**
     * In-app PDF preview with PdfRenderer: pages rendered to images,
     * scroll to read, Zoom buttons to enlarge. No system app chooser.
     */
    private fun showPdfPreview(file: File, title: String, job: Job) {
        if (!file.exists()) {
            toast("PDF file is missing. Edit the job and create documents again.")
            return
        }
        screen = SCREEN_PREVIEW
        recyclePreviewBitmaps()
        val pages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(51, 65, 85))
            setPadding(dp(12), dp(12), dp(12), dp(16))
        }
        var renderError: String? = null
        try {
            val descriptor = ParcelFileDescriptor.open(
                file, ParcelFileDescriptor.MODE_READ_ONLY
            )
            val renderer = PdfRenderer(descriptor)
            for (index in 0 until renderer.pageCount) {
                val page = renderer.openPage(index)
                val scale = 2
                val bitmap = Bitmap.createBitmap(
                    page.width * scale, page.height * scale, Bitmap.Config.ARGB_8888
                )
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                previewBitmaps.add(bitmap)
                pages.addView(ImageView(this).apply {
                    setImageBitmap(bitmap)
                    adjustViewBounds = true
                    setBackgroundColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(12) }
                })
            }
            renderer.close()
            descriptor.close()
        } catch (e: Exception) {
            renderError = e.message
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(NAVY, Color.rgb(7, 89, 133))
            )
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        header.addView(text("← Back", 16f, Color.WHITE, bold = true).apply {
            setPadding(dp(8), dp(8), dp(14), dp(8))
            setOnClickListener {
                recyclePreviewBitmaps()
                showDocuments(job)
            }
        })
        header.addView(text(title, 19f, Color.WHITE, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        var zoom = 1f
        val zoomLabel = text("100%", 14f, Color.WHITE, bold = true)
        header.addView(text("−", 22f, Color.WHITE, bold = true).apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener {
                zoom = maxOf(1f, zoom - 0.5f)
                pages.scaleX = zoom
                pages.scaleY = zoom
                pages.pivotX = 0f
                pages.pivotY = 0f
                zoomLabel.text = "${(zoom * 100).toInt()}%"
            }
        })
        header.addView(zoomLabel)
        header.addView(text("+", 22f, Color.WHITE, bold = true).apply {
            setPadding(dp(12), dp(4), dp(8), dp(4))
            setOnClickListener {
                zoom = minOf(3f, zoom + 0.5f)
                pages.scaleX = zoom
                pages.scaleY = zoom
                pages.pivotX = 0f
                pages.pivotY = 0f
                zoomLabel.text = "${(zoom * 100).toInt()}%"
            }
        })
        root.addView(header)
        if (renderError != null) {
            pages.addView(text(
                "Preview could not open ($renderError). Use Share instead.",
                15f, Color.WHITE
            ))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(51, 65, 85))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            addView(pages)
        }
        // Pinch to zoom the rendered pages.
        val pinch = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    zoom = (zoom * detector.scaleFactor).coerceIn(1f, 3f)
                    pages.scaleX = zoom
                    pages.scaleY = zoom
                    pages.pivotX = 0f
                    pages.pivotY = 0f
                    zoomLabel.text = "${(zoom * 100).toInt()}%"
                    return true
                }
            })
        scroll.setOnTouchListener { _, event ->
            pinch.onTouchEvent(event)
            false
        }
        root.addView(scroll)
        root.addView(bottomNav(SCREEN_JOBS))
        setContentView(root)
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
            if (job.status == Job.STATUS_DRAFT || job.status == Job.STATUS_READY) {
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
        scaffold("Clients", "Saved automatically from your jobs.", SCREEN_CLIENTS, themeToggle = true) { body ->
            val clients = store.clients()
            if (clients.isEmpty()) {
                val empty = card()
                empty.addView(text("👥", 40f, gravity = Gravity.CENTER))
                empty.addView(text(
                    "No clients yet. Speak a job with the customer name and " +
                            "the client is saved automatically — no account, " +
                            "no typing contacts.",
                    15.5f, MUTED, gravity = Gravity.CENTER
                ).apply { setPadding(dp(6), dp(10), dp(6), 0) })
                body.addView(empty)
                body.addView(button("🎙  Record your first job") { startRecordingFlow() })
                body.addView(button("▶  Try sample job (free)", primary = false) {
                    openSampleJob()
                })
            }
            for (client in clients) {
                val clientJobs = store.jobs.filter { it.customer.equals(client, true) }
                val paidTotal = clientJobs.filter { it.status == Job.STATUS_PAID }
                    .sumOf { it.total() }
                val card = card()
                card.addView(text(client, 17f, INK, bold = true))
                card.addView(text(
                    "${clientJobs.size} ${if (clientJobs.size == 1) "job" else "jobs"}" +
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
        val rateInputs = LinkedHashMap<String, EditText>()
        fun collectRates() {
            for ((name, priceInput) in rateInputs) {
                store.rates[name] = priceInput.text.toString().toDoubleOrNull() ?: 0.0
            }
        }
        val stickyBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(CARD)
            elevation = dp(8).toFloat()
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        stickyBar.addView(button("✓  Save my rates") {
            collectRates()
            store.save()
            toast("Rates saved.")
            showJobs()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 0 }
            minHeight = dp(52)
        })
        scaffold(
            "My Rates", "Your HVAC price book, saved on this phone.",
            SCREEN_RATES, stickyBottom = stickyBar, themeToggle = true
        ) { body ->
            body.addView(text(
                "When you speak an item without a price, the app fills it from " +
                        "here and marks it “from My Rates” so you can change it " +
                        "before sending.",
                14.5f, MUTED
            ))
            for ((name, price) in store.rates) {
                val card = card()
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(text(name, 15.5f, INK, bold = true).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(text("$", 16f, MUTED, bold = true).apply {
                    setPadding(dp(8), 0, 0, 0)
                })
                val priceInput = input("0.00", trimNumber(price), numeric = true, decimal = true).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(104), ViewGroup.LayoutParams.WRAP_CONTENT)
                        .apply { topMargin = 0; leftMargin = dp(4) }
                }
                rateInputs[name] = priceInput
                row.addView(priceInput)
                card.addView(row)
                if (name in store.customRateNames) {
                    card.addView(text("Remove my item", 13f,
                        DANGER, bold = true).apply {
                        setPadding(0, dp(8), dp(8), dp(2))
                        setOnClickListener {
                            collectRates()
                            store.rates.remove(name)
                            store.customRateNames.remove(name)
                            store.save()
                            toast("Removed $name.")
                            showRates()
                        }
                    })
                }
                body.addView(card)
            }

            // Add your own rate item
            val addCard = card()
            addCard.addView(text("Add your own item", 16f, INK, bold = true))
            addCard.addView(text(
                "Example: UV light installation, Duct sealing, Smart thermostat setup.",
                13.5f, MUTED
            ).apply { setPadding(0, dp(4), 0, 0) })
            val newNameInput = input("Item name", "")
            addCard.addView(newNameInput)
            val newPriceRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            newPriceRow.addView(text("$", 16f, MUTED, bold = true).apply {
                setPadding(0, dp(16), 0, 0)
            })
            val newPriceInput = input("0.00", "", numeric = true, decimal = true).apply {
                layoutParams = LinearLayout.LayoutParams(dp(130), ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { leftMargin = dp(4) }
            }
            newPriceRow.addView(newPriceInput)
            addCard.addView(newPriceRow)
            addCard.addView(button("＋  Add item to My Rates", primary = false) {
                val name = newNameInput.text.toString().trim()
                val price = newPriceInput.text.toString().toDoubleOrNull()
                if (name.isBlank() || price == null) {
                    toast("Write the item name and its price first.")
                    return@button
                }
                collectRates()
                store.rates[name] = price
                store.customRateNames.add(name)
                store.save()
                toast("Added $name.")
                showRates()
            })
            body.addView(addCard)
        }
    }

    // --------------------------------------------------------------- Settings

    private fun showSettings() {
        screen = SCREEN_SETTINGS
        val settings = store.settings
        scaffold("Settings", "Business details shown on your PDFs.", SCREEN_SETTINGS, themeToggle = true) { body ->
            body.addView(text("Appearance", 15f, MUTED, bold = true))
            val themeRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            themeRow.addView(button(
                if (isDark()) "☀  Light mode" else "☀  Light mode ✓",
                primary = !isDark()
            ) {
                if (isDark()) toggleDarkMode()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { topMargin = dp(8); rightMargin = dp(6) }
                minHeight = dp(52)
            })
            themeRow.addView(button(
                if (isDark()) "🌙  Dark mode ✓" else "🌙  Dark mode",
                primary = isDark()
            ) {
                if (!isDark()) toggleDarkMode()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { topMargin = dp(8); leftMargin = dp(6) }
                minHeight = dp(52)
            })
            body.addView(themeRow)
            body.addView(text(
                "PDFs always stay light, like paper, for your customers.",
                13f, MUTED
            ).apply { setPadding(0, dp(8), 0, 0) })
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

            body.addView(text("Business logo", 15f, MUTED, bold = true).apply {
                setPadding(0, dp(20), 0, 0)
            })
            body.addView(text(
                "Shown here and at the top of your Estimate, Invoice and " +
                        "Service Report PDFs.",
                13.5f, MUTED
            ))
            if (settings.logoUri.isNotBlank()) {
                body.addView(ImageView(this).apply {
                    try {
                        setImageURI(Uri.parse(settings.logoUri))
                    } catch (e: Exception) {
                        // Unreadable logo: keep the placeholder area empty.
                    }
                    adjustViewBounds = true
                    maxHeight = dp(110)
                    background = roundedBg(Color.WHITE, 12, BORDER)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(10) }
                })
            }
            body.addView(button(
                if (settings.logoUri.isBlank()) "🖼  Choose logo image"
                else "🖼  Change logo image", primary = false
            ) {
                // Keep any typed settings before leaving for the picker.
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
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "image/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                try {
                    startActivityForResult(intent, REQ_LOGO)
                } catch (e: Exception) {
                    toast("No image picker found on this phone.")
                }
            })
            if (settings.logoUri.isNotBlank()) {
                body.addView(button("Remove logo", primary = false) {
                    settings.logoUri = ""
                    store.save()
                    toast("Logo removed.")
                    showSettings()
                })
            }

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
                "HVAC Voice Invoice & Reports v1.1 (test build). " +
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
        private const val REQ_LOGO = 1002
        private const val SCREEN_JOBS = "jobs"
        private const val SCREEN_CLIENTS = "clients"
        private const val SCREEN_RATES = "rates"
        private const val SCREEN_SETTINGS = "settings"
        private const val SCREEN_RECORD = "record"
        private const val SCREEN_TYPE = "type"
        private const val SCREEN_CONFIRM = "confirm"
        private const val SCREEN_DOCUMENTS = "documents"
        private const val SCREEN_PRO = "pro"
        private const val SCREEN_PREVIEW = "preview"

    }

    // Palette (light default; applyPalette switches for dark mode).
    private var NAVY: Int = Color.rgb(11, 42, 68)
    private var SKY: Int = Color.rgb(2, 132, 199)
    private var INK: Int = Color.rgb(18, 35, 52)
    private var MUTED: Int = Color.rgb(100, 116, 139)
    private var BG: Int = Color.rgb(247, 250, 252)
    private var CARD: Int = Color.WHITE
    private var BORDER: Int = Color.rgb(226, 232, 240)
    private var DANGER: Int = Color.rgb(220, 38, 38)

    private fun isDark(): Boolean = store.settings.darkMode

    /** Deep navy dark palette; PDFs stay light (customer documents). */
    private fun applyPalette() {
        if (isDark()) {
            NAVY = Color.rgb(11, 42, 68)
            SKY = Color.rgb(56, 189, 248)
            INK = Color.rgb(241, 248, 255)
            MUTED = Color.rgb(168, 196, 220)
            BG = Color.rgb(7, 24, 39)
            CARD = Color.rgb(17, 45, 72)
            BORDER = Color.rgb(38, 77, 110)
            DANGER = Color.rgb(248, 113, 113)
        } else {
            NAVY = Color.rgb(11, 42, 68)
            SKY = Color.rgb(2, 132, 199)
            INK = Color.rgb(18, 35, 52)
            MUTED = Color.rgb(100, 116, 139)
            BG = Color.rgb(247, 250, 252)
            CARD = Color.WHITE
            BORDER = Color.rgb(226, 232, 240)
            DANGER = Color.rgb(220, 38, 38)
        }
    }

    private fun toggleDarkMode() {
        store.settings.darkMode = !store.settings.darkMode
        store.save()
        applyPalette()
        when (screen) {
            SCREEN_CLIENTS -> showClients()
            SCREEN_RATES -> showRates()
            SCREEN_SETTINGS -> showSettings()
            else -> showJobs()
        }
    }
}
