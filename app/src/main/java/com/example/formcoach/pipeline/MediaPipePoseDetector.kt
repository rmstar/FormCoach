package com.example.formcoach.pipeline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import androidx.camera.core.ImageProxy
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.Landmark2D
import com.example.formcoach.core.pose.Landmark3D
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * POSE-1, POSE-10, POSE-12, CAM-8, FRM-5:
 * Wraps MediaPipe PoseLandmarker supporting BOTH:
 * - `RunningMode.LIVE_STREAM` (`detectAsync` with GPU -> CPU delegate fallback and hot-swappable lite model for CAM-8)
 * - `RunningMode.VIDEO` (`detectForVideo` for offline set pass POSE-12)
 * Computes fast Y-plane luminance & backlight metrics directly from `ImageProxy` luma planes (FRM-5).
 */
class MediaPipePoseDetector(
    private val context: Context,
    modelAssetName: String = DEFAULT_MODEL_ASSET,
    val runningMode: RunningMode = RunningMode.VIDEO,
    private val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    private var liveResultCallback: ((PoseFrame) -> Unit)? = null
) {
    private val lock = Any()
    private var landmarker: PoseLandmarker? = null

    @Volatile
    var activeModelAssetName: String = modelAssetName
        private set

    @Volatile
    var activeDelegateName: String = "UNINITIALIZED"
        private set

    @Volatile
    var initializationError: String? = null
        private set

    private var lastSubmittedAsyncTimestampMs: Long = -1L

    private data class PendingAsyncMeta(
        val frameIndex: Int,
        val originalTimestampMs: Long,
        val widthPx: Int,
        val heightPx: Int,
        val personBoxLuminance: Double,
        val backgroundLuminance: Double
    )

    private val pendingAsyncFrames = ConcurrentHashMap<Long, PendingAsyncMeta>()
    private val pendingSnapshot = AtomicReference<CompletableDeferred<Bitmap?>?>(null)

    /**
     * TRK-2/TRK-3 (M_TRK3): captures a single already-oriented copy of the next live frame arriving at
     * [detectFromImageProxy]. Normal frames incur only a single volatile null read.
     */
    suspend fun captureNextOrientedBitmap(timeoutMs: Long): Bitmap? {
        val deferred = CompletableDeferred<Bitmap?>()
        pendingSnapshot.getAndSet(deferred)?.complete(null)
        val captured = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) {
            deferred.await()
        }
        if (captured == null) {
            pendingSnapshot.compareAndSet(deferred, null)
            deferred.cancel()
        }
        return captured
    }

    fun setOnLiveResultListener(listener: ((PoseFrame) -> Unit)?) {
        liveResultCallback = listener
    }

    fun initialize(): Boolean = synchronized(lock) {
        if (landmarker != null) return true
        return createLandmarkerLocked(activeModelAssetName)
    }

    /**
     * CAM-8: Dynamically switches between `pose_landmarker_full.task` and `pose_landmarker_lite.task`
     * when thermal status crosses `SEVERE`.
     */
    fun switchModelAsset(newModelAsset: String): Boolean = synchronized(lock) {
        if (activeModelAssetName == newModelAsset && landmarker != null) return true
        runCatching { landmarker?.close() }
        landmarker = null
        activeModelAssetName = newModelAsset
        return createLandmarkerLocked(newModelAsset)
    }

    private fun createLandmarkerLocked(assetName: String): Boolean {
        // POSE-10: Try GPU delegate first, fall back to CPU cleanly
        for (delegate in listOf(Delegate.GPU, Delegate.CPU)) {
            try {
                val baseOptions = BaseOptions.builder()
                    .setModelAssetBuffer(PoseModelBuffers.get(assetName) { context.assets.open(assetName) })
                    .setDelegate(delegate)
                    .build()
                val optionsBuilder = PoseLandmarker.PoseLandmarkerOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setRunningMode(runningMode)
                    .setNumPoses(2)
                    .setMinPoseDetectionConfidence(thresholds.poseMinDetectionConfidence.toFloat().coerceIn(0.05f, 0.95f))
                    .setMinPosePresenceConfidence(thresholds.poseMinPresenceConfidence.toFloat().coerceIn(0.05f, 0.95f))
                    .setMinTrackingConfidence(thresholds.poseMinTrackingConfidence.toFloat().coerceIn(0.05f, 0.95f))

                if (runningMode == RunningMode.LIVE_STREAM) {
                    optionsBuilder.setResultListener { result, inputImage ->
                        val tsMs = result.timestampMs()
                        val meta = pendingAsyncFrames.remove(tsMs)
                        // Prune stale entries if MediaPipe dropped intermediate frames
                        if (pendingAsyncFrames.size > 16) {
                            val cutoff = tsMs - 2_000L
                            pendingAsyncFrames.keys.removeIf { it < cutoff }
                        }
                        val poseFrame = convertResultToPoseFrame(
                            result = result,
                            frameIndex = meta?.frameIndex ?: 0,
                            timestampMs = meta?.originalTimestampMs ?: tsMs,
                            widthPx = meta?.widthPx ?: inputImage.width,
                            heightPx = meta?.heightPx ?: inputImage.height,
                            personBoxLuminance = meta?.personBoxLuminance ?: 120.0,
                            backgroundLuminance = meta?.backgroundLuminance ?: 120.0
                        )
                        liveResultCallback?.invoke(poseFrame)
                    }
                    optionsBuilder.setErrorListener { e ->
                        initializationError = "LIVE_STREAM: ${e.message}"
                    }
                }

                landmarker = PoseLandmarker.createFromOptions(context, optionsBuilder.build())
                activeDelegateName = delegate.name
                initializationError = null
                return true
            } catch (e: Throwable) {
                initializationError = "${delegate.name}: ${e.message}"
            }
        }
        activeDelegateName = "FALLBACK_SYNTHETIC"
        return false
    }

    fun detectFromImageProxy(
        imageProxy: ImageProxy,
        frameIndex: Int,
        timestampMs: Long,
        isFrontCamera: Boolean
    ): PoseFrame? {
        val (subjectLum, bgLum) = computeYPlaneLuminance(imageProxy)
        val rawBitmap = imageProxy.toBitmap()
        val rotation = imageProxy.imageInfo.rotationDegrees
        val matrix = Matrix().apply {
            if (rotation != 0) postRotate(rotation.toFloat())
            // CAM-1: Front camera preview is mirrored; mirror before feeding so coordinates match
            if (isFrontCamera) postScale(-1f, 1f, rawBitmap.width / 2f, rawBitmap.height / 2f)
        }
        val oriented = if (rotation != 0 || isFrontCamera) {
            Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
        } else {
            rawBitmap
        }
        if (pendingSnapshot.get() != null) {
            pendingSnapshot.getAndSet(null)?.let { waiter ->
                val copy = runCatching { oriented.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
                waiter.complete(copy)
            }
        }

        return if (runningMode == RunningMode.LIVE_STREAM) {
            submitLiveStreamBitmap(
                bitmap = oriented,
                frameIndex = frameIndex,
                timestampMs = timestampMs,
                personBoxLuminance = subjectLum,
                backgroundLuminance = bgLum
            )
            null
        } else {
            detectForVideoFrame(
                bitmap = oriented,
                frameIndex = frameIndex,
                timestampMs = timestampMs,
                personBoxLuminance = subjectLum,
                backgroundLuminance = bgLum
            )
        }
    }

    fun submitLiveStreamBitmap(
        bitmap: Bitmap,
        frameIndex: Int,
        timestampMs: Long,
        personBoxLuminance: Double = 120.0,
        backgroundLuminance: Double = 120.0
    ): Boolean = synchronized(lock) {
        if (landmarker == null && !createLandmarkerLocked(activeModelAssetName)) {
            return false
        }
        val activeDetector = landmarker ?: return false
        return try {
            val monotonicTs = maxOf(timestampMs.coerceAtLeast(1L), lastSubmittedAsyncTimestampMs + 1L)
            lastSubmittedAsyncTimestampMs = monotonicTs
            pendingAsyncFrames[monotonicTs] = PendingAsyncMeta(
                frameIndex = frameIndex,
                originalTimestampMs = timestampMs,
                widthPx = bitmap.width,
                heightPx = bitmap.height,
                personBoxLuminance = personBoxLuminance,
                backgroundLuminance = backgroundLuminance
            )
            val mpImage = BitmapImageBuilder(bitmap).build()
            activeDetector.detectAsync(mpImage, monotonicTs)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun detectForVideoFrame(
        bitmap: Bitmap,
        frameIndex: Int,
        timestampMs: Long,
        personBoxLuminance: Double = 120.0,
        backgroundLuminance: Double = 120.0
    ): PoseFrame? = synchronized(lock) {
        if (landmarker == null && !createLandmarkerLocked(activeModelAssetName)) {
            return null
        }
        val activeDetector = landmarker ?: return null
        return try {
            val monotonicTs = maxOf(timestampMs.coerceAtLeast(0L), lastSubmittedAsyncTimestampMs + 1L)
            lastSubmittedAsyncTimestampMs = monotonicTs
            val mpImage = BitmapImageBuilder(bitmap).build()
            val result = if (runningMode == RunningMode.IMAGE) {
                activeDetector.detect(mpImage)
            } else {
                activeDetector.detectForVideo(mpImage, monotonicTs)
            }
            convertResultToPoseFrame(
                result = result,
                frameIndex = frameIndex,
                timestampMs = timestampMs,
                widthPx = bitmap.width,
                heightPx = bitmap.height,
                personBoxLuminance = personBoxLuminance,
                backgroundLuminance = backgroundLuminance
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun close() = synchronized(lock) {
        runCatching { landmarker?.close() }
        landmarker = null
        pendingAsyncFrames.clear()
        pendingSnapshot.getAndSet(null)?.complete(null)
    }

    companion object {
        const val DEFAULT_MODEL_ASSET = "pose_landmarker_full.task"
        const val LITE_MODEL_ASSET = "pose_landmarker_lite.task"
        const val HEAVY_MODEL_ASSET = "pose_landmarker_heavy.task"

        /**
         * FRM-5: Samples a sparse 16x16 grid directly from the YUV_420_888 luma plane (zero copy)
         * to compute central subject luminance vs outer background luminance.
         */
        fun computeYPlaneLuminance(imageProxy: ImageProxy): Pair<Double, Double> {
            if (imageProxy.format != ImageFormat.YUV_420_888 || imageProxy.planes.isEmpty()) {
                return 120.0 to 120.0
            }
            return try {
                val yPlane = imageProxy.planes[0]
                val buf = yPlane.buffer
                val rowStride = yPlane.rowStride
                val pixelStride = yPlane.pixelStride.coerceAtLeast(1)
                val w = imageProxy.width
                val h = imageProxy.height
                if (w < 16 || h < 16) return 120.0 to 120.0

                var centerSum = 0L
                var centerCount = 0
                var borderSum = 0L
                var borderCount = 0

                val stepX = (w / 16).coerceAtLeast(1)
                val stepY = (h / 16).coerceAtLeast(1)
                val xMinCenter = (w * 0.30).toInt()
                val xMaxCenter = (w * 0.70).toInt()
                val yMinCenter = (h * 0.20).toInt()
                val yMaxCenter = (h * 0.85).toInt()

                var y = stepY / 2
                while (y < h) {
                    var x = stepX / 2
                    while (x < w) {
                        val offset = y * rowStride + x * pixelStride
                        if (offset in 0 until buf.limit()) {
                            val luma = buf.get(offset).toInt() and 0xFF
                            if (x in xMinCenter..xMaxCenter && y in yMinCenter..yMaxCenter) {
                                centerSum += luma
                                centerCount += 1
                            } else {
                                borderSum += luma
                                borderCount += 1
                            }
                        }
                        x += stepX
                    }
                    y += stepY
                }
                val subjectAvg = if (centerCount > 0) centerSum.toDouble() / centerCount else 120.0
                val bgAvg = if (borderCount > 0) borderSum.toDouble() / borderCount else subjectAvg
                subjectAvg to bgAvg
            } catch (_: Throwable) {
                120.0 to 120.0
            }
        }

        fun convertResultToPoseFrame(
            result: PoseLandmarkerResult,
            frameIndex: Int,
            timestampMs: Long,
            widthPx: Int,
            heightPx: Int,
            personBoxLuminance: Double = 120.0,
            backgroundLuminance: Double = 120.0
        ): PoseFrame {
            val allPoses2D = result.landmarks()
            val allPoses3D = result.worldLandmarks()
            val numPoses = allPoses2D.size
            if (numPoses == 0) {
                return PoseFrame(
                    frameIndex = frameIndex,
                    timestampMs = timestampMs,
                    imageLandmarks = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark2D(0.0, 0.0, 0.0) },
                    worldLandmarks = List(LandmarkIndex.TOTAL_LANDMARKS) { Landmark3D(0.0, 0.0, 0.0, 0.0) },
                    frameWidthPx = widthPx,
                    frameHeightPx = heightPx,
                    numPosesDetected = 0,
                    personBoxLuminance = personBoxLuminance,
                    backgroundLuminance = backgroundLuminance
                )
            }

            // Pick largest bounding-box pose when multiple poses are present (POSE-1)
            val bestIdx = allPoses2D.indices.maxByOrNull { idx ->
                val lms = allPoses2D[idx]
                val minX = lms.minOfOrNull { it.x() } ?: 0f
                val maxX = lms.maxOfOrNull { it.x() } ?: 0f
                val minY = lms.minOfOrNull { it.y() } ?: 0f
                val maxY = lms.maxOfOrNull { it.y() } ?: 0f
                (maxX - minX) * (maxY - minY)
            } ?: 0

            val chosen2D = allPoses2D[bestIdx]
            val chosen3D = allPoses3D.getOrNull(bestIdx)

            val imageLandmarks = List(LandmarkIndex.TOTAL_LANDMARKS) { i ->
                val lm = chosen2D.getOrNull(i)
                val vis = lm?.visibility()?.orElse(0f)?.toDouble() ?: 0.0
                Landmark2D(
                    x = lm?.x()?.toDouble() ?: 0.0,
                    y = lm?.y()?.toDouble() ?: 0.0,
                    visibility = vis
                )
            }
            val worldLandmarks = List(LandmarkIndex.TOTAL_LANDMARKS) { i ->
                val lm = chosen3D?.getOrNull(i)
                val vis = lm?.visibility()?.orElse(0f)?.toDouble() ?: imageLandmarks[i].visibility
                Landmark3D(
                    x = lm?.x()?.toDouble() ?: 0.0,
                    y = lm?.y()?.toDouble() ?: 0.0,
                    z = lm?.z()?.toDouble() ?: 0.0,
                    visibility = vis
                )
            }
            return PoseFrame(
                frameIndex = frameIndex,
                timestampMs = timestampMs,
                imageLandmarks = imageLandmarks,
                worldLandmarks = worldLandmarks,
                frameWidthPx = widthPx,
                frameHeightPx = heightPx,
                numPosesDetected = numPoses,
                personBoxLuminance = personBoxLuminance,
                backgroundLuminance = backgroundLuminance
            )
        }
    }
}
