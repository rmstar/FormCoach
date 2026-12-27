package com.example.formcoach.pipeline

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.pose.OfflinePlateSelector
import com.example.formcoach.core.pose.PlateCandidateFrameQueue
import com.example.formcoach.core.pose.PlateFaceMatch
import com.example.formcoach.core.pose.PlateFaceMatcher
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.RawPlateDetection
import com.example.formcoach.core.pose.ScoredPlateCandidate
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PLT-14 / PLT-15: On-device, zero-network barbell plate detector returning a calibrated [PlateAnchorBox]
 * directly from the recorded video using Apache-2.0 D-FINE ONNX + motion-energy gating.
 */
interface OfflinePlateDetector {
    fun isModelAvailable(): Boolean

    fun detectMovingPlate(
        videoFile: File,
        clipOriginRawMs: Long,
        candidateTimestampsRawMs: List<Long>,
        poseScaleNormPerCm: Double? = null,
        poseSizeReliable: Boolean = false,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        /**
         * PLT-14: the set's pose frames in raw recording time. A detected box that holds the tracked lifter's
         * shoulders, hips, knees and ankles is the lifter and is never returned. Empty when no pose stream exists.
         */
        lifterFrames: List<PoseFrame> = emptyList()
    ): PlateAnchorBox?
}

/**
 * PLT-14: Production Android implementation backed by Apache-2.0 `aguxez/snap-plate-dfine-small-v87-gt25`
 * (`app/src/main/assets/plate_detector_dfine.onnx`) executed via MIT-licensed ONNX Runtime Android.
 *
 * Copies the ONNX model lazily to `filesDir/models/` so ONNX Runtime memory-maps it without allocating
 * 41 MB in the Java heap, and gracefully returns `null` when the model asset is absent (`OSS-1`, `NFR-8`).
 */
class OnnxDfinePlateDetector(context: Context) : OfflinePlateDetector {
    private val appContext: Context = context.applicationContext

    override fun isModelAvailable(): Boolean = hasAssetModel(appContext)

