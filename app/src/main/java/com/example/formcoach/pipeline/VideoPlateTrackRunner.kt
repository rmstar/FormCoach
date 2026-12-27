package com.example.formcoach.pipeline

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.Image
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Log
import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.AiRepTime
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.pose.BarbellPlateTracker
import com.example.formcoach.core.pose.PlateTrackedSetResult
import com.example.formcoach.core.pose.RgbFrame
import com.example.formcoach.core.pose.YuvColorFormat
import com.example.formcoach.core.pose.YuvToRgb
import com.example.formcoach.core.pose.YuvUprightPlan
import com.example.formcoach.core.time.RecordingTimeMapping
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PLT-1..PLT-5, PLT-9..PLT-13: Extracts the single upright JPEG anchor frame (OPTION_CLOSEST),
 * optionally selects a peak-motion anchor frame directly from video without Gemini `rep_times`,
 * and streams the recorded video through [BarbellPlateTracker] with bounded memory (<35 MB)
 * to measure every barbell rep across all plate sizes.
 */
interface PlateTrackRunner {
    fun extractAnchorJpegBytes(
        videoFile: File,
        anchorTimestampRawMs: Long,
        clipOriginRawMs: Long
    ): ByteArray?

    /**
     * PLT-13 / PLT-23 (M_PSZ3, ADR 18): Decodes the exact frame at [anchorBox.timestampMs] (`OPTION_CLOSEST`),
     * scaled up to <= 1024 px long edge, and draws a crisp cyan rectangle with a dark contrast halo outside
     * [anchorBox] so online Gemini visual sizing inspects the exact D-FINE plate without jumping to another plate.
     */
    fun extractAnnotatedAnchorJpegBytes(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        clipOriginRawMs: Long
    ): ByteArray? = extractAnchorJpegBytes(videoFile, anchorBox.timestampMs, clipOriginRawMs)

    /**
     * PLT-10: Scans the video on-device at ~2 fps (tiny ~90p frames) to locate the active motion
     * window and a crisp mid-rep peak-motion anchor timestamp in raw recording time `t_rec`,
     * requiring zero MediaPipe landmarks and zero Gemini `rep_times`.
     * Returns `Pair(firstActiveRawMs, anchorRawMs)` or `null` if the video cannot be scanned.
     */
    fun findPeakMotionAnchorRawMs(
        videoFile: File,
        clipOriginRawMs: Long
    ): Pair<Long, Long>? = null

    /**
     * PLT-14: Returns up to 3 well-spaced high-motion timestamps in raw recording time `t_rec`
     * for offline D-FINE plate detection (early rep 1 peak, global peak, and third distinct peak).
     */
    fun findPeakMotionAnchorCandidatesRawMs(
        videoFile: File,
        clipOriginRawMs: Long
    ): List<Long> = findPeakMotionAnchorRawMs(videoFile, clipOriginRawMs)?.let { listOf(it.second) } ?: emptyList()

    /**
     * PLT-14 / PLT-16: width over height of the upright stored video, or null when it cannot be read. Needed to
     * place the tracked lifter's joints (pose-frame coordinates) in the video when a plate pick is checked.
     */
    fun videoAspectWOverH(videoFile: File): Double? = null

    fun trackPlate(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        repWindowsRawMs: List<AiRepTime>,
        liftType: LiftType,
        clipOriginRawMs: Long,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig,
        poseScaleNormPerCm: Double? = null,
        poseSizeReliable: Boolean = false,
        preferWaveSegmentation: Boolean = true
    ): PlateTrackedSetResult
}

/**
 * PLT-20: the colour range and matrix a video declares, as the plate tracker is to read its frames.
 *
 * The decoder's output format is asked first: it has seen the stream itself. What it does not say is taken from
 * the container's track format, and what neither says is read as before M_CNT1 ([YuvColorFormat.UNDECLARED]).
 * Each of the two keys is settled by itself.
 */
object VideoColorFormats {
    fun of(decoderOutput: MediaFormat?, track: MediaFormat?): YuvColorFormat = YuvColorFormat.fromAndroidKeys(
        colorRange = declared(decoderOutput, MediaFormat.KEY_COLOR_RANGE) ?: declared(track, MediaFormat.KEY_COLOR_RANGE),
        colorStandard = declared(decoderOutput, MediaFormat.KEY_COLOR_STANDARD)
            ?: declared(track, MediaFormat.KEY_COLOR_STANDARD)
    )

    /**
     * The format the plate tracker reads a video's frames by. While the switch `pltReadDeclaredVideoColours` is off
     * that is the one it always used ([YuvColorFormat.UNDECLARED]), whatever the video declares.
     */
    fun forPlateTracking(thresholds: ThresholdConfig, decoderOutput: MediaFormat?, track: MediaFormat?): YuvColorFormat =
        if (thresholds.plateFramesReadAsDeclared) of(decoderOutput, track) else YuvColorFormat.UNDECLARED

