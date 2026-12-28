package com.example.formcoach.audio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.formcoach.core.voice.VoiceCommand
import com.example.formcoach.core.voice.VoiceCommandContextState
import com.example.formcoach.core.voice.VoiceCommandParser
import java.util.Locale
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hands-Free Rack Voice Commands ("Coach, start" & "Coach, end set"):
 * Wraps SpeechRecognizer behind an injectable [VoiceCommandSource] so tests can dispatch spoken
 * transcripts deterministically, while production keeps a self-healing SpeechRecognizer session
 * active strictly on the Camera screen (FRAMING & active set RECORDING/PAUSE).
 */
interface VoiceCommandSource {
    val commandsFlow: SharedFlow<VoiceCommand>
    val isActivelyListeningFlow: StateFlow<Boolean>
    val activeContextStateFlow: StateFlow<VoiceCommandContextState>
    /** M_TRK2: raw transcript (+ partial/final rank) that produced the most recent emitted command. */
    val lastMatchedTranscript: String? get() = null

    fun updateListeningState(
        voiceCommandsEnabled: Boolean,
        contextState: VoiceCommandContextState
    )

    fun stopListening()
    fun shutdown()
}

class FakeVoiceCommandSource : VoiceCommandSource {
    private val _commandsFlow = MutableSharedFlow<VoiceCommand>(extraBufferCapacity = 8)
    override val commandsFlow: SharedFlow<VoiceCommand> = _commandsFlow.asSharedFlow()

    private val _isListening = MutableStateFlow(false)
    override val isActivelyListeningFlow: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _contextState = MutableStateFlow(VoiceCommandContextState.INACTIVE_SCREEN)
    override val activeContextStateFlow: StateFlow<VoiceCommandContextState> = _contextState.asStateFlow()

    private var currentEnabled: Boolean = false
    override var lastMatchedTranscript: String? = null
        private set

    override fun updateListeningState(
        voiceCommandsEnabled: Boolean,
        contextState: VoiceCommandContextState
    ) {
        currentEnabled = voiceCommandsEnabled
        _contextState.value = contextState
        _isListening.value = VoiceCommandParser.isListeningAllowed(voiceCommandsEnabled, contextState)
    }

    fun simulateSpokenTranscript(transcript: String): VoiceCommand? {
        val parsed = VoiceCommandParser.parseTranscript(
            rawTranscript = transcript,
            contextState = _contextState.value,
            voiceCommandsEnabled = currentEnabled
        )
        if (parsed != null) {
            lastMatchedTranscript = "$transcript [simulated]"
            _commandsFlow.tryEmit(parsed)
        }
        return parsed
    }

    override fun stopListening() {
        _isListening.value = false
    }

    override fun shutdown() {
        _isListening.value = false
    }
}

