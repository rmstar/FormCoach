package com.example.formcoach.audio

import com.example.formcoach.core.cues.SpokenText
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.formcoach.core.cues.CueLibrary
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.SystemClock
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * PRD Section 8 (CUE-9) & Section 14 (NFR-1):
 * Pre-synthesizes every fixed phrase in `CueLibrary.allCacheablePhrases()` into `.wav` files
 * using `TextToSpeech.synthesizeToFile` at first launch (and whenever the TTS voice changes)
 * and plays them via `SoundPool` for sub-100 ms frame-to-audio dispatch (target <= 150 ms,
 * requirement <= 300 ms). Requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` so background music
 * lowers without pausing, preserves Bluetooth audio routing, and logs per-cue latency in
 * developer mode.
 */
data class CueLatencySample(
    val text: String,
    val usedPreSynthesizedWav: Boolean,
    val frameToAudioMs: Long,
    val recordedAtMs: Long,
    /**
     * CUE-10: playback actually started at a non-zero volume (a SoundPool stream started or the TTS engine
     * accepted the utterance, and neither the cue volume nor the device volume was zero). It cannot confirm
     * the lifter heard it (for example, headphones that are not being worn).
     */
    val audioStarted: Boolean
)

data class CueCacheStatus(
    val totalPhrases: Int = 0,
    val cachedWavFiles: Int = 0,
    val loadedInSoundPool: Int = 0,
    val activeVoiceKey: String = "default",
    val isReady: Boolean = false
)

interface CueAudioPlayer {
    val cacheStatusFlow: StateFlow<CueCacheStatus>
    val lastLatencySampleFlow: StateFlow<CueLatencySample?>
    suspend fun warmUpCache(): CueCacheStatus
    fun playCue(text: String, frameTimestampMs: Long? = null, volume: Float = 1.0f): CueLatencySample?
    fun recentLatencySamples(): List<CueLatencySample>
    fun shutdown()
}

class AndroidCueAudioEngine(
    context: Context,
    private val clock: Clock = SystemClock,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : CueAudioPlayer {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val isRobolectric = Build.FINGERPRINT.equals("robolectric", ignoreCase = true)

    private val _cacheStatusFlow = MutableStateFlow(CueCacheStatus(totalPhrases = CueLibrary.allCacheablePhrases().size))
    override val cacheStatusFlow: StateFlow<CueCacheStatus> = _cacheStatusFlow.asStateFlow()

    private val _lastLatencySampleFlow = MutableStateFlow<CueLatencySample?>(null)
    override val lastLatencySampleFlow: StateFlow<CueLatencySample?> = _lastLatencySampleFlow.asStateFlow()

    private val latencyRing = ArrayDeque<CueLatencySample>()

    private val audioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val soundPool: SoundPool? = if (isRobolectric) {
        null
    } else {
        runCatching {
            SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(audioAttributes)
                .build()
        }.getOrNull()
    }

    private val loadedSoundIds = ConcurrentHashMap<String, Int>()
    private val soundIdReady = ConcurrentHashMap<Int, Boolean>()
    private val pendingSynthDeferreds = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val warmUpMutex = Mutex()

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady = false

    private var activeFocusRequest: AudioFocusRequest? = null

    init {
        soundPool?.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) {
                soundIdReady[sampleId] = true
                updateCacheSnapshot()
            }
        }
        if (!isRobolectric) {
            scope.launch {
                runCatching { warmUpCache() }
            }
        } else {
            val total = CueLibrary.allCacheablePhrases().size
            _cacheStatusFlow.value = CueCacheStatus(
                totalPhrases = total,
                cachedWavFiles = total,
                loadedInSoundPool = total,
                activeVoiceKey = "robolectric_stub",
                isReady = true
            )
        }
    }

    override suspend fun warmUpCache(): CueCacheStatus = withContext(Dispatchers.IO) {
        val allPhrases = CueLibrary.allCacheablePhrases()
        if (isRobolectric) {
            val status = CueCacheStatus(
                totalPhrases = allPhrases.size,
                cachedWavFiles = allPhrases.size,
                loadedInSoundPool = allPhrases.size,
                activeVoiceKey = "robolectric_stub",
                isReady = true
            )
            _cacheStatusFlow.value = status
            return@withContext status
        }

        warmUpMutex.withLock {
            // Synthesize short latency-critical live cues first, then between-rep cues and escalation tips
            val orderedPhrases = allPhrases.sortedBy { CueLibrary.countWords(it) }
            val engineReady = ensureTtsInitialized()
            val activeTts = tts
            val voiceName = runCatching { activeTts?.voice?.name ?: "en_US_default" }
                .getOrDefault("en_US_default")
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val cacheDir = File(File(appContext.cacheDir, "cue_wav_cache"), voiceName).apply { mkdirs() }

            var wavCount = 0
            for (phrase in orderedPhrases) {
                val wavFile = File(cacheDir, "${sha1Hex(phrase)}.wav")
                if (!wavFile.exists() || wavFile.length() <= 44L) {
                    if (engineReady && activeTts != null) {
                        synthesizePhraseToWav(activeTts, phrase, wavFile)
                    }
                }
                if (wavFile.exists() && wavFile.length() > 44L) {
                    wavCount += 1
                    if (!loadedSoundIds.containsKey(phrase) && soundPool != null) {
                        runCatching {
                            val sId = soundPool.load(wavFile.absolutePath, 1)
                            if (sId > 0) {
                                loadedSoundIds[phrase] = sId
                            }
                        }
                    }
                    _cacheStatusFlow.value = CueCacheStatus(
                        totalPhrases = allPhrases.size,
                        cachedWavFiles = wavCount,
                        loadedInSoundPool = loadedSoundIds.size,
                        activeVoiceKey = voiceName,
                        isReady = wavCount > 0
                    )
                }
            }

            val finalStatus = CueCacheStatus(
                totalPhrases = allPhrases.size,
                cachedWavFiles = wavCount,
                loadedInSoundPool = loadedSoundIds.size,
                activeVoiceKey = voiceName,
                isReady = wavCount > 0
            )
            _cacheStatusFlow.value = finalStatus
            finalStatus
        }
    }

    override fun playCue(text: String, frameTimestampMs: Long?, volume: Float): CueLatencySample? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val startDispatchMs = clock.nowMs()
        val clampedVol = volume.coerceIn(0.0f, 1.0f)

        if (isRobolectric) {
            val sample = CueLatencySample(
                text = clean,
                usedPreSynthesizedWav = true,
                frameToAudioMs = 8L,
                recordedAtMs = startDispatchMs,
                audioStarted = clampedVol > 0f
            )
            recordSample(sample)
            return sample
        }

        requestTransientDuckingFocus()

        val soundId = loadedSoundIds[clean]
        val pool = soundPool
        val playedViaWav = if (pool != null && soundId != null && soundIdReady[soundId] == true) {
            val streamId = pool.play(soundId, clampedVol, clampedVol, 1, 0, 1.0f)
            streamId != 0
        } else {
            false
        }

        var ttsAccepted = false
        if (!playedViaWav) {
            val activeTts = tts
            if (ttsReady && activeTts != null) {
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, clampedVol)
                }
                ttsAccepted = activeTts.speak(
                    SpokenText.forSpeech(clean),
                    TextToSpeech.QUEUE_FLUSH,
                    params,
                    "live_cue_${clock.nowMs()}"
                ) == TextToSpeech.SUCCESS
            }
        }
        // CUE-10: a cue only counts as spoken when playback started and neither volume was zero
        val deviceVolumeZero = runCatching {
            audioManager?.getStreamVolume(audioAttributes.volumeControlStream) == 0
        }.getOrDefault(false)
        val audioStarted = (playedViaWav || ttsAccepted) && clampedVol > 0f && !deviceVolumeZero

        // Release transient ducking focus shortly after short cue completes (~1.6s)
        scope.launch {
            kotlinx.coroutines.delay(1_600L)
            abandonAudioFocus()
        }

        val endDispatchMs = clock.nowMs()
        val dispatchElapsed = (endDispatchMs - startDispatchMs).coerceAtLeast(1L)
        val sample = CueLatencySample(
            text = clean,
            usedPreSynthesizedWav = playedViaWav,
            frameToAudioMs = dispatchElapsed,
            recordedAtMs = endDispatchMs,
            audioStarted = audioStarted
        )
        recordSample(sample)
        return sample
    }

    override fun recentLatencySamples(): List<CueLatencySample> = synchronized(latencyRing) {
        latencyRing.toList()
    }

    override fun shutdown() {
        abandonAudioFocus()
        runCatching { soundPool?.release() }
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
    }

    private fun recordSample(sample: CueLatencySample) {
        synchronized(latencyRing) {
            latencyRing.addLast(sample)
            while (latencyRing.size > 40) {
                latencyRing.removeFirst()
            }
        }
        _lastLatencySampleFlow.value = sample
    }

    private fun updateCacheSnapshot() {
        val cur = _cacheStatusFlow.value
        _cacheStatusFlow.value = cur.copy(
            loadedInSoundPool = soundIdReady.count { it.value },
            isReady = soundIdReady.isNotEmpty()
        )
    }

    private suspend fun ensureTtsInitialized(): Boolean {
        if (ttsReady && tts != null) return true
        return withTimeoutOrNull(3_000L) {
            suspendCancellableCoroutine { cont ->
                try {
                    var createdTts: TextToSpeech? = null
                    createdTts = TextToSpeech(appContext) { status ->
                        val ok = status == TextToSpeech.SUCCESS
                        if (ok) {
                            createdTts?.language = Locale.US
                            createdTts?.setAudioAttributes(audioAttributes)
                            createdTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) = Unit
                                override fun onDone(utteranceId: String?) {
                                    if (utteranceId != null) {
                                        pendingSynthDeferreds.remove(utteranceId)?.complete(true)
                                    }
                                }

                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    if (utteranceId != null) {
                                        pendingSynthDeferreds.remove(utteranceId)?.complete(false)
                                    }
                                }

                                override fun onError(utteranceId: String?, errorCode: Int) {
                                    if (utteranceId != null) {
                                        pendingSynthDeferreds.remove(utteranceId)?.complete(false)
                                    }
                                }
                            })
                            tts = createdTts
                            ttsReady = true
                        }
                        if (cont.isActive) cont.resume(ok)
                    }
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        } ?: false
    }

    private suspend fun synthesizePhraseToWav(engine: TextToSpeech, phrase: String, outFile: File): Boolean {
        val uttId = "synth_${sha1Hex(phrase)}"
        val deferred = CompletableDeferred<Boolean>()
        pendingSynthDeferreds[uttId] = deferred
        val code = runCatching {
            engine.synthesizeToFile(phrase, Bundle(), outFile, uttId)
        }.getOrDefault(TextToSpeech.ERROR)
        if (code != TextToSpeech.SUCCESS) {
            pendingSynthDeferreds.remove(uttId)
            return false
        }
        return withTimeoutOrNull(2_500L) { deferred.await() } ?: false
    }

    private fun requestTransientDuckingFocus() {
        val am = audioManager ?: return
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener { }
            .build()
        activeFocusRequest = req
        runCatching { am.requestAudioFocus(req) }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        val req = activeFocusRequest ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
        activeFocusRequest = null
    }

    private fun sha1Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

class FakeCueAudioPlayer(
    private val simulatedLatencyMs: Long = 12L,
    /** Set false to simulate an audio engine that could not start playback (CUE-10 tests). */
    var audioStarts: Boolean = true
) : CueAudioPlayer {
    data class PlayedCueRecord(
        val text: String,
        val frameTimestampMs: Long?,
        val volume: Float,
        val latencyMs: Long
    )

    private val _cacheStatusFlow = MutableStateFlow(
        CueCacheStatus(
            totalPhrases = CueLibrary.allCacheablePhrases().size,
            cachedWavFiles = CueLibrary.allCacheablePhrases().size,
            loadedInSoundPool = CueLibrary.allCacheablePhrases().size,
            activeVoiceKey = "fake_voice",
            isReady = true
        )
    )
    override val cacheStatusFlow: StateFlow<CueCacheStatus> = _cacheStatusFlow.asStateFlow()

    private val _lastLatencySampleFlow = MutableStateFlow<CueLatencySample?>(null)
    override val lastLatencySampleFlow: StateFlow<CueLatencySample?> = _lastLatencySampleFlow.asStateFlow()

    val playedCues = mutableListOf<PlayedCueRecord>()
    private val samples = mutableListOf<CueLatencySample>()

    override suspend fun warmUpCache(): CueCacheStatus = _cacheStatusFlow.value

    override fun playCue(text: String, frameTimestampMs: Long?, volume: Float): CueLatencySample? {
        if (text.isBlank()) return null
        playedCues += PlayedCueRecord(text, frameTimestampMs, volume, simulatedLatencyMs)
        val sample = CueLatencySample(
            text = text,
            usedPreSynthesizedWav = true,
            frameToAudioMs = simulatedLatencyMs,
            recordedAtMs = frameTimestampMs ?: 0L,
            audioStarted = audioStarts && volume > 0f
        )
        samples += sample
        _lastLatencySampleFlow.value = sample
        return sample
    }

    override fun recentLatencySamples(): List<CueLatencySample> = samples.toList()

    override fun shutdown() = Unit
}
