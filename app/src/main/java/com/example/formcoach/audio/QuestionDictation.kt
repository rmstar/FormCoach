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
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** ASK-2: where a spoken question is in the listen → recognised text cycle. */
sealed interface DictationState {
    data object Idle : DictationState

    /** Listening; [partialText] is what has been recognised so far. */
    data class Listening(val partialText: String = "") : DictationState

    /** Finished: the recognised question, shown to the lifter before anything is sent. */
    data class Heard(val text: String) : DictationState

    data class Failed(val message: String) : DictationState
}

/**
 * ASK-2: one-shot dictation of a question using the phone's speech recognition (the same service the
 * "Coach, start" commands use, but without a wake word and for a single utterance).
 */
interface QuestionDictation {
    val stateFlow: StateFlow<DictationState>

    /** False when the phone has no speech recognition service; the mic button is then not offered. */
    val isAvailable: Boolean

    fun start()

    /** Stops listening and returns to [DictationState.Idle]. */
    fun cancel()

    fun shutdown()
}

object DictationMessages {
    const val NOT_HEARD = "Didn't catch that. Try again or type your question."
    const val NEEDS_MICROPHONE = "Allow the microphone to ask by voice, or type your question."
    const val NEEDS_CONNECTION = "Voice typing can't reach its service right now. Type your question instead."
    const val UNAVAILABLE = "Voice typing isn't available on this phone. Type your question instead."
    const val GENERIC = "Voice typing stopped. Try again or type your question."
}

/** Test and preview double: the test decides what was "heard". */
class FakeQuestionDictation(override val isAvailable: Boolean = true) : QuestionDictation {
    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    override val stateFlow: StateFlow<DictationState> = _state.asStateFlow()
    var startCount: Int = 0
        private set

    override fun start() {
        startCount += 1
        _state.value = DictationState.Listening()
    }

    override fun cancel() {
        _state.value = DictationState.Idle
    }

    override fun shutdown() = cancel()

    fun simulatePartial(text: String) {
        if (_state.value is DictationState.Listening) _state.value = DictationState.Listening(text)
    }

    fun simulateHeard(text: String) {
        if (_state.value is DictationState.Listening) _state.value = DictationState.Heard(text)
    }

    fun simulateFailure(message: String = DictationMessages.NOT_HEARD) {
        if (_state.value is DictationState.Listening) _state.value = DictationState.Failed(message)
    }
}

class AndroidQuestionDictation(context: Context) : QuestionDictation {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    override val stateFlow: StateFlow<DictationState> = _state.asStateFlow()

    override val isAvailable: Boolean
        get() = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)

    override fun start() {
        mainHandler.post {
            if (!isAvailable) {
                _state.value = DictationState.Failed(DictationMessages.UNAVAILABLE)
                return@post
            }
            val micGranted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (!micGranted) {
                _state.value = DictationState.Failed(DictationMessages.NEEDS_MICROPHONE)
                return@post
            }
            destroyRecognizer()
            val created = runCatching {
                SpeechRecognizer.createSpeechRecognizer(appContext).apply { setRecognitionListener(listener) }
            }.getOrNull()
            if (created == null) {
                _state.value = DictationState.Failed(DictationMessages.UNAVAILABLE)
                return@post
            }
            recognizer = created
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            runCatching {
                created.startListening(intent)
                _state.value = DictationState.Listening()
            }.onFailure {
                destroyRecognizer()
                _state.value = DictationState.Failed(DictationMessages.GENERIC)
            }
        }
    }

    override fun cancel() {
        mainHandler.post {
            destroyRecognizer()
            _state.value = DictationState.Idle
        }
    }

    override fun shutdown() = cancel()

    private fun destroyRecognizer() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (partial.isNotBlank() && _state.value is DictationState.Listening) {
                _state.value = DictationState.Listening(partial)
            }
        }

        override fun onResults(results: Bundle?) {
            val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
            destroyRecognizer()
            _state.value = if (heard.isNotEmpty()) DictationState.Heard(heard) else DictationState.Failed(DictationMessages.NOT_HEARD)
        }

        override fun onError(error: Int) {
            destroyRecognizer()
            _state.value = DictationState.Failed(
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> DictationMessages.NOT_HEARD
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> DictationMessages.NEEDS_MICROPHONE
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                        DictationMessages.NEEDS_CONNECTION
                    else -> DictationMessages.GENERIC
                }
            )
        }
    }
}
