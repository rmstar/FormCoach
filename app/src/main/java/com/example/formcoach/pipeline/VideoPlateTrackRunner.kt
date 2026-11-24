package com.example.formcoach.pipeline

import android.graphics.Bitmap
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
import com.example.formcoach.core.time.RecordingTimeMapping
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PLT-1..PLT-5: Extracts the single upright JPEG anchor frame (OPTION_CLOSEST) and streams the recorded video
 * through [BarbellPlateTracker] with bounded memory (<25 MB) to measure every barbell rep.
 */
interface PlateTrackRunner {
    fun extractAnchorJpegBytes(
        videoFile: File,
        anchorTimestampRawMs: Long,
        clipOriginRawMs: Long
    ): ByteArray?

    fun trackPlate(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        repWindowsRawMs: List<AiRepTime>,
        liftType: LiftType,
        clipOriginRawMs: Long,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig
    ): PlateTrackedSetResult
}

object AndroidVideoPlateTrackRunner : PlateTrackRunner {
    private const val TAG = "VideoPlateTrackRunner"
    private const val ANCHOR_MAX_EDGE_PX = 768
    private const val ANCHOR_JPEG_QUALITY = 88
    private const val PRE_ANCHOR_BUFFER_CAP = 120
    private const val WINDOW_PAD_MS = 700L

    /**
     * PLT-1: Decodes the exact frame at [anchorTimestampRawMs] using `OPTION_CLOSEST` (never sync-frame),
     * already upright-oriented by Android's `MediaMetadataRetriever`, scaled to <= 768 px long edge.
     */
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

