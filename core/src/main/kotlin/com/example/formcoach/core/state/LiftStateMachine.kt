package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.FramingOverallState
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

@Serializable
enum class SetState {
    IDLE,
    FRAMING,
    ARMED,
    SETUP,
    REP,
    PAUSE,
    SET_END,
    ANALYZING,
    REVIEW
}

@Serializable
enum class RepPhase {
    NONE,
    SETUP,
    ECCENTRIC,
    BOTTOM,
    TOUCH,
    CONCENTRIC,
    BAR_AT_KNEE,
    LOCKOUT,
    RETURN_TO_START
}

@Serializable
data class PhaseTimestamps(
    val repStartMs: Long,
    val concentricStartMs: Long,
    val midPointMs: Long,
    val lockoutMs: Long,
    val eccentricStartMs: Long,
    val bottomMs: Long? = null,
    val repEndMs: Long
) {
    /**
     * GEM-3 & REC-5: The 4 key phase-still instants per rep in raw recording time t_rec:
     * (1) setup/rep start, (2) first 150 ms of concentric, (3) mid-point (bar-at-knee / bottom / mid-press), (4) lockout.
     */
    fun keyframeInstantsMs(): List<Long> = if (bottomMs != null) {
        listOf(
            repStartMs,
            bottomMs,
            minOf(concentricStartMs + 200L, lockoutMs),
            lockoutMs
        ).sorted()
    } else {
        listOf(
            repStartMs,
            minOf(concentricStartMs + 150L, lockoutMs),
            midPointMs,
            lockoutMs
        )
    }
}

@Serializable
data class SegmentedRep(
    val repNumber: Int,
    val counted: Boolean,
    val isFailedRep: Boolean,
    val phaseTimestamps: PhaseTimestamps,
    val eccentricDurationSec: Double,
    val concentricDurationSec: Double,
    val bottomDwellSec: Double,
    val pauseAfterSec: Double = 0.0,
    val romCm: Double,
    val peakConcentricVelocityMpS: Double,
    val meanConcentricVelocityMpS: Double,
    val frames: List<PoseFrame>,
    val setupFrames: List<PoseFrame>
)

@Serializable
data class StateMachineSnapshot(
    val state: SetState,
    val subPhase: RepPhase,
    val repCount: Int,
    val failedRepCount: Int,
    val isPausedBetweenReps: Boolean,
    val firstStaticSetupTimestampMs: Long?,
    val lastRepEndTimestampMs: Long?,
    val multiPersonDetected: Boolean,
    val completedReps: List<SegmentedRep>
)

/**
 * Deterministic lift state machine and rep segmenter (PRD Section 6: SEG-1..7).
 * Operates identically on live frames and offline pose pass streams.
 */
