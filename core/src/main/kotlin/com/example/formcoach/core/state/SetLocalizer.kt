package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.NearSideSelector
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseFrameSmoother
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
    val stateMachineSnapshot: StateMachineSnapshot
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

        val smoother = PoseFrameSmoother(thresholds)
        val smoothedFrames = rawFrames.map { smoother.smooth(it) }

        val validFrames = smoothedFrames.filter { it.numPosesDetected >= 1 }
        val nearSide = NearSideSelector.selectNearSide(validFrames.ifEmpty { smoothedFrames })

        val scalePxPerCm = overrideScalePxPerCm
            ?: Geometry.standingScalePxPerCm(validFrames, profileHeightCm, thresholds)
            ?: 3.5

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
        val snap = stateMachine.snapshot()

        val firstRecordingMs = smoothedFrames.first().timestampMs
        val lastRecordingMs = smoothedFrames.last().timestampMs

        val setStartRawMs = snap.firstStaticSetupTimestampMs
            ?: snap.completedReps.firstOrNull()?.phaseTimestamps?.repStartMs
            ?: firstRecordingMs

        val setEndRawMs = snap.lastRepEndTimestampMs
            ?: snap.completedReps.lastOrNull()?.phaseTimestamps?.repEndMs
            ?: lastRecordingMs

        val leadInMs = (thresholds.leadInSecondsFor(liftType) * 1000.0).roundToLong()
        val leadOutMs = (thresholds.leadOutSec * 1000.0).roundToLong()

        val requestedTrimStartRawMs = max(firstRecordingMs, setStartRawMs - leadInMs)
        val requestedTrimEndRawMs = min(lastRecordingMs, setEndRawMs + leadOutMs)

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
            stateMachineSnapshot = snap
        )
    }
}
