package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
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
import kotlin.math.roundToInt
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
    fun keyframeInstantsMs(): List<Long> = keyframes().map { it.timestampMs }

    /**
     * GEM-3: the same four instants, each with the label of the moment it is. A lift with a bottom (squat, bench,
     * a deadlift counted from the top) has them in time order, and the picture taken at the bottom is the one
     * labelled as the bottom. Until M_DEPTH2 the labels were given by position in the list, which on those lifts
     * called the bottom picture the start of the way up and the next picture the bottom.
     */
    fun keyframes(): List<RepKeyframe> = if (bottomMs != null) {
        listOf(
            RepKeyframe(RepKeyframe.SETUP_START, repStartMs),
            RepKeyframe(RepKeyframe.MID_POINT_OR_BOTTOM, bottomMs),
            RepKeyframe(RepKeyframe.EARLY_CONCENTRIC, minOf(concentricStartMs + 200L, lockoutMs)),
            RepKeyframe(RepKeyframe.LOCKOUT, lockoutMs)
        ).sortedBy { it.timestampMs }
    } else {
        listOf(
            RepKeyframe(RepKeyframe.SETUP_START, repStartMs),
            RepKeyframe(RepKeyframe.EARLY_CONCENTRIC, minOf(concentricStartMs + 150L, lockoutMs)),
            RepKeyframe(RepKeyframe.MID_POINT_OR_BOTTOM, midPointMs),
            RepKeyframe(RepKeyframe.LOCKOUT, lockoutMs)
        )
    }
}

