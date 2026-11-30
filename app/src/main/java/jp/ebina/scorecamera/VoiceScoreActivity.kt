package jp.ebina.scorecamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import jp.ebina.scorecamera.databinding.ActivityVoiceScoreBinding
import java.util.Locale
import java.util.concurrent.Executors

class VoiceScoreActivity : AppCompatActivity() {
    private lateinit var binding: ActivityVoiceScoreBinding
    private val session by lazy { ViewModelProvider(this)[VoiceScoreViewModel::class.java].session }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listen = Runnable { listenForUtterance() }
    private val recognitionTimeout = Runnable {
        releaseRecognizer()
        showFeedback(R.string.voice_score_invalid)
        scheduleListening()
    }
    private val captureExecutor = Executors.newSingleThreadExecutor()
    private var capture: VoiceCommandCapture? = null
    private var utteranceAudio: ParcelFileDescriptor? = null
    private var recognizer: SpeechRecognizer? = null
    private var modelDownloader: SpeechRecognizer? = null
    private var microphoneEnabled = false
    private var foreground = false
    private var tts: TextToSpeech? = null
    private var ttsInitialized = false
    private var ttsReady = false
    private var utteranceSequence = 0L
    private var speakingId: String? = null

    private val microphonePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enableMicrophone() else showFeedback(R.string.voice_score_mic_denied)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityVoiceScoreBinding.inflate(layoutInflater)
        setContentView(binding.root)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val edges = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            insets
        }
        binding.microphoneButton.setOnClickListener {
            when {
                microphoneEnabled -> disableMicrophone()
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED -> enableMicrophone()
                else -> microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        binding.prepareSpeechButton.setOnClickListener { downloadSpeechModel() }
        binding.nextButton.setOnClickListener { submitFromScreen(if (session.started) "次" else "開始") }
        binding.undoButton.setOnClickListener { submitFromScreen("取り消し") }
        binding.sumButton.setOnClickListener { submitFromScreen("合計") }
        binding.sampleButton.setOnClickListener {
            binding.manualTranscript.setText(R.string.voice_score_manual_hint)
            binding.manualTranscript.setSelection(binding.manualTranscript.length())
        }
        binding.applyButton.setOnClickListener { submitManualText() }
        binding.manualTranscript.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            submitManualText()
            true
        }
        renderScores()
        tts = TextToSpeech(this) { status ->
            mainHandler.post {
                ttsInitialized = status == TextToSpeech.SUCCESS
                if (ttsInitialized) configureSpeechOutput()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        if (ttsInitialized && !ttsReady) configureSpeechOutput()
        scheduleListening()
    }

    override fun onPause() {
        foreground = false
        disableMicrophone()
        speakingId = null
        tts?.stop()
        super.onPause()
    }

    override fun onDestroy() {
        releaseRecognizer()
        captureExecutor.shutdown()
        modelDownloader?.destroy()
        modelDownloader = null
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }

    private fun submitManualText() {
        val input = binding.manualTranscript.text.toString().trim()
        if (input.isEmpty()) return
        if (submitFromScreen(input)) binding.manualTranscript.text.clear()
        WindowCompat.getInsetsController(window, binding.root).hide(WindowInsetsCompat.Type.ime())
        binding.manualTranscript.clearFocus()
    }

    private fun submitFromScreen(text: String): Boolean {
        releaseRecognizer()
        val accepted = submit(text)
        scheduleListening()
        return accepted
    }

    private fun submit(transcript: String): Boolean {
        binding.transcript.text = getString(R.string.voice_score_transcript, transcript)
        binding.transcript.isVisible = true
        val result = session.submit(transcript)
        renderScores()
        val feedback = when (result) {
            VoiceScoreSession.Result.STARTED -> R.string.voice_score_started
            VoiceScoreSession.Result.NEXT -> R.string.voice_score_next_ready
            VoiceScoreSession.Result.RESET -> R.string.voice_score_reset
            VoiceScoreSession.Result.ADDED -> R.string.voice_score_added
            VoiceScoreSession.Result.UNDONE -> R.string.voice_score_undone
            VoiceScoreSession.Result.FINISHED -> R.string.voice_score_finished
            VoiceScoreSession.Result.NEED_START -> R.string.voice_score_need_start
            VoiceScoreSession.Result.NEED_SCORE -> R.string.voice_score_need_score
            VoiceScoreSession.Result.NEED_OPERAND -> R.string.voice_score_need_operand
            VoiceScoreSession.Result.INVALID -> R.string.voice_score_invalid
            VoiceScoreSession.Result.TOTAL -> null
        }
        showFeedback(feedback)
        if (result == VoiceScoreSession.Result.FINISHED) disableMicrophone()

        if (result == VoiceScoreSession.Result.TOTAL) {
            session.total?.let(::speakTotal)
        } else if (result in acceptedResults && speakingId != null) {
            speakingId = null
            tts?.stop()
            scheduleListening()
        }
        return result in acceptedResults
    }

    private fun renderScores() {
        val expression = session.expression
        val total = session.total
        binding.expression.text = expression.ifEmpty { getString(R.string.voice_score_empty) }
        binding.voiceTotal.isVisible = total != null
        if (total != null) binding.voiceTotal.text = getString(R.string.voice_score_total, total)
        binding.nextButton.setText(if (session.started) R.string.voice_score_next else R.string.voice_score_start)
    }

    private fun showFeedback(message: Int?) {
        binding.voiceFeedback.isVisible = message != null
        if (message != null) binding.voiceFeedback.setText(message)
    }

    private fun enableMicrophone() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            showFeedback(R.string.voice_score_no_model)
            return
        }
        microphoneEnabled = true
        binding.prepareSpeechButton.isVisible = false
        binding.microphoneButton.setText(R.string.voice_score_disable)
        showFeedback(null)
        if (speakingId != null) binding.microphoneStatus.setText(R.string.voice_score_mic_speaking)
        scheduleListening()
    }

    private fun disableMicrophone(message: Int? = null) {
        microphoneEnabled = false
        releaseRecognizer()
        binding.microphoneButton.setText(R.string.voice_score_enable)
        binding.microphoneStatus.setText(R.string.voice_score_mic_off)
        if (message != null) showFeedback(message)
    }

    private fun releaseRecognizer() {
        mainHandler.removeCallbacks(listen)
        mainHandler.removeCallbacks(recognitionTimeout)
        capture?.stop()
        capture = null
        val previous = recognizer
        recognizer = null
        previous?.destroy()
        runCatching { utteranceAudio?.close() }
        utteranceAudio = null
    }

    private fun scheduleListening() {
        if (!foreground || !microphoneEnabled || speakingId != null) return
        mainHandler.removeCallbacks(listen)
        mainHandler.post(listen)
    }

    private fun listenForUtterance() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !foreground || !microphoneEnabled || speakingId != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            captureUtterance()
        } else {
            startRecognition()
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun captureUtterance() {
        if (capture != null || utteranceAudio != null) return
        val pending = VoiceCommandCapture()
        capture = pending
        binding.microphoneStatus.setText(R.string.voice_score_mic_on)
        captureExecutor.execute {
            val result = runCatching { pending.capture() }
            val audio = result.getOrNull()
            mainHandler.post {
                if (capture !== pending) {
                    runCatching { audio?.close() }
                    return@post
                }
                capture = null
                if (audio == null) {
                    result.exceptionOrNull()?.let { Log.w("VoiceScore", "Could not capture audio", it) }
                    disableMicrophone(R.string.voice_score_mic_error)
                } else {
                    startRecognition(audio)
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun startRecognition(audio: ParcelFileDescriptor? = null) {
        utteranceAudio = audio
        try {
            val current = recognizer ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(this).also {
                recognizer = it
                it.setRecognitionListener(UtteranceListener(it))
            }
            binding.microphoneStatus.setText(R.string.voice_score_mic_processing)
            val request = recognitionIntent()
            if (audio != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                request.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, audio)
                request.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                request.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, VoiceCommandCapture.ENCODING)
                request.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoiceCommandCapture.RATE)
                request.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                mainHandler.postDelayed(recognitionTimeout, 12_000)
            }
            current.startListening(request)
        } catch (_: RuntimeException) {
            disableMicrophone(R.string.voice_score_mic_error)
        }
    }

    private fun recognitionIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.JAPAN.toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

    private fun downloadSpeechModel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || modelDownloader != null) return
        try {
            val downloader = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            modelDownloader = downloader
            binding.prepareSpeechButton.isEnabled = false
            binding.microphoneButton.isEnabled = false
            showFeedback(R.string.voice_score_model_downloading)
            downloader.triggerModelDownload(recognitionIntent(), mainExecutor, object : ModelDownloadListener {
                override fun onProgress(completedPercent: Int) = Unit

                override fun onSuccess() = finishModelDownload(R.string.voice_score_model_ready, canRetry = false)

                override fun onScheduled() = finishModelDownload(R.string.voice_score_model_scheduled, canRetry = false)

                override fun onError(error: Int) {
                    val supported = error != SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                    finishModelDownload(
                        if (supported) R.string.voice_score_model_failed else R.string.voice_score_no_model,
                        canRetry = supported,
                    )
                }
            })
        } catch (_: RuntimeException) {
            finishModelDownload(R.string.voice_score_model_failed, canRetry = true)
        }
    }

    private fun finishModelDownload(message: Int, canRetry: Boolean) {
        if (isDestroyed) return
        val downloader = modelDownloader
        modelDownloader = null
        downloader?.destroy()
        binding.microphoneButton.isEnabled = true
        binding.prepareSpeechButton.isEnabled = true
        binding.prepareSpeechButton.isVisible = canRetry
        showFeedback(message)
    }

    private inner class UtteranceListener(private val owner: SpeechRecognizer) : RecognitionListener {
        private var heardSpeech = false
        private val segments = mutableListOf<String>()

        override fun onReadyForSpeech(params: Bundle?) {
            if (recognizer !== owner) return
            heardSpeech = false
            if (utteranceAudio == null) binding.microphoneStatus.setText(R.string.voice_score_mic_on)
        }

        override fun onBeginningOfSpeech() { heardSpeech = true }
        override fun onEndOfSpeech() {
            if (recognizer === owner) binding.microphoneStatus.setText(R.string.voice_score_mic_processing)
        }

        override fun onResults(results: Bundle?) {
            if (recognizer !== owner) return
            finishUtterance(topTranscript(results) ?: segments.joinToString(" "))
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            if (recognizer !== owner) return
            topTranscript(segmentResults)?.let(segments::add)
        }

        override fun onEndOfSegmentedSession() {
            if (recognizer === owner) finishUtterance(segments.joinToString(" "))
        }

        private fun topTranscript(results: Bundle?) =
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

        private fun finishUtterance(text: String?) {
            if (utteranceAudio != null) releaseRecognizer()
            if (text.isNullOrBlank()) showFeedback(R.string.voice_score_invalid) else submit(text)
            scheduleListening()
        }

        override fun onError(error: Int) {
            if (recognizer !== owner) return
            val capturedSpeech = utteranceAudio != null
            if (capturedSpeech) releaseRecognizer()
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    if (heardSpeech || capturedSpeech) showFeedback(R.string.voice_score_invalid)
                    scheduleListening()
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> disableMicrophone(R.string.voice_score_no_model)
                SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    val canDownload = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                    disableMicrophone(if (canDownload) R.string.voice_score_model_missing else R.string.voice_score_no_model)
                    binding.prepareSpeechButton.isVisible = canDownload
                }
                else -> disableMicrophone(R.string.voice_score_mic_error)
            }
        }

        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun configureSpeechOutput() {
        val engine = tts ?: return
        val voice = engine.voices.orEmpty().firstOrNull {
            it.locale.language == Locale.JAPANESE.language && !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
        } ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
            override fun onDone(utteranceId: String) = finishSpeaking(utteranceId, failed = false)
            @Deprecated("Required by UtteranceProgressListener")
            override fun onError(utteranceId: String) = finishSpeaking(utteranceId, failed = true)
            override fun onStop(utteranceId: String, interrupted: Boolean) = finishSpeaking(utteranceId, failed = true)
        })
        ttsReady = engine.setVoice(voice) == TextToSpeech.SUCCESS
    }

    private fun speakTotal(total: Long) {
        val engine = tts
        if (engine == null || !ttsReady) {
            showFeedback(R.string.voice_score_tts_unavailable)
            return
        }
        val id = (++utteranceSequence).toString()
        speakingId = id
        releaseRecognizer()
        if (microphoneEnabled) binding.microphoneStatus.setText(R.string.voice_score_mic_speaking)
        if (engine.speak(total.toString(), TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            finishSpeaking(id, failed = true)
        }
    }

    private fun finishSpeaking(id: String, failed: Boolean) {
        mainHandler.post {
            if (speakingId != id) return@post
            speakingId = null
            if (failed) showFeedback(R.string.voice_score_tts_unavailable)
            scheduleListening()
        }
    }

    private companion object {
        val acceptedResults = setOf(
            VoiceScoreSession.Result.STARTED, VoiceScoreSession.Result.NEXT, VoiceScoreSession.Result.RESET,
            VoiceScoreSession.Result.ADDED, VoiceScoreSession.Result.TOTAL, VoiceScoreSession.Result.UNDONE,
            VoiceScoreSession.Result.FINISHED,
        )
    }
}

internal class VoiceScoreViewModel : ViewModel() {
    val session = VoiceScoreSession()
}