class LiftStateMachine(
    val liftType: LiftType,
    nearSide: BodySide = BodySide.LEFT,
    scalePxPerCm: Double = 3.5,
    val profileHeightCm: Double = 175.0,
    calibratedRomCm: Double? = null,
    val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    val requireGreenFramingToArm: Boolean = false
) {
    var nearSide: BodySide = nearSide
        private set

    var scalePxPerCm: Double = scalePxPerCm
        private set

    fun updateCalibrationWhileFraming(newNearSide: BodySide, newScalePxPerCm: Double) {
        if (currentState == SetState.IDLE || currentState == SetState.FRAMING || currentState == SetState.ARMED) {
            nearSide = newNearSide
            if (newScalePxPerCm > 0.2) {
                scalePxPerCm = newScalePxPerCm
            }
        }
    }
    var currentState: SetState = SetState.FRAMING
        private set

    var currentSubPhase: RepPhase = RepPhase.NONE
        private set

    private val completedReps = mutableListOf<SegmentedRep>()
    private val setupBuffer = mutableListOf<PoseFrame>()
    private val currentRepFrames = mutableListOf<PoseFrame>()

    private var prevFrame: PoseFrame? = null
    private var prevBarHeightCm: Double? = null
    private var prevBarXCm: Double? = null
    private var prevHipHeightCm: Double? = null

    private var staticStartCandidateMs: Long? = null
    var firstStaticSetupTimestampMs: Long? = null
        private set

    var lastRepEndTimestampMs: Long? = null
        private set

    private var pauseCandidateStartMs: Long? = null
    var isPausedBetweenReps: Boolean = false
        private set

    private var startBarHeightCm: Double? = null
    private var startHipHeightCm: Double? = null
    private var readyForNextRepFromTop: Boolean = true

    private var repStartMs: Long = 0L
    private var concentricStartMs: Long = 0L
    private var eccentricStartMs: Long = 0L
    private var bottomOrTouchMs: Long = 0L
    private var barAtKneeMs: Long? = null
    private var lockoutReachedMs: Long? = null

    private var minBarHeightDuringRepCm: Double = Double.POSITIVE_INFINITY
    private var maxBarHeightDuringRepCm: Double = Double.NEGATIVE_INFINITY
    private var minHipHeightDuringRepCm: Double = Double.POSITIVE_INFINITY
    private var maxHipHeightDuringRepCm: Double = Double.NEGATIVE_INFINITY
    private var minBarHeightTimestampMs: Long = 0L
    private var maxBarHeightTimestampMs: Long = 0L
    private var minHipHeightTimestampMs: Long = 0L
    private var minBarHeightSinceLockoutCm: Double = Double.POSITIVE_INFINITY
    private var minBarHeightSinceLockoutTsMs: Long = 0L
    private var smoothedBarVelYCmPerS: Double = 0.0
    private var consecutiveSetupPostureFrames: Int = 0

    private var dynamicBaselineRomCm: Double? = calibratedRomCm
    private var setStartTimestampMs: Long? = null
    private var consecutiveDropoutFrames: Int = 0
    private var consecutiveWalkAwayFrames: Int = 0
    var multiPersonDetected: Boolean = false
        private set

    fun manualArm(timestampMs: Long) {
        if (currentState == SetState.IDLE || currentState == SetState.FRAMING) {
            currentState = SetState.ARMED
            if (setStartTimestampMs == null) setStartTimestampMs = timestampMs
        }
    }

    fun manualEndSet() {
        finalizeAtStreamEnd()
        currentState = SetState.SET_END
        currentSubPhase = RepPhase.NONE
    }

    /**
     * Finalizes an active rep if the recording/video clip ends right at lockout, during lowering,
     * or past the knees on the final pull of a trimmed clip.
     */
    fun finalizeAtStreamEnd() {
        val endFrame = prevFrame ?: currentRepFrames.lastOrNull() ?: return
        if (currentState == SetState.REP) {
            val repRom = max(0.0, maxBarHeightDuringRepCm - minBarHeightDuringRepCm)
            val minCutoffRom = max(18.0, 0.35 * (dynamicBaselineRomCm ?: 40.0))
            val completedAtCutoff = currentSubPhase == RepPhase.LOCKOUT ||
                ((liftType == LiftType.DEADLIFT || liftType == LiftType.OVERHEAD_PRESS) && currentSubPhase == RepPhase.ECCENTRIC) ||
                (liftType == LiftType.DEADLIFT &&
                    currentSubPhase == RepPhase.BAR_AT_KNEE &&
                    smoothedBarVelYCmPerS >= -2.0 &&
                    repRom >= minCutoffRom)
            if (completedAtCutoff) {
                if (lockoutReachedMs == null) {
                    lockoutReachedMs = maxBarHeightTimestampMs.coerceAtLeast(concentricStartMs)
                }
                // Temporarily relax dynamicBaselineRomCm check for a clip cut off mid-ascent past the knees
                val savedBaseline = dynamicBaselineRomCm
                if (savedBaseline != null && repRom < savedBaseline * thresholds.minRomFraction) {
                    dynamicBaselineRomCm = repRom
                }
                recordCompletedOrFailedRep(endFrame, isLockoutAchieved = true)
                dynamicBaselineRomCm = savedBaseline ?: dynamicBaselineRomCm
            }
        }
        finalizeTrailingPause(endFrame.timestampMs)
    }

    fun processFrame(frame: PoseFrame): StateMachineSnapshot {
        if (currentState == SetState.SET_END || currentState == SetState.ANALYZING || currentState == SetState.REVIEW) {
            return snapshot()
        }

        if (setStartTimestampMs == null) {
            setStartTimestampMs = frame.timestampMs
        }

        // SEG-4: 10-minute hard cap
        val setElapsedSec = (frame.timestampMs - (setStartTimestampMs ?: frame.timestampMs)) / 1000.0
        if (setElapsedSec >= thresholds.hardCapSetDurationSec &&
            (currentState == SetState.SETUP || currentState == SetState.REP || currentState == SetState.PAUSE || currentState == SetState.ARMED)
        ) {
            finalizeTrailingPause(frame.timestampMs)
            currentState = SetState.SET_END
            currentSubPhase = RepPhase.NONE
            return snapshot()
        }

        multiPersonDetected = frame.numPosesDetected > 1

        val barPt = Geometry.barProxy(frame, nearSide, thresholds)
        val hipPt = Geometry.effectiveJoint2D(
            frame,
            SideLandmarkIndices.hip(nearSide),
            SideLandmarkIndices.hip(nearSide.opposite()),
            thresholds
        )

        if (barPt == null || hipPt == null || frame.numPosesDetected == 0) {
            consecutiveDropoutFrames += 1
            if (frame.numPosesDetected == 0) {
                prevFrame = null
                prevBarHeightCm = null
                prevBarXCm = null
                prevHipHeightCm = null
                staticStartCandidateMs = null
            }
            checkAutoSetEndOnWalkOff(frame)
            return snapshot()
        }
        consecutiveDropoutFrames = 0

        val barHeightCm = (frame.frameHeightPx - barPt.pointPx.y) / scalePxPerCm
        val barXCm = barPt.pointPx.x / scalePxPerCm
        val hipHeightCm = (frame.frameHeightPx - hipPt.pointPx.y) / scalePxPerCm

        val dtSec = prevFrame?.let { ((frame.timestampMs - it.timestampMs) / 1000.0).coerceAtLeast(1e-3) } ?: (1.0 / 30.0)
        val barVelYCmPerS = prevBarHeightCm?.let { (barHeightCm - it) / dtSec } ?: 0.0
        val barVelXCmPerS = prevBarXCm?.let { (barXCm - it) / dtSec } ?: 0.0
        val barSpeed2DCmPerS = kotlin.math.hypot(barVelXCmPerS, barVelYCmPerS)
        val hipVelCmPerS = prevHipHeightCm?.let { (hipHeightCm - it) / dtSec } ?: 0.0
        smoothedBarVelYCmPerS = if (prevFrame == null) barVelYCmPerS else (0.5 * smoothedBarVelYCmPerS + 0.5 * barVelYCmPerS)

        prevFrame = frame
        prevBarHeightCm = barHeightCm
        prevBarXCm = barXCm
        prevHipHeightCm = hipHeightCm

        when (currentState) {
            SetState.IDLE, SetState.FRAMING, SetState.ARMED -> {
                handlePreSetup(frame, barHeightCm, hipHeightCm, barSpeed2DCmPerS, barVelYCmPerS)
            }
            SetState.SETUP -> {
                setupBuffer.add(frame)
                handleSetupState(frame, barHeightCm, hipHeightCm, barVelYCmPerS, hipVelCmPerS)
            }
            SetState.PAUSE -> {
                setupBuffer.add(frame)
                handlePauseState(frame, barHeightCm, hipHeightCm, barVelYCmPerS, hipVelCmPerS)
            }
            SetState.REP -> {
                currentRepFrames.add(frame)
                handleRepState(frame, barHeightCm, hipHeightCm, barVelYCmPerS, hipVelCmPerS)
            }
            else -> Unit
        }

        return snapshot()
    }

    private fun handlePreSetup(
        frame: PoseFrame,
        barHeightCm: Double,
        hipHeightCm: Double,
        barVelCmPerS: Double,
        barVelYCmPerS: Double
    ) {
        val framing = FramingEvaluator.evaluate(frame, liftType, nearSide, thresholds)
        val framingAllowed = if (requireGreenFramingToArm && currentState != SetState.ARMED) {
            framing.overallState == FramingOverallState.GREEN ||
                ((liftType == LiftType.BACK_SQUAT || liftType == LiftType.OVERHEAD_PRESS || liftType == LiftType.BENCH_PRESS) &&
                    framing.fullBodyVisible &&
                    framing.distanceOk &&
                    framing.lightingOk &&
                    framing.barRegionVisible &&
                    framing.viewAngle == CameraViewAngle.FRONT_REAR)
        } else {
            // Allow tight gym framing (e.g. 95% of frame height or ankle behind 45 lb plate) while still
            // rejecting cropped torso-only walk-ups / passers-by during lead-in (REC-2 / REC-7).
            framing.fullBodyVisible || isCoreLiftingBodyInFrame(frame)
        }

        if (!framingAllowed) {
            staticStartCandidateMs = null
            consecutiveSetupPostureFrames = 0
            return
        }

        val inStartPosture = isLiftStartPosture(frame)
        if (inStartPosture) {
            consecutiveSetupPostureFrames += 1
        } else {
            consecutiveSetupPostureFrames = 0
        }
        val isStatic = abs(barVelCmPerS) <= thresholds.autoArmStaticVelocityCmPerS * 1.6

        if (inStartPosture && isStatic) {
            val candidateStart = staticStartCandidateMs ?: frame.timestampMs.also { staticStartCandidateMs = it }
            val heldSec = (frame.timestampMs - candidateStart) / 1000.0
            val requiredHoldSec = if (!requireGreenFramingToArm && liftType == LiftType.DEADLIFT) {
                minOf(thresholds.autoArmHoldSec, 0.25)
            } else {
                thresholds.autoArmHoldSec
            }
            if (heldSec >= requiredHoldSec) {
                currentState = SetState.SETUP
                currentSubPhase = RepPhase.SETUP
                if (firstStaticSetupTimestampMs == null) {
                    firstStaticSetupTimestampMs = candidateStart
                }
                startBarHeightCm = barHeightCm
                startHipHeightCm = hipHeightCm
                setupBuffer.clear()
                setupBuffer.add(frame)
            }
        } else if (
            !requireGreenFramingToArm &&
            liftType == LiftType.DEADLIFT &&
            inStartPosture &&
            consecutiveSetupPostureFrames >= 2 &&
            barVelYCmPerS > 7.0
        ) {
            // Grip-and-rip deadlift: lifter hinged to the bar and immediately began pulling Rep 1
            val setupTs = staticStartCandidateMs ?: frame.timestampMs
            if (firstStaticSetupTimestampMs == null) {
                firstStaticSetupTimestampMs = setupTs
            }
            startBarHeightCm = startBarHeightCm?.let { minOf(it, barHeightCm) } ?: barHeightCm
            startHipHeightCm = startHipHeightCm ?: hipHeightCm
            if (setupBuffer.isEmpty()) setupBuffer.add(frame)
            beginRep(frame, barHeightCm, hipHeightCm)
        } else {
            if (!inStartPosture) {
                staticStartCandidateMs = null
            }
        }
    }

    private fun handleSetupState(
        frame: PoseFrame,
        barHeightCm: Double,
        hipHeightCm: Double,
        barVelCmPerS: Double,
        hipVelCmPerS: Double
    ) {
        var baseBar = startBarHeightCm ?: barHeightCm.also { startBarHeightCm = it }
        val baseHip = startHipHeightCm ?: hipHeightCm.also { startHipHeightCm = it }

        if (liftType == LiftType.DEADLIFT && barHeightCm < baseBar) {
            // Floor cannot drop below the bar; immediately adapt if bar settled lower or camera tilted slightly
            baseBar = barHeightCm
            startBarHeightCm = barHeightCm
        } else if (abs(barVelCmPerS) <= thresholds.autoArmStaticVelocityCmPerS && isLiftStartPosture(frame)) {
            // Refine baseline start height while stationary in setup
            startBarHeightCm = 0.8 * baseBar + 0.2 * barHeightCm
            startHipHeightCm = 0.8 * baseHip + 0.2 * hipHeightCm
        }

        if (shouldEnterRepFromSetup(barHeightCm, hipHeightCm, baseBar, baseHip, barVelCmPerS, hipVelCmPerS)) {
            beginRep(frame, barHeightCm, hipHeightCm)
            return
        }

        // Check if lifter walked away after completing reps
        checkAutoSetEndFromIdle(frame, barVelCmPerS)
    }

    private fun handlePauseState(
        frame: PoseFrame,
        barHeightCm: Double,
        hipHeightCm: Double,
        barVelCmPerS: Double,
        hipVelCmPerS: Double
    ) {
        var baseBar = startBarHeightCm ?: barHeightCm
        val baseHip = startHipHeightCm ?: hipHeightCm

        if (liftType == LiftType.DEADLIFT && barHeightCm < baseBar) {
            // Adapt baseline immediately when floor projection shifts downward (e.g. phone tilt or stepping closer)
            baseBar = barHeightCm
            startBarHeightCm = barHeightCm
        }

        // SEG-5: Pause detection: bar proxy speed < 2 cm/s for >= 0.6 s at the rep's end position
        if (abs(barVelCmPerS) < thresholds.pauseMaxVelocityCmPerS) {
            val pStart = pauseCandidateStartMs ?: frame.timestampMs.also { pauseCandidateStartMs = it }
            if ((frame.timestampMs - pStart) / 1000.0 >= thresholds.pauseMinDurationSec) {
                isPausedBetweenReps = true
            }
        } else {
            pauseCandidateStartMs = null
        }

        if (!readyForNextRepFromTop) {
            if (abs(barHeightCm - baseBar) <= 6.0 && abs(hipHeightCm - baseHip) <= 6.0 && abs(barVelCmPerS) <= 5.0) {
                readyForNextRepFromTop = true
            } else {
                checkAutoSetEndFromIdle(frame, barVelCmPerS)
                return
            }
        }

        if (shouldEnterRepFromSetup(barHeightCm, hipHeightCm, baseBar, baseHip, barVelCmPerS, hipVelCmPerS)) {
            finalizeTrailingPause(frame.timestampMs)
            beginRep(frame, barHeightCm, hipHeightCm)
            return
        }

        checkAutoSetEndFromIdle(frame, barVelCmPerS)
    }

    private fun shouldEnterRepFromSetup(
        barHeightCm: Double,
        hipHeightCm: Double,
        baseBarCm: Double,
        baseHipCm: Double,
        barVelCmPerS: Double,
        hipVelCmPerS: Double
    ): Boolean {
        return when (liftType) {
            LiftType.DEADLIFT -> {
                // Bar leaves floor: bar height > start + 3 cm with upward velocity
                (barHeightCm - baseBarCm) >= 3.0 && barVelCmPerS > 4.0
            }
            LiftType.OVERHEAD_PRESS -> {
                // Bar rises from rack
                (barHeightCm - baseBarCm) >= 4.0 && barVelCmPerS > 4.0
            }
            LiftType.BACK_SQUAT -> {
                // Eccentric: hip descends > 5 cm
                (baseHipCm - hipHeightCm) >= 5.0 && hipVelCmPerS < -4.0
            }
            LiftType.BENCH_PRESS -> {
                // Eccentric: bar descends > 4 cm toward chest
                (baseBarCm - barHeightCm) >= 4.0 && barVelCmPerS < -4.0
            }
        }
    }

    private fun beginRep(frame: PoseFrame, barHeightCm: Double, hipHeightCm: Double) {
        currentState = SetState.REP
        isPausedBetweenReps = false
        pauseCandidateStartMs = null
        repStartMs = setupBuffer.firstOrNull()?.timestampMs ?: frame.timestampMs
        currentRepFrames.clear()
        currentRepFrames.addAll(setupBuffer.takeLast(5))
        currentRepFrames.add(frame)

        minBarHeightDuringRepCm = minOf(barHeightCm, startBarHeightCm ?: barHeightCm)
        maxBarHeightDuringRepCm = maxOf(barHeightCm, startBarHeightCm ?: barHeightCm)
        minHipHeightDuringRepCm = minOf(hipHeightCm, startHipHeightCm ?: hipHeightCm)
        maxHipHeightDuringRepCm = maxOf(hipHeightCm, startHipHeightCm ?: hipHeightCm)
        minBarHeightTimestampMs = frame.timestampMs
        maxBarHeightTimestampMs = frame.timestampMs
        minHipHeightTimestampMs = frame.timestampMs
        minBarHeightSinceLockoutCm = Double.POSITIVE_INFINITY
        minBarHeightSinceLockoutTsMs = frame.timestampMs
        barAtKneeMs = null
        lockoutReachedMs = null

        when (liftType) {
            LiftType.DEADLIFT, LiftType.OVERHEAD_PRESS -> {
                currentSubPhase = RepPhase.CONCENTRIC
                concentricStartMs = frame.timestampMs
                eccentricStartMs = frame.timestampMs
                bottomOrTouchMs = frame.timestampMs
            }
            LiftType.BACK_SQUAT, LiftType.BENCH_PRESS -> {
                currentSubPhase = RepPhase.ECCENTRIC
                eccentricStartMs = frame.timestampMs
                concentricStartMs = frame.timestampMs
                bottomOrTouchMs = frame.timestampMs
            }
        }
    }

    private fun handleRepState(
        frame: PoseFrame,
        barHeightCm: Double,
        hipHeightCm: Double,
        barVelCmPerS: Double,
        hipVelCmPerS: Double
    ) {
        if (barHeightCm < minBarHeightDuringRepCm - 0.10 && barVelCmPerS < -4.0) {
            minBarHeightTimestampMs = frame.timestampMs
        }
        if (barHeightCm >= maxBarHeightDuringRepCm) {
            maxBarHeightTimestampMs = frame.timestampMs
        }
        minBarHeightDuringRepCm = minOf(minBarHeightDuringRepCm, barHeightCm)
        maxBarHeightDuringRepCm = maxOf(maxBarHeightDuringRepCm, barHeightCm)
        if (hipHeightCm < minHipHeightDuringRepCm - 0.10 && hipVelCmPerS < -4.0) {
            minHipHeightTimestampMs = frame.timestampMs
        }
        minHipHeightDuringRepCm = minOf(minHipHeightDuringRepCm, hipHeightCm)
        maxHipHeightDuringRepCm = maxOf(maxHipHeightDuringRepCm, hipHeightCm)

        val baseBar = startBarHeightCm ?: barHeightCm
        val minPhaseMs = thresholds.minPhaseDurationMs.roundToLong()

        when (liftType) {
            LiftType.DEADLIFT -> {
                val kneePt = Geometry.effectiveJoint2D(
                    frame,
                    SideLandmarkIndices.knee(nearSide),
                    SideLandmarkIndices.knee(nearSide.opposite()),
                    thresholds
                )
                val kneeHeightCm = kneePt?.let { (frame.frameHeightPx - it.pointPx.y) / scalePxPerCm }

                if (currentSubPhase == RepPhase.CONCENTRIC || currentSubPhase == RepPhase.BAR_AT_KNEE) {
                    if (barAtKneeMs == null && kneeHeightCm != null && barHeightCm >= kneeHeightCm) {
                        barAtKneeMs = frame.timestampMs
                        currentSubPhase = RepPhase.BAR_AT_KNEE
                    }
                    val hipAng = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val kneeAngNullable = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees
                    val backAng = Geometry.backAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val romSoFar = maxBarHeightDuringRepCm - baseBar
                    val aboveKneeForLockout = kneeHeightCm == null || barHeightCm >= kneeHeightCm + 5.0
                    val kneeOrTorsoLocked = if (kneeAngNullable != null) {
                        kneeAngNullable >= 136.0
                    } else {
                        // Ankle occluded by plates/rack: verify upright trunk inclination instead of failing with kneeAng=0
                        backAng >= 72.0
                    }
                    val postureLockedOut = romSoFar >= 18.0 && aboveKneeForLockout &&
                        hipAng >= 136.0 && kneeOrTorsoLocked &&
                        (frame.timestampMs - concentricStartMs) >= minPhaseMs
                    val settledAtTop = abs(smoothedBarVelYCmPerS) <= 22.0 || abs(barVelCmPerS) <= 15.0
                    val reversingAfterTop = smoothedBarVelYCmPerS < -4.0 || (maxBarHeightDuringRepCm - barHeightCm) >= 2.5

                    if (postureLockedOut && settledAtTop) {
                        currentSubPhase = RepPhase.LOCKOUT
                        lockoutReachedMs = frame.timestampMs
                    } else if (postureLockedOut && reversingAfterTop) {
                        lockoutReachedMs = maxBarHeightTimestampMs.coerceAtLeast(concentricStartMs + minPhaseMs)
                        currentSubPhase = RepPhase.ECCENTRIC
                        eccentricStartMs = frame.timestampMs
                        minBarHeightSinceLockoutCm = barHeightCm
                        minBarHeightSinceLockoutTsMs = frame.timestampMs
                    } else if (barHeightCm <= baseBar + 4.5 && (frame.timestampMs - concentricStartMs) >= minPhaseMs * 2) {
                        // Reversed before lockout -> failed/partial rep (SEG-7)
                        if (romSoFar >= 8.0) {
                            recordCompletedOrFailedRep(frame, isLockoutAchieved = false)
                        } else {
                            transitionToPauseOrSetup(frame)
                        }
                    }
                } else if (currentSubPhase == RepPhase.LOCKOUT) {
                    if (barVelCmPerS < -5.0 || smoothedBarVelYCmPerS < -4.0 || (maxBarHeightDuringRepCm - barHeightCm) >= 3.0) {
                        currentSubPhase = RepPhase.ECCENTRIC
                        eccentricStartMs = frame.timestampMs
                        minBarHeightSinceLockoutCm = barHeightCm
                        minBarHeightSinceLockoutTsMs = frame.timestampMs
                    }
                } else if (currentSubPhase == RepPhase.ECCENTRIC) {
                    if (barHeightCm <= minBarHeightSinceLockoutCm) {
                        minBarHeightSinceLockoutCm = barHeightCm
                        minBarHeightSinceLockoutTsMs = frame.timestampMs
                    }
                    val concentricRom = (maxBarHeightDuringRepCm - baseBar).coerceAtLeast(15.0)
                    val eccentricDrop = maxBarHeightDuringRepCm - minBarHeightSinceLockoutCm
                    val returnedNearFloor = (barHeightCm <= baseBar + 5.5 && smoothedBarVelYCmPerS >= -14.0) ||
                        (barHeightCm <= baseBar + 8.5 && abs(smoothedBarVelYCmPerS) <= 10.0) ||
                        (eccentricDrop >= max(18.0, 0.65 * concentricRom) &&
                            abs(smoothedBarVelYCmPerS) <= 7.5 &&
                            (frame.timestampMs - minBarHeightSinceLockoutTsMs) >= 90L)
                    val touchAndGoReversal = eccentricDrop >= max(12.0, 0.55 * concentricRom) &&
                        (barHeightCm - minBarHeightSinceLockoutCm) >= 3.5 &&
                        smoothedBarVelYCmPerS > 5.0

                    if (returnedNearFloor && (frame.timestampMs - eccentricStartMs) >= minPhaseMs) {
                        startBarHeightCm = minBarHeightSinceLockoutCm
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = true)
                    } else if (touchAndGoReversal && (frame.timestampMs - eccentricStartMs) >= minPhaseMs) {
                        // Touch-and-go deadlift: bar tapped floor and immediately began next rep
                        val touchFrame = currentRepFrames.lastOrNull { it.timestampMs <= minBarHeightSinceLockoutTsMs } ?: frame
                        startBarHeightCm = minBarHeightSinceLockoutCm
                        recordCompletedOrFailedRep(touchFrame, isLockoutAchieved = true)
                        beginRep(frame, barHeightCm, hipHeightCm)
                    }
                }
            }

            LiftType.OVERHEAD_PRESS -> {
                val nose = frame.imageLandmark(com.example.formcoach.core.pose.LandmarkIndex.NOSE)
                val noseHeightCm = (frame.frameHeightPx - nose.toPixelY(frame.frameHeightPx)) / scalePxPerCm
                if (currentSubPhase == RepPhase.CONCENTRIC) {
                    val elbowAng = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val barClearedHead = barHeightCm > noseHeightCm + 4.0
                    val settledOverhead = abs(smoothedBarVelYCmPerS) <= 22.0 || abs(barVelCmPerS) <= 20.0
                    val lockoutMet = elbowAng >= 132.0 && barClearedHead &&
                        settledOverhead && (frame.timestampMs - concentricStartMs) >= minPhaseMs
                    val reversingAfterOverheadPeak = elbowAng >= 132.0 && barHeightCm > noseHeightCm + 6.0 &&
                        (smoothedBarVelYCmPerS < -5.0 || (maxBarHeightDuringRepCm - barHeightCm) >= 3.0) &&
                        (frame.timestampMs - concentricStartMs) >= minPhaseMs

                    if (lockoutMet) {
                        currentSubPhase = RepPhase.LOCKOUT
                        lockoutReachedMs = frame.timestampMs
                    } else if (reversingAfterOverheadPeak) {
                        lockoutReachedMs = maxBarHeightTimestampMs.coerceAtLeast(concentricStartMs + minPhaseMs)
                        currentSubPhase = RepPhase.ECCENTRIC
                        eccentricStartMs = frame.timestampMs
                        minBarHeightSinceLockoutCm = barHeightCm
                        minBarHeightSinceLockoutTsMs = frame.timestampMs
                    } else if (barHeightCm <= baseBar + 4.5 && (frame.timestampMs - concentricStartMs) >= minPhaseMs * 2) {
                        val romSoFar = maxBarHeightDuringRepCm - baseBar
                        if (romSoFar >= 8.0) {
                            recordCompletedOrFailedRep(frame, isLockoutAchieved = false)
                        } else {
                            transitionToPauseOrSetup(frame)
                        }
                    }
                } else if (currentSubPhase == RepPhase.LOCKOUT) {
                    if (barVelCmPerS < -5.0 || smoothedBarVelYCmPerS < -4.0 || (maxBarHeightDuringRepCm - barHeightCm) >= 3.0) {
                        currentSubPhase = RepPhase.ECCENTRIC
                        eccentricStartMs = frame.timestampMs
                        minBarHeightSinceLockoutCm = barHeightCm
                        minBarHeightSinceLockoutTsMs = frame.timestampMs
                    }
                } else if (currentSubPhase == RepPhase.ECCENTRIC) {
                    if (barHeightCm <= minBarHeightSinceLockoutCm) {
                        minBarHeightSinceLockoutCm = barHeightCm
                        minBarHeightSinceLockoutTsMs = frame.timestampMs
                    }
                    val concentricRom = (maxBarHeightDuringRepCm - baseBar).coerceAtLeast(18.0)
                    val eccentricDrop = maxBarHeightDuringRepCm - minBarHeightSinceLockoutCm
                    val returnedToRack = barHeightCm <= baseBar + 5.0
                    val touchAndGoRackReversal = eccentricDrop >= max(14.0, 0.65 * concentricRom) &&
                        (barHeightCm - minBarHeightSinceLockoutCm) >= 3.5 &&
                        smoothedBarVelYCmPerS > 5.0

                    if (returnedToRack && (frame.timestampMs - eccentricStartMs) >= minPhaseMs) {
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = true)
                    } else if (touchAndGoRackReversal && (frame.timestampMs - eccentricStartMs) >= minPhaseMs) {
                        // Touch-and-go press: bar lowered to chin/clavicle height and immediately rebounded upward
                        val rackTurnFrame = currentRepFrames.lastOrNull { it.timestampMs <= minBarHeightSinceLockoutTsMs } ?: frame
                        recordCompletedOrFailedRep(rackTurnFrame, isLockoutAchieved = true)
                        beginRep(frame, barHeightCm, hipHeightCm)
                    }
                }
            }

            LiftType.BACK_SQUAT -> {
                val baseHip = startHipHeightCm ?: hipHeightCm
                val descendedCm = baseHip - minHipHeightDuringRepCm
                if (currentSubPhase == RepPhase.ECCENTRIC) {
                    if (descendedCm >= 8.0 && (hipHeightCm - minHipHeightDuringRepCm) >= 1.5 &&
                        (frame.timestampMs - eccentricStartMs) >= minPhaseMs
                    ) {
                        // Fast stretch-reflex turnaround
                        currentSubPhase = RepPhase.CONCENTRIC
                        bottomOrTouchMs = minHipHeightTimestampMs
                        concentricStartMs = minHipHeightTimestampMs
                    } else if (descendedCm >= 8.0 && abs(hipVelCmPerS) <= 5.5 &&
                        (frame.timestampMs - eccentricStartMs) >= minPhaseMs
                    ) {
                        // Settled at bottom or onto a box: hold safely in BOTTOM without ending rep
                        currentSubPhase = RepPhase.BOTTOM
                        bottomOrTouchMs = minHipHeightTimestampMs
                    }
                } else if (currentSubPhase == RepPhase.BOTTOM) {
                    if (hipHeightCm <= minHipHeightDuringRepCm + 0.15 && hipVelCmPerS < -3.0) {
                        // Lifter sank slightly deeper before sitting fully
                        bottomOrTouchMs = frame.timestampMs
                    } else if ((hipHeightCm - minHipHeightDuringRepCm) >= 1.5 && hipVelCmPerS > 2.0) {
                        // Upward drive off the bottom / box begins here (accurate concentricStartMs for VBT!)
                        currentSubPhase = RepPhase.CONCENTRIC
                        concentricStartMs = frame.timestampMs
                    }
                } else if (currentSubPhase == RepPhase.CONCENTRIC) {
                    val hipAng = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val kneeAng = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val returnedNearTop = hipHeightCm >= baseHip - 9.0
                    if (returnedNearTop && hipAng >= 145.0 && kneeAng >= 145.0 && abs(hipVelCmPerS) <= 5.0 &&
                        (frame.timestampMs - concentricStartMs) >= minPhaseMs
                    ) {
                        lockoutReachedMs = frame.timestampMs
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = true)
                    } else if (hipVelCmPerS < -6.0 && (hipHeightCm - minHipHeightDuringRepCm) >= 4.0 &&
                        hipHeightCm < baseHip - 10.0 && (frame.timestampMs - concentricStartMs) >= minPhaseMs
                    ) {
                        // Reversed mid-ascent -> failed rep (SEG-7)
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = false)
                    }
                }
            }

            LiftType.BENCH_PRESS -> {
                val descendedCm = baseBar - minBarHeightDuringRepCm
                if (currentSubPhase == RepPhase.ECCENTRIC) {
                    if (descendedCm >= 6.0 && (barHeightCm - minBarHeightDuringRepCm) >= 1.5 &&
                        (frame.timestampMs - eccentricStartMs) >= minPhaseMs
                    ) {
                        currentSubPhase = RepPhase.CONCENTRIC
                        bottomOrTouchMs = minBarHeightTimestampMs
                        concentricStartMs = minBarHeightTimestampMs
                    } else if (descendedCm >= 6.0 && abs(barVelCmPerS) <= 5.5 &&
                        (frame.timestampMs - eccentricStartMs) >= minPhaseMs
                    ) {
                        // Paused bench: hold cleanly in TOUCH until upward press begins so VBT concentric velocity isn't diluted
                        currentSubPhase = RepPhase.TOUCH
                        bottomOrTouchMs = minBarHeightTimestampMs
                    }
                } else if (currentSubPhase == RepPhase.TOUCH) {
                    if (barHeightCm <= minBarHeightDuringRepCm + 0.15 && barVelCmPerS < -3.0) {
                        bottomOrTouchMs = frame.timestampMs
                    } else if ((barHeightCm - minBarHeightDuringRepCm) >= 1.5 && barVelCmPerS > 2.0) {
                        currentSubPhase = RepPhase.CONCENTRIC
                        concentricStartMs = frame.timestampMs
                    }
                } else if (currentSubPhase == RepPhase.CONCENTRIC) {
                    val elbowAng = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val returnedNearTop = barHeightCm >= baseBar - 8.5
                    val touchAndGoTopReversal = returnedNearTop && elbowAng >= 135.0 &&
                        barVelCmPerS < -4.0 && (maxBarHeightDuringRepCm - barHeightCm) >= 2.5
                    if (returnedNearTop && elbowAng >= 135.0 && abs(barVelCmPerS) <= 5.0 &&
                        (frame.timestampMs - concentricStartMs) >= minPhaseMs
                    ) {
                        lockoutReachedMs = frame.timestampMs
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = true)
                    } else if (touchAndGoTopReversal && (frame.timestampMs - concentricStartMs) >= minPhaseMs) {
                        val topFrame = currentRepFrames.lastOrNull { it.timestampMs <= maxBarHeightTimestampMs } ?: frame
                        lockoutReachedMs = maxBarHeightTimestampMs.coerceAtLeast(concentricStartMs + minPhaseMs)
                        recordCompletedOrFailedRep(topFrame, isLockoutAchieved = true)
                        beginRep(frame, barHeightCm, hipHeightCm)
                    } else if (barVelCmPerS < -6.0 && (barHeightCm - minBarHeightDuringRepCm) >= 4.0 &&
                        barHeightCm < baseBar - 10.0 && (frame.timestampMs - concentricStartMs) >= minPhaseMs
                    ) {
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = false)
                    }
                }
            }
        }
    }

    private fun recordCompletedOrFailedRep(endFrame: PoseFrame, isLockoutAchieved: Boolean) {
        val barRomCm = max(0.0, maxBarHeightDuringRepCm - minBarHeightDuringRepCm)
        val hipRomCm = max(0.0, maxHipHeightDuringRepCm - minHipHeightDuringRepCm)
        val repRomCm = if (liftType == LiftType.BACK_SQUAT) max(barRomCm, hipRomCm) else barRomCm
        val expectedRom = dynamicBaselineRomCm
        val meetsRomThreshold = if (expectedRom == null) {
            repRomCm >= 12.0
        } else {
            repRomCm >= expectedRom * thresholds.minRomFraction
        }

        val counted = isLockoutAchieved && meetsRomThreshold
        val isFailed = !counted

        if (counted && dynamicBaselineRomCm == null) {
            dynamicBaselineRomCm = repRomCm.coerceAtMost(75.0)
        }

        val lockoutTs = lockoutReachedMs ?: endFrame.timestampMs
        val midTs = when (liftType) {
            LiftType.DEADLIFT -> barAtKneeMs ?: ((concentricStartMs + lockoutTs) / 2)
            LiftType.OVERHEAD_PRESS -> (concentricStartMs + lockoutTs) / 2
            LiftType.BACK_SQUAT, LiftType.BENCH_PRESS -> bottomOrTouchMs
        }

        val phaseTimestamps = PhaseTimestamps(
            repStartMs = repStartMs,
            concentricStartMs = concentricStartMs,
            midPointMs = midTs,
            lockoutMs = lockoutTs,
            eccentricStartMs = eccentricStartMs,
            bottomMs = if (liftType == LiftType.BACK_SQUAT || liftType == LiftType.BENCH_PRESS) bottomOrTouchMs else null,
            repEndMs = endFrame.timestampMs
        )

        val concentricWindow = currentRepFrames.filter {
            it.timestampMs in concentricStartMs..max(concentricStartMs, lockoutTs)
        }.ifEmpty { currentRepFrames }

        val velocities = Geometry.centralDifferenceVelocitiesMpS(concentricWindow, nearSide, scalePxPerCm, thresholds)
            .filter { it > 0.0 }
        val peakVel = velocities.maxOrNull() ?: 0.0
        val meanVel = if (velocities.isNotEmpty()) velocities.average() else 0.0

        val eccentricSec = when (liftType) {
            LiftType.DEADLIFT, LiftType.OVERHEAD_PRESS ->
                max(0.0, (endFrame.timestampMs - eccentricStartMs) / 1000.0)
            LiftType.BACK_SQUAT, LiftType.BENCH_PRESS ->
                max(0.0, (bottomOrTouchMs - eccentricStartMs) / 1000.0)
        }
        val concentricSec = max(0.0, (lockoutTs - concentricStartMs) / 1000.0)

        val nextNumber = if (counted) {
            completedReps.count { it.counted } + 1
        } else {
            completedReps.count { it.counted }
        }

        completedReps += SegmentedRep(
            repNumber = nextNumber,
            counted = counted,
            isFailedRep = isFailed,
            phaseTimestamps = phaseTimestamps,
            eccentricDurationSec = eccentricSec,
            concentricDurationSec = concentricSec,
            bottomDwellSec = computeBottomDwellSec(),
            romCm = repRomCm,
            peakConcentricVelocityMpS = peakVel,
            meanConcentricVelocityMpS = meanVel,
            frames = currentRepFrames.toList(),
            setupFrames = setupBuffer.toList()
        )

        lastRepEndTimestampMs = endFrame.timestampMs
        readyForNextRepFromTop = isLockoutAchieved || (liftType == LiftType.DEADLIFT || liftType == LiftType.OVERHEAD_PRESS)
        transitionToPauseOrSetup(endFrame)
    }

    private fun computeBottomDwellSec(): Double {
        if (currentRepFrames.size < 2) return 0.1
        val dtSec = (currentRepFrames.last().timestampMs - currentRepFrames.first().timestampMs)
            .toDouble() / 1000.0 / (currentRepFrames.size - 1).coerceAtLeast(1)
        if (liftType == LiftType.BACK_SQUAT) {
            val farSide = nearSide.opposite()
            val hipYCm = currentRepFrames.map { f ->
                val hp = Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
                hp?.let { (f.frameHeightPx - it.pointPx.y) / scalePxPerCm }
            }
            var nearBottomHipCount = 0
            for (i in currentRepFrames.indices) {
                val hCur = hipYCm[i] ?: continue
                val prevIdx = maxOf(0, i - 1)
                val nextIdx = minOf(currentRepFrames.lastIndex, i + 1)
                val hPrev = hipYCm[prevIdx]
                val hNext = hipYCm[nextIdx]
                val spanSec = (currentRepFrames[nextIdx].timestampMs - currentRepFrames[prevIdx].timestampMs) / 1000.0
                val hipVelMpS = if (hPrev != null && hNext != null && spanSec > 1e-4) {
                    abs(hNext - hPrev) / spanSec / 100.0
                } else {
                    0.0
                }
                if ((hCur - minHipHeightDuringRepCm) <= 1.60 && hipVelMpS <= 0.12) {
                    nearBottomHipCount += 1
                }
            }
            return (nearBottomHipCount * dtSec).coerceAtLeast(0.01)
        }
        val vels = Geometry.centralDifferenceVelocitiesMpS(currentRepFrames, nearSide, scalePxPerCm, thresholds)
        var nearBottomCount = 0
        for (i in currentRepFrames.indices) {
            val f = currentRepFrames[i]
            val bp = Geometry.barProxy(f, nearSide, thresholds) ?: continue
            val barHeightCm = (f.frameHeightPx - bp.pointPx.y) / scalePxPerCm
            val velMpS = abs(vels.getOrElse(i) { 0.0 })
            if ((barHeightCm - minBarHeightDuringRepCm) <= 0.60 && velMpS <= 0.10) {
                nearBottomCount += 1
            }
        }
        return (nearBottomCount * dtSec).coerceAtLeast(0.01)
    }

    private fun transitionToPauseOrSetup(frame: PoseFrame) {
        currentState = SetState.PAUSE
        currentSubPhase = RepPhase.SETUP
        pauseCandidateStartMs = frame.timestampMs
        isPausedBetweenReps = false
        setupBuffer.clear()
        setupBuffer.add(frame)
    }

    private fun finalizeTrailingPause(nowMs: Long) {
        val lastIdx = completedReps.lastIndex
        if (lastIdx >= 0) {
            val lastRep = completedReps[lastIdx]
            if (lastRep.pauseAfterSec == 0.0 && nowMs > lastRep.phaseTimestamps.repEndMs) {
                val pauseSec = (nowMs - lastRep.phaseTimestamps.repEndMs) / 1000.0
                completedReps[lastIdx] = lastRep.copy(pauseAfterSec = pauseSec)
            }
        }
    }

    private fun checkAutoSetEndFromIdle(frame: PoseFrame, barVelCmPerS: Double) {
        val lastEnd = lastRepEndTimestampMs ?: return
        val idleSec = (frame.timestampMs - lastEnd) / 1000.0

        // Smart walk-away detection: if the lifter has completed >=1 rep and genuinely steps out of the
        // camera view (e.g., walking away from the bar or walking right up to the phone so legs leave the frame)
        // for ~2 seconds, finish the set cleanly — without false-stopping on tight 95% framing between reps.
        if (completedReps.isNotEmpty()) {
            if (!isCoreLiftingBodyInFrame(frame) && !isLiftStartPosture(frame)) {
                consecutiveWalkAwayFrames += 1
                if (consecutiveWalkAwayFrames >= 30 && idleSec >= 2.0) {
                    finalizeTrailingPause(lastEnd)
                    currentState = SetState.SET_END
                    currentSubPhase = RepPhase.NONE
                    return
                }
            } else {
                consecutiveWalkAwayFrames = 0
            }
        }

        if (idleSec >= thresholds.autoEndIdleSec) {
            val notInSetup = !isLiftStartPosture(frame)
            val barStatic = abs(barVelCmPerS) <= thresholds.autoArmStaticVelocityCmPerS * 1.5
            if (notInSetup || barStatic) {
                finalizeTrailingPause(lastEnd)
                currentState = SetState.SET_END
                currentSubPhase = RepPhase.NONE
            }
        }
    }

    private fun checkAutoSetEndOnWalkOff(frame: PoseFrame) {
        val lastEnd = lastRepEndTimestampMs ?: firstStaticSetupTimestampMs ?: return
        val idleSec = (frame.timestampMs - lastEnd) / 1000.0
        if (idleSec >= thresholds.autoEndIdleSec || (completedReps.isNotEmpty() && consecutiveDropoutFrames >= 30)) {
            finalizeTrailingPause(lastEnd)
            currentState = SetState.SET_END
            currentSubPhase = RepPhase.NONE
        }
    }

    /**
     * Checks that the lifter's core body (shoulder, hip, knee, and lower-leg/bar region) is inside
     * the actual camera frame [0..1], tolerating tight 95–98% gym framing or a deadlift ankle
     * partially occluded behind a 45 lb plate while still rejecting torso-only close-ups.
     */
    private fun isCoreLiftingBodyInFrame(frame: PoseFrame): Boolean {
        if (frame.numPosesDetected < 1) return false
        val farSide = nearSide.opposite()
        val shoulder = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds) ?: return false
        val hip = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds) ?: return false
        val knee = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds) ?: return false

        val coreJointsInside = listOf(shoulder.normalizedPoint, hip.normalizedPoint, knee.normalizedPoint).all { pt ->
            pt.x in 0.005..0.995 && pt.y in 0.002..0.992
        }
        if (!coreJointsInside) return false

        if (liftType == LiftType.BENCH_PRESS) return true

        val nearAnkle = frame.imageLandmark(SideLandmarkIndices.ankle(nearSide))
        val farAnkle = frame.imageLandmark(SideLandmarkIndices.ankle(farSide))
        val ankleInBounds = (nearAnkle.visibility >= 0.35 && nearAnkle.x in 0.005..0.995 && nearAnkle.y in 0.01..0.998) ||
            (farAnkle.visibility >= 0.35 && farAnkle.x in 0.005..0.995 && farAnkle.y in 0.01..0.998)
        if (ankleInBounds) return true

        // In side-view deadlifts, a 45 lb bumper/iron plate often occludes the ankle landmark while knee & wrists are clear
        if (liftType == LiftType.DEADLIFT) {
            val bar = Geometry.barProxy(frame, nearSide, thresholds)
            return knee.normalizedPoint.y <= 0.90 && bar != null && bar.normalizedPoint.y in 0.40..0.99
        }
        return false
    }

    /**
     * Section 6.2: Lift-specific start postures for arming/setup.
     */
    fun isLiftStartPosture(frame: PoseFrame): Boolean {
        val bar = Geometry.barProxy(frame, nearSide, thresholds) ?: return false
        val farSide = nearSide.opposite()
        val shoulder = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds) ?: return false
        val hip = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds) ?: return false
        val knee = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds) ?: return false

        return when (liftType) {
            LiftType.DEADLIFT -> {
                // Lifter bent over, wrists near/below knee height, bar proxy near plate/floor height
                val backAng = Geometry.backAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val ankle = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide), thresholds)
                val wristBelowOrNearKnee = bar.pointPx.y >= knee.pointPx.y - (8.0 * scalePxPerCm)
                val nearFloor = if (ankle != null) {
                    abs(ankle.pointPx.y - bar.pointPx.y) <= 26.0 * scalePxPerCm
                } else {
                    bar.normalizedPoint.y >= 0.58
                }
                backAng in 0.0..75.0 && wristBelowOrNearKnee && nearFloor
            }
            LiftType.BACK_SQUAT -> {
                // Standing upright with straight bar near shoulder OR SSB handles in front of sternum (well above hip)
                val hipAng = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val kneeAng = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val wristDyFromShoulderPx = bar.pointPx.y - shoulder.pointPx.y
                val barInSquatRackZone = wristDyFromShoulderPx in (-18.0 * scalePxPerCm)..(32.0 * scalePxPerCm) &&
                    bar.pointPx.y < hip.pointPx.y - (8.0 * scalePxPerCm)
                hipAng >= 150.0 && kneeAng >= 150.0 && barInSquatRackZone && shoulder.pointPx.y < hip.pointPx.y
            }
            LiftType.BENCH_PRESS -> {
                // Lying flat or on a 15–45 deg incline bench, arms extended, bar proxy above shoulder
                val backAng = Geometry.backAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val elbowAng = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val barAboveShoulder = bar.pointPx.y < shoulder.pointPx.y - (8.0 * scalePxPerCm)
                backAng <= 52.0 && elbowAng >= 145.0 && barAboveShoulder
            }
            LiftType.OVERHEAD_PRESS -> {
                // Standing, bar proxy at clavicle/shoulder height
                val hipAng = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val kneeAng = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val barNearClavicle = abs(bar.pointPx.y - shoulder.pointPx.y) <= 18.0 * scalePxPerCm
                hipAng >= 150.0 && kneeAng >= 150.0 && barNearClavicle && shoulder.pointPx.y < hip.pointPx.y
            }
        }
    }

    fun snapshot(): StateMachineSnapshot = StateMachineSnapshot(
        state = currentState,
        subPhase = currentSubPhase,
        repCount = completedReps.count { it.counted },
        failedRepCount = completedReps.count { it.isFailedRep },
        isPausedBetweenReps = isPausedBetweenReps,
        firstStaticSetupTimestampMs = firstStaticSetupTimestampMs,
        lastRepEndTimestampMs = lastRepEndTimestampMs,
        multiPersonDetected = multiPersonDetected,
        completedReps = completedReps.toList()
    )
}
