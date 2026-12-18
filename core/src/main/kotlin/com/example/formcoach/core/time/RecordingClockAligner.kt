package com.example.formcoach.core.time

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.cues.CueLogEntry
import com.example.formcoach.core.dev.RecordedLandmarkFrame
import com.example.formcoach.core.live.LiveCompletedSetSummary
import com.example.formcoach.core.pose.PoseFrame
import kotlin.math.abs

/**
 * CAM-5 / REC-4 / SEG-1 (M_START1): pure-Kotlin Start-clock barrier and presentation timestamp tracker shared by
 * live camera capture.
 *
 * Eliminates three Start-clock faults observed in the Dec 17 gym test:
 * 1. Pre-Start framing frames still in-flight inside MediaPipe `LIVE_STREAM` or buffered in the frame `SharedFlow`
 *    leaked into `LiveCoachingSession` stamped with the camera screen's age (~30–45 s), breaking start-posture
 *    detection (missed first two reps on 9:38 PM squat) and silencing the `TRK-6` notice (9:27 PM RDL).
 * 2. Calling `prepareForRecordingStart()` twice (once on Start, once asynchronously inside `startRecording()`)
 *    reset the timestamp origin a second time mid-stream.
 * 3. `ImageAnalysis` began stamping `t = 0` ~240 ms before CameraX `VideoCapture` actually started writing frame 0
 *    of the MP4, leaving saved landmark times ~0.24 s ahead of the recorded video.
 */
class RecordingStartClock {
    private val lock = Any()
    private var frameCounter: Int = 0
    private var recordingArmed: Boolean = false
    private var minRecordingFrameIndex: Int = 0
    private var recordingOriginPresentationNs: Long? = null
    private var firstRecordingPosePtsNs: Long? = null
    private var firstRecordingPoseWallNs: Long? = null
    private var videoOriginWallNs: Long? = null
    private var videoOriginRefinedFromStatus: Boolean = false

    /**
     * Atomically assigns the next monotonic [frameIndex] and computes its relative timestamp (ms) from the current
     * presentation-clock origin. When armed for recording, the first frame at or past the barrier establishes both
     * `t = 0` and the reference wall time used to measure the encoder start lag.
     */
    fun nextFrameTimestamp(
        presentationNs: Long,
        wallNowNs: Long,
        fallbackClockMs: Long
    ): Pair<Int, Long> = synchronized(lock) {
        val idx = frameCounter++
        val tsMs = if (presentationNs > 0L) {
            val origin = recordingOriginPresentationNs ?: presentationNs.also {
                recordingOriginPresentationNs = it
                if (recordingArmed && idx >= minRecordingFrameIndex && firstRecordingPosePtsNs == null) {
                    firstRecordingPosePtsNs = it
                    firstRecordingPoseWallNs = wallNowNs
                }
            }
            ((presentationNs - origin) / 1_000_000L).coerceAtLeast(0L)
        } else {
            if (recordingArmed && idx >= minRecordingFrameIndex && firstRecordingPoseWallNs == null) {
                firstRecordingPoseWallNs = wallNowNs
            }
            fallbackClockMs
        }
        idx to tsMs
    }

    /**
     * Synchronously arms the Start barrier and clears the timestamp origin once, returning the barrier frame index.
     * Any frame with `frameIndex < barrier` is a pre-Start preview frame and must never reach the live coach.
     */
    fun armForRecordingStart(): Int = synchronized(lock) {
        val barrier = frameCounter
        minRecordingFrameIndex = barrier
        recordingArmed = true
        recordingOriginPresentationNs = null
        firstRecordingPosePtsNs = null
        firstRecordingPoseWallNs = null
        videoOriginWallNs = null
        videoOriginRefinedFromStatus = false
        barrier
    }

    /**
     * Called by `startRecording()`: if the UI already called [armForRecordingStart], keeps the existing barrier
     * and timestamp origin untouched so a second async reset never splits the recording's clock.
     */
    fun ensureArmedForRecordingStart(): Int = synchronized(lock) {
        if (recordingArmed) minRecordingFrameIndex else armForRecordingStart()
    }