    override fun detectMovingPlate(
        videoFile: File,
        clipOriginRawMs: Long,
        candidateTimestampsRawMs: List<Long>,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        thresholds: ThresholdConfig,
        lifterFrames: List<PoseFrame>
    ): PlateAnchorBox? {
        if (!videoFile.exists() || videoFile.length() < 1024L || candidateTimestampsRawMs.isEmpty()) {
            return null
        }
        val session = getOrCreateSession(appContext) ?: return null
        val env = OrtEnvironment.getEnvironment()
        val retriever = MediaMetadataRetriever()
        val inputSize = OfflinePlateSelector.DFINE_INPUT_SIZE
        val inputShape = longArrayOf(1L, 3L, inputSize.toLong(), inputSize.toLong())
        val floatData = FloatArray(3 * inputSize * inputSize)

        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dispW = if (rot == 90 || rot == 270) metaH else metaW
            val dispH = if (rot == 90 || rot == 270) metaW else metaH
            val scale = min(inputSize.toDouble() / dispW.coerceAtLeast(1), inputSize.toDouble() / dispH.coerceAtLeast(1))
            val contentW = (dispW * scale).roundToInt().coerceIn(64, inputSize)
            val contentH = (dispH * scale).roundToInt().coerceIn(64, inputSize)

            fun fetchScaledUpright(clipMs: Long): Bitmap? {
                val clamped = clipMs.coerceIn(0L, (durMs - 33L).coerceAtLeast(0L))
                val raw = retriever.getScaledFrameAtTime(
                    clamped * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    contentW,
                    contentH
                ) ?: return null
                return if (raw.config != Bitmap.Config.ARGB_8888) {
                    val copy = raw.copy(Bitmap.Config.ARGB_8888, false)
                    raw.recycle()
                    copy
                } else raw
            }

            var bestOverall: ScoredPlateCandidate? = null
            var bestFaceMatch: PlateFaceMatch? = null
            var bestTimestampRawMs = candidateTimestampsRawMs.first()
            val startAllNs = System.nanoTime()
            var decodeCurrNs = 0L
            var decodeNbrNs = 0L
            var tensorNs = 0L
            var onnxNs = 0L
            var postNs = 0L
            val videoAspectWOverH = dispW.toDouble() / dispH.coerceAtLeast(1).toDouble()
            // PLT-14: starting frames first; a frame the lifter/size checks left empty is retried a little later.
            val frameQueue = PlateCandidateFrameQueue(
                candidateTimestampsMs = candidateTimestampsRawMs,
                lastUsableTimestampMs = clipOriginRawMs + (durMs - 33L).coerceAtLeast(0L),
                thresholds = thresholds
            )

            while (true) {
                val candRawMs = frameQueue.next() ?: break
                val clipMs = (candRawMs - clipOriginRawMs).coerceIn(0L, (durMs - 33L).coerceAtLeast(0L))
                val tDec0 = System.nanoTime()
                val currBmp = fetchScaledUpright(clipMs) ?: continue
                decodeCurrNs += System.nanoTime() - tDec0
                try {
                    val tTen0 = System.nanoTime()
                    val bw = currBmp.width
                    val bh = currBmp.height
                    val currPx = IntArray(bw * bh)
                    currBmp.getPixels(currPx, 0, bw, 0, 0, bw, bh)

                    // Aspect-preserving top-left-padded RGB CHW float32 tensor in [0, 1]
                    floatData.fill(0f)
                    val planeSize = inputSize * inputSize
                    val gOffset = planeSize
                    val bOffset = planeSize * 2
                    val inv255 = 1.0f / 255.0f
                    val copyH = min(bh, inputSize)
                    val copyW = min(bw, inputSize)
                    for (y in 0 until copyH) {
                        val srcRow = y * bw
                        val dstRow = y * inputSize
                        for (x in 0 until copyW) {
                            val px = currPx[srcRow + x]
                            val dst = dstRow + x
                            floatData[dst] = ((px shr 16) and 0xFF) * inv255
                            floatData[gOffset + dst] = ((px shr 8) and 0xFF) * inv255
                            floatData[bOffset + dst] = (px and 0xFF) * inv255
                        }
                    }

                    tensorNs += System.nanoTime() - tTen0
                    val rescueScore = thresholds.pltOfflineFaceRescueMinScore
                    val decodeMinScore = if (PlateFaceMatcher.isAnyEnabled(thresholds) && rescueScore.isFinite() && rescueScore > 0.0) {
                        min(thresholds.pltOfflineMinScore, rescueScore)
                    } else {
                        thresholds.pltOfflineMinScore
                    }
                    val decoded = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatData), inputShape).use { tensor ->
                        val tOnnx0 = System.nanoTime()
                        session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                            onnxNs += System.nanoTime() - tOnnx0
                            val tPost0 = System.nanoTime()
                            val logitsOut = flattenLogits(result.get(0).value)
                            val boxesOut = flattenBoxes(result.get(1).value)
                            val out = OfflinePlateSelector.decodeDfineOutputs(
                                logits = logitsOut,
                                predBoxes = boxesOut,
                                contentWidthPx = copyW,
                                contentHeightPx = copyH,
                                minScore = decodeMinScore
                            )
                            postNs += System.nanoTime() - tPost0
                            out
                        }
                    }
                    // PLT-14: defer ±350 ms OPTION_CLOSEST neighbor decodes until D-FINE returns at least one box.
                    withMotionNeighborsIfDetected(
                        hasDetections = decoded.isNotEmpty(),
                        clipMs = clipMs,
                        durMs = durMs,
                        fetch = ::fetchScaledUpright,
                        recycle = Bitmap::recycle
                    ) { prevBmp, nextBmp, nbrDecodeNs ->
                        decodeNbrNs += nbrDecodeNs
                        val tPost1 = System.nanoTime()

                        val currLuma = pixelsToLuma(currPx)
                        val prevPixels = prevBmp?.let { matchingPixels(it, bw, bh) }
                        val nextPixels = nextBmp?.let { matchingPixels(it, bw, bh) }
                        val prevLuma = prevPixels?.let(::pixelsToLuma) ?: currLuma
                        val nextLuma = nextPixels?.let(::pixelsToLuma) ?: currLuma

                        val withMotion = decoded.map { det ->
                            val mot = computeBoxMotionEnergy(currLuma, prevLuma, nextLuma, bw, bh, det)
                            det.copy(motionEnergy = mot)
                        }
                        val lifterJoints = if (lifterFrames.isEmpty()) {
                            null
                        } else {
                            OfflinePlateSelector.lifterJointsAt(lifterFrames, candRawMs, videoAspectWOverH, thresholds)
                        }
                        val selection = OfflinePlateSelector.selectMovingPlateInFrame(
                            candidates = withMotion,
                            imageWidthPx = bw,
                            imageHeightPx = bh,
                            thresholds = thresholds,
                            lifterJoints = lifterJoints,
                            poseScaleNormPerCm = poseScaleNormPerCm,
                            poseSizeReliable = poseSizeReliable
                        )
                        if (selection.emptiedByChecks) {
                            frameQueue.retryLater(candRawMs)
                        }
                        val neighbors = listOfNotNull(prevPixels, nextPixels)
                        val frameBest = selection.best
                        if (frameBest != null && (bestOverall == null || frameBest.rank > bestOverall.rank)) {
                            // Reuse the two motion frames; no extra decode, media storage or network request.
                            val match = PlateFaceMatcher.identifyMovingFace(
                                frameBest.detection, bw, bh, currPx, neighbors, thresholds
                            )
                            if (match != null || bestFaceMatch == null || OfflinePlateSelector.shouldEarlyExit(frameBest, thresholds)) {
                                bestOverall = frameBest
                                bestTimestampRawMs = candRawMs
                                bestFaceMatch = match
                            }
                            if (OfflinePlateSelector.shouldEarlyExit(frameBest, thresholds) &&
                                (bestFaceMatch != null || frameBest.detection.heightFrac >= 0.14)
                            ) {
                                postNs += System.nanoTime() - tPost1
                                break
                            }
                        }
                        // PLT-23: Visual-face-only rescue for small change plates below D-FINE's primary score/motion gate
                        // or occluded by an oversized low-confidence sleeve box.
                        if (bestFaceMatch == null &&
                            (bestOverall == null || !OfflinePlateSelector.shouldEarlyExit(bestOverall, thresholds))
                        ) {
                            val rescueList = OfflinePlateSelector.selectFaceRescueCandidates(
                                candidates = withMotion,
                                imageWidthPx = bw,
                                imageHeightPx = bh,
                                thresholds = thresholds,
                                lifterJoints = lifterJoints,
                                poseScaleNormPerCm = poseScaleNormPerCm,
                                poseSizeReliable = poseSizeReliable,
                                primaryBox = bestOverall?.detection
                            )
                            for (cand in rescueList) {
                                val match = PlateFaceMatcher.identifyMovingFace(cand, bw, bh, currPx, neighbors, thresholds)
                                if (match != null) {
                                    val rank = cand.score * min(cand.motionEnergy, 35.0) * (0.6 + 2.5 * cand.heightFrac)
                                    bestOverall = ScoredPlateCandidate(cand, rank)
                                    bestTimestampRawMs = candRawMs
                                    bestFaceMatch = match
                                    break
                                }
                            }
                        }
                        postNs += System.nanoTime() - tPost1
                    }
                } finally {
                    currBmp.recycle()
                }
            }

            val elapsedMs = (System.nanoTime() - startAllNs) / 1_000_000L
            val split = "decodeCurr=${decodeCurrNs / 1_000_000L}ms decodeNbr=${decodeNbrNs / 1_000_000L}ms " +
                "tensor=${tensorNs / 1_000_000L}ms onnx=${onnxNs / 1_000_000L}ms post=${postNs / 1_000_000L}ms"
            val winner = bestOverall ?: run {
                Log.i(
                    TAG,
                    "Offline D-FINE miss on ${videoFile.name} in ${elapsedMs}ms over ${frameQueue.framesLookedAt} frames ($split)"
                )
                return null
            }
            Log.i(
                TAG,
                "Offline D-FINE hit on ${videoFile.name} in ${elapsedMs}ms over ${frameQueue.framesLookedAt} frames ($split): score=${"%.2f".format(winner.detection.score)} " +
                    "mot=${"%.1f".format(winner.detection.motionEnergy)} box=[${"%.3f".format(winner.detection.left)},${"%.3f".format(winner.detection.top)}," +
                    "${"%.3f".format(winner.detection.right)},${"%.3f".format(winner.detection.bottom)}]"
            )
            val anchor = OfflinePlateSelector.buildOfflineAnchorBox(
                timestampMs = bestTimestampRawMs,
                candidate = winner.detection,
                poseScaleNormPerCm = poseScaleNormPerCm,
                poseSizeReliable = poseSizeReliable,
                thresholds = thresholds
            )
            val matched = bestFaceMatch
            if (matched != null) PlateFaceMatcher.applyMatch(anchor, matched, thresholds) else anchor
        } catch (t: Throwable) {
            Log.w(TAG, "Offline D-FINE plate detection failed on ${videoFile.name}", t)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun pixelsToLuma(pixels: IntArray): IntArray = IntArray(pixels.size) { i ->
        val c = pixels[i]
        (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
    }

    private fun matchingPixels(bmp: Bitmap, expectedW: Int, expectedH: Int): IntArray? {
        if (bmp.width != expectedW || bmp.height != expectedH) return null
        val px = IntArray(expectedW * expectedH)
        bmp.getPixels(px, 0, expectedW, 0, 0, expectedW, expectedH)
        return px
    }

    private fun computeBoxMotionEnergy(
        currLuma: IntArray,
        prevLuma: IntArray,
        nextLuma: IntArray,
        w: Int,
        h: Int,
        det: RawPlateDetection
    ): Double {
        val x1 = (det.left * w).roundToInt().coerceIn(0, (w - 1).coerceAtLeast(0))
        val y1 = (det.top * h).roundToInt().coerceIn(0, (h - 1).coerceAtLeast(0))
        val x2 = (det.right * w).roundToInt().coerceIn(x1 + 1, w)
        val y2 = (det.bottom * h).roundToInt().coerceIn(y1 + 1, h)
        var sumDiff = 0L
        var count = 0L
        for (y in y1 until y2) {
            val row = y * w
            for (x in x1 until x2) {
                val idx = row + x
                val c = currLuma[idx]
                sumDiff += abs(c - prevLuma[idx]) + abs(c - nextLuma[idx])
                count += 1L
            }
        }
        return if (count > 0L) (sumDiff.toDouble() / (2.0 * count)) else 0.0
    }

    @Suppress("UNCHECKED_CAST")
    private fun flattenLogits(raw: Any?): FloatArray {
        val batch = raw as? Array<*> ?: return FloatArray(0)
        val queries = batch.firstOrNull() as? Array<*> ?: return FloatArray(0)
        return FloatArray(queries.size) { i ->
            val cls = queries[i] as? FloatArray
            cls?.firstOrNull() ?: -20f
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun flattenBoxes(raw: Any?): FloatArray {
        val batch = raw as? Array<*> ?: return FloatArray(0)
        val queries = batch.firstOrNull() as? Array<*> ?: return FloatArray(0)
        val out = FloatArray(queries.size * 4)
        for (i in queries.indices) {
            val coords = queries[i] as? FloatArray ?: continue
            if (coords.size >= 4) {
                val base = i * 4
                out[base] = coords[0]
                out[base + 1] = coords[1]
                out[base + 2] = coords[2]
                out[base + 3] = coords[3]
            }
        }
        return out
    }

    companion object {
        private const val TAG = "OnnxDfinePlateDetector"
        const val MODEL_ASSET_NAME = "plate_detector_dfine.onnx"
        private const val INPUT_NAME = "pixel_values"
        @PublishedApi
        internal const val MOTION_DELTA_MS = 350L

        @Volatile
        private var cachedSession: OrtSession? = null
        @Volatile
        private var assetChecked: Boolean = false
        @Volatile
        private var assetPresent: Boolean = false

        fun hasAssetModel(context: Context): Boolean {
            if (assetChecked) return assetPresent
            val present = runCatching {
                context.assets.list("")?.contains(MODEL_ASSET_NAME) == true
            }.getOrDefault(false)
            assetPresent = present
            assetChecked = true
            return present
        }

        private fun getOrCreateSession(context: Context): OrtSession? {
            cachedSession?.let { return it }
            if (!hasAssetModel(context)) return null
            synchronized(this) {
                cachedSession?.let { return it }
                return runCatching {
                    val modelDir = File(context.filesDir, "models").apply { mkdirs() }
                    val localFile = File(modelDir, MODEL_ASSET_NAME)
                    val assetSize = runCatching {
                        context.assets.openFd(MODEL_ASSET_NAME).use { it.length }
                    }.getOrDefault(-1L)
                    if (!localFile.exists() || (assetSize > 0L && localFile.length() != assetSize)) {
                        val tmp = File(modelDir, "$MODEL_ASSET_NAME.part")
                        context.assets.open(MODEL_ASSET_NAME).use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output) }
                        }
                        if (localFile.exists()) localFile.delete()
                        tmp.renameTo(localFile)
                    }
                    val opts = OrtSession.SessionOptions().apply {
                        setIntraOpNumThreads(max(2, min(4, Runtime.getRuntime().availableProcessors() / 2)))
                        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    }
                    val env = OrtEnvironment.getEnvironment()
                    val tLoad0 = System.nanoTime()
                    val session = env.createSession(localFile.absolutePath, opts)
                    val loadMs = (System.nanoTime() - tLoad0) / 1_000_000L
                    cachedSession = session
                    Log.i(TAG, "Loaded offline D-FINE plate detector (${localFile.length() / 1_000_000} MB) in ${loadMs}ms")
                    session
                }.onFailure {
                    Log.w(TAG, "Failed to initialize ONNX D-FINE plate detector", it)
                }.getOrNull()
            }
        }
    }
}

/**
 * PLT-14: fetches `clipMs ± 350 ms` neighbor frames only when [hasDetections] is true, and guarantees both
 * acquired frames are passed to [recycle] on normal completion, non-local `break`, or exception (including
 * when the second fetch throws after the first succeeds).
 */
internal inline fun <T> withMotionNeighborsIfDetected(
    hasDetections: Boolean,
    clipMs: Long,
    durMs: Long,
    fetch: (Long) -> T?,
    recycle: (T) -> Unit,
    block: (prev: T?, next: T?, decodeNs: Long) -> Unit
): Boolean {
    if (!hasDetections) return false
    var prev: T? = null
    var next: T? = null
    return try {
        val t0 = System.nanoTime()
        prev = fetch((clipMs - OnnxDfinePlateDetector.MOTION_DELTA_MS).coerceAtLeast(0L))
        next = fetch(min(durMs, clipMs + OnnxDfinePlateDetector.MOTION_DELTA_MS))
        val decodeNs = System.nanoTime() - t0
        block(prev, next, decodeNs)
        true
    } finally {
        prev?.let(recycle)
        next?.let(recycle)
    }
}
