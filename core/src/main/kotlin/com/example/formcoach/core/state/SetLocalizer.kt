package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.NearSideSelector
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseGlitchFilter
import com.example.formcoach.core.pose.PoseFrameSmoother
import com.example.formcoach.core.pose.SideLandmarkIndices
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

@Serializable
enum class RecordingSegmentClass {
    PRE,
    SET,
    POST
}

@Serializable
data class LocalizedSetResult(
    val nearSide: BodySide,
    val scalePxPerCm: Double,
    val setStartRawMs: Long,
    val setEndRawMs: Long,
    val requestedTrimStartRawMs: Long,
    val requestedTrimEndRawMs: Long,
    val frameClassifications: List<RecordingSegmentClass>,
    val smoothedFrames: List<PoseFrame>,
    val stateMachineSnapshot: StateMachineSnapshot,
    /**
     * SEG-2 count-only fallback: set only when normal detection counted no reps but a clear repeated
     * pattern was found. The reps in [stateMachineSnapshot] stay empty, so no speed, range of motion
     * or form check is ever derived from this count.
     */
    val countOnlyReps: CountOnlyRepEstimate? = null
)

/**
 * REC-1..7 & POSE-12:
 * Runs over an offline landmark stream, smooths landmarks, selects the near side and scale,
 * localizes the set into PRE / SET / POST, and computes the trim window in raw recording time `t_rec`.
 */
object SetLocalizer {