    /** Current Start barrier index for filtering frames buffered in an async stream collector. */
    fun currentBarrierFrameIndex(): Int = synchronized(lock) { minRecordingFrameIndex }

    /**
     * True when an asynchronous `LIVE_STREAM` pose result should be emitted. While framing (neither armed nor
     * recording), every preview frame passes; once armed or recording, every frame submitted before the barrier
     * is dropped immediately.
     */
    fun shouldEmitLiveResult(frameIndex: Int, isVideoRecording: Boolean): Boolean = synchronized(lock) {
        if (!recordingArmed && !isVideoRecording) true else frameIndex >= minRecordingFrameIndex
    }

    /** Records the monotonic wall clock when `VideoRecordEvent.Start` fires. */
    fun onVideoEncoderStart(wallNowNs: Long) = synchronized(lock) {
        if (videoOriginWallNs == null && wallNowNs > 0L) {
            videoOriginWallNs = wallNowNs
        }
    }

    /**
     * Refines frame 0's wall clock from the first `VideoRecordEvent.Status` with a positive
     * `recordedDurationNanos` (`wallNowNs - recordedDurationNanos`).
     */
    fun onVideoEncoderStatus(wallNowNs: Long, recordedDurationNanos: Long) = synchronized(lock) {
        if (!videoOriginRefinedFromStatus &&
            wallNowNs > 0L &&
            recordedDurationNanos > 0L &&
            wallNowNs > recordedDurationNanos
        ) {
            videoOriginWallNs = wallNowNs - recordedDurationNanos
            videoOriginRefinedFromStatus = true
        }
    }

    /**
     * Disarms the Start barrier when recording ends, keeping the measured video-start timestamps readable until
     * the next [armForRecordingStart].
     */
    fun onRecordingStopped() = synchronized(lock) {
        recordingArmed = false
    }

    /**
     * Measured lag (ms) between frame 0 of pose tracking and frame 0 of the recorded video, bounded by
     * `thresholds.camMaxVideoStartOffsetMs`. Returns 0 when not measured or out of bounds.
     */
    fun measuredVideoStartOffsetMs(thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Long = synchronized(lock) {
        RecordingClockAligner.resolveVideoStartOffsetMs(
            firstPosePtsNs = firstRecordingPosePtsNs,
            firstPoseWallNs = firstRecordingPoseWallNs,
            videoOriginWallNs = videoOriginWallNs,
            thresholds = thresholds
        )
    }
}

/**
 * CAM-5 / REC-4 (M_START1): aligns saved pose-frame and live-cue timestamps to frame 0 of the recorded video.
 */
object RecordingClockAligner {

    /**
     * Maximum allowed difference between a camera frame's `imageInfo.timestamp` and `elapsedRealtimeNanos` for
     * both to be treated as sharing the `REALTIME` clock domain (Pixel 9 and modern Camera2 devices).
     */
    const val CLOCK_DOMAIN_MATCH_TOLERANCE_NS: Long = 2_000_000_000L

