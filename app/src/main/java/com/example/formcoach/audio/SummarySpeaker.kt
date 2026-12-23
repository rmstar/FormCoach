package com.example.formcoach.audio

import com.example.formcoach.core.cues.SpokenText
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * GEM-7, GEM-17 & CUE-8:
 * Speaks the streamed 2-sentence debrief summary via Android TextToSpeech as soon as
 * [com.example.formcoach.core.gemini.StreamingSummaryExtractor] emits it, requesting
 * AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK so background music ducks cleanly and restores on completion.
 */
interface SummarySpeaker {
    val lastSpokenSummaryFlow: StateFlow<String?>
    fun speakSummaryIfEligible(summary: String, isUserOnActiveScreen: Boolean, silentMode: Boolean)
    fun stop()
    fun shutdown()
}

class AndroidSummarySpeaker(context: Context) : SummarySpeaker {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady = false

    @Volatile
    private var pendingSummary: String? = null

    private val _lastSpokenSummary = MutableStateFlow<String?>(null)
    override val lastSpokenSummaryFlow: StateFlow<String?> = _lastSpokenSummary.asStateFlow()

    private val focusRequest: AudioFocusRequest by lazy {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { }
            .build()
    }

    init {
        runCatching {
            tts = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.US
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit
                        override fun onDone(utteranceId: String?) {
                            abandonAudioFocus()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            abandonAudioFocus()
                        }
                    })
                    synchronized(this@AndroidSummarySpeaker) {
                        ttsReady = true
                        pendingSummary?.let { queued ->
                            pendingSummary = null
                            speakNow(queued)
                        }
                    }
                }
            }
        }
    }

    @Synchronized
    override fun speakSummaryIfEligible(
        summary: String,
        isUserOnActiveScreen: Boolean,
        silentMode: Boolean
    ) {
        val clean = summary.trim()
        if (clean.isEmpty() || !isUserOnActiveScreen || silentMode) return
        _lastSpokenSummary.value = clean
        if (ttsReady) {
            speakNow(clean)
        } else {
            pendingSummary = clean
        }
    }

    private fun speakNow(text: String) {
        runCatching {
            audioManager?.requestAudioFocus(focusRequest)
            val utteranceId = "debrief_summary_${UUID.randomUUID()}"
            tts?.speak(SpokenText.forSpeech(text), TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }
    }

    private fun abandonAudioFocus() {
        runCatching {
            audioManager?.abandonAudioFocusRequest(focusRequest)
        }
    }

    @Synchronized
    override fun stop() {
        pendingSummary = null
        runCatching { tts?.stop() }
        abandonAudioFocus()
    }

    override fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
    }
}

class FakeSummarySpeaker : SummarySpeaker {
    private val _lastSpoken = MutableStateFlow<String?>(null)
    override val lastSpokenSummaryFlow: StateFlow<String?> = _lastSpoken.asStateFlow()
    val spokenSummaries = mutableListOf<String>()

    @Synchronized
    override fun speakSummaryIfEligible(
        summary: String,
        isUserOnActiveScreen: Boolean,
        silentMode: Boolean
    ) {
        if (summary.isNotBlank() && isUserOnActiveScreen && !silentMode) {
            spokenSummaries += summary
            _lastSpoken.value = summary
        }
    }

    var stopCount = 0
        private set

    override fun stop() {
        stopCount++
        _lastSpoken.value = null
    }
    override fun shutdown() = Unit
}