    override fun trackPlate(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        repWindowsRawMs: List<AiRepTime>,
        liftType: LiftType,
        clipOriginRawMs: Long,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig
    ): PlateTrackedSetResult {
        if (!anchorBox.isStandard45cm) {
            return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "non_standard_plate")
        }
        if (!videoFile.exists() || videoFile.length() < 1024L || repWindowsRawMs.isEmpty()) {
            return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "missing_video_or_reps")
        }

        val minRawMs = min(anchorBox.timestampMs, repWindowsRawMs.minOf { it.startMs })
        val maxRawMs = max(anchorBox.timestampMs, repWindowsRawMs.maxOf { it.endMs })
        val firstClipMs = (minRawMs - clipOriginRawMs - WINDOW_PAD_MS).coerceAtLeast(0L)
        val lastClipMs = (maxRawMs - clipOriginRawMs + WINDOW_PAD_MS).coerceAtLeast(firstClipMs + 500L)
        val targetShortEdge = thresholds.pltTrackTargetWidthPx.roundToInt().coerceIn(160, 480)

        val codecResult = runCatching {
            trackViaMediaCodec(
                videoFile = videoFile,
                anchorBox = anchorBox,
                repWindowsRawMs = repWindowsRawMs,
                liftType = liftType,
                clipOriginRawMs = clipOriginRawMs,
                firstClipMs = firstClipMs,
                lastClipMs = lastClipMs,
                targetShortEdge = targetShortEdge,
                timeMapping = timeMapping,
                thresholds = thresholds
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
            firstClipMs = firstClipMs,
            lastClipMs = lastClipMs,
            targetShortEdge = targetShortEdge,
            timeMapping = timeMapping,
            thresholds = thresholds
        )
    }

    private fun trackViaMediaCodec(
        videoFile: File,
        anchorBox: PlateAnchorBox,
        repWindowsRawMs: List<AiRepTime>,
        liftType: LiftType,
        clipOriginRawMs: Long,
        firstClipMs: Long,
        lastClipMs: Long,
        targetShortEdge: Int,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig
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

            extractor.seekTo(firstClipMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var pendingEos = false
            var outputDone = false
            var drainTriesAfterEos = 0
            var session: BarbellPlateTracker.Session? = null
            val preAnchor = ArrayDeque<RgbFrame>(64)
            val reusableRgb = ByteArray(outW * outH * 3)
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
                                if (ptsUs / 1000L > lastClipMs + 500L) {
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
                    if (bufferInfo.size > 0 && clipMs in firstClipMs..lastClipMs && clipMs > lastDecodedClipMs) {
                        lastDecodedClipMs = clipMs
                        val rawTsMs = clipMs + clipOriginRawMs
                        val img = codec.getOutputImage(outIdx)
                        if (img != null) {
                            try {
                                if (session == null) {
                                    val buf = ByteArray(outW * outH * 3)
                                    yuvImageToUprightRgb(img, rotation, outW, outH, buf)
                                    val frame = RgbFrame(rawTsMs, outW, outH, buf)
                                    if (rawTsMs >= anchorBox.timestampMs) {
                                        val s = BarbellPlateTracker.Session(frame, anchorBox, thresholds)
                                        s.trackBackward(preAnchor.toList())
                                        preAnchor.clear()
                                        session = s
                                    } else {
                                        if (preAnchor.size >= PRE_ANCHOR_BUFFER_CAP) preAnchor.removeFirst()
                                        preAnchor.addLast(frame)
                                    }
                                } else {
                                    yuvImageToUprightRgb(img, rotation, outW, outH, reusableRgb)
                                    session.trackForward(RgbFrame(rawTsMs, outW, outH, reusableRgb))
                                }
                            } finally {
                                img.close()
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if (isEos || clipMs > lastClipMs) {
                        outputDone = true
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && inputDone) {
                    drainTriesAfterEos += 1
                    if (drainTriesAfterEos >= 30) {
                        outputDone = true
                    }
                }
            }

            // If anchor timestamp was slightly after the last decoded frame, initialize on the last pre-anchor frame
            val finalSession = session ?: preAnchor.lastOrNull()?.let { lastFrame ->
                val s = BarbellPlateTracker.Session(lastFrame, anchorBox, thresholds)
                val prior = preAnchor.toList().dropLast(1)
                if (prior.isNotEmpty()) s.trackBackward(prior)
                s
            } ?: return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "no_frames_decoded")

            return BarbellPlateTracker.extractReps(
                samples = finalSession.allSamples(),
                repWindowsRawMs = repWindowsRawMs,
                liftType = liftType,
                plateHeightPx = finalSession.boxHeightPx,
                isStandard45cm = anchorBox.isStandard45cm,
                timeMapping = timeMapping,
                thresholds = thresholds
            )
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
        firstClipMs: Long,
        lastClipMs: Long,
        targetShortEdge: Int,
        timeMapping: RecordingTimeMapping,
        thresholds: ThresholdConfig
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

            val endMs = min(lastClipMs, durMs)
            val stepMs = 50L
            var session: BarbellPlateTracker.Session? = null
            val preAnchor = ArrayDeque<RgbFrame>(64)
            var tMs = firstClipMs
            while (tMs <= endMs) {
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
                    val rawTs = tMs + clipOriginRawMs
                    val frame = RgbFrame(rawTs, bw, bh, rgb)
                    if (session == null) {
                        if (rawTs >= anchorBox.timestampMs) {
                            val s = BarbellPlateTracker.Session(frame, anchorBox, thresholds)
                            s.trackBackward(preAnchor.toList())
                            preAnchor.clear()
                            session = s
                        } else {
                            if (preAnchor.size >= PRE_ANCHOR_BUFFER_CAP) preAnchor.removeFirst()
                            preAnchor.addLast(frame)
                        }
                    } else {
                        session.trackForward(frame)
                    }
                }
                tMs += stepMs
            }
            val finalSession = session ?: preAnchor.lastOrNull()?.let { lastFrame ->
                val s = BarbellPlateTracker.Session(lastFrame, anchorBox, thresholds)
                val prior = preAnchor.toList().dropLast(1)
                if (prior.isNotEmpty()) s.trackBackward(prior)
                s
            } ?: return PlateTrackedSetResult(emptyList(), 0.0, 0.0, 0, usable = false, rejectionReason = "retriever_no_frames")

            BarbellPlateTracker.extractReps(
                samples = finalSession.allSamples(),
                repWindowsRawMs = repWindowsRawMs,
                liftType = liftType,
                plateHeightPx = finalSession.boxHeightPx,
                isStandard45cm = anchorBox.isStandard45cm,
                timeMapping = timeMapping,
                thresholds = thresholds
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
     */
    private fun yuvImageToUprightRgb(
        image: Image,
        rotationDeg: Int,
        outW: Int,
        outH: Int,
        outRgb: ByteArray
    ) {
        val crop = image.cropRect
        val srcW = crop.width()
        val srcH = crop.height()
        val cropL = crop.left
        val cropT = crop.top
        val planes = image.planes
        val yBuf = planes[0].buffer
        val uBuf = planes[1].buffer
        val vBuf = planes[2].buffer
        val yRowStride = planes[0].rowStride
        val yPixStride = planes[0].pixelStride
        val uvRowStride = planes[1].rowStride
        val uvPixStride = planes[1].pixelStride

        val dispW = if (rotationDeg == 90 || rotationDeg == 270) srcH else srcW
        val dispH = if (rotationDeg == 90 || rotationDeg == 270) srcW else srcH

        var k = 0
        for (oy in 0 until outH) {
            val dy = ((oy + 0.5) * dispH / outH).toInt().coerceIn(0, dispH - 1)
            for (ox in 0 until outW) {
                val dx = ((ox + 0.5) * dispW / outW).toInt().coerceIn(0, dispW - 1)
                // Map upright display coordinate (dx, dy) back to raw sensor coordinate (sx, sy)
                val sx: Int
                val sy: Int
                when (rotationDeg) {
                    90 -> {
                        sx = dy
                        sy = srcH - 1 - dx
                    }
                    180 -> {
                        sx = srcW - 1 - dx
                        sy = srcH - 1 - dy
                    }
                    270 -> {
                        sx = srcW - 1 - dy
                        sy = dx
                    }
                    else -> {
                        sx = dx
                        sy = dy
                    }
                }
                val cx = cropL + sx
                val cy = cropT + sy
                val yVal = (yBuf.get(cy * yRowStride + cx * yPixStride).toInt() and 0xFF) - 16
                val uvOff = (cy shr 1) * uvRowStride + (cx shr 1) * uvPixStride
                val uVal = (uBuf.get(uvOff).toInt() and 0xFF) - 128
                val vVal = (vBuf.get(uvOff).toInt() and 0xFF) - 128
                val y298 = 298 * (if (yVal < 0) 0 else yVal)
                val r = ((y298 + 409 * vVal + 128) shr 8).coerceIn(0, 255)
                val g = ((y298 - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
                val b = ((y298 + 516 * uVal + 128) shr 8).coerceIn(0, 255)
                outRgb[k++] = r.toByte()
                outRgb[k++] = g.toByte()
                outRgb[k++] = b.toByte()
            }
        }
    }
}