class AndroidSpeechVoiceCommandController(
    private val context: Context
) : VoiceCommandSource {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var sessionInFlight: Boolean = false
    private var lastEmittedCommand: VoiceCommand? = null
    private var lastEmittedAtElapsedMs: Long = 0L

    private val _commandsFlow = MutableSharedFlow<VoiceCommand>(extraBufferCapacity = 8)
    override val commandsFlow: SharedFlow<VoiceCommand> = _commandsFlow.asSharedFlow()

    private val _isListening = MutableStateFlow(false)
    override val isActivelyListeningFlow: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _contextState = MutableStateFlow(VoiceCommandContextState.INACTIVE_SCREEN)
    override val activeContextStateFlow: StateFlow<VoiceCommandContextState> = _contextState.asStateFlow()

    @Volatile
    private var desiredEnabled: Boolean = false

    @Volatile
    override var lastMatchedTranscript: String? = null
        private set

    private val restartRunnable = Runnable {
        if (VoiceCommandParser.isListeningAllowed(desiredEnabled, _contextState.value) &&
            hasRecordAudioPermission()
        ) {
            startRecognizerOnMain(forceRestart = false)
        } else {
            stopRecognizerOnMain()
        }
    }

    override fun updateListeningState(
        voiceCommandsEnabled: Boolean,
        contextState: VoiceCommandContextState
    ) {
        desiredEnabled = voiceCommandsEnabled
        _contextState.value = contextState
        val shouldListen = VoiceCommandParser.isListeningAllowed(voiceCommandsEnabled, contextState) &&
            hasRecordAudioPermission()
        mainHandler.post {
            if (shouldListen) {
                if (!sessionInFlight) {
                    startRecognizerOnMain(forceRestart = false)
                } else {
                    _isListening.value = true
                }
            } else {
                stopRecognizerOnMain()
            }
        }
    }

    override fun stopListening() {
        desiredEnabled = false
        mainHandler.post { stopRecognizerOnMain() }
    }

    override fun shutdown() {
        desiredEnabled = false
        mainHandler.post {
            stopRecognizerOnMain()
            destroyRecognizerOnMain()
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun ensureRecognizerCreatedOnMain(): SpeechRecognizer? {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            _isListening.value = false
            return null
        }
        if (recognizer == null) {
            recognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(context.applicationContext).apply {
                    setRecognitionListener(listener)
                }
            }.getOrNull()
        }
        return recognizer
    }

    private fun destroyRecognizerOnMain() {
        sessionInFlight = false
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private fun startRecognizerOnMain(forceRestart: Boolean) {
        mainHandler.removeCallbacks(restartRunnable)
        if (sessionInFlight && !forceRestart) {
            _isListening.value = true
            return
        }
        val sr = ensureRecognizerCreatedOnMain() ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }
        runCatching {
            sessionInFlight = true
            sr.startListening(intent)
            _isListening.value = true
        }.onFailure {
            sessionInFlight = false
            _isListening.value = false
            destroyRecognizerOnMain()
            scheduleRestartIfStillAllowed(delayMs = 600L)
        }
    }

    private fun stopRecognizerOnMain() {
        mainHandler.removeCallbacks(restartRunnable)
        sessionInFlight = false
        _isListening.value = false
        runCatching { recognizer?.cancel() }
    }

    private fun tryEmitMatches(candidates: List<String>?, fromPartial: Boolean): Boolean {
        if (candidates.isNullOrEmpty()) return false
        val nowElapsed = SystemClock.elapsedRealtime()
        val kind = if (fromPartial) "partial" else "final"
        for ((idx, candidate) in candidates.withIndex()) {
            val cmd = VoiceCommandParser.parseTranscript(
                rawTranscript = candidate,
                contextState = _contextState.value,
                voiceCommandsEnabled = desiredEnabled
            )
            if (cmd != null) {
                val isDuplicateCooldown = (cmd == lastEmittedCommand) && (nowElapsed - lastEmittedAtElapsedMs < 1_800L)
                if (!isDuplicateCooldown) {
                    lastEmittedCommand = cmd
                    lastEmittedAtElapsedMs = nowElapsed
                    lastMatchedTranscript = "$candidate [$kind #$idx]"
                    runCatching { Log.i("FormCoachVoice", "Matched $cmd from \"$candidate\" ($kind #$idx)") }
                    _commandsFlow.tryEmit(cmd)
                }
                return true
            }
        }
        return false
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            sessionInFlight = true
            _isListening.value = true
        }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val partials = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            if (tryEmitMatches(partials, fromPartial = true)) {
                // Command already recognized from partial speech (critical when background gym music delays VAD end-of-speech);
                // cycle cleanly into a fresh session after cooldown.
                sessionInFlight = false
                runCatching { recognizer?.cancel() }
                scheduleRestartIfStillAllowed(delayMs = 500L)
            }
        }

        override fun onResults(results: Bundle?) {
            sessionInFlight = false
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            tryEmitMatches(matches, fromPartial = false)
            scheduleRestartIfStillAllowed(delayMs = 250L)
        }

        override fun onError(error: Int) {
            sessionInFlight = false
            val needsRecreate = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                error == SpeechRecognizer.ERROR_CLIENT ||
                error == SpeechRecognizer.ERROR_AUDIO ||
                error == 11 // ERROR_SERVER_DISCONNECTED (API 31+)
            if (needsRecreate) {
                destroyRecognizerOnMain()
            }
            val backoffMs = if (needsRecreate) 650L else 300L
            scheduleRestartIfStillAllowed(delayMs = backoffMs)
        }
    }

    private fun scheduleRestartIfStillAllowed(delayMs: Long = 350L) {
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMs)
    }
}
