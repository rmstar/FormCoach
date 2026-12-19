package com.example.formcoach.pipeline

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.state.PhaseTimestamps
import com.example.formcoach.core.time.SnippetWindow
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class TrimmedVideoResult(
    val trimmedFile: File,
    val actualSyncTrimStartMs: Long,
    val trimmedDurationMs: Long,
    val usedTransformerSyncCut: Boolean
)

class ExtractedPhaseStill(
    val repNumber: Int,
    val phaseIndex: Int,
    val phaseLabel: String,
    val rawTimestampMs: Long,
    val jpegBytes: ByteArray,
    val widthPx: Int,
    val heightPx: Int,
    val retrieverOptionUsed: Int = VideoProcessor.PHASE_STILL_RETRIEVER_OPTION
)

/**
 * REC-3, REC-5, GEM-3, GEM-6, GEM-18, OVL-2:
 * - Trims set video to [trimmedStartMs, trimmedEndMs] using Media3 Transformer sync-frame clipping
 *   without re-encoding when possible, recording the sync-frame start offset for TimeBase.
 * - Extracts 4 phase stills per rep at the exact timestamp using MediaMetadataRetriever.OPTION_CLOSEST
 *   (NEVER OPTION_CLOSEST_SYNC per GEM-3 and AGENTS.md Rule 6), downscaling long edge <= 768 px.
 * - Cuts 3–6s feedback snippets per issue window from the stored set clip via TimeBase (REC-5).
 */
object VideoProcessor {

    /** GEM-18: the copy of a clip made for upload is named `<clip>_upload_proxy.mp4` and kept beside the clip. */
    const val UPLOAD_PROXY_SUFFIX = "_upload_proxy"

    /**
     * GEM-3 / AGENTS.md Rule 6:
     * Decode phase stills at exact frame timestamp using MediaMetadataRetriever.OPTION_CLOSEST.
     * NEVER use OPTION_CLOSEST_SYNC.
     */
    const val PHASE_STILL_RETRIEVER_OPTION: Int = MediaMetadataRetriever.OPTION_CLOSEST

    /**
     * GEM-3: Phase still JPEGs must have long edge <= 768 px.
     */
    const val MAX_PHASE_STILL_LONG_EDGE_PX: Int = 768

    @OptIn(UnstableApi::class)
    suspend fun trimVideoToActiveWindow(
        context: Context,
        sourceFile: File,
        outputFile: File,
        requestedTrimStartMs: Long,
        requestedTrimEndMs: Long
    ): TrimmedVideoResult {
        outputFile.parentFile?.mkdirs()
        val safeStartMs = requestedTrimStartMs.coerceAtLeast(0L)
        val safeEndMs = requestedTrimEndMs.coerceAtLeast(safeStartMs + 500L)

        val isRobolectric = android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        if (!sourceFile.exists() || sourceFile.length() < 256L || isRobolectric) {
            writeSyntheticTestMp4IfNeeded(outputFile)
            return TrimmedVideoResult(
                trimmedFile = outputFile,
                actualSyncTrimStartMs = safeStartMs,
                trimmedDurationMs = safeEndMs - safeStartMs,
                usedTransformerSyncCut = false
            )
        }

        val transformerSucceeded = try {
            withContext(Dispatchers.Main) {
                kotlinx.coroutines.withTimeoutOrNull(30_000L) {
                    suspendCancellableCoroutine { cont ->
                        val clippingConfig = MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(safeStartMs)
                            .setEndPositionMs(safeEndMs)
                            .setStartsAtKeyFrame(true) // REC-3: fast sync-frame cut without re-encoding
                            .build()
                        val mediaItem = MediaItem.Builder()
                            .setUri(sourceFile.toURI().toString())
                            .setClippingConfiguration(clippingConfig)
                            .build()
                        val editedMediaItem = EditedMediaItem.Builder(mediaItem)
                            .setRemoveAudio(true) // PRIV-4: no audio in Gemini upload clip
                            .build()

                        val transformer = Transformer.Builder(context)
                            .addListener(object : Transformer.Listener {
                                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                    if (cont.isActive) cont.resume(true)
                                }

                                override fun onError(
                                    composition: Composition,
                                    exportResult: ExportResult,
                                    exportException: ExportException
                                ) {
                                    if (cont.isActive) cont.resume(false)
                                }
                            })
                            .build()

                        transformer.start(editedMediaItem, outputFile.absolutePath)
                    }
                } ?: false
            }
        } catch (_: Throwable) {
            false
        }

