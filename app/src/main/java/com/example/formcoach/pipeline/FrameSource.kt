package com.example.formcoach.pipeline

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.formcoach.core.config.CameraFacing
import com.example.formcoach.core.config.RecordingPreset
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.dev.LandmarkStreamFile
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.time.Clock
import com.example.formcoach.core.time.RecordingStartClock
import com.example.formcoach.core.time.SystemClock
import com.google.mediapipe.tasks.vision.core.RunningMode
import java.io.File
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * TEST-1, CAM-1..8, POSE-1, POSE-10:
 * Abstraction over the source of pose frames and video recording.
 * Implementations:
 * 1) CameraXFrameSource (production camera + Preview + ImageAnalysis + VideoCapture + CAM-8 thermal ladder)
 * 2) FileFrameSource (reads a local video file or recorded/synthetic landmark JSON stream at 1x or fast-as-possible)
 */
interface FrameSource {
    val sourceName: String
    val isRecordingFlow: StateFlow<Boolean>
    val tripleBindingFallbackTakenFlow: StateFlow<Boolean>
    val poseFpsFlow: StateFlow<Double>
    val thermalBannerFlow: StateFlow<String?>
    fun frameStream(): Flow<PoseFrame>
    suspend fun startRecording(outputFile: File): RecordingHandle
    fun stopRecording()
    suspend fun stopRecordingAndAwaitFinalize(timeoutMs: Long = 3_000L) {
        stopRecording()
    }
    /** TRK-2/TRK-3 (M_TRK3): captures one upright snapshot of the next preview frame on demand. */
    suspend fun captureLatestFrameBitmap(timeoutMs: Long): Bitmap? = null
    fun applyThermalDegradation(action: ThermalDegradationAction)
    fun close()
}

data class RecordingHandle(
    val outputFile: File,
    val startTimestampMs: Long,
    val targetBitrateBps: Int,
    val widthPx: Int,
    val heightPx: Int,
    val fps: Int,
    val tripleBindingFallbackTaken: Boolean
)

enum class ReplaySpeedMode {
    REALTIME_1X,
    AS_FAST_AS_POSSIBLE
}

/**
 * TEST-1 / DEV-2: File-backed FrameSource that reads either a LandmarkStreamFile JSON (DEV-1 / DEV-9)
 * or pre-decoded video PoseFrames, emitting PoseFrames to the exact same downstream pipeline as CameraXFrameSource.
 */