    fun localizeAndSegment(
        rawFrames: List<PoseFrame>,
        liftType: LiftType,
        profileHeightCm: Double = 175.0,
        calibratedRomCm: Double? = null,
        overrideScalePxPerCm: Double? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): LocalizedSetResult {
        if (rawFrames.isEmpty()) {
            return LocalizedSetResult(
                nearSide = BodySide.LEFT,
                scalePxPerCm = overrideScalePxPerCm ?: 3.5,
                setStartRawMs = 0L,
                setEndRawMs = 0L,
                requestedTrimStartRawMs = 0L,
                requestedTrimEndRawMs = 0L,
                frameClassifications = emptyList(),
                smoothedFrames = emptyList(),
                stateMachineSnapshot = StateMachineSnapshot(
                    state = SetState.IDLE,
                    subPhase = RepPhase.NONE,
                    repCount = 0,
                    failedRepCount = 0,
                    isPausedBetweenReps = false,
                    firstStaticSetupTimestampMs = null,
                    lastRepEndTimestampMs = null,
                    multiPersonDetected = false,
                    completedReps = emptyList()
                )
            )
        }

        val sanitizedRawFrames = sanitizeMonotonicRecordingFrames(rawFrames)

        // Frames where the tracker briefly put the skeleton somewhere else are treated as "no pose" (POSE-13),
        // so a single misplaced frame can never look like a lockout or a failed rep.
        val trackedRawFrames = PoseGlitchFilter.dropGlitchFrames(sanitizedRawFrames, thresholds)

        val smoother = PoseFrameSmoother(thresholds)
        val smoothedFrames = trackedRawFrames.map { smoother.smooth(it) }

        val validFrames = smoothedFrames.filter { it.numPosesDetected >= 1 }
        val nearSide = NearSideSelector.selectNearSide(
            frames = validFrames.ifEmpty { smoothedFrames },
            windowMs = Long.MAX_VALUE
        )

        val scalePxPerCm = overrideScalePxPerCm ?: if (liftType == LiftType.BENCH_PRESS) {
            val uprightFrames = validFrames.filter { f ->
                val hipDeg = Geometry.hipAngle(f, nearSide, thresholds)?.degrees ?: 0.0
                val kneeDeg = Geometry.kneeAngle(f, nearSide, thresholds)?.degrees ?: 0.0
                hipDeg >= 150.0 && kneeDeg >= 150.0 &&
                    f.imageLandmark(SideLandmarkIndices.shoulder(nearSide)).y + 0.12 <
                    f.imageLandmark(SideLandmarkIndices.hip(nearSide)).y
            }
            if (uprightFrames.size >= 3) {
                Geometry.standingScalePxPerCm(uprightFrames, profileHeightCm, thresholds)
            } else {
                Geometry.benchScalePxPerCm(validFrames, profileHeightCm, nearSide, thresholds)
            }
        } else {
            Geometry.standingScalePxPerCm(validFrames, profileHeightCm, thresholds)
        } ?: 3.5

        val stateMachine = LiftStateMachine(
            liftType = liftType,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            profileHeightCm = profileHeightCm,
            calibratedRomCm = calibratedRomCm,
            thresholds = thresholds,
            requireGreenFramingToArm = false
        )

        smoothedFrames.forEach { stateMachine.processFrame(it) }
        stateMachine.finalizeAtStreamEnd()
        val snap = stateMachine.snapshot()

        val countOnlyReps = if (snap.completedReps.none { it.counted && !it.isFailedRep }) {
            // Unsmoothed frames: smoothing lags the quick turnaround at the top of touch-and-go reps.
            CountOnlyRepCounter.estimate(sanitizedRawFrames, liftType, nearSide, thresholds)
        } else {
            null
        }

        val firstRecordingMs = smoothedFrames.first().timestampMs
        val lastRecordingMs = max(firstRecordingMs, smoothedFrames.last().timestampMs)

        val setStartRawMs = (snap.firstStaticSetupTimestampMs
            ?: snap.completedReps.firstOrNull()?.phaseTimestamps?.repStartMs
            ?: firstRecordingMs).coerceIn(firstRecordingMs, lastRecordingMs)

        val setEndRawMs = (snap.lastRepEndTimestampMs
            ?: snap.completedReps.lastOrNull()?.phaseTimestamps?.repEndMs
            ?: lastRecordingMs).coerceIn(setStartRawMs, lastRecordingMs)

        val leadInMs = (thresholds.leadInSecondsFor(liftType) * 1000.0).roundToLong()
        val leadOutMs = (thresholds.leadOutSec * 1000.0).roundToLong()

        val requestedTrimStartRawMs = max(firstRecordingMs, setStartRawMs - leadInMs)
        val requestedTrimEndRawMs = max(requestedTrimStartRawMs, min(lastRecordingMs, setEndRawMs + leadOutMs))

        val classifications = smoothedFrames.map { f ->
            when {
                f.timestampMs < setStartRawMs -> RecordingSegmentClass.PRE
                f.timestampMs <= setEndRawMs -> RecordingSegmentClass.SET
                else -> RecordingSegmentClass.POST
            }
        }

        return LocalizedSetResult(
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            setStartRawMs = setStartRawMs,
            setEndRawMs = setEndRawMs,
            requestedTrimStartRawMs = requestedTrimStartRawMs,
            requestedTrimEndRawMs = requestedTrimEndRawMs,
            frameClassifications = classifications,
            smoothedFrames = smoothedFrames,
            stateMachineSnapshot = snap,
            countOnlyReps = countOnlyReps
        )
    }

    /**
     * Strips any leading pre-reset camera frames emitted before the recording presentation clock
     * origin reset (e.g. `[56938ms, 0ms, 33ms, ...]`) and enforces non-decreasing timestamps.
     */
    fun sanitizeMonotonicRecordingFrames(rawFrames: List<PoseFrame>): List<PoseFrame> {
        if (rawFrames.size < 2) return rawFrames
        var lastResetIdx = 0
        val earlySearchLimit = min(rawFrames.lastIndex, 30)
        for (i in 1..earlySearchLimit) {
            if (rawFrames[i].timestampMs + 500L < rawFrames[i - 1].timestampMs) {
                lastResetIdx = i
            }
        }
        val sliced = if (lastResetIdx > 0 && rawFrames.size - lastResetIdx >= 2) {
            rawFrames.subList(lastResetIdx, rawFrames.size)
        } else {
            rawFrames
        }
        var monotonicFloor = sliced.first().timestampMs.coerceAtLeast(0L)
        return sliced.mapIndexed { idx, pf ->
            val cleanTs = max(monotonicFloor, pf.timestampMs)
            monotonicFloor = cleanTs
            if (cleanTs == pf.timestampMs && pf.frameIndex == idx) {
                pf
            } else {
                pf.copy(frameIndex = idx, timestampMs = cleanTs)
            }
        }
    }
}