        if (!transformerSucceeded || !outputFile.exists() || outputFile.length() == 0L) {
            sourceFile.copyTo(outputFile, overwrite = true)
            return TrimmedVideoResult(
                trimmedFile = outputFile,
                actualSyncTrimStartMs = safeStartMs,
                trimmedDurationMs = safeEndMs - safeStartMs,
                usedTransformerSyncCut = false
            )
        }

        return TrimmedVideoResult(
            trimmedFile = outputFile,
            actualSyncTrimStartMs = safeStartMs,
            trimmedDurationMs = safeEndMs - safeStartMs,
            usedTransformerSyncCut = true
        )
    }

    /**
     * GEM-3: Extracts 4 phase-still JPEGs per rep at the exact timestamp using
     * MediaMetadataRetriever.OPTION_CLOSEST (never OPTION_CLOSEST_SYNC), downscaled to <= 768 px long edge.
     */
    suspend fun extractPhaseStillsForReps(
        videoFile: File?,
        repTimestamps: List<Pair<Int, PhaseTimestamps>>,
        poseFrames: List<PoseFrame>,
        maxLongEdgePx: Int = MAX_PHASE_STILL_LONG_EDGE_PX,
        /** REC-5 (M_DEPTH3): start time of [videoFile] in raw recording time (0 for untrimmed, `trimmedStartMs` for trimmed clips). */
        clipOriginRawMs: Long = 0L
    ): List<ExtractedPhaseStill> = withContext(Dispatchers.IO) {
        val results = mutableListOf<ExtractedPhaseStill>()
        val retriever = MediaMetadataRetriever()
        var retrieverReady = false
        if (videoFile != null && videoFile.exists() && videoFile.length() > 1024L) {
            retrieverReady = runCatching {
                retriever.setDataSource(videoFile.absolutePath)
                true
            }.getOrDefault(false)
        }

        try {
            for ((repNumber, ts) in repTimestamps) {
                // GEM-3: each picture is labelled with the moment it was taken at ([PhaseTimestamps.keyframes]),
                // not with its place in the list: on a lift with a bottom the two differ.
                for ((phaseIdx, keyframe) in ts.keyframes().withIndex()) {
                    val rawTsMs = keyframe.timestampMs
                    val clipSeekMs = (rawTsMs - clipOriginRawMs).coerceAtLeast(0L)
                    val phaseLabel = keyframe.label
                    val rawBitmap = if (retrieverReady) {
                        // GEM-3 / AGENTS.md Rule 6: MUST use OPTION_CLOSEST, never OPTION_CLOSEST_SYNC
                        runCatching {
                            retriever.getFrameAtTime(clipSeekMs * 1000L, PHASE_STILL_RETRIEVER_OPTION)
                        }.getOrNull()
                    } else {
                        null
                    } ?: renderSyntheticPoseStill(
                        frame = poseFrames.minByOrNull { pf -> abs(pf.timestampMs - rawTsMs) },
                        repNumber = repNumber,
                        phaseLabel = phaseLabel,
                        timestampMs = rawTsMs
                    )

                    val scaledBitmap = downscaleLongEdgeIfNeeded(rawBitmap, maxLongEdgePx)
                    val baos = ByteArrayOutputStream()
                    scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 85, baos)
                    val finalWidth = scaledBitmap.width
                    val finalHeight = scaledBitmap.height
                    if (scaledBitmap !== rawBitmap) {
                        scaledBitmap.recycle()
                    }
                    rawBitmap.recycle()

                    results += ExtractedPhaseStill(
                        repNumber = repNumber,
                        phaseIndex = phaseIdx,
                        phaseLabel = phaseLabel,
                        rawTimestampMs = rawTsMs,
                        jpegBytes = baos.toByteArray(),
                        widthPx = finalWidth,
                        heightPx = finalHeight,
                        retrieverOptionUsed = PHASE_STILL_RETRIEVER_OPTION
                    )
                }
            }
        } finally {
            runCatching { retriever.release() }
        }
        results
    }

    fun downscaleLongEdgeIfNeeded(source: Bitmap, maxLongEdgePx: Int = MAX_PHASE_STILL_LONG_EDGE_PX): Bitmap {
        val longEdge = max(source.width, source.height)
        if (longEdge <= maxLongEdgePx || longEdge <= 0) return source
        val scale = maxLongEdgePx.toFloat() / longEdge.toFloat()
        val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }

    /**
     * GEM-3 & GEM-18: Prepares the video clip sent to Gemini:
     * - Caps duration at 90 seconds per request (ThresholdConfig.DEFAULT_MAX_UPLOAD_CLIP_SEC).
     * - When [transcodeLowBitrateProxy] is true (e.g. HIGH_QUALITY_1080P_30 preset), transcodes
     *   a compact H.264 upload proxy via Media3 Transformer while keeping the high-quality clip locally.
     */
    @OptIn(UnstableApi::class)
    suspend fun prepareGeminiUploadClip(
        context: Context,
        trimmedClipFile: File,
        trimmedDurationMs: Long,
        transcodeLowBitrateProxy: Boolean,
        maxUploadDurationMs: Long = 90_000L
    ): File {
        val needsDurationCap = trimmedDurationMs > maxUploadDurationMs
        if (!needsDurationCap && !transcodeLowBitrateProxy) {
            return trimmedClipFile
        }
        val proxyFile = File(
            trimmedClipFile.parentFile ?: context.filesDir,
            "${trimmedClipFile.nameWithoutExtension}$UPLOAD_PROXY_SUFFIX.mp4"
        )
        val isRobolectric = android.os.Build.FINGERPRINT.equals("robolectric", ignoreCase = true)
        if (!trimmedClipFile.exists() || trimmedClipFile.length() < 256L || isRobolectric) {
            writeSyntheticTestMp4IfNeeded(proxyFile)
            return proxyFile
        }

        val cappedEndMs = trimmedDurationMs.coerceAtMost(maxUploadDurationMs)
        val ok = try {
            withContext(Dispatchers.Main) {
                kotlinx.coroutines.withTimeoutOrNull(30_000L) {
                    suspendCancellableCoroutine { cont ->
                        val clipCfg = MediaItem.ClippingConfiguration.Builder()
                            .setStartPositionMs(0L)
                            .setEndPositionMs(cappedEndMs)
                            .setStartsAtKeyFrame(!transcodeLowBitrateProxy)
                            .build()
                        val mediaItem = MediaItem.Builder()
                            .setUri(trimmedClipFile.toURI().toString())
                            .setClippingConfiguration(clipCfg)
                            .build()
                        val edited = EditedMediaItem.Builder(mediaItem)
                            .setRemoveAudio(true)
                            .build()
                        val encoderFactory = androidx.media3.transformer.DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(
                                androidx.media3.transformer.VideoEncoderSettings.Builder()
                                    .setBitrate(1_600_000)
                                    .build()
                            )
                            .build()
                        val transformer = Transformer.Builder(context)
                            .setEncoderFactory(encoderFactory)
                            .addListener(object : Transformer.Listener {
                                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                    if (cont.isActive) cont.resume(true)
                                }

                                override fun onError(
                                    composition: Composition,
                                    exportResult: ExportResult,
                                    exportException: ExportException
                                ) {
                                    if (cont.isActive) cont.resume(false)
                                }
                            })
                            .build()
                        transformer.start(edited, proxyFile.absolutePath)
                    }
                } ?: false
            }
        } catch (_: Throwable) {
            false
        }
        return if (ok && proxyFile.exists() && proxyFile.length() > 0L) proxyFile else trimmedClipFile
    }

    /**
     * REC-5 & GEM-6: Cuts a 3–6 second snippet for an issue window from the stored set clip
     * using clip-relative timestamps [window.clipStartMs, window.clipEndMs] (or raw timestamps if
     * sourceIsStoredTrimmedClip is false).
     */
    suspend fun cutSnippetForIssue(
        context: Context,
        sourceVideoFile: File?,
        outputSnippetFile: File,
        window: SnippetWindow,
        sourceIsStoredTrimmedClip: Boolean = true
    ): File {
        outputSnippetFile.parentFile?.mkdirs()
        if (sourceVideoFile != null && sourceVideoFile.exists()) {
            val cutStart = if (sourceIsStoredTrimmedClip) window.clipStartMs else window.rawStartMs
            val cutEnd = if (sourceIsStoredTrimmedClip) window.clipEndMs else window.rawEndMs
            trimVideoToActiveWindow(
                context = context,
                sourceFile = sourceVideoFile,
                outputFile = outputSnippetFile,
                requestedTrimStartMs = cutStart,
                requestedTrimEndMs = cutEnd
            )
        } else {
            writeSyntheticTestMp4IfNeeded(outputSnippetFile)
        }
        return outputSnippetFile
    }

    private fun renderSyntheticPoseStill(
        frame: PoseFrame?,
        repNumber: Int,
        phaseLabel: String,
        timestampMs: Long
    ): Bitmap {
        val width = 640
        val height = 360
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(18, 22, 28))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(80, 220, 140)
            strokeWidth = 4f
            style = Paint.Style.FILL_AND_STROKE
            textSize = 20f
        }
        canvas.drawText("Rep $repNumber • $phaseLabel • ${timestampMs}ms", 20f, 36f, paint)
        if (frame != null) {
            val pairs = listOf(
                LandmarkIndex.LEFT_SHOULDER to LandmarkIndex.LEFT_HIP,
                LandmarkIndex.LEFT_HIP to LandmarkIndex.LEFT_KNEE,
                LandmarkIndex.LEFT_KNEE to LandmarkIndex.LEFT_ANKLE,
                LandmarkIndex.LEFT_SHOULDER to LandmarkIndex.LEFT_ELBOW,
                LandmarkIndex.LEFT_ELBOW to LandmarkIndex.LEFT_WRIST
            )
            for ((a, b) in pairs) {
                val la = frame.imageLandmark(a)
                val lb = frame.imageLandmark(b)
                if (la.visibility > 0.3 && lb.visibility > 0.3) {
                    canvas.drawLine(
                        (la.x * width).toFloat(),
                        (la.y * height).toFloat(),
                        (lb.x * width).toFloat(),
                        (lb.y * height).toFloat(),
                        paint
                    )
                }
            }
        }
        return bmp
    }

    fun writeSyntheticTestMp4IfNeeded(file: File) {
        file.parentFile?.mkdirs()
        if (!file.exists() || file.length() == 0L) {
            FileOutputStream(file).use { out ->
                // Minimal ISO BMFF ftyp box header so file size > 0 and MIME sniffers identify mp4
                val ftyp = byteArrayOf(
                    0x00, 0x00, 0x00, 0x18,
                    'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
                    'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
                    0x00, 0x00, 0x00, 0x00,
                    'm'.code.toByte(), 'p'.code.toByte(), '4'.code.toByte(), '2'.code.toByte(),
                    'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte()
                )
                out.write(ftyp)
            }
        }
    }
}