    /** The key's value when the format declares one; 0 is the platform's "unspecified" and counts as not declared. */
    private fun declared(format: MediaFormat?, key: String): Int? {
        if (format == null || !format.containsKey(key)) return null
        return runCatching { format.getInteger(key) }.getOrNull()?.takeIf { it > 0 }
    }
}

object AndroidVideoPlateTrackRunner : PlateTrackRunner {
    private const val TAG = "VideoPlateTrackRunner"
    private const val ANCHOR_MAX_EDGE_PX = 768
    private const val ANCHOR_JPEG_QUALITY = 88
    private const val SIZING_MAX_EDGE_PX = 1024
    private const val SIZING_JPEG_QUALITY = 90
    private const val BACKWARD_CHUNK_MS = 1_500L
    private const val MAX_FULL_SCAN_DURATION_MS = 90_000L
    private const val SMALL_PLATE_HEIGHT_FRAC_THRESHOLD = 0.08
    private const val MOTION_SCAN_STEP_MS = 500L
    private const val MOTION_SCAN_SHORT_EDGE_PX = 90

    /**
     * PLT-1: Decodes the exact frame at [anchorTimestampRawMs] using `OPTION_CLOSEST` (never sync-frame),
     * already upright-oriented by Android's `MediaMetadataRetriever`, scaled to <= 768 px long edge.
     */
    override fun videoAspectWOverH(videoFile: File): Double? {
        if (!videoFile.exists() || videoFile.length() < 1024L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dispW = if (rot == 90 || rot == 270) metaH else metaW
            val dispH = if (rot == 90 || rot == 270) metaW else metaH
            if (dispW <= 0 || dispH <= 0) null else dispW.toDouble() / dispH.toDouble()
        } catch (t: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    override fun extractAnchorJpegBytes(
        videoFile: File,
        anchorTimestampRawMs: Long,
        clipOriginRawMs: Long
    ): ByteArray? {
        if (!videoFile.exists() || videoFile.length() < 1024L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dispW = if (rot == 90 || rot == 270) metaH else metaW
            val dispH = if (rot == 90 || rot == 270) metaW else metaH
            val scale = (ANCHOR_MAX_EDGE_PX.toDouble() / max(dispW, dispH).coerceAtLeast(1)).coerceAtMost(1.0)
            val targetW = (dispW * scale).roundToInt().coerceAtLeast(160)
            val targetH = (dispH * scale).roundToInt().coerceAtLeast(160)

            val clipMs = (anchorTimestampRawMs - clipOriginRawMs)
                .coerceIn(0L, (durMs - 33L).coerceAtLeast(0L))
            val bmp = retriever.getScaledFrameAtTime(
                clipMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST,
                targetW,
                targetH
            ) ?: retriever.getFrameAtTime(clipMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: return null
            try {
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, ANCHOR_JPEG_QUALITY, baos)
                baos.toByteArray()
            } finally {
                bmp.recycle()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "extractAnchorJpegBytes failed for ${videoFile.name}", t)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * PLT-13 / PLT-23 (M_PSZ3, ADR 18): Draws a dark contrast halo and bright cyan rectangle slightly outside
     * [anchorBox] on [source] (leaving the interior plate face untouched) and returns a new mutable bitmap.
     */
    fun drawPlateBoxOverlay(source: Bitmap, anchorBox: PlateAnchorBox): Bitmap {
        val annotated = source.copy(Bitmap.Config.ARGB_8888, true)
        val w = annotated.width.toFloat()
        val h = annotated.height.toFloat()
        val strokePx = (max(w, h) * 0.005f).coerceIn(3f, 8f)
        val haloPx = strokePx + 3f
        // Expand outward by half the halo stroke so the interior plate face and rim pixels stay unmodified.
        val inset = -haloPx * 0.5f
        val rect = RectF(
            ((anchorBox.left.toFloat() * w) + inset).coerceIn(haloPx * 0.5f, w - haloPx * 0.5f),
            ((anchorBox.top.toFloat() * h) + inset).coerceIn(haloPx * 0.5f, h - haloPx * 0.5f),
            ((anchorBox.right.toFloat() * w) - inset).coerceIn(haloPx * 0.5f, w - haloPx * 0.5f),
            ((anchorBox.bottom.toFloat() * h) - inset).coerceIn(haloPx * 0.5f, h - haloPx * 0.5f)
        )
        val canvas = Canvas(annotated)
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(220, 0, 0, 0)
            strokeWidth = haloPx
        }
        val cyanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(0, 255, 255)
            strokeWidth = strokePx
        }
        canvas.drawRect(rect, haloPaint)
        canvas.drawRect(rect, cyanPaint)
        return annotated
    }

    override fun extractAnnotatedAnchorJpegBytes(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        clipOriginRawMs: Long
    ): ByteArray? {
        if (!videoFile.exists() || videoFile.length() < 1024L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dispW = if (rot == 90 || rot == 270) metaH else metaW
            val dispH = if (rot == 90 || rot == 270) metaW else metaH
            val scale = (SIZING_MAX_EDGE_PX.toDouble() / max(dispW, dispH).coerceAtLeast(1)).coerceAtMost(1.0)
            val targetW = (dispW * scale).roundToInt().coerceAtLeast(160)
            val targetH = (dispH * scale).roundToInt().coerceAtLeast(160)

            val clipMs = (anchorBox.timestampMs - clipOriginRawMs)
                .coerceIn(0L, (durMs - 33L).coerceAtLeast(0L))
            val raw = retriever.getScaledFrameAtTime(
                clipMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST,
                targetW,
                targetH
            ) ?: retriever.getFrameAtTime(clipMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: return null
            val annotated = try {
                drawPlateBoxOverlay(raw, anchorBox)
            } finally {
                raw.recycle()
            }
            try {
                val baos = ByteArrayOutputStream()
                annotated.compress(Bitmap.CompressFormat.JPEG, SIZING_JPEG_QUALITY, baos)
                baos.toByteArray()
            } finally {
                annotated.recycle()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "extractAnnotatedAnchorJpegBytes failed for ${videoFile.name}", t)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * PLT-17: Extracts an upright `OPTION_CLOSEST` bitmap (<= 768 px long edge) at [anchorTimestampRawMs]
     * for the manual 1-tap barbell plate picker dialog.
     */
    fun extractAnchorBitmap(
        videoFile: File,
        anchorTimestampRawMs: Long,
        clipOriginRawMs: Long
    ): Bitmap? {
        if (!videoFile.exists() || videoFile.length() < 1024L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dispW = if (rot == 90 || rot == 270) metaH else metaW
            val dispH = if (rot == 90 || rot == 270) metaW else metaH
            val scale = (ANCHOR_MAX_EDGE_PX.toDouble() / max(dispW, dispH).coerceAtLeast(1)).coerceAtMost(1.0)
            val targetW = (dispW * scale).roundToInt().coerceAtLeast(160)
            val targetH = (dispH * scale).roundToInt().coerceAtLeast(160)
            val clipMs = (anchorTimestampRawMs - clipOriginRawMs)
                .coerceIn(0L, (durMs - 33L).coerceAtLeast(0L))
            val raw = retriever.getScaledFrameAtTime(
                clipMs * 1000L,
                MediaMetadataRetriever.OPTION_CLOSEST,
                targetW,
                targetH
            ) ?: retriever.getFrameAtTime(clipMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
            if (raw != null && raw.config != Bitmap.Config.ARGB_8888) {
                val copy = raw.copy(Bitmap.Config.ARGB_8888, false)
                raw.recycle()
                copy
            } else raw
        } catch (t: Throwable) {
            Log.w(TAG, "extractAnchorBitmap failed for ${videoFile.name}", t)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * PLT-10: Lightweight ~2 fps frame-difference scan (~90p) to pick a clean mid-rep anchor frame
     * directly from motion energy, independent of MediaPipe landmarks and Gemini `rep_times`.
     */
    override fun findPeakMotionAnchorRawMs(
        videoFile: File,
        clipOriginRawMs: Long
    ): Pair<Long, Long>? {
        val scan = scanMotionCandidates(videoFile, clipOriginRawMs) ?: return null
        return scan.first to scan.second.first()
    }

    /**
     * PLT-14: Returns up to 3 well-spaced high-motion raw timestamps for offline plate detection.
     */
    override fun findPeakMotionAnchorCandidatesRawMs(
        videoFile: File,
        clipOriginRawMs: Long
    ): List<Long> = scanMotionCandidates(videoFile, clipOriginRawMs)?.second ?: emptyList()

    private fun scanMotionCandidates(
        videoFile: File,
        clipOriginRawMs: Long
    ): Pair<Long, List<Long>>? {
        if (!videoFile.exists() || videoFile.length() < 1024L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (durMs < 500L) return null
            val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dispW = if (rot == 90 || rot == 270) metaH else metaW
            val dispH = if (rot == 90 || rot == 270) metaW else metaH
            val scale = min(1.0, MOTION_SCAN_SHORT_EDGE_PX.toDouble() / min(dispW, dispH).coerceAtLeast(1))
            val outW = (dispW * scale).roundToInt().coerceAtLeast(64)
            val outH = (dispH * scale).roundToInt().coerceAtLeast(64)

            val times = ArrayList<Long>()
            val energies = ArrayList<Double>()
            var prevLuma: IntArray? = null
            var tMs = 0L
            while (tMs <= durMs) {
                val rawBmp = retriever.getScaledFrameAtTime(
                    tMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    outW,
                    outH
                )
                if (rawBmp != null) {
                    val bmp = if (rawBmp.config != Bitmap.Config.ARGB_8888) {
                        val c = rawBmp.copy(Bitmap.Config.ARGB_8888, false)
                        rawBmp.recycle()
                        c
                    } else rawBmp
                    val bw = bmp.width
                    val bh = bmp.height
                    val px = IntArray(bw * bh)
                    bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
                    bmp.recycle()
                    val luma = IntArray(px.size) { i ->
                        val c = px[i]
                        (((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
                    }
                    val prev = prevLuma
                    val energy = if (prev != null && prev.size == luma.size) {
                        var sum = 0L
                        for (i in luma.indices) sum += abs(luma[i] - prev[i])
                        sum.toDouble() / luma.size
                    } else 0.0
                    prevLuma = luma
                    times.add(tMs)
                    energies.add(energy)
                }
                tMs += MOTION_SCAN_STEP_MS
            }
            if (times.size < 3) {
                val mid = durMs / 2L
                return clipOriginRawMs to listOf(clipOriginRawMs + mid)
            }
            val edgePadMs = if (durMs > 5_000L) 800L else 0L
            val smoothed = DoubleArray(energies.size) { i ->
                val a = energies[max(0, i - 1)]
                val b = energies[i]
                val c = energies[min(energies.lastIndex, i + 1)]
                0.25 * a + 0.50 * b + 0.25 * c
            }
            var bestIdx = times.size / 2
            var maxEnergy = -1.0
            for (i in times.indices) {
                if (times[i] < edgePadMs || times[i] > durMs - edgePadMs) continue
                if (smoothed[i] > maxEnergy) {
                    maxEnergy = smoothed[i]
                    bestIdx = i
                }
            }
            if (maxEnergy < 1.2) {
                val mid = durMs / 2L
                return clipOriginRawMs to listOf(clipOriginRawMs + mid)
            }
            val activeThresh = maxEnergy * 0.30
            val firstActiveIdx = times.indices.firstOrNull {
                times[it] >= edgePadMs && smoothed[it] >= activeThresh
            } ?: bestIdx
            val firstActiveClipMs = times[firstActiveIdx]
            val earlyWindowEnd = min(durMs - edgePadMs, firstActiveClipMs + 5_000L)
            var earlyBestIdx = bestIdx
            var earlyMax = -1.0
            for (i in firstActiveIdx..times.lastIndex) {
                if (times[i] > earlyWindowEnd) break
                if (smoothed[i] > earlyMax) {
                    earlyMax = smoothed[i]
                    earlyBestIdx = i
                }
            }
            val cands = ArrayList<Long>(3)
            val t1 = times[earlyBestIdx]
            val t2 = times[bestIdx]
            cands.add(clipOriginRawMs + t1)
            if (abs(t2 - t1) >= 1_000L) {
                cands.add(clipOriginRawMs + t2)
            }
            // Third well-spaced high-motion frame (>= 2s from t1 and t2) for multi-frame resilience
            var thirdIdx = -1
            var thirdMax = -1.0
            for (i in times.indices) {
                val tm = times[i]
                if (tm < edgePadMs || tm > durMs - edgePadMs) continue
                if (abs(tm - t1) < 2_000L || abs(tm - t2) < 2_000L) continue
                if (smoothed[i] > thirdMax) {
                    thirdMax = smoothed[i]
                    thirdIdx = i
                }
            }
            if (thirdIdx >= 0) {
                cands.add(clipOriginRawMs + times[thirdIdx])
            }
            (clipOriginRawMs + firstActiveClipMs) to cands
        } catch (t: Throwable) {
            Log.w(TAG, "scanMotionCandidates failed for ${videoFile.name}", t)
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    override fun trackPlate(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        repWindowsRawMs: List<AiRepTime>,
        liftType: LiftType,
        clipOriginRawMs: Long,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        preferWaveSegmentation: Boolean
    ): PlateTrackedSetResult {
        if (!videoFile.exists() || videoFile.length() < 1024L) {
            return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "missing_video")
        }
        if (!preferWaveSegmentation && repWindowsRawMs.isEmpty()) {
            return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "missing_video_or_reps")
        }

        val videoDurMs = readVideoDurationMs(videoFile).coerceAtLeast(1_000L)
        val anchorClipMs = (anchorBox.timestampMs - clipOriginRawMs).coerceIn(0L, (videoDurMs - 33L).coerceAtLeast(0L))

        // PLT-9: When wave segmentation is enabled (default), track the full stored clip (capped at 90s around
        // the anchor if untrimmed) so every rep is captured even when Gemini rep_times is empty or misses a rep.
        val firstClipMs: Long
        val lastClipMs: Long
        if (preferWaveSegmentation || repWindowsRawMs.isEmpty()) {
            if (videoDurMs <= MAX_FULL_SCAN_DURATION_MS) {
                firstClipMs = 0L
                lastClipMs = videoDurMs
            } else {
                firstClipMs = (anchorClipMs - MAX_FULL_SCAN_DURATION_MS / 2L).coerceAtLeast(0L)
                lastClipMs = min(videoDurMs, firstClipMs + MAX_FULL_SCAN_DURATION_MS)
            }
        } else {
            val minRawMs = min(anchorBox.timestampMs, repWindowsRawMs.minOf { it.startMs })
            val maxRawMs = max(anchorBox.timestampMs, repWindowsRawMs.maxOf { it.endMs })
            firstClipMs = (minRawMs - clipOriginRawMs - 700L).coerceAtLeast(0L)
            lastClipMs = min(videoDurMs, (maxRawMs - clipOriginRawMs + 700L).coerceAtLeast(firstClipMs + 500L))
        }

        // PLT-13: Adaptive resolution — boost to 360p when tracking smaller plates (< 8% of frame height).
        val baseShortEdge = if (anchorBox.heightFrac < SMALL_PLATE_HEIGHT_FRAC_THRESHOLD) {
            thresholds.pltSmallPlateTargetWidthPx
        } else {
            thresholds.pltTrackTargetWidthPx
        }
        val targetShortEdge = baseShortEdge.roundToInt().coerceIn(160, 480)

        val codecResult = runCatching {
            trackViaMediaCodec(
                videoFile = videoFile,
                anchorBox = anchorBox,
                repWindowsRawMs = repWindowsRawMs,
                liftType = liftType,
                clipOriginRawMs = clipOriginRawMs,
                anchorClipMs = anchorClipMs,
                firstClipMs = firstClipMs,
                lastClipMs = lastClipMs,
                targetShortEdge = targetShortEdge,
                timeMapping = timeMapping,
                thresholds = thresholds,
                poseScaleNormPerCm = poseScaleNormPerCm,
                poseSizeReliable = poseSizeReliable,
                preferWaveSegmentation = preferWaveSegmentation
            )
        }.onFailure {
            Log.w(TAG, "MediaCodec plate track failed on ${videoFile.name}; trying retriever fallback", it)
        }.getOrNull()

        if (codecResult != null && codecResult.totalFramesTracked >= 10) {
            return codecResult
        }

        return trackViaRetrieverFallback(
            videoFile = videoFile,
            anchorBox = anchorBox,
            repWindowsRawMs = repWindowsRawMs,
            liftType = liftType,
            clipOriginRawMs = clipOriginRawMs,
            anchorClipMs = anchorClipMs,
            firstClipMs = firstClipMs,
            lastClipMs = lastClipMs,
            targetShortEdge = targetShortEdge,
            timeMapping = timeMapping,
            thresholds = thresholds,
            poseScaleNormPerCm = poseScaleNormPerCm,
            poseSizeReliable = poseSizeReliable,
            preferWaveSegmentation = preferWaveSegmentation
        )
    }

    private fun readVideoDurationMs(videoFile: File): Long {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(videoFile.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { r.release() }
        }
    }

    /**
     * PLT-2 / PLT-9: Two-pass bounded-memory MediaCodec tracker:
     * 1) Forward pass from [anchorClipMs] to [lastClipMs] using a single reusable RGB buffer (<1 MB).
     * 2) Chunked backward pass from [anchorClipMs] back to [firstClipMs] in 1.5s chunks (<30 MB peak)
     *    so arbitrarily long clips with a mid-video anchor never drop pre-anchor reps or risk OOM.
     */
    private fun trackViaMediaCodec(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        repWindowsRawMs: List<AiRepTime>,
        liftType: LiftType,
        clipOriginRawMs: Long,
        anchorClipMs: Long,
        firstClipMs: Long,
        lastClipMs: Long,
        targetShortEdge: Int,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        preferWaveSegmentation: Boolean
    ): PlateTrackedSetResult {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(videoFile.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "no_video_track")
            }
            extractor.selectTrack(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val rotation = readRotationDegrees(videoFile, format)
            val rawW = format.getInteger(MediaFormat.KEY_WIDTH)
            val rawH = format.getInteger(MediaFormat.KEY_HEIGHT)
            val dispW = if (rotation == 90 || rotation == 270) rawH else rawW
            val dispH = if (rotation == 90 || rotation == 270) rawW else rawH
            val scale = min(1.0, targetShortEdge.toDouble() / min(dispW, dispH).coerceAtLeast(1))
            val outW = (dispW * scale).roundToInt().coerceAtLeast(96)
            val outH = (dispH * scale).roundToInt().coerceAtLeast(96)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            // PLT-20: with the switch on (default), the frames are read by the colour range and matrix the video
            // declares. The decoder says so once it has seen the stream, so it is asked at the first frame and again
            // after every change of its format. With the switch off they are read as before M_CNT1.
            var yuvToRgb: YuvToRgb? = null
            fun converter(): YuvToRgb = yuvToRgb ?: run {
                val decoderOutput = runCatching { codec.outputFormat }.getOrNull()
                val declared = VideoColorFormats.of(decoderOutput, track = format)
                YuvToRgb(VideoColorFormats.forPlateTracking(thresholds, decoderOutput, track = format)).also {
                    yuvToRgb = it
                    Log.i(
                        TAG,
                        "PlateTrack colours of ${videoFile.name}: read as ${it.format.range} ${it.format.matrix}; " +
                            "the video declares ${declared.range} ${declared.matrix}"
                    )
                }
            }

            fun decodeWindow(
                windowStartClipMs: Long,
                windowEndClipMs: Long,
                onFrame: (clipMs: Long, image: Image) -> Unit
            ) {
                extractor.seekTo(windowStartClipMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val bufferInfo = MediaCodec.BufferInfo()
                var inputDone = false
                var pendingEos = false
                var outputDone = false
                var drainTriesAfterEos = 0
                var lastDecodedClipMs = Long.MIN_VALUE

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            if (pendingEos) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val inBuf = codec.getInputBuffer(inIdx)!!
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    val ptsUs = extractor.sampleTime
                                    codec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                                    extractor.advance()
                                    if (ptsUs / 1000L > windowEndClipMs + 500L) {
                                        pendingEos = true
                                    }
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                    if (outIdx >= 0) {
                        drainTriesAfterEos = 0
                        val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        val clipMs = bufferInfo.presentationTimeUs / 1000L
                        if (bufferInfo.size > 0 && clipMs in windowStartClipMs..windowEndClipMs && clipMs > lastDecodedClipMs) {
                            lastDecodedClipMs = clipMs
                            val img = codec.getOutputImage(outIdx)
                            if (img != null) {
                                try {
                                    onFrame(clipMs, img)
                                } finally {
                                    img.close()
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (isEos || clipMs > windowEndClipMs) {
                            outputDone = true
                        }
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        yuvToRgb = null
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                        drainTriesAfterEos += 1
                        if (drainTriesAfterEos >= 30) {
                            outputDone = true
                        }
                    }
                }
            }

            // Pass 1: anchorClipMs -> lastClipMs (zero frame buffering, 1 reusable RGB buffer + reusable YUV scratch)
            val tTrackAll0 = System.nanoTime()
            var pass1Frames = 0
            var pass2Frames = 0
            var pass2Chunks = 0
            var maxChunkFrames = 0
            var yuvNs = 0L
            var trackNs = 0L
            var session: BarbellPlateTracker.Session? = null
            var lastFallbackFrame: RgbFrame? = null
            val frameByteSize = outW * outH * 3
            val reusableRgb = ByteArray(frameByteSize)
            val yuvScratch = YuvConversionScratch()
            val pass1StartMs = max(firstClipMs, anchorClipMs - 150L)
            decodeWindow(pass1StartMs, lastClipMs) { clipMs, img ->
                pass1Frames += 1
                val rawTsMs = clipMs + clipOriginRawMs
                if (session == null) {
                    val ty0 = System.nanoTime()
                    yuvImageToUprightRgb(img, rotation, outW, outH, reusableRgb, converter(), yuvScratch)
                    yuvNs += System.nanoTime() - ty0
                    val frame = RgbFrame(rawTsMs, outW, outH, reusableRgb)
                    if (clipMs >= anchorClipMs) {
                        // BarbellPlateTracker.Session copies anchor pixels in init and retains no reference to frame.rgb.
                        session = BarbellPlateTracker.Session(frame, anchorBox, thresholds)
                    } else {
                        lastFallbackFrame = frame
                    }
                } else {
                    val ty0 = System.nanoTime()
                    yuvImageToUprightRgb(img, rotation, outW, outH, reusableRgb, converter(), yuvScratch)
                    yuvNs += System.nanoTime() - ty0
                    val tt0 = System.nanoTime()
                    session!!.trackForward(RgbFrame(rawTsMs, outW, outH, reusableRgb))
                    trackNs += System.nanoTime() - tt0
                }
            }
            val pass1Ms = (System.nanoTime() - tTrackAll0) / 1_000_000L

            val finalSession = session ?: lastFallbackFrame?.let { lf ->
                BarbellPlateTracker.Session(lf, anchorBox, thresholds)
            } ?: return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "no_frames_decoded")

            // Pass 2: Chunked backward pass from anchor back to firstClipMs in 1.5s slices.
            // PLT-2: reuse a single grow-only chunk buffer pool (capped at maxChunkFrames) because
            // trackBackwardChunk processes frames synchronously and retains no references to RgbFrame.rgb.
            val tPass20 = System.nanoTime()
            val anchorActualClipMs = (finalSession.anchorTimestampMs - clipOriginRawMs).coerceAtLeast(firstClipMs)
            var chunkEndMs = anchorActualClipMs
            val chunkBufPool = RgbBufferPool(frameByteSize)
            val chunkFrames = ArrayList<RgbFrame>(60)
            while (chunkEndMs > firstClipMs) {
                val chunkStartMs = max(firstClipMs, chunkEndMs - BACKWARD_CHUNK_MS)
                chunkFrames.clear()
                codec.flush()
                decodeWindow(chunkStartMs, chunkEndMs) { clipMs, img ->
                    val rawTsMs = clipMs + clipOriginRawMs
                    if (rawTsMs < finalSession.anchorTimestampMs) {
                        val buf = chunkBufPool.acquire(chunkFrames.size)
                        val ty0 = System.nanoTime()
                        yuvImageToUprightRgb(img, rotation, outW, outH, buf, converter(), yuvScratch)
                        yuvNs += System.nanoTime() - ty0
                        chunkFrames.add(RgbFrame(rawTsMs, outW, outH, buf))
                    }
                }
                if (chunkFrames.isNotEmpty()) {
                    pass2Chunks += 1
                    pass2Frames += chunkFrames.size
                    if (chunkFrames.size > maxChunkFrames) maxChunkFrames = chunkFrames.size
                    val tt0 = System.nanoTime()
                    finalSession.trackBackwardChunk(chunkFrames)
                    trackNs += System.nanoTime() - tt0
                }
                chunkEndMs = chunkStartMs
            }
            val pass2Ms = (System.nanoTime() - tPass20) / 1_000_000L

            val poseScaleInTrackPxPerCm = poseScaleNormPerCm?.takeIf { it > 0.0 }?.times(outH.toDouble())
            val tExt0 = System.nanoTime()
            val result = BarbellPlateTracker.extractReps(
                samples = finalSession.allSamples(),
                repWindowsRawMs = repWindowsRawMs,
                liftType = liftType,
                plateHeightPx = finalSession.boxHeightPx,
                isStandard45cm = anchorBox.isStandard45cm,
                timeMapping = timeMapping,
                thresholds = thresholds,
                anchorBox = anchorBox,
                poseScaleInTrackFramePxPerCm = poseScaleInTrackPxPerCm,
                poseSizeReliable = poseSizeReliable,
                preferWaveSegmentation = preferWaveSegmentation,
                frameWidthPx = finalSession.frameWidth,
                frameHeightPx = finalSession.frameHeight,
                plateWidthPx = finalSession.boxWidthPx
            )
            val extractMs = (System.nanoTime() - tExt0) / 1_000_000L
            val totalMs = (System.nanoTime() - tTrackAll0) / 1_000_000L
            val yuvMs = yuvNs / 1_000_000L
            val trackMs = trackNs / 1_000_000L
            val decodeMs = (pass1Ms + pass2Ms - yuvMs - trackMs).coerceAtLeast(0L)
            Log.i(
                TAG,
                "PlateTrack profile ${videoFile.name}: ${outW}x${outH} total=${totalMs}ms " +
                    "pass1=${pass1Ms}ms(${pass1Frames}f) pass2=${pass2Ms}ms(${pass2Frames}f/${pass2Chunks}ch maxCh=${maxChunkFrames}f) " +
                    "codecDecode~=${decodeMs}ms yuv=${yuvMs}ms track=${trackMs}ms extract=${extractMs}ms reps=${result.reps.size}"
            )
            return result
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun trackViaRetrieverFallback(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        repWindowsRawMs: List<AiRepTime>,
        liftType: LiftType,
        clipOriginRawMs: Long,
        anchorClipMs: Long,
        firstClipMs: Long,
        lastClipMs: Long,
        targetShortEdge: Int,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        preferWaveSegmentation: Boolean
    ): PlateTrackedSetResult {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            val durMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val metaW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 1080
            val metaH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1920
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dispW = if (rot == 90 || rot == 270) metaH else metaW
            val dispH = if (rot == 90 || rot == 270) metaW else metaH
            val scale = min(1.0, targetShortEdge.toDouble() / min(dispW, dispH).coerceAtLeast(1))
            val outW = (dispW * scale).roundToInt().coerceAtLeast(96)
            val outH = (dispH * scale).roundToInt().coerceAtLeast(96)

            fun fetchRgbFrame(tMs: Long): RgbFrame? {
                val rawBmp = retriever.getScaledFrameAtTime(
                    tMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    outW,
                    outH
                ) ?: return null
                val bmp = if (rawBmp.config != Bitmap.Config.ARGB_8888) {
                    val c = rawBmp.copy(Bitmap.Config.ARGB_8888, false)
                    rawBmp.recycle()
                    c
                } else rawBmp
                val bw = bmp.width
                val bh = bmp.height
                val pixels = IntArray(bw * bh)
                bmp.getPixels(pixels, 0, bw, 0, 0, bw, bh)
                bmp.recycle()
                val rgb = ByteArray(bw * bh * 3)
                var k = 0
                for (px in pixels) {
                    rgb[k++] = ((px shr 16) and 0xFF).toByte()
                    rgb[k++] = ((px shr 8) and 0xFF).toByte()
                    rgb[k++] = (px and 0xFF).toByte()
                }
                return RgbFrame(tMs + clipOriginRawMs, bw, bh, rgb)
            }

            val endMs = min(lastClipMs, durMs)
            val stepMs = 50L
            val anchorFrame = fetchRgbFrame(anchorClipMs.coerceIn(firstClipMs, endMs))
                ?: return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "retriever_no_frames")
            val finalSession = BarbellPlateTracker.Session(anchorFrame, anchorBox, thresholds)
            var tMs = anchorClipMs + stepMs
            while (tMs <= endMs) {
                fetchRgbFrame(tMs)?.let { finalSession.trackForward(it) }
                tMs += stepMs
            }
            var bMs = anchorClipMs - stepMs
            while (bMs >= firstClipMs) {
                fetchRgbFrame(bMs)?.let { finalSession.trackBackwardChunk(listOf(it)) }
                bMs -= stepMs
            }

            val poseScaleInTrackPxPerCm = poseScaleNormPerCm?.takeIf { it > 0.0 }?.times(outH.toDouble())
            BarbellPlateTracker.extractReps(
                samples = finalSession.allSamples(),
                repWindowsRawMs = repWindowsRawMs,
                liftType = liftType,
                plateHeightPx = finalSession.boxHeightPx,
                isStandard45cm = anchorBox.isStandard45cm,
                timeMapping = timeMapping,
                thresholds = thresholds,
                anchorBox = anchorBox,
                poseScaleInTrackFramePxPerCm = poseScaleInTrackPxPerCm,
                poseSizeReliable = poseSizeReliable,
                preferWaveSegmentation = preferWaveSegmentation,
                frameWidthPx = finalSession.frameWidth,
                frameHeightPx = finalSession.frameHeight,
                plateWidthPx = finalSession.boxWidthPx
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Retriever fallback failed for ${videoFile.name}", t)
            PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "decode_error")
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun readRotationDegrees(videoFile: File, format: MediaFormat): Int {
        if (format.containsKey(MediaFormat.KEY_ROTATION)) {
            return format.getInteger(MediaFormat.KEY_ROTATION)
        }
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(videoFile.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { r.release() }
        }
    }

    /**
     * Converts a `YUV_420_888` decoded [Image] directly into an upright `[outW] x [outH]` 24-bit RGB buffer,
     * applying display rotation (`0/90/180/270` degrees clockwise) and downsampling in a single pass.
     * PLT-20: the samples are read by [yuvToRgb], which carries the colour range and matrix the video declares.
     */
    private fun yuvImageToUprightRgb(
        image: Image,
        rotationDeg: Int,
        outW: Int,
        outH: Int,
        outRgb: ByteArray,
        yuvToRgb: YuvToRgb,
        scratch: YuvConversionScratch
    ) {
        val crop = image.cropRect
        val srcW = crop.width()
        val srcH = crop.height()
        val cropL = crop.left
        val cropT = crop.top
        val planes = image.planes
        val yRowStride = planes[0].rowStride
        val yPixStride = planes[0].pixelStride
        val uvRowStride = planes[1].rowStride
        val uvPixStride = planes[1].pixelStride
        scratch.copyPlanes(planes[0].buffer, planes[1].buffer, planes[2].buffer)
        val cached = scratch.plan
        val plan = if (cached != null && cached.matches(
                srcW = srcW,
                srcH = srcH,
                cropL = cropL,
                cropT = cropT,
                yRowStride = yRowStride,
                yPixStride = yPixStride,
                uvRowStride = uvRowStride,
                uvPixStride = uvPixStride,
                rotationDeg = rotationDeg,
                outW = outW,
                outH = outH
            )
        ) {
            cached
        } else {
            YuvUprightPlan.build(
                srcW = srcW,
                srcH = srcH,
                cropL = cropL,
                cropT = cropT,
                yRowStride = yRowStride,
                yPixStride = yPixStride,
                uvRowStride = uvRowStride,
                uvPixStride = uvPixStride,
                rotationDeg = rotationDeg,
                outW = outW,
                outH = outH
            ).also { scratch.plan = it }
        }
        yuvToRgb.convertUprightRgb(scratch.y, scratch.u, scratch.v, plan, outRgb)
    }
}

/** PLT-2: grow-only per-pass pool of reusable RGB frame buffers capped at the largest Pass-2 chunk. */
internal class RgbBufferPool(private val frameByteSize: Int) {
    private val buffers = ArrayList<ByteArray>(60)

    val allocatedCount: Int get() = buffers.size

    fun acquire(index: Int): ByteArray {
        require(index >= 0) { "index must be non-negative: $index" }
        while (buffers.size <= index) {
            buffers.add(ByteArray(frameByteSize))
        }
        return buffers[index]
    }
}

/** PLT-2: per-track reusable heap scratch buffers and cached [YuvUprightPlan] for bulk plane copies. */
internal class YuvConversionScratch {
    var y: ByteArray = ByteArray(0)
        private set
    var u: ByteArray = ByteArray(0)
        private set
    var v: ByteArray = ByteArray(0)
        private set
    var plan: YuvUprightPlan? = null

    fun copyPlanes(yBuf: ByteBuffer, uBuf: ByteBuffer, vBuf: ByteBuffer) {
        y = copyPlane(yBuf, y)
        u = copyPlane(uBuf, u)
        v = copyPlane(vBuf, v)
    }

    private fun copyPlane(buffer: ByteBuffer, scratch: ByteArray): ByteArray {
        val dup = buffer.duplicate()
        dup.rewind()
        val len = dup.remaining()
        val dst = if (scratch.size >= len) scratch else ByteArray(len)
        dup.get(dst, 0, len)
        return dst
    }
}