class FileFrameSource(
    private val frames: List<PoseFrame>,
    private val sourceVideoFile: File? = null,
    private val speedMode: ReplaySpeedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE,
    private val clock: Clock = SystemClock,
    simulatedPoseFps: Double = 30.0,
    override val sourceName: String = "FileFrameSource"
) : FrameSource {

    constructor(
        landmarkStreamFile: LandmarkStreamFile,
        sourceVideoFile: File? = null,
        speedMode: ReplaySpeedMode = ReplaySpeedMode.AS_FAST_AS_POSSIBLE,
        clock: Clock = SystemClock
    ) : this(
        frames = landmarkStreamFile.rawFrames(),
        sourceVideoFile = sourceVideoFile,
        speedMode = speedMode,
        clock = clock,
        simulatedPoseFps = landmarkStreamFile.recordingFps.toDouble(),
        sourceName = "FileFrameSource(${landmarkStreamFile.liftType})"
    )

    private val _isRecordingFlow = MutableStateFlow(false)
    override val isRecordingFlow: StateFlow<Boolean> = _isRecordingFlow.asStateFlow()

    private val _tripleBindingFallbackTakenFlow = MutableStateFlow(false)
    override val tripleBindingFallbackTakenFlow: StateFlow<Boolean> = _tripleBindingFallbackTakenFlow.asStateFlow()

    private val _poseFpsFlow = MutableStateFlow(simulatedPoseFps)
    override val poseFpsFlow: StateFlow<Double> = _poseFpsFlow.asStateFlow()

    private val _thermalBannerFlow = MutableStateFlow<String?>(null)
    override val thermalBannerFlow: StateFlow<String?> = _thermalBannerFlow.asStateFlow()

    var lastAppliedThermalAction: ThermalDegradationAction = ThermalDegradationAction.NORMAL
        private set

    override fun frameStream(): Flow<PoseFrame> = flow {
        var prevTs: Long? = null
        for (frame in frames) {
            if (speedMode == ReplaySpeedMode.REALTIME_1X && prevTs != null) {
                val deltaMs = (frame.timestampMs - prevTs).coerceIn(0L, 1000L)
                if (deltaMs > 0L) {
                    delay(deltaMs.milliseconds)
                }
            }
            prevTs = frame.timestampMs
            emit(frame)
        }
    }

    override suspend fun startRecording(outputFile: File): RecordingHandle {
        _isRecordingFlow.value = true
        if (sourceVideoFile != null && sourceVideoFile.exists() && sourceVideoFile.absolutePath != outputFile.absolutePath) {
            outputFile.parentFile?.mkdirs()
            sourceVideoFile.copyTo(outputFile, overwrite = true)
        } else if (!outputFile.exists()) {
            outputFile.parentFile?.mkdirs()
            VideoProcessor.writeSyntheticTestMp4IfNeeded(outputFile)
        }
        return RecordingHandle(
            outputFile = outputFile,
            startTimestampMs = clock.nowMs(),
            targetBitrateBps = RecordingPreset.UPLOAD_720P_30_2_5MBPS.targetBitrateBps,
            widthPx = frames.firstOrNull()?.frameWidthPx ?: 1280,
            heightPx = frames.firstOrNull()?.frameHeightPx ?: 720,
            fps = 30,
            tripleBindingFallbackTaken = false
        )
    }

    override fun stopRecording() {
        _isRecordingFlow.value = false
    }

    override fun applyThermalDegradation(action: ThermalDegradationAction) {
        lastAppliedThermalAction = action
        when (action) {
            ThermalDegradationAction.NORMAL -> _thermalBannerFlow.value = null
            ThermalDegradationAction.SWITCH_TO_LITE_960x540 -> {
                _thermalBannerFlow.value = "Thermal warning (SEVERE): switched to lite pose model (960×540)"
            }
            ThermalDegradationAction.STOP_RECORDING_KEEP_COACHING -> {
                stopRecording()
                _thermalBannerFlow.value = "Critical thermal limit: recording stopped — live coaching active"
            }
        }
    }

    override fun close() {
        _isRecordingFlow.value = false
    }
}

/**
 * CAM-1..8, POSE-1, POSE-10: Production CameraX implementation binding Preview + ImageAnalysis + VideoCapture.
 * Sets explicit target bitrate (2.5 Mbps for 720p30 per CAM-3 / GEM-18), aligns presentation
 * timestamps (CAM-5), enforces the 10-minute safety cap (CAM-4), implements CAM-6 fallback
 * to Preview + ImageAnalysis if triple binding fails, tracks real-time pose FPS (POSE-10),
 * and executes the CAM-8 thermal degradation ladder.
 */