/** GEM-3: one keyframe of a rep: which moment it is ([label]) and when (raw recording time). */
data class RepKeyframe(val label: String, val timestampMs: Long) {
    companion object {
        const val SETUP_START = "setup_start"
        const val EARLY_CONCENTRIC = "early_concentric"
        const val MID_POINT_OR_BOTTOM = "mid_point_or_bottom"
        const val LOCKOUT = "lockout"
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
    val setupFrames: List<PoseFrame>,
    /**
     * SEG-8: a deadlift rep counted from the top (an RDL): down from standing and back up, counted when the lifter
     * stands again. Its phases run the other way round from a pull off the floor: the lowering comes first, and
     * the rep starts and ends at the top. The deadlift's form checks are not run on it.
     */
    val startedFromTop: Boolean = false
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
 * SEG-2: a delayed descent trigger can omit the highest part of a squat. Walk backwards from
 * that trigger only through a continuous descent. Use the middle of the earliest three
 * supported heights, never a single high reading. Heights are in cm, positive upwards.
 */
internal fun bufferedSquatTopCm(
    lead: List<Pair<Long, Double>>,
    trigger: Pair<Long, Double>,
    limits: ThresholdConfig
): Double? {
    var next = trigger
    val descending = mutableListOf<Double>()
    for (sample in lead.asReversed()) {
        val gap = next.first - sample.first
        val drop = sample.second - next.second
        if (trigger.first - sample.first > limits.segSquatRomLookbackMs ||
            gap <= 0 || gap > limits.segSquatRomMaxGapMs || !drop.isFinite() || drop <= 0.0 ||
            drop * 1000.0 > limits.segSquatRomMaxSpeedCmPerS * gap
        ) break
        descending += sample.second
        next = sample
    }
    // Newest first, strictly increasing: the penultimate value is the median of the last triple.
    val required = limits.segSquatRomMinLeadFrames.roundToInt().coerceAtLeast(3)
    return if (descending.size >= required) descending[descending.lastIndex - 1] else null
}

/**
 * Deterministic lift state machine and rep segmenter (PRD Section 6: SEG-1..7).
 * Operates identically on live frames and offline pose pass streams.
 */
class LiftStateMachine(
    val liftType: LiftType,
    nearSide: BodySide = BodySide.LEFT,
    scalePxPerCm: Double = 3.5,
    val profileHeightCm: Double = 175.0,
    private val calibratedRomCm: Double? = null,
    val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    val requireGreenFramingToArm: Boolean = false,
    /**
     * SEG-8: a deadlift may also start at the top, standing with the bar (an RDL), and is then counted when the
     * lifter is back at the top. Only the live coach turns this on; the pass after the set segments as before.
     */
    val deadliftFromTopEnabled: Boolean = false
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

    // SEG-2/SEG-4: the dead stop between pulls, judged with its own speed (segDeadStopMaxVelocityCmPerS)
    private var deadStopCandidateStartMs: Long? = null
    private var cameToDeadStopBetweenReps: Boolean = false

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
    private var maxHipHeightTimestampMs: Long = 0L
    private var peakConcentricHipHeightCm: Double = Double.NEGATIVE_INFINITY
    private var peakConcentricHipTimestampMs: Long = 0L
    private var concentricEntryMinHipHeightCm: Double = Double.POSITIVE_INFINITY
    private var peakConcentricBarHeightCm: Double = Double.NEGATIVE_INFINITY
    private var peakConcentricBarTimestampMs: Long = 0L
    private var maxConcentricHipAngleDeg: Double = 0.0
    private var maxConcentricKneeAngleDeg: Double = 0.0
    private var maxConcentricElbowAngleDeg: Double = 0.0
    private var minFlexionAngleDuringRepDeg: Double = 180.0
    private var minBarHeightSinceLockoutCm: Double = Double.POSITIVE_INFINITY
    private var minBarHeightSinceLockoutTsMs: Long = 0L
    private var smoothedBarVelYCmPerS: Double = 0.0
    private var smoothedHipVelYCmPerS: Double = 0.0
    private var consecutiveSetupPostureFrames: Int = 0
    private var candidateLockoutBarHeightCm: Double? = null

    private var dynamicBaselineRomCm: Double? = calibratedRomCm
    private var setStartTimestampMs: Long? = null
    private var consecutiveDropoutFrames: Int = 0
    private var lastTrackedTimestampMs: Long? = null

    // Squat: how long the lifter has been seen at the top during the current ascent (frames in a row)
    private var topRunStartMs: Long? = null
    private var topRunFrames: Int = 0
    private var seenStandingAtTop: Boolean = false
    private var hipSpeedKnown: Boolean = false
    private var trackedAgainSinceMs: Long = Long.MIN_VALUE / 2
    private var consecutiveWalkAwayFrames: Int = 0

    // ---- SEG-8: the deadlift from the top (an RDL) ----

    /** A descent from the top that is under way. It becomes a rep when the lifter is back at the top. */
    private class DeadliftTopCycle(val startMs: Long, val departBarCm: Double, val stateBefore: SetState) {
        /**
         * (time, height of the hands in cm) of every picture of the descent. The height is the median of the last
         * five pictures, so that one stray picture cannot set the lowest point.
         */
        val samples = ArrayList<Pair<Long, Double>>()
        val lastFive = ArrayDeque<Double>()

        /** For each sample: whether the lifter was in the floor start position. */
        val inFloorPosture = ArrayList<Boolean>()
        var minBarCm = Double.POSITIVE_INFINITY
        var minBarMs = 0L
        var nearBottomSec = 0.0

        /** Since when the lifter has been in the floor start position without leaving it (the start rule's candidate). */
        var floorStillSinceMs: Long? = null
    }

    private var dlTopCycle: DeadliftTopCycle? = null
    private var dlTopRunFrames: Int = 0

    /**
     * One picture of the lifter at the top: where the hands were, and how far under the hip joint. In pixels,
     * because the scale still moves before the set.
     */
    private class TopSample(val ms: Long, val barPx: Double, val handsBelowHipPx: Double)

    /** The pictures of the last segTopDepartWindowSec at the top. */
    private val dlTopRecent = ArrayDeque<TopSample>()

    /** The bar came to rest on the floor: the set is a deadlift from the floor, and the top is not looked for again. */
    private var dlTopOff: Boolean = false

    /** A descent from the top has ended, one way or another: the next one is not the first of the set. */
    private var dlTopDescentEnded: Boolean = false

    /** Reps were counted at the top, and then the bar came to rest on the floor. */
    private var dlRestedOnFloorAfterRepsFromTop: Boolean = false

    /** SEG-8: the lifter is standing at the top with no rep under way; a descent from here can be a rep. */
    var isAtDeadliftTop: Boolean = false
        private set

    /** SEG-8: the lifter has been found at the top at least once since the set was opened. */
    var deadliftTopSeen: Boolean = false
        private set

    /**
     * SEG-8: during the last descent from the top, the moment the deadlift's own start rule (SEG-1: the floor start
     * position, held still) would have entered the setup, had the coach not been following a descent; null when it
     * would not have. Should the bar turn out to rest on the floor, the picture is judged for the form checks from
     * this moment (FRM-9), so that a lifter seen standing first is judged like one found at the bar.
     */
    var deadliftFloorSetupSinceMs: Long? = null
        private set

    /**
     * SEG-8: the set is being counted from the top: a descent from the top is under way, or a rep has been counted
     * at the top, and the bar has not come to rest on the floor since.
     */
    val countsFromTop: Boolean
        get() = deadliftTopActive() && (dlTopCycle != null || completedReps.any { it.counted && it.startedFromTop })

    private fun deadliftTopActive(): Boolean =
        deadliftFromTopEnabled && liftType == LiftType.DEADLIFT && !dlTopOff

    /**
     * True when the rep in progress began after a dead stop at the bottom, false for touch-and-go. A dead stop is
     * the bar held below segDeadStopMaxVelocityCmPerS for pauseMinDurationSec. It is not the SEG-5 pause, whose
     * speed (pauseMaxVelocityCmPerS) only times the cues between reps: that one was raised on 2026-12-15, and
     * which trailing pull is counted (SEG-2/SEG-4) must not move with it.
     */
    private var currentRepBeganAfterPause: Boolean = false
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
        // The recording can end on frames with no pose (the lifter walked out of the picture): there is then no
        // rep in progress to close, but the reps already recorded still get their end-of-set checks below.
        // SEG-8: a descent from the top that is still under way when the set ends is not a rep
        dlTopCycle?.let { cycle ->
            dlTopCycle = null
            currentRepFrames.clear()
            currentState = cycle.stateBefore
        }
        // SEG-8: on a set that was counted at the top until the bar was put down on the floor, standing up from that
        // rest is not a pull. A rep still open when the set ends that began from a dead stop is not counted (the
        // rule the trailing pull already follows when the lifter walks away).
        if (dlRestedOnFloorAfterRepsFromTop && currentState == SetState.REP && currentRepBeganAfterPause) {
            currentRepFrames.clear()
            currentState = SetState.PAUSE
            currentSubPhase = RepPhase.SETUP
        }
        val endFrame = prevFrame ?: currentRepFrames.lastOrNull()
        if (endFrame != null && currentState == SetState.REP) {
            val repRom = if (liftType == LiftType.BACK_SQUAT) {
                max(0.0, maxHipHeightDuringRepCm - minHipHeightDuringRepCm)
            } else {
                max(0.0, maxBarHeightDuringRepCm - minBarHeightDuringRepCm)
            }
            val minCutoffRom = max(18.0, 0.35 * (dynamicBaselineRomCm ?: 40.0))
            val squatAtTopCutoff = liftType == LiftType.BACK_SQUAT &&
                currentSubPhase == RepPhase.CONCENTRIC &&
                repRom >= minCutoffRom &&
                minFlexionAngleDuringRepDeg <= 135.0 &&
                (Geometry.hipAngle(endFrame, nearSide, thresholds)?.degrees ?: 0.0) >= 142.0 &&
                (Geometry.kneeAngle(endFrame, nearSide, thresholds)?.degrees ?: 0.0) >= 142.0
            val completedAtCutoff = currentSubPhase == RepPhase.LOCKOUT ||
                squatAtTopCutoff ||
                ((liftType == LiftType.DEADLIFT || liftType == LiftType.OVERHEAD_PRESS) && currentSubPhase == RepPhase.ECCENTRIC) ||
                (liftType == LiftType.DEADLIFT &&
                    currentSubPhase == RepPhase.BAR_AT_KNEE &&
                    smoothedBarVelYCmPerS >= -2.0 &&
                    repRom >= minCutoffRom)
            if (completedAtCutoff) {
                if (lockoutReachedMs == null) {
                    val peakTs = if (liftType == LiftType.BACK_SQUAT) maxHipHeightTimestampMs else maxBarHeightTimestampMs
                    lockoutReachedMs = peakTs.coerceAtLeast(concentricStartMs)
                }
                // Temporarily relax dynamicBaselineRomCm check for a clip cut off mid-ascent past the knees
                val savedBaseline = dynamicBaselineRomCm
                if (savedBaseline != null && repRom < savedBaseline * thresholds.minRomFraction) {
                    dynamicBaselineRomCm = repRom
                }
                recordCompletedOrFailedRep(endFrame, isLockoutAchieved = true, atStreamCutoff = true)
                dynamicBaselineRomCm = savedBaseline ?: dynamicBaselineRomCm
            }
        }
        rejectBenchEdgeMovements()
        rejectTrailingRackOut()
        endFrame?.let { finalizeTrailingPause(it.timestampMs) }
    }

    /**
     * SEG-2 / SEG-4 / CUE-7: on bench press, taking the bar out of the J-cups before the first rep and putting
     * it back after the last one can each look like a press (a short dip-and-press, or a slow partial lowering).
     * Those movements sit at the edges of the set and travel clearly less than the set's real reps. Any leading
     * or trailing movement (counted or failed) whose bar travel is below [ThresholdConfig.segRackOutMaxRomFraction]
     * of the median travel of the set's counted reps is dropped, and the remaining reps are renumbered 1..N.
     * Reps in the middle of the set are never removed, and at least [ThresholdConfig.segRackOutMinPriorReps]
     * counted reps must remain.
     */
    private fun rejectBenchEdgeMovements() {
        if (liftType != LiftType.BENCH_PRESS) return
        val minReps = thresholds.segRackOutMinPriorReps.roundToInt().coerceAtLeast(1)
        val counted = completedReps.filter { it.counted && !it.isFailedRep }
        if (counted.size <= minReps) return
        val medianRom = median(counted.map { it.romCm })
        if (medianRom <= 0.0) return
        val minEdgeRom = medianRom * thresholds.segRackOutMaxRomFraction
        fun countedLeft(): Int = completedReps.count { it.counted && !it.isFailedRep }
        fun canDrop(rep: SegmentedRep): Boolean {
            if (rep.romCm >= minEdgeRom) return false
            val isCounted = rep.counted && !rep.isFailedRep
            return !isCounted || countedLeft() > minReps
        }
        var changed = false
        while (completedReps.isNotEmpty() && canDrop(completedReps.first())) {
            completedReps.removeAt(0)
            changed = true
        }
        while (completedReps.isNotEmpty() && canDrop(completedReps.last())) {
            completedReps.removeAt(completedReps.lastIndex)
            changed = true
        }
        if (!changed) return
        var nextNum = 0
        for (i in completedReps.indices) {
            val r = completedReps[i]
            if (r.counted && !r.isFailedRep) nextNum += 1
            completedReps[i] = r.copy(repNumber = nextNum)
        }
        lastRepEndTimestampMs = completedReps.lastOrNull()?.phaseTimestamps?.repEndMs
    }

    /**
     * SEG-2 / SEG-4: after the last overhead press the lifter walks the bar back into the rack. That short,
     * quick up-and-down can look like one more press. When the final counted press is clearly shorter than the
     * set's earlier reps AND its lowering is far quicker than theirs, it is the rack-out, not a rep, and is
     * dropped. A genuine slow last rep keeps its full travel and a controlled lowering, so it is never removed.
     */
    private fun rejectTrailingRackOut() {
        if (liftType != LiftType.OVERHEAD_PRESS) return
        val last = completedReps.lastOrNull() ?: return
        if (!last.counted || last.isFailedRep) return
        val prior = completedReps.dropLast(1).filter { it.counted && !it.isFailedRep }
        if (prior.size < thresholds.segRackOutMinPriorReps.roundToInt().coerceAtLeast(1)) return
        val medianRom = median(prior.map { it.romCm })
        val medianEcc = median(prior.map { it.eccentricDurationSec })
        if (medianRom <= 0.0 || medianEcc <= 0.0) return
        val shortTravel = last.romCm < medianRom * thresholds.segRackOutMaxRomFraction
        val quickLowering = last.eccentricDurationSec < medianEcc * thresholds.segRackOutMaxEccentricFraction
        if (!(shortTravel && quickLowering)) return
        completedReps.removeAt(completedReps.lastIndex)
        lastRepEndTimestampMs = completedReps.lastOrNull()?.phaseTimestamps?.repEndMs
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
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

        val hipPt = Geometry.effectiveJoint2D(
            frame,
            SideLandmarkIndices.hip(nearSide),
            SideLandmarkIndices.hip(nearSide.opposite()),
            thresholds
        )
        val barPt = if (liftType == LiftType.BACK_SQUAT) {
            Geometry.squatLoadProxy(
                frame = frame,
                nearSide = nearSide,
                variant = com.example.formcoach.core.config.LiftVariant.HIGH_BAR,
                scalePxPerCm = scalePxPerCm,
                thresholds = thresholds
            ) ?: hipPt?.let { hp ->
                // Plate temporarily occluded both wrists and shoulder while lower body remains tracked in frame
                val synthY = (hp.pointPx.y - 42.0 * scalePxPerCm).coerceAtLeast(0.0)
                com.example.formcoach.core.pose.PointMeasurement2D(
                    pointPx = com.example.formcoach.core.pose.Point2D(hp.pointPx.x, synthY),
                    normalizedPoint = com.example.formcoach.core.pose.Point2D(
                        hp.normalizedPoint.x,
                        synthY / frame.frameHeightPx.coerceAtLeast(1)
                    ),
                    confidence = hp.confidence,
                    usedFallback = true
                )
            }
        } else {
            Geometry.barProxy(
                frame = frame,
                nearSide = nearSide,
                thresholds = thresholds,
                preferHigherWristOnDisagreement = (liftType == LiftType.BENCH_PRESS)
            )
        }

        if (barPt == null || hipPt == null || frame.numPosesDetected == 0) {
            consecutiveDropoutFrames += 1
            if (frame.numPosesDetected == 0) {
                prevFrame = null
                prevBarHeightCm = null
                prevBarXCm = null
                prevHipHeightCm = null
                smoothedBarVelYCmPerS = 0.0
                smoothedHipVelYCmPerS = 0.0
                staticStartCandidateMs = null
                val dropoutMs = lastTrackedTimestampMs?.let { frame.timestampMs - it } ?: 0L
                val maxBenchDropoutMs = (thresholds.segBenchMaxRepDropoutSec * 1000.0).roundToLong()
                if (liftType == LiftType.BENCH_PRESS &&
                    currentState == SetState.REP &&
                    dropoutMs >= maxBenchDropoutMs
                ) {
                    // Long NO_POSE blackout (e.g., lying down / setting up before unrack): abort the
                    // interrupted attempt so it never splices onto post-blackout movement (SEG-2 / POSE-13).
                    currentRepFrames.clear()
                    setupBuffer.clear()
                    if (completedReps.isEmpty()) {
                        currentState = SetState.IDLE
                        currentSubPhase = RepPhase.NONE
                        firstStaticSetupTimestampMs = null
                        startBarHeightCm = null
                        startHipHeightCm = null
                        candidateLockoutBarHeightCm = null
                        consecutiveSetupPostureFrames = 0
                    } else {
                        currentState = SetState.PAUSE
                        currentSubPhase = RepPhase.SETUP
                    }
                }
            }
            checkAutoSetEndOnWalkOff(frame)
            return snapshot()
        }
        consecutiveDropoutFrames = 0
        lastTrackedTimestampMs = frame.timestampMs

        val barHeightCm = (frame.frameHeightPx - barPt.pointPx.y) / scalePxPerCm
        val barXCm = barPt.pointPx.x / scalePxPerCm
        val hipHeightCm = (frame.frameHeightPx - hipPt.pointPx.y) / scalePxPerCm

        val dtSec = prevFrame?.let { ((frame.timestampMs - it.timestampMs) / 1000.0).coerceAtLeast(1e-3) } ?: (1.0 / 30.0)
        val barVelYCmPerS = prevBarHeightCm?.let { (barHeightCm - it) / dtSec } ?: 0.0
        val barVelXCmPerS = prevBarXCm?.let { (barXCm - it) / dtSec } ?: 0.0
        val barSpeed2DCmPerS = kotlin.math.hypot(barVelXCmPerS, barVelYCmPerS)
        val hipVelCmPerS = prevHipHeightCm?.let { (hipHeightCm - it) / dtSec } ?: 0.0
        // Right after the lifter was lost and found again the speed is not trustworthy yet: the first frame has no
        // previous position at all, and the smoothing needs a moment to catch up, so early readings look like
        // "standing still".
        if (prevFrame == null) trackedAgainSinceMs = frame.timestampMs
        hipSpeedKnown = (frame.timestampMs - trackedAgainSinceMs) >=
            (thresholds.segSpeedSettleAfterLossSec * 1000.0).roundToLong()
        smoothedBarVelYCmPerS = if (prevFrame == null) barVelYCmPerS else (0.5 * smoothedBarVelYCmPerS + 0.5 * barVelYCmPerS)
        smoothedHipVelYCmPerS = if (prevFrame == null) hipVelCmPerS else (0.5 * smoothedHipVelYCmPerS + 0.5 * hipVelCmPerS)

        prevFrame = frame
        prevBarHeightCm = barHeightCm
        prevBarXCm = barXCm
        prevHipHeightCm = hipHeightCm

        when (currentState) {
            SetState.IDLE, SetState.FRAMING, SetState.ARMED -> {
                handlePreSetup(frame, barHeightCm, hipHeightCm, barSpeed2DCmPerS, barVelYCmPerS, hipVelCmPerS)
            }
            SetState.SETUP -> {
                setupBuffer.add(frame)
                while (setupBuffer.size > 20) setupBuffer.removeFirst()
                handleSetupState(frame, barHeightCm, hipHeightCm, barVelYCmPerS, hipVelCmPerS)
            }
            SetState.PAUSE -> {
                setupBuffer.add(frame)
                while (setupBuffer.size > 20) setupBuffer.removeFirst()
                handlePauseState(frame, barHeightCm, hipHeightCm, barVelYCmPerS, hipVelCmPerS)
            }
            SetState.REP -> {
                currentRepFrames.add(frame)
                if (dlTopCycle != null) {
                    handleDeadliftTopCycle(frame, barHeightCm, hipHeightCm, barSpeed2DCmPerS)
                } else {
                    handleRepState(frame, barHeightCm, hipHeightCm, barVelYCmPerS, hipVelCmPerS)
                }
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
        barVelYCmPerS: Double,
        hipVelCmPerS: Double
    ) {
        val framingAllowed = framingAllowsStart(frame, armed = currentState == SetState.ARMED)

        // SEG-8: a deadlift may also start at the top. A descent from there is followed as a rep from the top;
        // until one begins, the floor start position is looked for as always. The top is judged from the
        // shoulders, hips and hands alone (at the top of an RDL the plates hide the knees), so it does not wait
        // for the legs to be in view; a coach that waits for the whole camera checklist waits here too.
        if (deadliftTopActive()) {
            if (requireGreenFramingToArm && currentState != SetState.ARMED && !framingAllowed) {
                leaveDeadliftTop()
            } else if (updateDeadliftTop(frame, barHeightCm, hipHeightCm)) {
                return
            }
        }

        if (!framingAllowed) {
            staticStartCandidateMs = null
            consecutiveSetupPostureFrames = 0
            candidateLockoutBarHeightCm = null
            return
        }

        val inStartPosture = isLiftStartPosture(frame)
        val benchHipsStable = liftType != LiftType.BENCH_PRESS ||
            (abs(smoothedHipVelYCmPerS) <= 15.0 && abs(hipVelCmPerS) <= 15.0)
        if (inStartPosture && benchHipsStable) {
            consecutiveSetupPostureFrames += 1
            candidateLockoutBarHeightCm = candidateLockoutBarHeightCm?.let { maxOf(it, barHeightCm) } ?: barHeightCm
        } else {
            consecutiveSetupPostureFrames = 0
            candidateLockoutBarHeightCm = null
        }
        val staticSpeedLimit = startStillSpeedLimitCmPerS()
        val isStatic = when {
            liftType == LiftType.BACK_SQUAT && !requireGreenFramingToArm -> abs(smoothedHipVelYCmPerS) <= staticSpeedLimit
            liftType == LiftType.BENCH_PRESS && !requireGreenFramingToArm -> abs(smoothedBarVelYCmPerS) <= staticSpeedLimit
            else -> abs(barVelCmPerS) <= staticSpeedLimit
        }

        if (inStartPosture && isStatic) {
            val candidateStart = staticStartCandidateMs ?: frame.timestampMs.also { staticStartCandidateMs = it }
            val heldSec = (frame.timestampMs - candidateStart) / 1000.0
            if (heldSec >= startHoldSec()) {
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
        } else if (
            !requireGreenFramingToArm &&
            liftType == LiftType.BENCH_PRESS &&
            inStartPosture &&
            benchHipsStable &&
            consecutiveSetupPostureFrames >= 2 &&
            smoothedBarVelYCmPerS < -4.0
        ) {
            // Smooth bench unrack straight into Rep 1 descent without a dead-still pause at lockout
            val setupTs = staticStartCandidateMs ?: frame.timestampMs
            if (firstStaticSetupTimestampMs == null) {
                firstStaticSetupTimestampMs = setupTs
            }
            val lockoutBar = candidateLockoutBarHeightCm ?: barHeightCm
            startBarHeightCm = startBarHeightCm?.let { maxOf(it, lockoutBar) } ?: lockoutBar
            startHipHeightCm = startHipHeightCm ?: hipHeightCm
            if (setupBuffer.isEmpty()) setupBuffer.add(frame)
            beginRep(frame, barHeightCm, hipHeightCm)
        } else {
            if (!inStartPosture) {
                staticStartCandidateMs = null
            }
        }
    }

    /** SEG-1: whether the picture lets the start position be looked for. */
    private fun framingAllowsStart(frame: PoseFrame, armed: Boolean): Boolean {
        val framing = FramingEvaluator.evaluate(frame, liftType, nearSide, thresholds)
        return if (requireGreenFramingToArm && !armed) {
            framing.overallState == FramingOverallState.GREEN ||
                ((liftType == LiftType.BACK_SQUAT || liftType == LiftType.OVERHEAD_PRESS || liftType == LiftType.BENCH_PRESS) &&
                    framing.fullBodyVisible &&
                    framing.distanceOk &&
                    framing.lightingOk &&
                    framing.barRegionVisible &&
                    (framing.viewAngle == CameraViewAngle.FRONT_REAR ||
                        (liftType == LiftType.BENCH_PRESS && framing.viewAngle == CameraViewAngle.SIDE)))
        } else {
            // Allow tight gym framing (e.g. 95% of frame height or ankle behind 45 lb plate) while still
            // rejecting cropped torso-only walk-ups / passers-by during lead-in (REC-2 / REC-7).
            framing.fullBodyVisible || isCoreLiftingBodyInFrame(frame)
        }
    }

    /** SEG-1: under this speed the bar counts as still for the start position. */
    private fun startStillSpeedLimitCmPerS(): Double = if (requireGreenFramingToArm) {
        thresholds.autoArmStaticVelocityCmPerS * 1.6
    } else {
        max(10.0, thresholds.autoArmStaticVelocityCmPerS * 3.0)
    }

    /** SEG-1: how long the start position is held still before the setup begins. */
    private fun startHoldSec(): Double = if (!requireGreenFramingToArm) {
        minOf(thresholds.autoArmHoldSec, 0.25)
    } else {
        thresholds.autoArmHoldSec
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
        } else if (liftType == LiftType.BENCH_PRESS && barHeightCm > baseBar && isLiftStartPosture(frame)) {
            // Lifter unracked the bar above the J-cups or extended further at lockout
            baseBar = 0.5 * baseBar + 0.5 * barHeightCm
            startBarHeightCm = baseBar
        } else if (abs(barVelCmPerS) <= thresholds.autoArmStaticVelocityCmPerS && isLiftStartPosture(frame)) {
            // Refine baseline start height while stationary in setup
            startBarHeightCm = 0.8 * baseBar + 0.2 * barHeightCm
            startHipHeightCm = 0.8 * baseHip + 0.2 * hipHeightCm
        }

        if (isCoreLiftingBodyInFrame(frame) &&
            shouldEnterRepFromSetup(frame, barHeightCm, hipHeightCm, baseBar, baseHip, barVelCmPerS, hipVelCmPerS)
        ) {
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
        if (countsFromTop) {
            handleDeadliftTopPause(frame, barHeightCm, hipHeightCm, barVelCmPerS)
            return
        }
        var baseBar = startBarHeightCm ?: barHeightCm
        var baseHip = startHipHeightCm ?: hipHeightCm

        if (liftType == LiftType.DEADLIFT && barHeightCm < baseBar) {
            // Adapt baseline immediately when floor projection shifts downward (e.g. phone tilt or stepping closer)
            baseBar = barHeightCm
            startBarHeightCm = barHeightCm
        } else if (liftType == LiftType.BENCH_PRESS && barHeightCm > baseBar && isLiftStartPosture(frame)) {
            // Adapt bench lockout baseline upward when lifter reaches full extension after unrack or rep
            baseBar = 0.65 * baseBar + 0.35 * barHeightCm
            startBarHeightCm = baseBar
        } else if (liftType == LiftType.BACK_SQUAT && hipHeightCm > baseHip && isLiftStartPosture(frame)) {
            // Adapt standing hip baseline upward if lifter settled slightly taller between reps
            baseHip = 0.65 * baseHip + 0.35 * hipHeightCm
            startHipHeightCm = baseHip
        }

        // SEG-5: Pause detection: bar proxy speed under pauseMaxVelocityCmPerS for pauseMinDurationSec at the rep's end position
        val pauseVelCheck = if (liftType == LiftType.BACK_SQUAT) abs(smoothedHipVelYCmPerS) else abs(barVelCmPerS)
        if (pauseVelCheck < thresholds.pauseMaxVelocityCmPerS) {
            val pStart = pauseCandidateStartMs ?: frame.timestampMs.also { pauseCandidateStartMs = it }
            if ((frame.timestampMs - pStart) / 1000.0 >= thresholds.pauseMinDurationSec) {
                isPausedBetweenReps = true
            }
        } else {
            pauseCandidateStartMs = null
        }
        // SEG-2/SEG-4: the dead stop before the next pull, with its own speed (see currentRepBeganAfterPause)
        if (pauseVelCheck < thresholds.segDeadStopMaxVelocityCmPerS) {
            val dStart = deadStopCandidateStartMs ?: frame.timestampMs.also { deadStopCandidateStartMs = it }
            if ((frame.timestampMs - dStart) / 1000.0 >= thresholds.pauseMinDurationSec) {
                cameToDeadStopBetweenReps = true
            }
        } else {
            deadStopCandidateStartMs = null
        }

        if (!readyForNextRepFromTop) {
            val barBackAtTop = liftType == LiftType.BACK_SQUAT || abs(barHeightCm - baseBar) <= 9.0
            if (barBackAtTop && abs(hipHeightCm - baseHip) <= 12.0 && abs(smoothedHipVelYCmPerS) <= 12.0) {
                readyForNextRepFromTop = true
            } else {
                checkAutoSetEndFromIdle(frame, barVelCmPerS)
                return
            }
        }

        if (isCoreLiftingBodyInFrame(frame) &&
            shouldEnterRepFromSetup(frame, barHeightCm, hipHeightCm, baseBar, baseHip, barVelCmPerS, hipVelCmPerS)
        ) {
            finalizeTrailingPause(frame.timestampMs)
            beginRep(frame, barHeightCm, hipHeightCm)
            return
        }

        checkAutoSetEndFromIdle(frame, barVelCmPerS)
    }

    private fun shouldEnterRepFromSetup(
        frame: PoseFrame,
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
                // Eccentric: hip descends > 5 cm while knees or hips actively flex out of standing lockout
                val hipAng3d = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees
                val hipAng2d = upright2DHipAngleDeg(frame)
                val hipAng = listOfNotNull(hipAng3d, hipAng2d).minOrNull() ?: 180.0
                val kneeAng3d = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees
                val kneeAng2d = upright2DKneeAngleDeg(frame)
                val kneeAng = listOfNotNull(kneeAng3d, kneeAng2d).minOrNull() ?: 180.0
                (baseHipCm - hipHeightCm) >= 5.0 && hipVelCmPerS < -4.0 && minOf(hipAng, kneeAng) <= 165.0
            }
            LiftType.BENCH_PRESS -> {
                // Eccentric: bar descends > 4 cm toward chest
                (baseBarCm - barHeightCm) >= 4.0 && barVelCmPerS < -4.0
            }
        }
    }

    private fun beginRep(frame: PoseFrame, barHeightCm: Double, hipHeightCm: Double) {
        currentState = SetState.REP
        currentRepBeganAfterPause = cameToDeadStopBetweenReps
        cameToDeadStopBetweenReps = false
        deadStopCandidateStartMs = null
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
        maxHipHeightTimestampMs = frame.timestampMs
        peakConcentricHipHeightCm = Double.NEGATIVE_INFINITY
        peakConcentricHipTimestampMs = frame.timestampMs
        concentricEntryMinHipHeightCm = Double.POSITIVE_INFINITY
        peakConcentricBarHeightCm = Double.NEGATIVE_INFINITY
        peakConcentricBarTimestampMs = frame.timestampMs
        maxConcentricHipAngleDeg = 0.0
        maxConcentricKneeAngleDeg = 0.0
        maxConcentricElbowAngleDeg = 0.0
        topRunStartMs = null
        topRunFrames = 0
        seenStandingAtTop = false
        val initHipAng = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees ?: 180.0
        val initKneeAng = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees ?: 180.0
        minFlexionAngleDuringRepDeg = minOf(initHipAng, initKneeAng)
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
        val baseBar = startBarHeightCm ?: barHeightCm
        val allowBenchMinUpdate = liftType != LiftType.BENCH_PRESS ||
            currentSubPhase != RepPhase.CONCENTRIC ||
            peakConcentricBarHeightCm < baseBar - 14.0
        if (allowBenchMinUpdate && barHeightCm < minBarHeightDuringRepCm - 0.10 &&
            (barVelCmPerS < -4.0 || liftType == LiftType.BENCH_PRESS)
        ) {
            minBarHeightTimestampMs = frame.timestampMs
        }
        if (barHeightCm >= maxBarHeightDuringRepCm) {
            maxBarHeightTimestampMs = frame.timestampMs
        }
        if (allowBenchMinUpdate) {
            minBarHeightDuringRepCm = minOf(minBarHeightDuringRepCm, barHeightCm)
        }
        maxBarHeightDuringRepCm = maxOf(maxBarHeightDuringRepCm, barHeightCm)
        if (hipHeightCm < minHipHeightDuringRepCm - 0.10) {
            minHipHeightTimestampMs = frame.timestampMs
        }
        if (hipHeightCm >= maxHipHeightDuringRepCm) {
            maxHipHeightTimestampMs = frame.timestampMs
        }
        minHipHeightDuringRepCm = minOf(minHipHeightDuringRepCm, hipHeightCm)
        maxHipHeightDuringRepCm = maxOf(maxHipHeightDuringRepCm, hipHeightCm)
        val curHipFlexDeg = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees
        val curKneeFlexDeg = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees
        if (curHipFlexDeg != null) minFlexionAngleDuringRepDeg = minOf(minFlexionAngleDuringRepDeg, curHipFlexDeg)
        if (curKneeFlexDeg != null) minFlexionAngleDuringRepDeg = minOf(minFlexionAngleDuringRepDeg, curKneeFlexDeg)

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
                    val hipAngNullable = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees
                    val kneeAngNullable = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees
                    val backAng = Geometry.backAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val romSoFar = maxBarHeightDuringRepCm - baseBar
                    val aboveKneeForLockout = kneeHeightCm == null || barHeightCm >= kneeHeightCm + 5.0
                    // Knee or ankle hidden by the plates / rack: the joint angle cannot be measured, so standing
                    // tall is judged from how upright the trunk is instead of failing the lockout with a 0° angle.
                    // (At the top of an RDL the plates sit at thigh height and hide the knee on every rep.)
                    val trunkUpright = backAng >= thresholds.segLockoutUprightBackAngleDeg
                    val hipLocked = hipAngNullable?.let { it >= 136.0 } ?: trunkUpright
                    val kneeOrTorsoLocked = kneeAngNullable?.let { it >= 136.0 } ?: trunkUpright
                    val postureLockedOut = romSoFar >= 18.0 && aboveKneeForLockout &&
                        hipLocked && kneeOrTorsoLocked &&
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
                        concentricEntryMinHipHeightCm = minHipHeightDuringRepCm
                        peakConcentricHipHeightCm = hipHeightCm
                        peakConcentricHipTimestampMs = frame.timestampMs
                    } else if (descendedCm >= 8.0 && abs(smoothedHipVelYCmPerS) <= 6.5 &&
                        (frame.timestampMs - eccentricStartMs) >= minPhaseMs
                    ) {
                        // Settled at bottom or onto a box: hold safely in BOTTOM without ending rep
                        currentSubPhase = RepPhase.BOTTOM
                        bottomOrTouchMs = minHipHeightTimestampMs
                    }
                } else if (currentSubPhase == RepPhase.BOTTOM) {
                    bottomOrTouchMs = minHipHeightTimestampMs
                    if ((hipHeightCm - minHipHeightDuringRepCm) >= 1.5 && hipVelCmPerS > 2.0) {
                        // Upward drive off the bottom / box begins here (accurate concentricStartMs for VBT!)
                        currentSubPhase = RepPhase.CONCENTRIC
                        concentricStartMs = frame.timestampMs
                        concentricEntryMinHipHeightCm = minHipHeightDuringRepCm
                        peakConcentricHipHeightCm = hipHeightCm
                        peakConcentricHipTimestampMs = frame.timestampMs
                    }
                } else if (currentSubPhase == RepPhase.CONCENTRIC) {
                    val entryMinHipCm = if (concentricEntryMinHipHeightCm.isFinite()) {
                        concentricEntryMinHipHeightCm
                    } else {
                        minHipHeightDuringRepCm
                    }
                    val entryPeakRiseCm = (peakConcentricHipHeightCm - entryMinHipCm).coerceAtLeast(0.0)
                    val meaningfulSquatRiseCm = max(12.0, 0.35 * descendedCm)
                    if (hipHeightCm < entryMinHipCm - 0.10 && entryPeakRiseCm < meaningfulSquatRiseCm) {
                        // M_TRIM3 (SEG-2 / SEG-7): a brief mid-descent upward blip flipped to CONCENTRIC before
                        // the real bottom; without meaningful upward rise, continued descent must resume
                        // ECCENTRIC instead of letting minHipHeightDuringRepCm artificially inflate concentricRiseCm.
                        currentSubPhase = RepPhase.ECCENTRIC
                        peakConcentricHipHeightCm = Double.NEGATIVE_INFINITY
                        peakConcentricHipTimestampMs = frame.timestampMs
                        concentricEntryMinHipHeightCm = Double.POSITIVE_INFINITY
                        maxConcentricHipAngleDeg = 0.0
                        maxConcentricKneeAngleDeg = 0.0
                        topRunStartMs = null
                        topRunFrames = 0
                        seenStandingAtTop = false
                        return
                    }
                    val hipAng3d = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val kneeAng3d = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    val hipAng = maxOf(hipAng3d, upright2DHipAngleDeg(frame) ?: 0.0)
                    val kneeAng = maxOf(kneeAng3d, upright2DKneeAngleDeg(frame) ?: 0.0)
                    if (hipHeightCm >= peakConcentricHipHeightCm) {
                        peakConcentricHipHeightCm = hipHeightCm
                        peakConcentricHipTimestampMs = frame.timestampMs
                    }
                    maxConcentricHipAngleDeg = maxOf(maxConcentricHipAngleDeg, hipAng)
                    maxConcentricKneeAngleDeg = maxOf(maxConcentricKneeAngleDeg, kneeAng)

                    // Standing at the top must be seen in several frames in a row: one or two stray frames where the
                    // tracker jumped (a rack post or plate in the way) are not a lockout. Judged by hip height only:
                    // from behind, the legs look straight in the image even at the bottom of the squat.
                    val looksAtTopNow = hipHeightCm >= baseHip - 14.0
                    if (looksAtTopNow) {
                        val runStart = topRunStartMs ?: frame.timestampMs.also { topRunStartMs = it }
                        topRunFrames += 1
                        if (topRunFrames >= thresholds.segTopReversalMinTopFrames.roundToInt() &&
                            (frame.timestampMs - runStart) >= (thresholds.segTopReversalMinTopSec * 1000.0).roundToLong()
                        ) {
                            seenStandingAtTop = true
                        }
                    } else {
                        topRunStartMs = null
                        topRunFrames = 0
                    }

                    val concentricRiseCm = (peakConcentricHipHeightCm - entryMinHipCm).coerceAtLeast(0.0)
                    val returnedNearTop = hipHeightCm >= baseHip - 10.5 ||
                        (hipAng >= 158.0 && kneeAng >= 158.0 && concentricRiseCm >= 18.0)
                    // "Settled" needs a trustworthy speed: right after losing and finding the lifter the reading looks
                    // like standing still, which used to end reps part-way up.
                    val settledAtTop = hipSpeedKnown && (abs(hipVelCmPerS) <= 5.5 || abs(smoothedHipVelYCmPerS) <= 5.5)
                    val reachedTopDuringConcentric = maxConcentricHipAngleDeg >= 152.0 &&
                        maxConcentricKneeAngleDeg >= 152.0 &&
                        concentricRiseCm >= 18.0 &&
                        (peakConcentricHipHeightCm >= baseHip - 14.0 || (maxConcentricHipAngleDeg >= 160.0 && maxConcentricKneeAngleDeg >= 160.0))
                    val continuousTopReversal = reachedTopDuringConcentric &&
                        seenStandingAtTop &&
                        hipVelCmPerS < -4.0 && (peakConcentricHipHeightCm - hipHeightCm) >= 5.0
                    val failedMidAscent = concentricRiseCm >= max(12.0, 0.35 * descendedCm) &&
                        !reachedTopDuringConcentric &&
                        peakConcentricHipHeightCm < baseHip - 10.0 &&
                        // A real failed rep drops back a good part of the way it had risen; a small dip at the
                        // sticking point (or tracking jitter) is not a failure.
                        (peakConcentricHipHeightCm - hipHeightCm) >=
                        max(5.5, thresholds.segFailedRepMinDropFraction * concentricRiseCm) &&
                        smoothedHipVelYCmPerS < -6.0

                    if (returnedNearTop && hipAng >= 145.0 && kneeAng >= 145.0 && settledAtTop &&
                        (frame.timestampMs - concentricStartMs) >= minPhaseMs
                    ) {
                        bottomOrTouchMs = minHipHeightTimestampMs
                        lockoutReachedMs = frame.timestampMs
                        startHipHeightCm = hipHeightCm
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = true)
                    } else if (continuousTopReversal && (frame.timestampMs - concentricStartMs) >= minPhaseMs) {
                        val topFrame = currentRepFrames.lastOrNull { it.timestampMs <= peakConcentricHipTimestampMs } ?: frame
                        bottomOrTouchMs = minHipHeightTimestampMs
                        lockoutReachedMs = peakConcentricHipTimestampMs.coerceAtLeast(concentricStartMs + minPhaseMs)
                        startHipHeightCm = peakConcentricHipHeightCm.coerceAtMost(baseHip + 8.0)
                        recordCompletedOrFailedRep(topFrame, isLockoutAchieved = true)
                        if (currentState != SetState.SET_END) beginRep(frame, barHeightCm, hipHeightCm)
                    } else if (failedMidAscent && (frame.timestampMs - concentricStartMs) >= minPhaseMs * 2) {
                        // Reversed mid-ascent after meaningful upward drive -> failed rep (SEG-7)
                        bottomOrTouchMs = minHipHeightTimestampMs
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = false)
                    }
                }
            }

            LiftType.BENCH_PRESS -> {
                val descendedCm = baseBar - minBarHeightDuringRepCm
                val minBenchDescentCm = thresholds.segBenchMinDescentCm
                val eccentricMovedMs = minBarHeightTimestampMs - eccentricStartMs
                if (currentSubPhase == RepPhase.ECCENTRIC) {
                    if (descendedCm >= minBenchDescentCm &&
                        (barHeightCm - minBarHeightDuringRepCm) >= 3.0 &&
                        smoothedBarVelYCmPerS > 2.0 &&
                        (frame.timestampMs - eccentricStartMs) >= minPhaseMs &&
                        eccentricMovedMs >= minPhaseMs / 2
                    ) {
                        currentSubPhase = RepPhase.CONCENTRIC
                        bottomOrTouchMs = minBarHeightTimestampMs
                        concentricStartMs = minBarHeightTimestampMs
                        peakConcentricBarHeightCm = barHeightCm
                        peakConcentricBarTimestampMs = frame.timestampMs
                        maxConcentricElbowAngleDeg = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    } else if (descendedCm >= minBenchDescentCm && hipSpeedKnown && abs(barVelCmPerS) <= 5.5 &&
                        (frame.timestampMs - eccentricStartMs) >= minPhaseMs &&
                        eccentricMovedMs >= minPhaseMs / 2
                    ) {
                        // Paused bench: hold cleanly in TOUCH until upward press begins so VBT concentric velocity isn't diluted
                        currentSubPhase = RepPhase.TOUCH
                        bottomOrTouchMs = minBarHeightTimestampMs
                    } else if ((descendedCm < minBenchDescentCm || eccentricMovedMs < minPhaseMs / 2) &&
                        barHeightCm >= baseBar - 2.0 &&
                        (frame.timestampMs - eccentricStartMs) >= minPhaseMs * 2
                    ) {
                        // Small unrack/setup wiggle returned to lockout without descending -> abort without counting a failed rep
                        if (barHeightCm > baseBar) {
                            startBarHeightCm = barHeightCm
                        }
                        transitionToPauseOrSetup(frame)
                    }
                } else if (currentSubPhase == RepPhase.TOUCH) {
                    if (barHeightCm <= minBarHeightDuringRepCm + 0.15 && barVelCmPerS < -3.0) {
                        bottomOrTouchMs = frame.timestampMs
                    } else if ((barHeightCm - minBarHeightDuringRepCm) >= 1.5 &&
                        (barVelCmPerS > 2.0 || smoothedBarVelYCmPerS > 2.0 || (barHeightCm - minBarHeightDuringRepCm) >= 4.0)
                    ) {
                        currentSubPhase = RepPhase.CONCENTRIC
                        concentricStartMs = frame.timestampMs
                        peakConcentricBarHeightCm = barHeightCm
                        peakConcentricBarTimestampMs = frame.timestampMs
                        maxConcentricElbowAngleDeg = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    }
                } else if (currentSubPhase == RepPhase.CONCENTRIC) {
                    val elbowAng = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
                    if (peakConcentricBarTimestampMs < minBarHeightTimestampMs) {
                        // Still descending to a deeper bottom after a brief mid-eccentric jitter: reset concentric peak
                        peakConcentricBarHeightCm = barHeightCm
                        peakConcentricBarTimestampMs = frame.timestampMs
                        bottomOrTouchMs = minBarHeightTimestampMs
                        concentricStartMs = minBarHeightTimestampMs
                    } else if (barHeightCm >= peakConcentricBarHeightCm) {
                        peakConcentricBarHeightCm = barHeightCm
                        peakConcentricBarTimestampMs = frame.timestampMs
                    }
                    maxConcentricElbowAngleDeg = maxOf(maxConcentricElbowAngleDeg, elbowAng)

                    val concentricRiseCm = (peakConcentricBarHeightCm - minBarHeightDuringRepCm).coerceAtLeast(0.0)
                    val meaningfulRise = concentricRiseCm >= max(minBenchDescentCm, 0.50 * descendedCm)
                    val returnedNearTop = meaningfulRise && (
                        barHeightCm >= baseBar - 11.0 ||
                            (concentricRiseCm >= max(16.0, 0.72 * descendedCm) && elbowAng >= 145.0)
                        )
                    val settledAtTop = hipSpeedKnown && (abs(barVelCmPerS) <= 5.0 || abs(smoothedBarVelYCmPerS) <= 5.0)
                    val reachedTopDuringConcentric = meaningfulRise &&
                        maxConcentricElbowAngleDeg >= 135.0 && (
                        peakConcentricBarHeightCm >= baseBar - 11.0 ||
                            (concentricRiseCm >= max(16.0, 0.72 * descendedCm) && maxConcentricElbowAngleDeg >= 145.0)
                        )
                    val touchAndGoTopReversal = reachedTopDuringConcentric &&
                        smoothedBarVelYCmPerS < -4.0 &&
                        (peakConcentricBarHeightCm - barHeightCm) >= 4.0
                    val fullDescentForFail = descendedCm >= max(minBenchDescentCm, (dynamicBaselineRomCm ?: 0.0) * 0.72)
                    val failedMidAscent = fullDescentForFail &&
                        concentricRiseCm >= max(6.0, 0.25 * descendedCm) &&
                        !reachedTopDuringConcentric &&
                        peakConcentricBarHeightCm < baseBar - 11.5 &&
                        // Require a sustained drop from the concentric peak so a single-frame far-wrist visibility
                        // flicker never aborts an active press (SEG-2 / SEG-7).
                        (peakConcentricBarHeightCm - barHeightCm) >=
                        max(4.5, thresholds.segFailedRepMinDropFraction * concentricRiseCm) &&
                        smoothedBarVelYCmPerS < -6.0

                    if (returnedNearTop && elbowAng >= 135.0 && settledAtTop &&
                        (frame.timestampMs - concentricStartMs) >= minPhaseMs
                    ) {
                        lockoutReachedMs = frame.timestampMs
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = true)
                    } else if (touchAndGoTopReversal && (frame.timestampMs - concentricStartMs) >= minPhaseMs) {
                        val topFrame = currentRepFrames.lastOrNull { it.timestampMs <= peakConcentricBarTimestampMs } ?: frame
                        lockoutReachedMs = peakConcentricBarTimestampMs.coerceAtLeast(concentricStartMs + minPhaseMs)
                        startBarHeightCm = peakConcentricBarHeightCm.coerceAtMost(baseBar + 6.0)
                        recordCompletedOrFailedRep(topFrame, isLockoutAchieved = true)
                        beginRep(frame, barHeightCm, hipHeightCm)
                    } else if (failedMidAscent && (frame.timestampMs - concentricStartMs) >= minPhaseMs) {
                        recordCompletedOrFailedRep(frame, isLockoutAchieved = false)
                    }
                }
            }
        }
    }

    private fun computeCleanSquatBarRomCm(
        lockoutTs: Long,
        fallbackHipRomCm: Double,
        requiredTravelCm: Double?
    ): Double {
        if (scalePxPerCm <= 0.0) return fallbackHipRomCm
        val activeFrames = currentRepFrames.filter {
            it.numPosesDetected > 0 && it.timestampMs in eccentricStartMs..max(eccentricStartMs, lockoutTs)
        }.ifEmpty { currentRepFrames.filter { it.numPosesDetected > 0 } }

        fun shoulderHeight(f: PoseFrame): Pair<Long, Double>? {
            val pt = Geometry.squatLoadProxy(
                frame = f,
                nearSide = nearSide,
                variant = LiftVariant.HIGH_BAR,
                scalePxPerCm = scalePxPerCm,
                thresholds = thresholds
            ) ?: return null
            return f.timestampMs to ((f.frameHeightPx - pt.pointPx.y) / scalePxPerCm)
        }
        val rawSamples = activeFrames.mapNotNull(::shoulderHeight)
        val cleanHeights = mutableListOf<Pair<Long, Double>>()
        for (sample in rawSamples) {
            val prev = cleanHeights.lastOrNull()
            if (prev == null) {
                cleanHeights += sample
            } else {
                val dtSec = ((sample.first - prev.first) / 1000.0).coerceAtLeast(0.016)
                val speedCmPerS = abs(sample.second - prev.second) / dtSec
                if (speedCmPerS <= 280.0) {
                    cleanHeights += sample
                }
            }
        }
        if (cleanHeights.size < 4) return fallbackHipRomCm
        val medHeights = cleanHeights.indices.map { idx ->
            val a = cleanHeights[maxOf(0, idx - 1)].second
            val b = cleanHeights[idx].second
            val c = cleanHeights[minOf(cleanHeights.lastIndex, idx + 1)].second
            listOf(a, b, c).sorted()[1]
        }
        val bottom = medHeights.minOrNull() ?: return fallbackHipRomCm
        val cleanBarRom = (medHeights.maxOrNull() ?: 0.0) - bottom
        if (!cleanBarRom.isFinite() || cleanBarRom < 10.0) return fallbackHipRomCm
        if (requiredTravelCm == null || cleanBarRom >= requiredTravelCm || thresholds.segSquatRomLookbackMs <= 0.0) {
            return cleanBarRom
        }

        // Only recover a short measurement. Do not change the bottom, the phase times, or an
        // already accepted rep. beginRep retains the last setup frames, including the trigger.
        val trigger = rawSamples.first()
        if (trigger.first != eccentricStartMs || activeFrames.first().numPosesDetected != 1) return cleanBarRom
        val lead = currentRepFrames.takeWhile { it.timestampMs < eccentricStartMs }
            .filter { it.timestampMs >= repStartMs && it.timestampMs > (lastRepEndTimestampMs ?: Long.MIN_VALUE) }
            .map { frame ->
                if (frame.numPosesDetected != 1) return cleanBarRom
                shoulderHeight(frame) ?: return cleanBarRom
            }
        val supportedTop = bufferedSquatTopCm(lead, trigger, thresholds) ?: return cleanBarRom
        val recovered = supportedTop - bottom
        return if (recovered >= requiredTravelCm) recovered else cleanBarRom
    }

    /** SEG-2 / SEG-4: after re-racking, perspective can turn walking toward the camera
     * into a large apparent shoulder rise. A long pause or a single step is not enough.
     * Check the candidate's own descent and return, never frames after a real lockout. */
    private fun isSquatWalkAway(end: PoseFrame): Boolean {
        if (liftType != LiftType.BACK_SQUAT || completedReps.none { it.counted }) return false
        val lastEnd = lastRepEndTimestampMs ?: return false
        if ((end.timestampMs - lastEnd) / 1000.0 < thresholds.autoEndIdleSec) return false
        val travel = thresholds.segSquatWalkAwayCm * scalePxPerCm
        if (!travel.isFinite() || travel <= 0.0) return false
        val start = currentRepFrames.firstOrNull { it.timestampMs == eccentricStartMs } ?: return false
        if (start.numPosesDetected != 1) return false
        val joints = listOf(
            SideLandmarkIndices.ankle(BodySide.LEFT), SideLandmarkIndices.ankle(BodySide.RIGHT),
            SideLandmarkIndices.hip(BodySide.LEFT), SideLandmarkIndices.hip(BodySide.RIGHT)
        )
        var direction = 0
        var samples = 0
        var newerMs = end.timestampMs
        for (frame in currentRepFrames.asReversed()) {
            if (frame.timestampMs > end.timestampMs) continue
            if (frame.timestampMs <= eccentricStartMs || frame.numPosesDetected != 1 ||
                newerMs - frame.timestampMs > thresholds.segSquatRomMaxGapMs) return false
            for (joint in joints) {
                val from = start.imageLandmark(joint)
                val to = frame.imageLandmark(joint)
                if (minOf(from.visibility, to.visibility) < thresholds.minLandmarkVisibility) return false
                val dx = (to.x - from.x) * frame.frameWidthPx
                if (!dx.isFinite() || abs(dx) < travel) return false
                if (direction == 0) direction = if (dx > 0.0) 1 else -1
                if (dx * direction < 0.0) return false
            }
            samples++
            newerMs = frame.timestampMs
            if (samples >= thresholds.segTopReversalMinTopFrames &&
                (end.timestampMs - newerMs) / 1000.0 >= thresholds.segSquatWalkAwayHoldSec) return true
        }
        return false
    }

    private fun isPostSetDeadliftWalkAway(
        endFrame: PoseFrame,
        repFrames: List<PoseFrame> = currentRepFrames
    ): Boolean {
        val priorCounted = completedReps.filter { it.counted }
        if (liftType != LiftType.DEADLIFT || priorCounted.isEmpty() || scalePxPerCm <= 0.1) {
            return false
        }
        val farSide = nearSide.opposite()
        fun barXCm(f: PoseFrame): Double? =
            Geometry.barProxy(f, nearSide, thresholds)?.let { it.pointPx.x / scalePxPerCm }
        fun ankleXCm(f: PoseFrame): Double? =
            Geometry.effectiveJoint2D(f, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide), thresholds)
                ?.let { it.pointPx.x / scalePxPerCm }
        fun torsoPx(f: PoseFrame): Double? {
            if (f.numPosesDetected < 1) return null
            val s = Geometry.effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)?.pointPx
                ?: return null
            val h = Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx
                ?: return null
            return kotlin.math.hypot(s.x - h.x, s.y - h.y)
        }

        val repBarXs = repFrames.mapNotNull(::barXCm)
        val barXSpanCm = if (repBarXs.size >= 2) (repBarXs.max() - repBarXs.min()) else 0.0

        val platformMaxTorsos = priorCounted.mapNotNull { r ->
            r.frames.mapNotNull(::torsoPx).maxOrNull()
        }.sorted()
        val platformTorsoRef = if (platformMaxTorsos.isNotEmpty()) platformMaxTorsos[platformMaxTorsos.size / 2] else null
        val curMaxTorso = repFrames.mapNotNull(::torsoPx).maxOrNull()
        val torsoRatio = if (platformTorsoRef != null && curMaxTorso != null && platformTorsoRef > 15.0) {
            curMaxTorso / platformTorsoRef
        } else {
            1.0
        }

        val platformAnkXs = priorCounted.flatMap { r -> r.frames.take(8).mapNotNull(::ankleXCm) }.sorted()
        val platformMedAnkX = if (platformAnkXs.isNotEmpty()) platformAnkXs[platformAnkXs.size / 2] else null
        val endAnkX = repFrames.takeLast(6).mapNotNull(::ankleXCm).lastOrNull() ?: ankleXCm(endFrame)
        val ankShiftFromPlatformCm = if (platformMedAnkX != null && endAnkX != null) {
            abs(endAnkX - platformMedAnkX)
        } else {
            0.0
        }

        return barXSpanCm > 24.0 ||
            torsoRatio > 1.30 ||
            torsoRatio < 0.68 ||
            ankShiftFromPlatformCm > 22.0
    }

    /**
     * SEG-2 / SEG-4: a pull set done touch-and-go from the top (RDLs taken from a rack) ends standing: after the
     * last rep the lifter walks the bar back to the rack instead of lowering it. That last pull is a rep when
     *  - it locked out on the platform before any walking,
     *  - it began without a dead stop at the bottom (segDeadStopMaxVelocityCmPerS for pauseMinDurationSec), i.e. it
     *    is the next rep of the same rhythm, and
     *  - it was no faster than [ThresholdConfig.segTrailingPullMaxSpeedFraction] times the set's typical rep
     *    (average and fastest speed). With the bar in the hands the last pull of a set is never far quicker than
     *    the others; hands rising because the lifter let go of the bar and stood up are.
     *
     * Returns the frames of the rep up to the end of its hold at the top when the pull is to be kept, or null.
     */
    private fun trailingPullLockedOutBeforeWalkAway(): List<PoseFrame>? {
        val lockMs = lockoutReachedMs ?: return null
        if (currentRepBeganAfterPause) return null
        // Keep the short hold at the top too (until the bar starts to move again), so lockout checks see the lifter
        // standing rather than only the last frames of the way up.
        val holdEndMs = lockMs + (thresholds.segTrailingPullHoldSec * 1000.0).roundToLong()
        val keepUntilMs = if (currentSubPhase == RepPhase.ECCENTRIC && eccentricStartMs > lockMs) {
            minOf(eccentricStartMs, holdEndMs)
        } else {
            holdEndMs
        }
        val framesToLockout = currentRepFrames.filter { it.timestampMs <= keepUntilMs }
        val lockoutFrame = framesToLockout.lastOrNull() ?: return null
        if (isPostSetDeadliftWalkAway(lockoutFrame, framesToLockout)) return null

        val prior = completedReps.filter { it.counted && !it.isFailedRep }
        val typicalMean = median(prior.map { it.meanConcentricVelocityMpS })
        val typicalPeak = median(prior.map { it.peakConcentricVelocityMpS })
        if (typicalMean <= 0.0 || typicalPeak <= 0.0) return null
        val pullSpeeds = Geometry.centralDifferenceVelocitiesMpS(
            framesToLockout.filter { it.timestampMs in concentricStartMs..lockMs }.ifEmpty { framesToLockout },
            nearSide,
            scalePxPerCm,
            thresholds
        ).filter { it > 0.0 }
        if (pullSpeeds.isEmpty()) return null
        val maxFraction = thresholds.segTrailingPullMaxSpeedFraction
        if (pullSpeeds.average() > maxFraction * typicalMean || pullSpeeds.max() > maxFraction * typicalPeak) return null
        return framesToLockout
    }

    private fun recordCompletedOrFailedRep(
        requestedEndFrame: PoseFrame,
        isLockoutAchieved: Boolean,
        atStreamCutoff: Boolean = false
    ) {
        var endFrame = requestedEndFrame
        var setEndsWithThisRep = false
        if (isLockoutAchieved && isSquatWalkAway(endFrame)) {
            // Discard before the live count, failed-rep log and baseline updates.
            currentRepFrames.clear()
            currentState = SetState.SET_END
            currentSubPhase = RepPhase.NONE
            return
        }
        if (isPostSetDeadliftWalkAway(endFrame)) {
            val framesToLockout = if (isLockoutAchieved) trailingPullLockedOutBeforeWalkAway() else null
            if (framesToLockout == null) {
                lastRepEndTimestampMs?.let { finalizeTrailingPause(it) }
                currentState = SetState.SET_END
                currentSubPhase = RepPhase.NONE
                return
            }
            // The rep ends with its hold at the top; the walk to the rack afterwards is not part of it, so the bar
            // travel is measured over the kept frames only (re-racking can lift the hands higher than the lockout).
            currentRepFrames.clear()
            currentRepFrames.addAll(framesToLockout)
            endFrame = framesToLockout.last()
            eccentricStartMs = endFrame.timestampMs
            framesToLockout.mapNotNull { f ->
                Geometry.barProxy(f, nearSide, thresholds)?.let { (f.frameHeightPx - it.pointPx.y) / scalePxPerCm }
            }.maxOrNull()?.let { maxBarHeightDuringRepCm = it }
            setEndsWithThisRep = true
        }
        val lockoutTs = lockoutReachedMs ?: endFrame.timestampMs
        val barRomCm = max(0.0, maxBarHeightDuringRepCm - minBarHeightDuringRepCm)
        val hipRomCm = max(0.0, maxHipHeightDuringRepCm - minHipHeightDuringRepCm)
        val requiredTravelCm = dynamicBaselineRomCm?.times(thresholds.minRomFraction)
        val squatFlexionValid = liftType != LiftType.BACK_SQUAT || minFlexionAngleDuringRepDeg <= 135.0
        val repRomCm = if (liftType == LiftType.BACK_SQUAT) {
            val canRecheck = isLockoutAchieved && squatFlexionValid && !atStreamCutoff
            computeCleanSquatBarRomCm(lockoutTs, hipRomCm, requiredTravelCm.takeIf { canRecheck })
        } else {
            barRomCm
        }
        val meetsRomThreshold = repRomCm >= (requiredTravelCm ?: 12.0)
        val counted = isLockoutAchieved && meetsRomThreshold && squatFlexionValid
        val isFailed = !counted

        if (counted && calibratedRomCm == null) {
            val romCap = if (liftType == LiftType.BENCH_PRESS) {
                minOf(85.0, 0.36 * profileHeightCm)
            } else {
                85.0
            }
            if (liftType == LiftType.BENCH_PRESS) {
                val countedRoms = (completedReps.filter { it.counted && !it.isFailedRep }.map { it.romCm } + repRomCm)
                    .map { it.coerceAtMost(romCap) }
                dynamicBaselineRomCm = median(countedRoms)
            } else if (dynamicBaselineRomCm == null) {
                dynamicBaselineRomCm = repRomCm.coerceAtMost(romCap)
            }
        }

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

        val velocities = if (liftType == LiftType.BACK_SQUAT) {
            Geometry.squatConcentricVelocitiesMpS(concentricWindow, nearSide, scalePxPerCm, thresholds)
                .filter { it > 0.0 }
        } else {
            Geometry.centralDifferenceVelocitiesMpS(
                frames = concentricWindow,
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm,
                thresholds = thresholds,
                preferHigherWristOnDisagreement = (liftType == LiftType.BENCH_PRESS)
            ).filter { it > 0.0 }
        }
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

        // SEG-7: a movement that was not counted is kept as a missed rep only when it was an attempt at a rep.
        val shouldRecordRep = counted || isMissedRepAttempt(repRomCm)
        if (shouldRecordRep) {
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
        }
        readyForNextRepFromTop = isLockoutAchieved || (liftType == LiftType.DEADLIFT || liftType == LiftType.OVERHEAD_PRESS)
        if (setEndsWithThisRep) {
            currentState = SetState.SET_END
            currentSubPhase = RepPhase.NONE
            return
        }
        transitionToPauseOrSetup(endFrame)
    }

    /**
     * SEG-7: whether an uncounted movement was an attempt at a rep, compared with the set's typical counted rep.
     * Squat and bench: the bar came down far enough. Deadlift and press: the bar rose far enough above where the
     * movement started, and for a deadlift the arms were not bent at the top (hands rising on bent arms are a
     * grip adjustment; the bar did not move). Re-racking and tracking blips fail these and are not logged.
     * With no counted rep to compare with, the movement is kept.
     */
    private fun isMissedRepAttempt(repRomCm: Double): Boolean {
        val countedRoms = completedReps.filter { it.counted && !it.isFailedRep }.map { it.romCm }
        val typicalRomCm = if (countedRoms.isNotEmpty()) median(countedRoms) else dynamicBaselineRomCm
        if (typicalRomCm == null || typicalRomCm <= 0.0) return true
        return when (liftType) {
            LiftType.BACK_SQUAT, LiftType.BENCH_PRESS ->
                repRomCm >= typicalRomCm * thresholds.segMissedRepMinTravelFraction
            LiftType.DEADLIFT, LiftType.OVERHEAD_PRESS -> {
                val heights = currentRepFrames.mapNotNull { f ->
                    Geometry.barProxy(f, nearSide, thresholds)?.let { f to (f.frameHeightPx - it.pointPx.y) / scalePxPerCm }
                }
                val start = heights.firstOrNull() ?: return true
                val top = heights.maxByOrNull { it.second } ?: return true
                if (top.second - start.second < typicalRomCm * thresholds.segMissedRepMinRiseFraction) return false
                if (liftType == LiftType.DEADLIFT) {
                    val elbowAtTopDeg = Geometry.elbowAngle(top.first, nearSide, thresholds)?.degrees
                    if (elbowAtTopDeg != null && elbowAtTopDeg < thresholds.segMissedPullMinElbowDeg) return false
                }
                true
            }
        }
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
                if ((hCur - minHipHeightDuringRepCm) <= 2.40 && hipVelMpS <= 0.15) {
                    nearBottomHipCount += 1
                }
            }
            return (nearBottomHipCount * dtSec).coerceAtLeast(0.01)
        }
        val preferHigherWrist = liftType == LiftType.BENCH_PRESS
        val vels = Geometry.centralDifferenceVelocitiesMpS(
            frames = currentRepFrames,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            thresholds = thresholds,
            preferHigherWristOnDisagreement = preferHigherWrist
        )
        var nearBottomCount = 0
        for (i in currentRepFrames.indices) {
            val f = currentRepFrames[i]
            val bp = Geometry.barProxy(f, nearSide, thresholds, preferHigherWristOnDisagreement = preferHigherWrist) ?: continue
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
        deadStopCandidateStartMs = frame.timestampMs
        cameToDeadStopBetweenReps = false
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
        if (completedReps.none { it.counted }) return
        val lastEnd = lastRepEndTimestampMs ?: return
        val idleSec = (frame.timestampMs - lastEnd) / 1000.0

        // Smart walk-away detection: if the lifter has completed >=1 rep and genuinely steps out of the
        // camera view (e.g., walking away from the bar or walking right up to the phone so legs leave the frame)
        // for ~2 seconds, finish the set cleanly — without false-stopping on tight 95% framing between reps.
        if (completedReps.isNotEmpty()) {
            val walkAwayFrameLimit = thresholds.segWalkOffDropoutFrames.roundToInt().coerceAtLeast(1)
            val walkAwayIdleLimitSec = thresholds.segWalkOffIdleSec.coerceAtLeast(0.0)
            if (!isCoreLiftingBodyInFrame(frame) && !isLiftStartPosture(frame)) {
                consecutiveWalkAwayFrames += 1
                if (consecutiveWalkAwayFrames >= walkAwayFrameLimit && idleSec >= walkAwayIdleLimitSec) {
                    finalizeTrailingPause(lastEnd)
                    currentState = SetState.SET_END
                    currentSubPhase = RepPhase.NONE
                    return
                }
            } else {
                consecutiveWalkAwayFrames = 0
            }
        }

        // SEG-4: no rep for autoEndIdleSec ends the set only once the lifter is no longer set up at the bar
        // (standing, walking away, bar racked). A lifter who stays in the start position is resting or adjusting
        // the grip between reps, however long the bar is still; the hard cap still bounds the set.
        if (idleSec >= thresholds.autoEndIdleSec && !isLiftStartPosture(frame)) {
            finalizeTrailingPause(lastEnd)
            currentState = SetState.SET_END
            currentSubPhase = RepPhase.NONE
        }
    }

    private fun checkAutoSetEndOnWalkOff(frame: PoseFrame) {
        if (completedReps.none { it.counted }) return
        val lastEnd = lastRepEndTimestampMs ?: return
        // While a rep is in progress the idle clock starts when the lifter was last tracked, not at the previous
        // rep's end: a rep can take longer than the idle limit, and losing sight of the lifter part-way through a
        // rep must not end the set (SEG-4).
        val idleStartMs = if (currentState == SetState.REP) max(lastEnd, lastTrackedTimestampMs ?: lastEnd) else lastEnd
        val idleSec = (frame.timestampMs - idleStartMs) / 1000.0
        val minDropoutFrames = thresholds.segWalkOffDropoutFrames.roundToInt().coerceAtLeast(1)
        val minIdleSec = thresholds.segWalkOffIdleSec.coerceAtLeast(0.0)
        val betweenRepWalkOff = (currentState == SetState.PAUSE || currentState == SetState.SETUP) &&
            completedReps.isNotEmpty() &&
            consecutiveDropoutFrames >= minDropoutFrames &&
            idleSec >= minIdleSec
        if (idleSec >= thresholds.autoEndIdleSec || betweenRepWalkOff) {
            finalizeTrailingPause(lastEnd)
            currentState = SetState.SET_END
            currentSubPhase = RepPhase.NONE
        }
    }

    // ---- SEG-8: the deadlift from the top (an RDL) ----

    private fun leaveDeadliftTop() {
        isAtDeadliftTop = false
        dlTopRunFrames = 0
        dlTopRecent.clear()
    }

    /**
     * SEG-8: standing with the hands hanging at hip height. For the start at the top the trunk may lean (a lifter
     * taking the bar out of a rack); for the lockout, where a rep is counted, the numbers are those of the
     * deadlift's lockout. Hip and knee angles are judged where they can be measured: at the top of an RDL the
     * plates often hide the knee.
     */
    private fun isDeadliftTopPosture(frame: PoseFrame, forLockout: Boolean): Boolean {
        if (frame.numPosesDetected < 1) return false
        val hip = Geometry.effectiveJoint2D(
            frame,
            SideLandmarkIndices.hip(nearSide),
            SideLandmarkIndices.hip(nearSide.opposite()),
            thresholds
        ) ?: return false
        val shoulder = Geometry.effectiveJoint2D(
            frame,
            SideLandmarkIndices.shoulder(nearSide),
            SideLandmarkIndices.shoulder(nearSide.opposite()),
            thresholds
        ) ?: return false
        val bar = Geometry.barProxy(frame, nearSide, thresholds) ?: return false
        // Shoulders, hips and hands inside the picture (the limits of isCoreLiftingBodyInFrame)
        val insidePicture = listOf(shoulder.normalizedPoint, hip.normalizedPoint, bar.normalizedPoint).all { pt ->
            pt.x in 0.005..0.995 && pt.y in 0.002..0.992
        }
        if (!insidePicture) return false
        val backDeg = Geometry.backAngle(frame, nearSide, thresholds)?.degrees ?: return false
        val minBackDeg = if (forLockout) thresholds.segLockoutUprightBackAngleDeg else thresholds.segTopStartMinBackAngleDeg
        if (backDeg < minBackDeg) return false
        val minJointDeg = if (forLockout) thresholds.segTopLockoutMinJointAngleDeg else thresholds.segTopStartMinJointAngleDeg
        Geometry.hipAngle(frame, nearSide, thresholds)?.degrees?.let { if (it < minJointDeg) return false }
        Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees?.let { if (it < minJointDeg) return false }
        val handsBelowHipCm = (bar.pointPx.y - hip.pointPx.y) / scalePxPerCm
        return handsBelowHipCm <= thresholds.segTopHandBelowHipMaxCm &&
            handsBelowHipCm >= -thresholds.segTopHandAboveHipMaxCm
    }

    /**
     * SEG-8: follows the lifter at the top, before the set and between reps counted from the top. Returns true
     * when a descent from the top has begun (the state is then REP).
     *
     * A descent is the hands going down against the hip: segTopDepartDropCm further under the hip joint than they
     * hung in the last segTopDepartWindowSec at the top. Measured against the hip, a lifter who walks back from the
     * rack with the bar, and so moves in the picture, has not begun a descent.
     */
    private fun updateDeadliftTop(frame: PoseFrame, barHeightCm: Double, hipHeightCm: Double): Boolean {
        val nowMs = frame.timestampMs
        val barPx = barHeightCm * scalePxPerCm
        val handsBelowHipPx = (hipHeightCm - barHeightCm) * scalePxPerCm
        val windowMs = (thresholds.segTopDepartWindowSec * 1000.0).roundToLong()
        while (dlTopRecent.isNotEmpty() && dlTopRecent.first().ms < nowMs - windowMs) {
            dlTopRecent.removeFirst()
        }
        val standing = isDeadliftTopPosture(frame, forLockout = false)
        if (!isAtDeadliftTop) {
            dlTopRunFrames = if (standing) dlTopRunFrames + 1 else 0
            if (dlTopRunFrames >= thresholds.segTopStartFrames.roundToInt().coerceAtLeast(1)) {
                isAtDeadliftTop = true
                deadliftTopSeen = true
                dlTopRecent.clear()
            }
        }
        if (!isAtDeadliftTop) return false
        val dropPx = thresholds.segTopDepartDropCm * scalePxPerCm
        val hungAtPx = dlTopRecent.minOfOrNull { it.handsBelowHipPx }
        if (hungAtPx != null && handsBelowHipPx > hungAtPx + dropPx) {
            // The descent is measured from where the hands were when they last hung at the top: the last picture
            // in which they had gone less than half-way to a descent
            val last = dlTopRecent.last { it.handsBelowHipPx <= hungAtPx + dropPx / 2.0 }
            beginDeadliftTopCycle(
                frame = frame,
                startMs = last.ms,
                departBarCm = last.barPx / scalePxPerCm,
                barHeightCm = barHeightCm,
                hipHeightCm = hipHeightCm
            )
            return true
        }
        if (standing) {
            dlTopRecent.addLast(TopSample(nowMs, barPx, handsBelowHipPx))
        } else if (dlTopRecent.isEmpty()) {
            // Not standing for a while and not on the way down (walked off, hands raised): the top is looked for again
            isAtDeadliftTop = false
            dlTopRunFrames = 0
        }
        return false
    }

    private fun beginDeadliftTopCycle(frame: PoseFrame, startMs: Long, departBarCm: Double, barHeightCm: Double, hipHeightCm: Double) {
        dlTopCycle = DeadliftTopCycle(startMs = startMs, departBarCm = departBarCm, stateBefore = currentState)
        leaveDeadliftTop()
        deadliftFloorSetupSinceMs = null
        currentState = SetState.REP
        currentSubPhase = RepPhase.ECCENTRIC
        isPausedBetweenReps = false
        pauseCandidateStartMs = null
        staticStartCandidateMs = null
        consecutiveSetupPostureFrames = 0
        currentRepFrames.clear()
        currentRepFrames.add(frame)
        // The first picture of a descent is the lifter leaving the top: not judged for stillness at the bar
        handleDeadliftTopCycle(frame, barHeightCm, hipHeightCm, barSpeedCmPerS = Double.POSITIVE_INFINITY)
    }

    /**
     * SEG-8: one picture of a descent from the top. The descent ends in one of three ways:
     *  - the lifter is back at the top: a rep, unless it was only a dip or the bar was put down;
     *  - the hands stay near the bottom for segTopFloorRestSec in the floor start position: the bar rests on the
     *    floor, and the set is a deadlift from the floor;
     *  - the hands stay near the bottom that long above the floor on the first descent of the set: the bar is
     *    being taken from a rack ("in my hand to start or picked up off J-cups", owner 2026-12-15), not a rep.
     * Later in the set a lifter who stays down above the floor is waited for: a rep with a pause in it.
     */
    private fun handleDeadliftTopCycle(frame: PoseFrame, barHeightCm: Double, hipHeightCm: Double, barSpeedCmPerS: Double) {
        val cycle = dlTopCycle ?: return
        val nowMs = frame.timestampMs
        cycle.lastFive.addLast(barHeightCm)
        if (cycle.lastFive.size > 5) cycle.lastFive.removeFirst()
        val barCm = median(cycle.lastFive.toList())
        cycle.samples += nowMs to barCm
        val inFloorPosture = isLiftStartPosture(frame)
        cycle.inFloorPosture += inFloorPosture
        // What the deadlift's own start rule (SEG-1, handlePreSetup) makes of this picture: it would have entered
        // the setup once the floor start position had been held still. Remembered, not acted on (see
        // deadliftFloorSetupSinceMs): the descent may still be a rep that turns in that position.
        if (deadliftFloorSetupSinceMs == null) {
            if (!inFloorPosture || !framingAllowsStart(frame, armed = cycle.stateBefore == SetState.ARMED)) {
                cycle.floorStillSinceMs = null
            } else if (abs(barSpeedCmPerS) <= startStillSpeedLimitCmPerS()) {
                val since = cycle.floorStillSinceMs ?: nowMs.also { cycle.floorStillSinceMs = it }
                if ((nowMs - since) / 1000.0 >= startHoldSec()) deadliftFloorSetupSinceMs = nowMs
            }
        }
        if (barCm < cycle.minBarCm) {
            cycle.minBarCm = barCm
            cycle.minBarMs = nowMs
        }
        val nearBottomBelowCm = cycle.minBarCm + thresholds.segTopNearBottomBandCm
        val nearBottom = cycle.samples.indices.filter { cycle.samples[it].second <= nearBottomBelowCm }
        cycle.nearBottomSec = (cycle.samples[nearBottom.last()].first - cycle.samples[nearBottom.first()].first) / 1000.0
        val onTheWayUp = nowMs > cycle.minBarMs && barCm > nearBottomBelowCm
        currentSubPhase = if (onTheWayUp) RepPhase.CONCENTRIC else RepPhase.ECCENTRIC

        // "On an RDL the weight is not put down on the floor at the end of the rep" (owner, 2026-12-15). The coach
        // cannot see the floor; it sees the hands stay down, in the position a pull from the floor starts from.
        // Down means as far down as a rep goes: a lifter who lets the arms hang after carrying the bar out, and
        // stands a moment before the first rep, has not stayed down.
        val stayedDown = cycle.nearBottomSec >= thresholds.segTopFloorRestSec &&
            cycle.departBarCm - cycle.minBarCm >= thresholds.segTopMinDescentCm
        val atTheFloor = nearBottom.count { cycle.inFloorPosture[it] } * 2 >= nearBottom.size
        if (stayedDown && atTheFloor) {
            endDeadliftTopCycleOnTheFloor(
                frame = frame,
                barHeightCm = barHeightCm,
                setupSinceMs = cycle.floorStillSinceMs ?: cycle.samples[nearBottom.first()].first
            )
        } else if (stayedDown && !dlTopDescentEnded) {
            endDeadliftTopCycleAtTheRack()
        } else if (onTheWayUp && isDeadliftTopPosture(frame, forLockout = true)) {
            endDeadliftTopCycleAtTheTop(frame, barHeightCm, hipHeightCm)
        }
    }

    /** SEG-8: the first descent of the set stayed down above the floor: the bar is being taken from a rack. */
    private fun endDeadliftTopCycleAtTheRack() {
        val cycle = dlTopCycle ?: return
        dlTopCycle = null
        dlTopDescentEnded = true
        leaveDeadliftTop()
        currentRepFrames.clear()
        currentState = cycle.stateBefore
        currentSubPhase = RepPhase.NONE
    }

    /**
     * SEG-8: the bar came to rest on the floor, so this is a deadlift from the floor. From here on the set is
     * handled by the code that has always handled it; reps already counted at the top are kept.
     */
    private fun endDeadliftTopCycleOnTheFloor(frame: PoseFrame, barHeightCm: Double, setupSinceMs: Long) {
        if (dlTopCycle == null) return
        dlTopCycle = null
        dlTopDescentEnded = true
        dlTopOff = true
        leaveDeadliftTop()
        currentRepFrames.clear()
        staticStartCandidateMs = null
        consecutiveSetupPostureFrames = 0
        startBarHeightCm = barHeightCm
        startHipHeightCm = prevHipHeightCm
        if (completedReps.none { it.counted }) {
            // No rep yet: the lifter is setting up at the bar, and has been since the hands came to rest there. The
            // setup of a deadlift from the floor is entered here, the way the floor start position enters it, so
            // that a pull that begins on the next picture is not missed while the start position is looked for.
            currentState = SetState.SETUP
            currentSubPhase = RepPhase.SETUP
            if (firstStaticSetupTimestampMs == null) firstStaticSetupTimestampMs = setupSinceMs
            setupBuffer.clear()
            setupBuffer.add(frame)
        } else {
            readyForNextRepFromTop = true
            transitionToPauseOrSetup(frame)
            // The bar has rested on the floor: whatever comes next begins from a dead stop
            cameToDeadStopBetweenReps = true
            dlRestedOnFloorAfterRepsFromTop = true
        }
    }

    private fun endDeadliftTopCycleAtTheTop(frame: PoseFrame, barHeightCm: Double, hipHeightCm: Double) {
        val cycle = dlTopCycle ?: return
        dlTopCycle = null
        val endMs = frame.timestampMs
        val depthCm = cycle.departBarCm - cycle.minBarCm
        // Deep enough, and not over in a moment: one or two pictures in which the tracking puts the hands far too
        // low look like a descent and a return, and are not one.
        val wentDownAndUp = depthCm >= thresholds.segTopMinDescentCm &&
            (endMs - cycle.startMs) / 1000.0 >= thresholds.segTopMinRepSec
        // A dip, or a jump of the tracking, does not use up "the first descent of the set"
        if (wentDownAndUp) dlTopDescentEnded = true
        isAtDeadliftTop = true
        dlTopRunFrames = 0
        dlTopRecent.clear()
        dlTopRecent.addLast(TopSample(endMs, barHeightCm * scalePxPerCm, (hipHeightCm - barHeightCm) * scalePxPerCm))

        val depthsOfRepsFromTop = completedReps.filter { it.counted && it.startedFromTop }.map { it.romCm }
        val barWasPutDown = depthsOfRepsFromTop.size >= 2 &&
            depthCm > median(depthsOfRepsFromTop) + thresholds.segTopPutDownDeeperCm
        if (!wentDownAndUp || barWasPutDown) {
            // A dip, a jump of the tracking, or the bar put down and the lifter standing up without it: not a rep,
            // and not a missed one
            currentRepFrames.clear()
            currentState = cycle.stateBefore
            currentSubPhase = if (cycle.stateBefore == SetState.PAUSE) RepPhase.SETUP else RepPhase.NONE
            return
        }

        val bottomMs = cycle.minBarMs
        val wayUp = currentRepFrames.filter { it.timestampMs in bottomMs..endMs }.ifEmpty { currentRepFrames.toList() }
        val speedsMpS = Geometry.centralDifferenceVelocitiesMpS(
            frames = wayUp,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            thresholds = thresholds,
            preferHigherWristOnDisagreement = false
        ).filter { it > 0.0 }
        completedReps += SegmentedRep(
            repNumber = completedReps.count { it.counted } + 1,
            counted = true,
            isFailedRep = false,
            phaseTimestamps = PhaseTimestamps(
                repStartMs = cycle.startMs,
                concentricStartMs = bottomMs,
                midPointMs = bottomMs,
                lockoutMs = endMs,
                eccentricStartMs = cycle.startMs,
                bottomMs = bottomMs,
                repEndMs = endMs
            ),
            eccentricDurationSec = max(0.0, (bottomMs - cycle.startMs) / 1000.0),
            concentricDurationSec = max(0.0, (endMs - bottomMs) / 1000.0),
            bottomDwellSec = cycle.nearBottomSec,
            romCm = depthCm,
            peakConcentricVelocityMpS = speedsMpS.maxOrNull() ?: 0.0,
            meanConcentricVelocityMpS = if (speedsMpS.isNotEmpty()) speedsMpS.average() else 0.0,
            frames = currentRepFrames.toList(),
            setupFrames = emptyList(),
            startedFromTop = true
        )
        lastRepEndTimestampMs = endMs
        transitionToPauseOrSetup(frame)
    }

    /** SEG-8: between reps counted from the top the lifter rests standing; the next descent is the next rep. */
    private fun handleDeadliftTopPause(frame: PoseFrame, barHeightCm: Double, hipHeightCm: Double, barVelCmPerS: Double) {
        // SEG-5: the pause between reps, as for every lift
        if (abs(barVelCmPerS) < thresholds.pauseMaxVelocityCmPerS) {
            val pStart = pauseCandidateStartMs ?: frame.timestampMs.also { pauseCandidateStartMs = it }
            if ((frame.timestampMs - pStart) / 1000.0 >= thresholds.pauseMinDurationSec) {
                isPausedBetweenReps = true
            }
        } else {
            pauseCandidateStartMs = null
        }
        if (updateDeadliftTop(frame, barHeightCm, hipHeightCm)) {
            finalizeTrailingPause(frame.timestampMs)
            return
        }
        checkAutoSetEndFromIdle(frame, barVelCmPerS)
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
        if (liftType == LiftType.OVERHEAD_PRESS) {
            // OPS-1: shoulders, hips and hands in the picture are enough; knees and ankles are not needed.
            val bar = Geometry.barProxy(frame, nearSide, thresholds) ?: return false
            return listOf(shoulder.normalizedPoint, hip.normalizedPoint, bar.normalizedPoint).all { pt ->
                pt.x in 0.005..0.995 && pt.y in 0.002..0.992
            }
        }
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
        val farSide = nearSide.opposite()
        val shoulder = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds) ?: return false
        val hip = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds) ?: return false
        if (liftType == LiftType.OVERHEAD_PRESS) {
            // OPS-1: the press is counted from the shoulders, elbows, hands and hips. Standing is read from an
            // upright torso with the bar at the shoulders; the legs are not consulted, so a rack, a bench or
            // plates hiding them (or the tracker misplacing them) cannot keep the set from starting.
            val bar = Geometry.barProxy(frame, nearSide, thresholds) ?: return false
            val barNearClavicle = abs(bar.pointPx.y - shoulder.pointPx.y) <= 18.0 * scalePxPerCm
            val torsoRisePx = hip.pointPx.y - shoulder.pointPx.y
            val upright = torsoRisePx > 0.0 &&
                abs(hip.pointPx.x - shoulder.pointPx.x) <= thresholds.opStartMaxTorsoLeanRatio * torsoRisePx
            return upright && barNearClavicle
        }
        val knee = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds) ?: return false

        if (liftType == LiftType.BACK_SQUAT) {
            val hipAng3d = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
            val kneeAng3d = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees ?: 0.0
            val hipAng = maxOf(hipAng3d, upright2DHipAngleDeg(frame) ?: return false)
            val kneeAng = maxOf(kneeAng3d, upright2DKneeAngleDeg(frame) ?: return false)
            if (hipAng < 148.0 || kneeAng < 148.0 || shoulder.pointPx.y >= hip.pointPx.y) return false
            val rawWristBar = Geometry.barProxy(frame, nearSide, thresholds)
            return if (rawWristBar != null) {
                val wristDyFromShoulderPx = rawWristBar.pointPx.y - shoulder.pointPx.y
                wristDyFromShoulderPx in (-22.0 * scalePxPerCm)..(38.0 * scalePxPerCm) &&
                    rawWristBar.pointPx.y < hip.pointPx.y - (5.0 * scalePxPerCm)
            } else {
                // Wrists occluded behind 45 lb bumper plates or 45° rear torso: verify elbow (if visible) is raised above hip
                val elbow = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.elbow(farSide), thresholds)
                elbow == null || elbow.pointPx.y < hip.pointPx.y - (2.0 * scalePxPerCm)
            }
        }

        val bar = Geometry.barProxy(
            frame = frame,
            nearSide = nearSide,
            thresholds = thresholds,
            preferHigherWristOnDisagreement = (liftType == LiftType.BENCH_PRESS)
        ) ?: return false

        return when (liftType) {
            LiftType.DEADLIFT -> {
                // Lifter bent over, wrists near/below knee height, bar proxy near plate/floor height
                val backAng = Geometry.backAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val ankle = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide), thresholds)
                val wristBelowOrNearKnee = bar.pointPx.y >= knee.pointPx.y - (8.0 * scalePxPerCm)
                val nearFloor = if (ankle != null) {
                    abs(ankle.pointPx.y - bar.pointPx.y) <= 26.0 * scalePxPerCm
                } else {
                    // M_TRIM1: when bumper plates hide the ankles, judge floor proximity relative to the knee
                    // rather than a fixed screen-height fraction (0.58) that fails when the camera is tilted higher.
                    bar.pointPx.y >= knee.pointPx.y - (2.0 * scalePxPerCm)
                }
                backAng in 0.0..75.0 && wristBelowOrNearKnee && nearFloor
            }
            LiftType.BACK_SQUAT -> true
            LiftType.BENCH_PRESS -> {
                // Lying flat or on a 15–45 deg incline bench, arms extended, bar proxy above shoulder
                val backAng = Geometry.backAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val elbowAng = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees ?: return false
                val barAboveShoulder = bar.pointPx.y < shoulder.pointPx.y - (8.0 * scalePxPerCm)
                backAng <= 52.0 && elbowAng >= 145.0 && barAboveShoulder
            }
            // Decided above (OPS-1), before the knee is required.
            LiftType.OVERHEAD_PRESS -> false
        }
    }

    private fun upright2DHipAngleDeg(frame: PoseFrame): Double? {
        val farSide = nearSide.opposite()
        val s = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)?.pointPx ?: return null
        val h = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx ?: return null
        val k = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds)?.pointPx ?: return null
        return angle2DPx(s, h, k)
    }

    private fun upright2DKneeAngleDeg(frame: PoseFrame): Double? {
        val farSide = nearSide.opposite()
        val h = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx ?: return null
        val k = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide), thresholds)?.pointPx ?: return null
        val a = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide), thresholds)?.pointPx ?: return null
        return angle2DPx(h, k, a)
    }

    private fun angle2DPx(
        a: com.example.formcoach.core.pose.Point2D,
        b: com.example.formcoach.core.pose.Point2D,
        c: com.example.formcoach.core.pose.Point2D
    ): Double? {
        val bax = a.x - b.x
        val bay = a.y - b.y
        val bcx = c.x - b.x
        val bcy = c.y - b.y
        val na = kotlin.math.hypot(bax, bay)
        val nc = kotlin.math.hypot(bcx, bcy)
        if (na < 1e-4 || nc < 1e-4) return null
        val cosVal = ((bax * bcx + bay * bcy) / (na * nc)).coerceIn(-1.0, 1.0)
        return Math.toDegrees(kotlin.math.acos(cosVal))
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
