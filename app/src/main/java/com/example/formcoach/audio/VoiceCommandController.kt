package com.example.formcoach.audio

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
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
 * PRD Section 11 (line 344 — P1 Hands-Free Voice Commands):
 * Wraps SpeechRecognizer behind an injectable [VoiceCommandSource] so emulator/Robolectric tests
 * can dispatch spoken transcripts deterministically, while production activates the microphone
 * strictly in FRAMING, PAUSE, and REVIEW states when `voiceCommandsEnabled == true`.
 */
interface VoiceCommandSource {
    val commandsFlow: SharedFlow<VoiceCommand>
    val isActivelyListeningFlow: StateFlow<Boolean>
    val activeContextStateFlow: StateFlow<VoiceCommandContextState>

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

    private val _commandsFlow = MutableSharedFlow<VoiceCommand>(extraBufferCapacity = 8)
    override val commandsFlow: SharedFlow<VoiceCommand> = _commandsFlow.asSharedFlow()

    private val _isListening = MutableStateFlow(false)
    override val isActivelyListeningFlow: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _contextState = MutableStateFlow(VoiceCommandContextState.INACTIVE_SCREEN)
    override val activeContextStateFlow: StateFlow<VoiceCommandContextState> = _contextState.asStateFlow()

    @Volatile
    private var desiredEnabled: Boolean = false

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
                startRecognizerOnMain()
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
            runCatching { recognizer?.destroy() }
            recognizer = null
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun startRecognizerOnMain() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            _isListening.value = false
            return
        }
        if (recognizer == null) {
            recognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(context.applicationContext).apply {
                    setRecognitionListener(listener)
                }
            }.getOrNull()
        }
        val sr = recognizer ?: return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        runCatching {
            sr.startListening(intent)
            _isListening.value = true
        }.onFailure {
            _isListening.value = false
        }
    }

    private fun stopRecognizerOnMain() {
        _isListening.value = false
        runCatching { recognizer?.cancel() }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            // Wait for final results to avoid duplicate triggers on partial prefixes
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
            for (candidate in matches) {
                val cmd = VoiceCommandParser.parseTranscript(
                    rawTranscript = candidate,
                    contextState = _contextState.value,
                    voiceCommandsEnabled = desiredEnabled
                )
                if (cmd != null) {
                    _commandsFlow.tryEmit(cmd)
                    break
                }
            }
            scheduleRestartIfStillAllowed()
        }

        override fun onError(error: Int) {
            scheduleRestartIfStillAllowed()
        }
    }

    private fun scheduleRestartIfStillAllowed() {
        mainHandler.postDelayed({
            if (VoiceCommandParser.isListeningAllowed(desiredEnabled, _contextState.value) &&
                hasRecordAudioPermission()
            ) {
                startRecognizerOnMain()
            } else {
                _isListening.value = false
            }
        }, 450L)
    }
}