class CameraXFrameSource(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val previewSurfaceProvider: Preview.SurfaceProvider?,
    private val cameraFacing: CameraFacing = CameraFacing.REAR,
    private val recordingPreset: RecordingPreset = RecordingPreset.UPLOAD_720P_30_2_5MBPS,
    @Volatile var recordAudio: Boolean = false,
    private val hardCapSetDurationSec: Double = ThresholdConfig.DEFAULTS.hardCapSetDurationSec,
    private val poseDetector: MediaPipePoseDetector,
    private val clock: Clock = SystemClock,
    override val sourceName: String = "CameraXFrameSource",
    private val elapsedRealtimeNanosProvider: () -> Long = { android.os.SystemClock.elapsedRealtimeNanos() }
) : FrameSource {

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val _frameSharedFlow = MutableSharedFlow<PoseFrame>(extraBufferCapacity = 8)
    private val _isRecordingFlow = MutableStateFlow(false)
    override val isRecordingFlow: StateFlow<Boolean> = _isRecordingFlow.asStateFlow()

    private val _tripleBindingFallbackTakenFlow = MutableStateFlow(false)
    override val tripleBindingFallbackTakenFlow: StateFlow<Boolean> = _tripleBindingFallbackTakenFlow.asStateFlow()

    private val _poseFpsFlow = MutableStateFlow(0.0)
    override val poseFpsFlow: StateFlow<Double> = _poseFpsFlow.asStateFlow()

    private val _thermalBannerFlow = MutableStateFlow<String?>(null)
    override val thermalBannerFlow: StateFlow<String?> = _thermalBannerFlow.asStateFlow()

    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var cameraProvider: ProcessCameraProvider? = null

    internal val startClock = RecordingStartClock()

    @Volatile
    private var currentAnalysisTargetSize: Size = Size(1280, 720)

    @Volatile
    private var recordingBlockedByCriticalThermal: Boolean = false

    @Volatile
    private var activeFinalizeDeferred: CompletableDeferred<Unit>? = null

    private val recentFrameArrivalMs = ArrayDeque<Long>()

    init {
        if (poseDetector.runningMode == RunningMode.LIVE_STREAM) {
            poseDetector.setOnLiveResultListener { poseFrame ->
                onLivePoseResult(poseFrame)
            }
        }
    }

    internal fun onLivePoseResult(poseFrame: PoseFrame) {
        recordDeliveredPoseFrame(clock.nowMs())
        // CAM-5 / SEG-1 (M_START1): drop any in-flight LIVE_STREAM frames submitted before the Start barrier
        if (startClock.shouldEmitLiveResult(poseFrame.frameIndex, _isRecordingFlow.value)) {
            _frameSharedFlow.tryEmit(poseFrame)
        }
    }

    internal fun allocateFrameTimestamp(ptsNs: Long): Pair<Int, Long> =
        startClock.nextFrameTimestamp(
            presentationNs = ptsNs,
            wallNowNs = elapsedRealtimeNanosProvider(),
            fallbackClockMs = clock.nowMs()
        )

    internal fun onVideoEncoderStartEvent() {
        startClock.onVideoEncoderStart(elapsedRealtimeNanosProvider())
        _isRecordingFlow.value = true
    }

    internal fun onVideoEncoderStatusEvent(recordedDurationNanos: Long) {
        startClock.onVideoEncoderStatus(
            wallNowNs = elapsedRealtimeNanosProvider(),
            recordedDurationNanos = recordedDurationNanos
        )
    }

    internal fun onVideoEncoderFinalizeEvent(finalizeSignal: CompletableDeferred<Unit>?) {
        _isRecordingFlow.value = false
        startClock.onRecordingStopped()
        finalizeSignal?.complete(Unit)
    }

    /**
     * CAM-5 / SEG-1 (M_START1): Synchronously arms the Start barrier and resets the presentation timestamp origin
     * once, returning the barrier frame index so the UI collector can also drop pre-Start frames buffered in the flow.
     */
    fun prepareForRecordingStart(): Int = startClock.armForRecordingStart()

    /**
     * CAM-5 / REC-4 (M_START1): Measured lag (ms) between frame 0 of live pose tracking and frame 0 of the MP4,
     * bounded by `thresholds.camMaxVideoStartOffsetMs`. Read after `stopRecordingAndAwaitFinalize`.
     */
    fun measuredVideoStartOffsetMs(thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Long =
        startClock.measuredVideoStartOffsetMs(thresholds)

    private fun recordDeliveredPoseFrame(nowMs: Long) {
        synchronized(recentFrameArrivalMs) {
            recentFrameArrivalMs.addLast(nowMs)
            val cutoff = nowMs - 1_000L
            while (recentFrameArrivalMs.size > 1 && recentFrameArrivalMs.first() < cutoff) {
                recentFrameArrivalMs.removeFirst()
            }
            val count = recentFrameArrivalMs.size
            if (count >= 2) {
                val spanSec = ((recentFrameArrivalMs.last() - recentFrameArrivalMs.first()) / 1000.0).coerceAtLeast(0.05)
                _poseFpsFlow.value = (count - 1) / spanSec
            } else {
                _poseFpsFlow.value = count.toDouble()
            }
        }
    }

    fun bindUseCases() {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProvider = provider
            provider.unbindAll()

            val selector = if (cameraFacing == CameraFacing.FRONT) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }

            val preview = Preview.Builder().build().also { prev ->
                previewSurfaceProvider?.let { prev.setSurfaceProvider(it) }
            }

            // CAM-2 & CAM-8: ImageAnalysis at 1280x720 (or 960x540 under SEVERE thermal) + KEEP_ONLY_LATEST
            val resolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        currentAnalysisTargetSize,
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val imageAnalysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()

            imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                try {
                    // CAM-5 (M_START1): Assign monotonic frameIndex + presentation-clock relative timestamp (t_rec in ms)
                    val ptsNs = imageProxy.imageInfo.timestamp
                    val (frameIdx, tsMs) = allocateFrameTimestamp(ptsNs)
                    val hardCapMs = (hardCapSetDurationSec * 1000.0).toLong()
                    if (_isRecordingFlow.value && tsMs >= hardCapMs) {
                        stopRecording()
                    }
                    val syncFrame: PoseFrame? = poseDetector.detectFromImageProxy(
                        imageProxy = imageProxy,
                        frameIndex = frameIdx,
                        timestampMs = tsMs,
                        isFrontCamera = cameraFacing == CameraFacing.FRONT
                    )
                    // In VIDEO mode syncFrame is returned directly; in LIVE_STREAM mode the listener emits asynchronously
                    if (syncFrame != null) {
                        recordDeliveredPoseFrame(clock.nowMs())
                        if (startClock.shouldEmitLiveResult(syncFrame.frameIndex, _isRecordingFlow.value)) {
                            _frameSharedFlow.tryEmit(syncFrame)
                        }
                    }
                } finally {
                    imageProxy.close()
                }
            }

            if (recordingBlockedByCriticalThermal) {
                videoCapture = null
                runCatching {
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, imageAnalysis)
                }
                return@addListener
            }

            // CAM-3: VideoCapture with explicit target bitrate (2.5 Mbps for 720p30)
            val quality = when (recordingPreset) {
                RecordingPreset.HIGH_QUALITY_1080P_30 -> Quality.FHD
                RecordingPreset.UPLOAD_720P_30_2_5MBPS,
                RecordingPreset.HIGH_FPS_720P_60_4MBPS -> Quality.HD
            }
            val recorder = Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.from(
                        quality,
                        FallbackStrategy.higherQualityOrLowerThan(Quality.HD)
                    )
                )
                .setTargetVideoEncodingBitRate(recordingPreset.targetBitrateBps)
                .build()
            val vc = VideoCapture.withOutput(recorder)
            videoCapture = vc

            try {
                // Attempt triple binding: Preview + ImageAnalysis + VideoCapture
                provider.bindToLifecycle(lifecycleOwner, selector, preview, imageAnalysis, vc)
                _tripleBindingFallbackTakenFlow.value = false
            } catch (_: Exception) {
                // CAM-6: Graceful fallback to Preview + ImageAnalysis if triple binding fails
                _tripleBindingFallbackTakenFlow.value = true
                videoCapture = null
                runCatching {
                    provider.bindToLifecycle(lifecycleOwner, selector, preview, imageAnalysis)
                }
            }
        }, ContextCompat.getMainExecutor(context))
    }

    override fun frameStream(): Flow<PoseFrame> = _frameSharedFlow.asSharedFlow()

    @SuppressLint("MissingPermission")
    override suspend fun startRecording(outputFile: File): RecordingHandle {
        outputFile.parentFile?.mkdirs()
        // CAM-5 (M_START1): keep the barrier & origin armed by prepareForRecordingStart() without double-resetting.
        startClock.ensureArmedForRecordingStart()
        val startTs = clock.nowMs()
        val vc = videoCapture
        if (vc != null && !_tripleBindingFallbackTakenFlow.value && !recordingBlockedByCriticalThermal) {
            val finalizeSignal = CompletableDeferred<Unit>()
            activeFinalizeDeferred = finalizeSignal
            val hardCapMs = (hardCapSetDurationSec * 1000.0).toLong().coerceAtLeast(1000L)
            val outputOptions = FileOutputOptions.Builder(outputFile)
                .setDurationLimitMillis(hardCapMs) // CAM-4: 10-minute safety cap
                .build()
            var pendingRecording = vc.output.prepareRecording(context, outputOptions)
            if (recordAudio &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                pendingRecording = pendingRecording.withAudioEnabled()
            }
            activeRecording = pendingRecording
                .start(ContextCompat.getMainExecutor(context)) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> onVideoEncoderStartEvent()
                        is VideoRecordEvent.Status -> onVideoEncoderStatusEvent(event.recordingStats.recordedDurationNanos)
                        is VideoRecordEvent.Finalize -> onVideoEncoderFinalizeEvent(finalizeSignal)
                    }
                }
            _isRecordingFlow.value = true
        } else {
            activeFinalizeDeferred = null
            _isRecordingFlow.value = true
        }
        return RecordingHandle(
            outputFile = outputFile,
            startTimestampMs = startTs,
            targetBitrateBps = recordingPreset.targetBitrateBps,
            widthPx = recordingPreset.widthPx,
            heightPx = recordingPreset.heightPx,
            fps = recordingPreset.fps,
            tripleBindingFallbackTaken = _tripleBindingFallbackTakenFlow.value
        )
    }

    override fun stopRecording() {
        runCatching { activeRecording?.stop() }
        activeRecording = null
        _isRecordingFlow.value = false
        startClock.onRecordingStopped()
    }

    override suspend fun stopRecordingAndAwaitFinalize(timeoutMs: Long) {
        val pendingFinalize = activeFinalizeDeferred
        stopRecording()
        if (pendingFinalize != null) {
            withTimeoutOrNull(timeoutMs) {
                pendingFinalize.await()
            }
        }
    }

    /**
     * CAM-8: Applies thermal degradation ladder on SEVERE or CRITICAL thermal notifications.
     */
    override fun applyThermalDegradation(action: ThermalDegradationAction) {
        when (action) {
            ThermalDegradationAction.NORMAL -> {
                val changed = currentAnalysisTargetSize != Size(1280, 720) || recordingBlockedByCriticalThermal
                recordingBlockedByCriticalThermal = false
                currentAnalysisTargetSize = Size(1280, 720)
                _thermalBannerFlow.value = null
                analysisExecutor.execute {
                    poseDetector.switchModelAsset(MediaPipePoseDetector.DEFAULT_MODEL_ASSET)
                }
                if (changed && !_isRecordingFlow.value) {
                    bindUseCases()
                }
            }

            ThermalDegradationAction.SWITCH_TO_LITE_960x540 -> {
                recordingBlockedByCriticalThermal = false
                val sizeChanged = currentAnalysisTargetSize != Size(960, 540)
                currentAnalysisTargetSize = Size(960, 540)
                _thermalBannerFlow.value = "Thermal warning (SEVERE): using lite pose model at 960×540"
                analysisExecutor.execute {
                    poseDetector.switchModelAsset(MediaPipePoseDetector.LITE_MODEL_ASSET)
                }
                if (sizeChanged && !_isRecordingFlow.value) {
                    bindUseCases()
                }
            }

            ThermalDegradationAction.STOP_RECORDING_KEEP_COACHING -> {
                recordingBlockedByCriticalThermal = true
                stopRecording()
                currentAnalysisTargetSize = Size(960, 540)
                _thermalBannerFlow.value = "Critical thermal limit: video recording stopped — live coaching continues"
                analysisExecutor.execute {
                    poseDetector.switchModelAsset(MediaPipePoseDetector.LITE_MODEL_ASSET)
                }
                bindUseCases()
            }
        }
    }

    override suspend fun captureLatestFrameBitmap(timeoutMs: Long): Bitmap? =
        poseDetector.captureNextOrientedBitmap(timeoutMs)

    override fun close() {
        stopRecording()
        poseDetector.setOnLiveResultListener(null)
        runCatching { cameraProvider?.unbindAll() }
        analysisExecutor.shutdown()
    }
}