    /**
     * Computes how many milliseconds after the first post-Start pose frame the recorded MP4 started.
     *
     * When [firstPosePtsNs] is in the same monotonic clock domain as [firstPoseWallNs] (`REALTIME`), the sensor
     * timestamp [firstPosePtsNs] is used directly so ImageAnalysis delivery latency is excluded; otherwise both
     * sides fall back to wall `elapsedRealtimeNanos` ([firstPoseWallNs] vs [videoOriginWallNs]).
     * Returns 0 when either side is missing, non-positive, or exceeds `thresholds.camMaxVideoStartOffsetMs`.
     */
    fun resolveVideoStartOffsetMs(
        firstPosePtsNs: Long?,
        firstPoseWallNs: Long?,
        videoOriginWallNs: Long?,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Long {
        val maxOffsetMs = thresholds.camMaxVideoStartOffsetMs.toLong()
        if (maxOffsetMs <= 0L || firstPoseWallNs == null || firstPoseWallNs <= 0L ||
            videoOriginWallNs == null || videoOriginWallNs <= 0L
        ) {
            return 0L
        }
        val poseOriginNs = if (firstPosePtsNs != null &&
            firstPosePtsNs > 0L &&
            abs(firstPoseWallNs - firstPosePtsNs) <= CLOCK_DOMAIN_MATCH_TOLERANCE_NS
        ) {
            firstPosePtsNs
        } else {
            firstPoseWallNs
        }
        val offsetMs = (videoOriginWallNs - poseOriginNs) / 1_000_000L
        return if (offsetMs in 1L..maxOffsetMs) offsetMs else 0L
    }

    /**
     * Shifts [frames] backward by [videoStartOffsetMs] so `timestampMs = 0` matches frame 0 of the MP4, dropping
     * frames captured strictly before the video started. If every frame preceded the video (defensive edge case),
     * keeps all frames clamped at `0L` so a short set is never wiped.
     */
    fun alignFrames(frames: List<PoseFrame>, videoStartOffsetMs: Long): List<PoseFrame> {
        if (videoStartOffsetMs <= 0L || frames.isEmpty()) return frames
        val afterVideoStart = frames.mapNotNull { f ->
            val shifted = f.timestampMs - videoStartOffsetMs
            if (shifted >= 0L) f.copy(timestampMs = shifted) else null
        }
        return if (afterVideoStart.isNotEmpty()) {
            afterVideoStart
        } else {
            frames.map { it.copy(timestampMs = (it.timestampMs - videoStartOffsetMs).coerceAtLeast(0L)) }
        }
    }

    /** Shifts [RecordedLandmarkFrame] raw and smoothed timestamps in lockstep with [alignFrames]. */
    fun alignRecordedFrames(
        frames: List<RecordedLandmarkFrame>,
        videoStartOffsetMs: Long
    ): List<RecordedLandmarkFrame> {
        if (videoStartOffsetMs <= 0L || frames.isEmpty()) return frames
        val afterVideoStart = frames.mapNotNull { rec ->
            val rawShifted = rec.rawFrame.timestampMs - videoStartOffsetMs
            if (rawShifted >= 0L) {
                rec.copy(
                    rawFrame = rec.rawFrame.copy(timestampMs = rawShifted),
                    smoothedFrame = rec.smoothedFrame.copy(
                        timestampMs = (rec.smoothedFrame.timestampMs - videoStartOffsetMs).coerceAtLeast(0L)
                    )
                )
            } else {
                null
            }
        }
        return if (afterVideoStart.isNotEmpty()) {
            afterVideoStart
        } else {
            frames.map { rec ->
                rec.copy(
                    rawFrame = rec.rawFrame.copy(
                        timestampMs = (rec.rawFrame.timestampMs - videoStartOffsetMs).coerceAtLeast(0L)
                    ),
                    smoothedFrame = rec.smoothedFrame.copy(
                        timestampMs = (rec.smoothedFrame.timestampMs - videoStartOffsetMs).coerceAtLeast(0L)
                    )
                )
            }
        }
    }

    /** Shifts live [CueLogEntry] timestamps by [videoStartOffsetMs] (clamped at 0) so CUE-10 matching aligns. */
    fun alignCueLogs(cueLogs: List<CueLogEntry>, videoStartOffsetMs: Long): List<CueLogEntry> {
        if (videoStartOffsetMs <= 0L || cueLogs.isEmpty()) return cueLogs
        return cueLogs.map { entry ->
            entry.copy(timestampMs = (entry.timestampMs - videoStartOffsetMs).coerceAtLeast(0L))
        }
    }

    /** Aligns both recorded landmark frames and live cue logs in a completed live summary to video time zero. */
    fun alignLiveSummary(
        summary: LiveCompletedSetSummary,
        videoStartOffsetMs: Long
    ): LiveCompletedSetSummary {
        if (videoStartOffsetMs <= 0L) return summary
        return summary.copy(
            recordedFrames = alignRecordedFrames(summary.recordedFrames, videoStartOffsetMs),
            cueLogs = alignCueLogs(summary.cueLogs, videoStartOffsetMs)
        )
    }
}
