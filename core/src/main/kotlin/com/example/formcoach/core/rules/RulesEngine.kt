package com.example.formcoach.core.rules

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SegmentedRep
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot

@Serializable
data class PersonalBaseline(
    val liftType: LiftType,
    val startBackAngleDeg: Double,
    val startShinAngleDeg: Double,
    val startShoulderToBarOffsetCm: Double,
    val romCm: Double,
    val referenceRepId: Long? = null,
    val variant: LiftVariant? = null
)

@Serializable
data class DetectedFault(
    val faultId: String,
    val severity: Int, // 3 = safety/injury-relevant, 2 = efficiency, 1 = polish, 0 = info
    val confidence: Double,
    val phase: RepPhase,
    val startFrameIndex: Int,
    val endFrameIndex: Int,
    val startTimestampMs: Long,
    val endTimestampMs: Long,
    val measuredValue: Double,
    val thresholdUsed: Double,
    /** Exact instant (raw recording ms) the rule measured the fault; null = see [FaultMoments.momentFor]. */
    val momentTimestampMs: Long? = null,
    /** What [measuredValue] means ("ratio", "deg", "cm", "s"); null = see [FaultMoments.metricUnitFor]. */
    val metricUnit: String? = null
)

@Serializable
data class NotEvaluatedReason(
    val faultId: String,
    val reason: String
)

@Serializable
data class RepRuleEvaluation(
    val repNumber: Int,
    val counted: Boolean,
    val isFailedRep: Boolean,
    val faults: List<DetectedFault>,
    val notEvaluated: List<NotEvaluatedReason>
)

@Serializable
data class SetRuleEvaluation(
    val repEvaluations: List<RepRuleEvaluation>,
    val setLevelFaults: List<DetectedFault>,
    val bestRepNumber: Int?
)

/**
 * DPT-1: squat depth (SQ-1) while the phone does not measure it ([ThresholdConfig.phoneMeasuresSquatDepth] off, the
 * default since M_DEPTH2). Every squat rep then carries this entry in its "not evaluated" list; the rep card
 * (DPT-2), the AI review request (DPT-3) and the spoken coach (DPT-5) all read it from there.
 */
object SquatDepthNotMeasured {
    const val FAULT_ID = "SQ-1"
    const val REASON = "depth_not_measured"

    /** The entry as the app stores it with a rep (`reps.not_evaluated`): fault id, a colon, the reason. */
    const val STORED_ENTRY = "$FAULT_ID:$REASON"

    val ENTRY = NotEvaluatedReason(FAULT_ID, REASON)

    fun appliesTo(notEvaluated: List<NotEvaluatedReason>): Boolean =
        notEvaluated.any { it.faultId == FAULT_ID && it.reason == REASON }

    /** [storedNotEvaluated]: the rep's stored "not evaluated" entries. */
    fun appliesToStored(storedNotEvaluated: List<String>): Boolean = STORED_ENTRY in storedNotEvaluated
}

/**
 * SQ-4 / CUE-7 (M_CUE2): squat heel lift while the phone does not measure it ([ThresholdConfig.phoneMeasuresSquatHeels]
 * off, default since M_CUE2). Mirrors [SquatDepthNotMeasured] so rep cards, review requests, drawings, praise, and the
 * live coach stay consistent.
 */
object SquatHeelsNotMeasured {
    const val FAULT_ID = "SQ-4"
    const val REASON = "heels_not_measured"
    const val STORED_ENTRY = "$FAULT_ID:$REASON"
    val ENTRY = NotEvaluatedReason(FAULT_ID, REASON)

    fun appliesTo(notEvaluated: List<NotEvaluatedReason>): Boolean =
        notEvaluated.any { it.faultId == FAULT_ID && it.reason == REASON }

    fun appliesToStored(storedNotEvaluated: List<String>): Boolean = STORED_ENTRY in storedNotEvaluated
}

/**
 * SQ-6 / CUE-7 (M_CUE2): squat top lockout ("stand all the way up") while the phone does not measure it
 * ([ThresholdConfig.phoneMeasuresSquatLockout] off, default since M_CUE2).
 */
object SquatLockoutNotMeasured {
    const val FAULT_ID = "SQ-6"
    const val REASON = "lockout_not_measured"
    const val STORED_ENTRY = "$FAULT_ID:$REASON"
    val ENTRY = NotEvaluatedReason(FAULT_ID, REASON)

    fun appliesTo(notEvaluated: List<NotEvaluatedReason>): Boolean =
        notEvaluated.any { it.faultId == FAULT_ID && it.reason == REASON }

    fun appliesToStored(storedNotEvaluated: List<String>): Boolean = STORED_ENTRY in storedNotEvaluated
}

/**
 * SQ-11 / CUE-7 (M_CUE3, ADR 19): squat lateral hip shift while the phone does not measure it
 * ([ThresholdConfig.phoneMeasuresSquatHipShift] off, default since M_CUE3). Mirrors [SquatDepthNotMeasured]
 * so review requests and pose drawings stay consistent without firing false directional cues.
 */
object SquatHipShiftNotMeasured {
    const val FAULT_ID = "SQ-11"
    const val REASON = "hip_shift_not_measured"
    const val STORED_ENTRY = "$FAULT_ID:$REASON"
    val ENTRY = NotEvaluatedReason(FAULT_ID, REASON)

    fun appliesTo(notEvaluated: List<NotEvaluatedReason>): Boolean =
        notEvaluated.any { it.faultId == FAULT_ID && it.reason == REASON }

    fun appliesToStored(storedNotEvaluated: List<String>): Boolean = STORED_ENTRY in storedNotEvaluated
}

/**
 * Deterministic rules engine (PRD Section 7: DL-1..13, SQ-1..10, BP-1..9, OP-1..6, BASE-1..3).
 * Respects visibility gating (POSE-5), evaluates checks over phase windows (POSE-13),
 * and never attempts landmark detection for visual-only faults (DL-12, SQ-8, SQ-9, BP-8, BP-9).
 */
object RulesEngine {

    val VISUAL_ONLY_FAULT_IDS: Set<String> = setOf("DL-12", "SQ-8", "SQ-9", "SQ-11", "SQ-12", "BP-8", "BP-9", "OP-8")

    /** SEG-8: what a rep counted from the top (an RDL) carries in place of the deadlift's form checks. */
    const val COUNTED_FROM_TOP_NOT_EVALUATED_ID = "DL"
    const val COUNTED_FROM_TOP_REASON = "counted_from_top"
    const val COUNTED_FROM_TOP_STORED_ENTRY = "$COUNTED_FROM_TOP_NOT_EVALUATED_ID:$COUNTED_FROM_TOP_REASON"

    fun evaluateSetupWindow(
        setupFrames: List<PoseFrame>,
        liftType: LiftType,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        baseline: PersonalBaseline? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        variant: LiftVariant? = null,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE
    ): Pair<List<DetectedFault>, List<NotEvaluatedReason>> {
        if (setupFrames.isEmpty()) return emptyList<DetectedFault>() to emptyList()
        return when (liftType) {
            LiftType.DEADLIFT -> evaluateDeadliftSetup(setupFrames, nearSide, scalePxPerCm, profileHeightCm, baseline, thresholds, variant)
            LiftType.BACK_SQUAT -> emptyList<DetectedFault>() to emptyList()
            LiftType.BENCH_PRESS -> evaluateBenchSetup(setupFrames, nearSide, thresholds, cameraViewAngle)
            LiftType.OVERHEAD_PRESS -> evaluateOverheadPressSetup(setupFrames, nearSide, scalePxPerCm, thresholds, cameraViewAngle)
        }
    }

    fun evaluateRep(
        rep: SegmentedRep,
        liftType: LiftType,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        baseline: PersonalBaseline? = null,
        squatDepthMode: SquatDepthMode = SquatDepthMode.COMPETITION,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        variant: LiftVariant? = null,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE,
        estimatedBoxDepthBelowKneeCm: Double? = null
    ): RepRuleEvaluation = evaluateRepInternal(
        rep = rep,
        liftType = liftType,
        nearSide = nearSide,
        scalePxPerCm = scalePxPerCm,
        profileHeightCm = profileHeightCm,
        baseline = baseline,
        squatDepthMode = squatDepthMode,
        thresholds = thresholds,
        variant = variant,
        cameraViewAngle = cameraViewAngle,
        estimatedBoxDepthBelowKneeCm = estimatedBoxDepthBelowKneeCm,
        setObliqueHeelStance = null
    )

    private fun evaluateRepInternal(
        rep: SegmentedRep,
        liftType: LiftType,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        baseline: PersonalBaseline?,
        squatDepthMode: SquatDepthMode,
        thresholds: ThresholdConfig,
        variant: LiftVariant?,
        cameraViewAngle: CameraViewAngle,
        estimatedBoxDepthBelowKneeCm: Double?,
        setObliqueHeelStance: Boolean?
    ): RepRuleEvaluation {
        if (rep.isFailedRep || !rep.counted) {
            // SEG-7 & CUE-11: Failed/partial reps never generate fault cues
            return RepRuleEvaluation(
                repNumber = rep.repNumber,
                counted = rep.counted,
                isFailedRep = rep.isFailedRep,
                faults = emptyList(),
                notEvaluated = emptyList()
            )
        }

        if (rep.startedFromTop) {
            // SEG-8 (CUE-7): a rep counted from the top (an RDL) is counted only. The deadlift's checks were written
            // for a pull from the floor; run on a rep that starts and ends at the top they would flag nonsense.
            return RepRuleEvaluation(
                repNumber = rep.repNumber,
                counted = rep.counted,
                isFailedRep = rep.isFailedRep,
                faults = emptyList(),
                notEvaluated = listOf(NotEvaluatedReason(COUNTED_FROM_TOP_NOT_EVALUATED_ID, COUNTED_FROM_TOP_REASON))
            )
        }

        val faults = mutableListOf<DetectedFault>()
        val notEvaluated = mutableListOf<NotEvaluatedReason>()

        when (liftType) {
            LiftType.DEADLIFT -> evaluateDeadliftRep(
                rep = rep,
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm,
                profileHeightCm = profileHeightCm,
                baseline = baseline,
                thresholds = thresholds,
                variant = variant,
                cameraViewAngle = cameraViewAngle,
                faults = faults,
                notEval = notEvaluated
            )
            LiftType.BACK_SQUAT -> evaluateSquatRep(
                rep = rep,
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm,
                profileHeightCm = profileHeightCm,
                baseline = baseline,
                squatDepthMode = squatDepthMode,
                thresholds = thresholds,
                variant = variant ?: LiftVariant.HIGH_BAR,
                cameraViewAngle = cameraViewAngle,
                estimatedBoxDepthBelowKneeCm = estimatedBoxDepthBelowKneeCm,
                setObliqueHeelStance = setObliqueHeelStance,
                faults = faults,
                notEval = notEvaluated
            )
            LiftType.BENCH_PRESS -> evaluateBenchRep(
                rep = rep,
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm,
                thresholds = thresholds,
                variant = variant ?: LiftVariant.FLAT_BENCH,
                cameraViewAngle = cameraViewAngle,
                faults = faults,
                notEval = notEvaluated
            )
            LiftType.OVERHEAD_PRESS -> evaluateOverheadPressRep(
                rep = rep,
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm,
                profileHeightCm = profileHeightCm,
                baseline = baseline,
                thresholds = thresholds,
                variant = variant ?: LiftVariant.STRICT_PRESS,
                cameraViewAngle = cameraViewAngle,
                faults = faults,
                notEval = notEvaluated
            )
        }

        return RepRuleEvaluation(
            repNumber = rep.repNumber,
            counted = rep.counted,
            isFailedRep = rep.isFailedRep,
            faults = faults,
            notEvaluated = notEvaluated
        )
    }

    fun evaluateSet(
        reps: List<SegmentedRep>,
        liftType: LiftType,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        baseline: PersonalBaseline? = null,
        squatDepthMode: SquatDepthMode = SquatDepthMode.COMPETITION,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        variant: LiftVariant? = null,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE,
        estimatedBoxDepthBelowKneeCm: Double? = null
    ): SetRuleEvaluation {
        val countedReps = reps.filter { it.counted && !it.isFailedRep }
        val resolvedBoxDepthCm = if (liftType == LiftType.BACK_SQUAT && variant?.isBoxSquat == true) {
            estimatedBoxDepthBelowKneeCm ?: estimateBoxStopDepthFromSet(countedReps, nearSide, scalePxPerCm, thresholds)
        } else {
            estimatedBoxDepthBelowKneeCm
        }

        val setObliqueHeelStance = if (liftType == LiftType.BACK_SQUAT && cameraViewAngle == CameraViewAngle.SIDE) {
            val pool = countedReps.flatMap { it.frames }.ifEmpty { reps.flatMap { it.frames } }
            hasObliqueHeelSeparation(pool, nearSide, scalePxPerCm, thresholds)
        } else {
            null
        }

        val repEvals = reps.map { rep ->
            evaluateRepInternal(
                rep = rep,
                liftType = liftType,
                nearSide = nearSide,
                scalePxPerCm = scalePxPerCm,
                profileHeightCm = profileHeightCm,
                baseline = baseline,
                squatDepthMode = squatDepthMode,
                thresholds = thresholds,
                variant = variant,
                cameraViewAngle = cameraViewAngle,
                estimatedBoxDepthBelowKneeCm = resolvedBoxDepthCm,
                setObliqueHeelStance = setObliqueHeelStance
            )
        }
        val setFaults = mutableListOf<DetectedFault>()
        // SEG-8: a set counted from the top is counted only; the slowdown note belongs to the form checks
        if (countedReps.size >= 2 && countedReps.none { it.startedFromTop }) {
            val bestVel = countedReps.maxOf { it.meanConcentricVelocityMpS }
            val lastVel = countedReps.last().meanConcentricVelocityMpS
            if (bestVel > 0.05) {
                val dropFraction = ((bestVel - lastVel).coerceAtLeast(0.0)) / bestVel
                val (velFaultId, threshold) = when (liftType) {
                    LiftType.DEADLIFT -> "DL-13" to thresholds.dl13VelocityLossWarnFraction
                    LiftType.BACK_SQUAT -> "SQ-10" to thresholds.sq10VelocityLossWarnFraction
                    LiftType.BENCH_PRESS -> "BP-10" to thresholds.bp10VelocityLossWarnFraction
                    LiftType.OVERHEAD_PRESS -> "OP-7" to thresholds.op7VelocityLossWarnFraction
                }
                if (dropFraction > threshold) {
                    val lastRep = countedReps.last()
                    setFaults += DetectedFault(
                        faultId = velFaultId,
                        severity = 0,
                        confidence = 0.9,
                        phase = RepPhase.CONCENTRIC,
                        startFrameIndex = countedReps.first().frames.firstOrNull()?.frameIndex ?: 0,
                        endFrameIndex = lastRep.frames.lastOrNull()?.frameIndex ?: 0,
                        startTimestampMs = countedReps.first().phaseTimestamps.concentricStartMs,
                        endTimestampMs = lastRep.phaseTimestamps.lockoutMs,
                        measuredValue = dropFraction,
                        thresholdUsed = threshold
                    )
                }
            }
        }

        val bestRepNum = selectBestRepNumber(countedReps, repEvals)
        return SetRuleEvaluation(
            repEvaluations = repEvals,
            setLevelFaults = setFaults,
            bestRepNumber = bestRepNum
        )
    }

    /**
     * BASE-3: Best rep auto-selection per set: fewest faults weighted by severity,
     * tie-break on highest mean concentric velocity.
     */
    fun selectBestRepNumber(
        countedReps: List<SegmentedRep>,
        repEvaluations: List<RepRuleEvaluation>
    ): Int? {
        if (countedReps.isEmpty()) return null
        val evalByRep = repEvaluations.associateBy { it.repNumber }
        return countedReps.minWithOrNull(
            compareBy<SegmentedRep> { rep ->
                evalByRep[rep.repNumber]?.faults?.filter { it.severity > 0 }?.sumOf { it.severity } ?: 0
            }.thenByDescending { it.meanConcentricVelocityMpS }
        )?.repNumber
    }

    private fun evaluateDeadliftSetup(
        setupFrames: List<PoseFrame>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        baseline: PersonalBaseline?,
        thresholds: ThresholdConfig,
        variant: LiftVariant? = null
    ): Pair<List<DetectedFault>, List<NotEvaluatedReason>> {
        val faults = mutableListOf<DetectedFault>()
        val notEval = mutableListOf<NotEvaluatedReason>()
        val window = setupFrames.takeLast(10).ifEmpty { setupFrames }
        val firstF = window.first()
        val lastF = window.last()

        val backAngles = window.mapNotNull { Geometry.backAngle(it, nearSide, thresholds)?.degrees }
        val setupKneeAngles = window.mapNotNull { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }
        val medBackAngleOrNull = if (backAngles.isNotEmpty()) median(backAngles) else null
        val medSetupKneeOrNull = if (setupKneeAngles.isNotEmpty()) median(setupKneeAngles) else null

        // Auto-detect Straight-Legged / RDL hinge (flat horizontal torso < 16.0 deg with extended knees >= 120 deg)
        // and wide-stance Sumo / oblique foot projection so sagittal conventional setup checks never false-fire (CUE-7).
        val isStraightLegHinge = variant == LiftVariant.STRAIGHT_LEG ||
            (baseline == null && medBackAngleOrNull != null && medBackAngleOrNull < 16.0 &&
                medSetupKneeOrNull != null && medSetupKneeOrNull >= 120.0)
        val isWideOrObliqueFootView = variant == LiftVariant.SUMO ||
            window.count { Geometry.isWideStanceOrObliqueFootView(it, thresholds) } > window.size / 2

        // DL-1: Bar not over midfoot at start (> 5 cm either direction; signed: + = forward away from shins, - = too close to ankles)
        if (isWideOrObliqueFootView || isStraightLegHinge) {
            notEval += NotEvaluatedReason("DL-1", "stance_or_hinge_projection")
        } else {
            val clearFootOffsets = window.mapNotNull { f ->
                val mf = Geometry.midfoot(f, nearSide, scalePxPerCm, profileHeightCm, thresholds) ?: return@mapNotNull null
                if (mf.usedFallback || mf.confidence < 0.72) return@mapNotNull null
                Geometry.barToMidfootOffsetCm(f, nearSide, scalePxPerCm, profileHeightCm, thresholds)
            }
            if (clearFootOffsets.isEmpty()) {
                notEval += NotEvaluatedReason("DL-1", "occlusion")
            } else {
                val medianOffset = median(clearFootOffsets)
                if (abs(medianOffset) > thresholds.dl1BarMidfootMaxOffsetCm) {
                    faults += DetectedFault(
                        faultId = "DL-1",
                        severity = 2,
                        confidence = 0.85,
                        phase = RepPhase.SETUP,
                        startFrameIndex = firstF.frameIndex,
                        endFrameIndex = lastF.frameIndex,
                        startTimestampMs = firstF.timestampMs,
                        endTimestampMs = lastF.timestampMs,
                        measuredValue = medianOffset,
                        thresholdUsed = thresholds.dl1BarMidfootMaxOffsetCm
                    )
                }
            }
        }

        // DL-2 & DL-3: Shoulders vs bar at start
        if (isWideOrObliqueFootView || isStraightLegHinge) {
            notEval += NotEvaluatedReason("DL-2", "stance_or_hinge_projection")
            notEval += NotEvaluatedReason("DL-3", "stance_or_hinge_projection")
        } else {
            val shoulderOffsets = window.mapNotNull {
                Geometry.shoulderToBarOffsetCm(it, nearSide, scalePxPerCm, thresholds)
            }
            if (shoulderOffsets.isEmpty()) {
                notEval += NotEvaluatedReason("DL-2", "occlusion")
                notEval += NotEvaluatedReason("DL-3", "occlusion")
            } else {
                val medShoulderOffset = median(shoulderOffsets)
                // Coaching "shoulder blades over the bar" refers to the mid-scapula; MediaPipe's SHOULDER landmark sits at the
                // anterior glenohumeral joint, which projects ~4-5 cm further forward when the torso hinges flatter (< 28 deg).
                val anatomicalScapulaProjectionAllowanceCm = if (medBackAngleOrNull != null && medBackAngleOrNull < 28.0) {
                    (28.0 - medBackAngleOrNull).coerceIn(0.0, 14.0) * 0.42
                } else {
                    0.0
                }
                val effectiveDl2MaxCm = thresholds.dl2ShoulderAheadMaxCm + anatomicalScapulaProjectionAllowanceCm
                if (medShoulderOffset > effectiveDl2MaxCm) {
                    faults += DetectedFault(
                        faultId = "DL-2",
                        severity = 2,
                        confidence = 0.85,
                        phase = RepPhase.SETUP,
                        startFrameIndex = firstF.frameIndex,
                        endFrameIndex = lastF.frameIndex,
                        startTimestampMs = firstF.timestampMs,
                        endTimestampMs = lastF.timestampMs,
                        measuredValue = medShoulderOffset,
                        thresholdUsed = effectiveDl2MaxCm
                    )
                } else if (medShoulderOffset < thresholds.dl3ShoulderBehindMinCm) {
                    faults += DetectedFault(
                        faultId = "DL-3",
                        severity = 2,
                        confidence = 0.85,
                        phase = RepPhase.SETUP,
                        startFrameIndex = firstF.frameIndex,
                        endFrameIndex = lastF.frameIndex,
                        startTimestampMs = firstF.timestampMs,
                        endTimestampMs = lastF.timestampMs,
                        measuredValue = medShoulderOffset,
                        thresholdUsed = thresholds.dl3ShoulderBehindMinCm
                    )
                }
            }
        }

        // DL-4 & DL-5: Back angle at start
        if (medBackAngleOrNull == null) {
            notEval += NotEvaluatedReason("DL-4", "occlusion")
            notEval += NotEvaluatedReason("DL-5", "occlusion")
        } else {
            val medBackAngle = medBackAngleOrNull
            val minAllowed = if (baseline != null && baseline.liftType == LiftType.DEADLIFT) {
                baseline.startBackAngleDeg - thresholds.dl4BaselineDeltaDeg
            } else {
                thresholds.dl4BackAngleMinDeg
            }
            val maxAllowed = if (baseline != null && baseline.liftType == LiftType.DEADLIFT) {
                baseline.startBackAngleDeg + thresholds.dl5BaselineDeltaDeg
            } else {
                thresholds.dl5BackAngleMaxDeg
            }
            if (isStraightLegHinge) {
                notEval += NotEvaluatedReason("DL-4", "straight_leg_hinge")
            } else if (medBackAngle < minAllowed) {
                faults += DetectedFault(
                    faultId = "DL-4",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.SETUP,
                    startFrameIndex = firstF.frameIndex,
                    endFrameIndex = lastF.frameIndex,
                    startTimestampMs = firstF.timestampMs,
                    endTimestampMs = lastF.timestampMs,
                    measuredValue = medBackAngle,
                    thresholdUsed = minAllowed,
                    momentTimestampMs = lastF.timestampMs,
                    metricUnit = "deg"
                )
            } else if (medBackAngle > maxAllowed) {
                faults += DetectedFault(
                    faultId = "DL-5",
                    severity = 1,
                    confidence = 0.85,
                    phase = RepPhase.SETUP,
                    startFrameIndex = firstF.frameIndex,
                    endFrameIndex = lastF.frameIndex,
                    startTimestampMs = firstF.timestampMs,
                    endTimestampMs = lastF.timestampMs,
                    measuredValue = medBackAngle,
                    thresholdUsed = maxAllowed,
                    momentTimestampMs = lastF.timestampMs,
                    metricUnit = "deg"
                )
            }
        }

        return faults to notEval
    }

    private fun evaluateDeadliftRep(
        rep: SegmentedRep,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        baseline: PersonalBaseline?,
        thresholds: ThresholdConfig,
        variant: LiftVariant?,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE,
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val setupFramesWindow = rep.setupFrames.ifEmpty { rep.frames.take(3) }
        val (setupFaults, setupNotEval) = evaluateDeadliftSetup(
            setupFramesWindow,
            nearSide,
            scalePxPerCm,
            profileHeightCm,
            baseline,
            thresholds,
            variant
        )
        faults += setupFaults
        notEval += setupNotEval
        val suppressHorizontalBarProjection = setupNotEval.any {
            it.faultId == "DL-1" && it.reason == "stance_or_hinge_projection"
        }

        val ts = rep.phaseTimestamps
        val concFrames = rep.frames.filter { it.timestampMs in ts.concentricStartMs..ts.lockoutMs }.ifEmpty { rep.frames }
        val breakWindow = concFrames.filter { it.timestampMs <= ts.concentricStartMs + 150L }.ifEmpty { concFrames.take(3) }

        // DL-6: Bent arms / slack not pulled (first 100 ms after bar leaves floor, elbow < 165 deg)
        val breakElbows = breakWindow.mapNotNull { Geometry.elbowAngle(it, nearSide, thresholds)?.degrees }
        if (breakElbows.isEmpty()) {
            notEval += NotEvaluatedReason("DL-6", "occlusion")
        } else {
            val minElbow = breakElbows.min()
            if (minElbow < thresholds.dl6MinElbowAngleDeg) {
                faults += DetectedFault(
                    faultId = "DL-6",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = breakWindow.first().frameIndex,
                    endFrameIndex = breakWindow.last().frameIndex,
                    startTimestampMs = breakWindow.first().timestampMs,
                    endTimestampMs = breakWindow.last().timestampMs,
                    measuredValue = minElbow,
                    thresholdUsed = thresholds.dl6MinElbowAngleDeg
                )
            }
        }

        // DL-7: Hips rise early (from floor to bar-at-knee)
        val toKneeFrames = concFrames.filter { it.timestampMs <= ts.midPointMs }.ifEmpty { concFrames.take(concFrames.size / 2 + 1) }
        val maxDl7Spread = thresholds.dl7MaxShoulderXDiffRatio
        val pullShoulderSpread = if (maxDl7Spread > 0.0) medianShoulderXDiffRatio(toKneeFrames) else null
        if (maxDl7Spread > 0.0 &&
            (cameraViewAngle != CameraViewAngle.SIDE || (pullShoulderSpread != null && pullShoulderSpread > maxDl7Spread))
        ) {
            notEval += NotEvaluatedReason("DL-7", DL7_OBLIQUE_VIEW_REASON)
        } else if (toKneeFrames.size >= 2) {
            val startF = toKneeFrames.first()
            val endKneeF = toKneeFrames.last()
            // PRD DL-7 (a): compare hip vs shoulder rise over the first 30% of the bar's travel to the knee.
            // Bar travel comes from the bar proxy's vertical position; falls back to the same fraction of frames.
            val earlyFraction = thresholds.dl7EarlyBarTravelFraction
            val startBarY = Geometry.barProxy(startF, nearSide, thresholds)?.pointPx?.y
            val kneeBarY = Geometry.barProxy(endKneeF, nearSide, thresholds)?.pointPx?.y
            val barTravelPx = if (startBarY != null && kneeBarY != null) startBarY - kneeBarY else null
            val travelIdx = if (barTravelPx != null && startBarY != null && scalePxPerCm > 0.1 && barTravelPx >= 3.0 * scalePxPerCm) {
                toKneeFrames.indexOfFirst { f ->
                    val y = Geometry.barProxy(f, nearSide, thresholds)?.pointPx?.y
                    y != null && (startBarY - y) >= earlyFraction * barTravelPx
                }.takeIf { it >= 1 }
            } else {
                null
            }
            val earlyEndIdx = travelIdx
                ?: maxOf(1, (toKneeFrames.size * earlyFraction).toInt().coerceAtMost(toKneeFrames.lastIndex))
            val earlyEndF = toKneeFrames[earlyEndIdx]

            val riseRatio = Geometry.hipShoulderRiseRatio(startF, earlyEndF, nearSide, thresholds)
            val setupRefBack = setupFramesWindow.lastOrNull()?.let { Geometry.backAngle(it, nearSide, thresholds)?.degrees }
            val startBack = Geometry.backAngle(startF, nearSide, thresholds)?.degrees
            val earlyBack = Geometry.backAngle(earlyEndF, nearSide, thresholds)?.degrees
            val kneeBack = Geometry.backAngle(endKneeF, nearSide, thresholds)?.degrees
            val backDrop = if (startBack != null && kneeBack != null) startBack - kneeBack else null
            val anchorBack = maxOf(setupRefBack ?: 0.0, startBack ?: 0.0).takeIf { it > 0.0 }
            val minPullBack = listOfNotNull(earlyBack, kneeBack).minOrNull()
            val earlyBackDrop = listOfNotNull(
                if (anchorBack != null && minPullBack != null) anchorBack - minPullBack else null,
                backDrop
            ).maxOrNull() ?: 0.0
            val farSideHip = nearSide.opposite()
            val hSetupPt = (setupFramesWindow.lastOrNull() ?: startF).let {
                Geometry.effectiveJoint2D(it, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSideHip), thresholds)?.pointPx
            }
            val hEarlyPt = Geometry.effectiveJoint2D(earlyEndF, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSideHip), thresholds)?.pointPx
            val earlyHipRiseCm = if (hSetupPt != null && hEarlyPt != null && scalePxPerCm > 0.1) {
                (hSetupPt.y - hEarlyPt.y) / scalePxPerCm
            } else {
                0.0
            }

            if (riseRatio == null && backDrop == null) {
                notEval += NotEvaluatedReason("DL-7", "occlusion")
            } else if (riseRatio != null &&
                riseRatio > thresholds.dl7MaxHipShoulderRiseRatio &&
                earlyHipRiseCm >= 2.0 &&
                earlyBackDrop >= 4.0
            ) {
                faults += DetectedFault(
                    faultId = "DL-7",
                    severity = 3,
                    confidence = 0.90,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = startF.frameIndex,
                    endFrameIndex = endKneeF.frameIndex,
                    startTimestampMs = startF.timestampMs,
                    endTimestampMs = endKneeF.timestampMs,
                    measuredValue = riseRatio,
                    thresholdUsed = thresholds.dl7MaxHipShoulderRiseRatio,
                    momentTimestampMs = earlyEndF.timestampMs,
                    metricUnit = "ratio"
                )
            } else if (backDrop != null && backDrop > thresholds.dl7MaxBackAngleDropDeg) {
                faults += DetectedFault(
                    faultId = "DL-7",
                    severity = 3,
                    confidence = 0.90,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = startF.frameIndex,
                    endFrameIndex = endKneeF.frameIndex,
                    startTimestampMs = startF.timestampMs,
                    endTimestampMs = endKneeF.timestampMs,
                    measuredValue = backDrop,
                    thresholdUsed = thresholds.dl7MaxBackAngleDropDeg,
                    momentTimestampMs = endKneeF.timestampMs,
                    metricUnit = "deg"
                )
            }
        } else {
            notEval += NotEvaluatedReason("DL-7", "occlusion")
        }

        // DL-8: Bar drifts away from the body (max horizontal distance bar-proxy <-> midfoot vertical > 5 cm forward)
        if (suppressHorizontalBarProjection) {
            notEval += NotEvaluatedReason("DL-8", "stance_or_hinge_projection")
        } else {
            val toeSignDl = Geometry.toeDirectionSign(concFrames.first(), nearSide, thresholds)
            val setupBarX = setupFramesWindow.lastOrNull()?.let { Geometry.barProxy(it, nearSide, thresholds)?.pointPx?.x }
                ?: concFrames.firstOrNull()?.let { Geometry.barProxy(it, nearSide, thresholds)?.pointPx?.x }
            val forwardDrifts = concFrames.mapNotNull { f ->
                val mfOff = Geometry.barToMidfootOffsetCm(f, nearSide, scalePxPerCm, profileHeightCm, thresholds) ?: return@mapNotNull null
                val curBarX = Geometry.barProxy(f, nearSide, thresholds)?.pointPx?.x ?: return@mapNotNull null
                val forwardFromStartCm = if (setupBarX != null && scalePxPerCm > 0.1) {
                    ((curBarX - setupBarX) * toeSignDl) / scalePxPerCm
                } else {
                    mfOff
                }
                // Guard against plate-occluded midfoot shifts when the bar actually swept straight up or backward into the legs
                if (forwardFromStartCm >= 2.2) mfOff else 0.0
            }
            if (forwardDrifts.isEmpty()) {
                notEval += NotEvaluatedReason("DL-8", "occlusion")
            } else {
                val maxForward = forwardDrifts.max()
                if (maxForward > thresholds.dl8MaxBarForwardDriftCm) {
                    faults += DetectedFault(
                        faultId = "DL-8",
                        severity = 2,
                        confidence = 0.85,
                        phase = RepPhase.CONCENTRIC,
                        startFrameIndex = concFrames.first().frameIndex,
                        endFrameIndex = concFrames.last().frameIndex,
                        startTimestampMs = concFrames.first().timestampMs,
                        endTimestampMs = concFrames.last().timestampMs,
                        measuredValue = maxForward,
                        thresholdUsed = thresholds.dl8MaxBarForwardDriftCm
                    )
                }
            }
        }

        // DL-9 (Soft lockout) & DL-10 (Hyperextension at lockout)
        val settledTopTs = if (ts.eccentricStartMs > ts.lockoutMs + 450L) ts.eccentricStartMs - 250L else ts.lockoutMs
        val lockoutWindow = rep.frames.filter { abs(it.timestampMs - settledTopTs) <= 250L }
            .ifEmpty { listOfNotNull(concFrames.lastOrNull()) }
        val farSideDl = nearSide.opposite()
        val lockoutAngles = lockoutWindow.mapNotNull { f ->
            val h3 = Geometry.hipAngle(f, nearSide, thresholds)?.degrees
            val k3 = Geometry.kneeAngle(f, nearSide, thresholds)?.degrees
            val s2 = Geometry.effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSideDl), thresholds)?.pointPx
            val h2 = Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSideDl), thresholds)?.pointPx
            val k2 = Geometry.effectiveJoint2D(f, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSideDl), thresholds)?.pointPx
            val a2 = Geometry.effectiveJoint2D(f, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSideDl), thresholds)?.pointPx
            val h2Deg = if (cameraViewAngle != CameraViewAngle.FRONT_REAR && s2 != null && h2 != null && k2 != null) angle2DPx(s2, h2, k2) else null
            val k2Deg = if (cameraViewAngle != CameraViewAngle.FRONT_REAR && h2 != null && k2 != null && a2 != null) angle2DPx(h2, k2, a2) else null
            val hEff = if (h3 != null && h2Deg != null && h3 >= 145.0) maxOf(h3, h2Deg) else (h3 ?: h2Deg)
            var kEff = if (k3 != null && k2Deg != null && k3 >= 145.0) maxOf(k3, k2Deg) else (k3 ?: k2Deg)
            val backDeg = Geometry.backAngle(f, nearSide, thresholds)?.degrees ?: 0.0
            // When 45 lb bumper plates partially occlude the lower shin/ankle, ankle projection can shift by ~4–7 deg
            // even when hips are fully extended (>= threshold) and torso is completely vertical (>= 83 deg).
            if (hEff != null && kEff != null && hEff >= thresholds.dl9MinLockoutAngleDeg && backDeg >= 83.0 && kEff >= 162.0) {
                kEff = maxOf(kEff, thresholds.dl9MinLockoutAngleDeg)
            }
            if (hEff != null && kEff != null) minOf(hEff, kEff) else null
        }
        // CUE-7: lockout checks are made only when the lockout can be seen, i.e. the hip and knee angles can be
        // measured through most of the lockout window (see threshold doc). When the plates cover the legs at the top
        // they cover the hip too, so the trunk angle behind DL-10 is a guess as well (owner decision 2026-11-16:
        // show nothing when unsure; the AI video review covers these).
        val lockoutSeen = lockoutAngles.isNotEmpty() &&
            lockoutAngles.size >= thresholds.dl9MinMeasuredLockoutFraction * lockoutWindow.size
        if (!lockoutSeen) {
            notEval += NotEvaluatedReason("DL-9", "occlusion")
        } else {
            val maxLockoutMinAngle = lockoutAngles.max()
            if (maxLockoutMinAngle < thresholds.dl9MinLockoutAngleDeg) {
                faults += DetectedFault(
                    faultId = "DL-9",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.LOCKOUT,
                    startFrameIndex = lockoutWindow.first().frameIndex,
                    endFrameIndex = lockoutWindow.last().frameIndex,
                    startTimestampMs = lockoutWindow.first().timestampMs,
                    endTimestampMs = lockoutWindow.last().timestampMs,
                    measuredValue = maxLockoutMinAngle,
                    thresholdUsed = thresholds.dl9MinLockoutAngleDeg
                )
            }
        }

        val lockoutInclinations = lockoutWindow.mapNotNull {
            Geometry.trunkInclination(it, nearSide, thresholds)?.degrees
        }
        if (lockoutInclinations.isEmpty() || !lockoutSeen) {
            notEval += NotEvaluatedReason("DL-10", "occlusion")
        } else {
            // Hyperextension / leaning back = negative trunk inclination < -dl10MaxHyperextensionDeg
            val mostLeanBack = lockoutInclinations.min()
            if (-mostLeanBack > thresholds.dl10MaxHyperextensionDeg) {
                faults += DetectedFault(
                    faultId = "DL-10",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.LOCKOUT,
                    startFrameIndex = lockoutWindow.first().frameIndex,
                    endFrameIndex = lockoutWindow.last().frameIndex,
                    startTimestampMs = lockoutWindow.first().timestampMs,
                    endTimestampMs = lockoutWindow.last().timestampMs,
                    measuredValue = -mostLeanBack,
                    thresholdUsed = thresholds.dl10MaxHyperextensionDeg,
                    momentTimestampMs = lockoutWindow.minByOrNull {
                        Geometry.trunkInclination(it, nearSide, thresholds)?.degrees ?: Double.MAX_VALUE
                    }?.timestampMs,
                    metricUnit = "deg"
                )
            }
        }

        // DL-11: Knees-first descent (knees flex > 15 deg BEFORE hip hinge while bar is still above kneecaps)
        val eccFrames = rep.frames.filter { it.timestampMs >= ts.eccentricStartMs }.ifEmpty { rep.frames.takeLast(5) }
        val startKneeDeg = lockoutWindow.mapNotNull { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }.maxOrNull()
            ?: eccFrames.firstNotNullOfOrNull { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }
        val startHipDeg = lockoutWindow.mapNotNull { Geometry.hipAngle(it, nearSide, thresholds)?.degrees }.maxOrNull()
            ?: 170.0
        if (startKneeDeg == null) {
            notEval += NotEvaluatedReason("DL-11", "occlusion")
        } else {
            val aboveKneeEccFrames = eccFrames.filter { f ->
                val bp = Geometry.barProxy(f, nearSide, thresholds)
                val kn = Geometry.effectiveJoint2D(f, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(nearSide.opposite()), thresholds)
                bp != null && kn != null && bp.pointPx.y < kn.pointPx.y - 0.02 * f.frameHeightPx
            }
            val maxKneeDropAboveKnee = aboveKneeEccFrames.mapNotNull { f ->
                val curKnee = Geometry.kneeAngle(f, nearSide, thresholds)?.degrees ?: return@mapNotNull null
                val curHip = Geometry.hipAngle(f, nearSide, thresholds)?.degrees ?: startHipDeg
                val kneeDrop = startKneeDeg - curKnee
                val hipDrop = (startHipDeg - curHip).coerceAtLeast(0.0)
                // Only flag knees-first descent when knee flexion outpaces hip hinge (squatting down instead of hinging)
                if (kneeDrop > hipDrop * 0.65) kneeDrop else 0.0
            }.maxOrNull() ?: 0.0
            if (maxKneeDropAboveKnee > thresholds.dl11MaxEarlyKneeBendDeg) {
                faults += DetectedFault(
                    faultId = "DL-11",
                    severity = 1,
                    confidence = 0.80,
                    phase = RepPhase.ECCENTRIC,
                    startFrameIndex = eccFrames.first().frameIndex,
                    endFrameIndex = eccFrames.last().frameIndex,
                    startTimestampMs = eccFrames.first().timestampMs,
                    endTimestampMs = eccFrames.last().timestampMs,
                    measuredValue = maxKneeDropAboveKnee,
                    thresholdUsed = thresholds.dl11MaxEarlyKneeBendDeg
                )
            }
        }
    }

    private fun estimateBoxStopDepthFromSet(
        countedReps: List<SegmentedRep>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): Double? {
        if (countedReps.isEmpty()) return null
        val depths = countedReps.mapNotNull { r ->
            val bTs = r.phaseTimestamps.bottomMs ?: r.phaseTimestamps.midPointMs
            val bWin = r.frames.filter { abs(it.timestampMs - bTs) <= 180L }.ifEmpty { r.frames }
            bWin.mapNotNull { Geometry.squatHipBelowKneeCm(it, nearSide, scalePxPerCm, thresholds) }.maxOrNull()
        }.sortedDescending()
        if (depths.isEmpty()) return null
        val clusterCount = if (depths.size >= 3) ((depths.size * 3 + 3) / 4).coerceAtLeast(2) else depths.size
        val cluster = depths.take(clusterCount).sorted()
        return cluster[cluster.size / 2]
    }

    /**
     * M_SQ2 (SQ-3 / SQ-7 / FRM-9): true when both heels are visible on at least 5 frames and their median
     * horizontal separation exceeds [ThresholdConfig.sqSagittalMaxHeelXDiffCm] (oblique tripod angle passing
     * FramingEvaluator's 0.30 shoulder floor). Computed across the whole set in [evaluateSet] so a stationary
     * tripod never flickers between oblique and side across reps of the same set.
     */
    private fun hasObliqueHeelSeparation(
        frames: List<PoseFrame>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig
    ): Boolean {
        val maxHeelDiffCm = thresholds.sqSagittalMaxHeelXDiffCm
        if (scalePxPerCm <= 0.0 || maxHeelDiffCm <= 0.0) return false
        val nearHeelIdx = SideLandmarkIndices.heel(nearSide)
        val farHeelIdx = SideLandmarkIndices.heel(nearSide.opposite())
        val diffsCm = frames.mapNotNull { f ->
            val nh = f.imageLandmark(nearHeelIdx)
            val fh = f.imageLandmark(farHeelIdx)
            if (nh.visibility >= thresholds.minLandmarkVisibility && fh.visibility >= thresholds.minLandmarkVisibility) {
                abs(nh.x - fh.x) * f.frameWidthPx / scalePxPerCm
            } else null
        }
        return diffsCm.size >= 5 && median(diffsCm) > maxHeelDiffCm
    }

    private fun evaluateSquatRep(
        rep: SegmentedRep,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        baseline: PersonalBaseline?,
        squatDepthMode: SquatDepthMode,
        thresholds: ThresholdConfig,
        variant: LiftVariant,
        cameraViewAngle: CameraViewAngle,
        estimatedBoxDepthBelowKneeCm: Double?,
        setObliqueHeelStance: Boolean? = null,
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val ts = rep.phaseTimestamps
        val bottomTs = ts.bottomMs ?: ts.midPointMs
        val bottomWindow = rep.frames.filter { abs(it.timestampMs - bottomTs) <= 180L }
            .ifEmpty { rep.frames }

        // SQ-1: Depth short at bottom (sagittal / straight-on only; foreshortened on 45° oblique pitch)
        if (!thresholds.phoneMeasuresSquatDepth) {
            // DPT-1: the phone does not measure squat depth, on any squat variation (a box squat's missed touch
            // is the same reading) or from any camera view. The rep says so; it is neither flagged nor passed.
            notEval += SquatDepthNotMeasured.ENTRY
            // CUE-7 is left as it was: a rep whose hip and knee were not seen at the bottom still tells the
            // confidence gate so, as the depth check did.
            if (cameraViewAngle != CameraViewAngle.OBLIQUE &&
                bottomWindow.none { Geometry.squatHipBelowKneeCm(it, nearSide, scalePxPerCm, thresholds) != null }
            ) {
                notEval += NotEvaluatedReason(SquatDepthNotMeasured.FAULT_ID, "occlusion")
            }
        } else if (cameraViewAngle == CameraViewAngle.OBLIQUE) {
            notEval += NotEvaluatedReason("SQ-1", "oblique_view")
        } else {
            val depthsBelowKnee = bottomWindow.mapNotNull {
                Geometry.squatHipBelowKneeCm(it, nearSide, scalePxPerCm, thresholds)
            }
            val requiredDepthCm = when {
                variant.isBoxSquat && estimatedBoxDepthBelowKneeCm != null ->
                    estimatedBoxDepthBelowKneeCm - thresholds.sqBoxMissedTouchMarginCm
                variant.isBoxSquat ->
                    -6.0 // Single-rep box squat tolerates parallel / slightly above-parallel boxes
                squatDepthMode == SquatDepthMode.COMPETITION ->
                    thresholds.sq1DepthBelowKneeCm
                else ->
                    0.0
            }
            if (depthsBelowKnee.isEmpty()) {
                notEval += NotEvaluatedReason("SQ-1", "occlusion")
            } else {
                val bestDepthCm = depthsBelowKnee.max()
                if (bestDepthCm < requiredDepthCm) {
                    faults += DetectedFault(
                        faultId = "SQ-1",
                        severity = 2,
                        confidence = 0.90,
                        phase = RepPhase.BOTTOM,
                        startFrameIndex = bottomWindow.first().frameIndex,
                        endFrameIndex = bottomWindow.last().frameIndex,
                        startTimestampMs = bottomWindow.first().timestampMs,
                        endTimestampMs = bottomWindow.last().timestampMs,
                        measuredValue = bestDepthCm,
                        thresholdUsed = requiredDepthCm,
                        momentTimestampMs = bottomWindow.maxByOrNull {
                            Geometry.squatHipBelowKneeCm(it, nearSide, scalePxPerCm, thresholds) ?: -Double.MAX_VALUE
                        }?.timestampMs,
                        metricUnit = "cm"
                    )
                }
            }
        }

        // SQ-5: Uncontrolled descent (eccentric duration < 0.6 s — valid across Side, Oblique, and Front/Rear views)
        if (rep.eccentricDurationSec < thresholds.sq5MinEccentricDurationSec) {
            faults += DetectedFault(
                faultId = "SQ-5",
                severity = 1,
                confidence = 0.90,
                phase = RepPhase.ECCENTRIC,
                startFrameIndex = rep.frames.first().frameIndex,
                endFrameIndex = bottomWindow.first().frameIndex,
                startTimestampMs = ts.eccentricStartMs,
                endTimestampMs = bottomTs,
                measuredValue = rep.eccentricDurationSec,
                thresholdUsed = thresholds.sq5MinEccentricDurationSec
            )
        }

        // SQ-6: Soft lockout / not standing fully (< 165 deg; cross-checks 2D sagittal leg/hip extension when 3D world Z foreshortens)
        val topWindow = rep.frames.takeLast(5).ifEmpty { rep.frames }
        val farSideSq = nearSide.opposite()
        val setupRefHipY = (rep.setupFrames.ifEmpty { rep.frames.take(4) }).mapNotNull { sf ->
            Geometry.effectiveJoint2D(sf, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSideSq), thresholds)?.pointPx?.y
        }.minOrNull()
        val topMinAngles = topWindow.mapNotNull { f ->
            val h3 = Geometry.hipAngle(f, nearSide, thresholds)?.degrees
            val k3 = Geometry.kneeAngle(f, nearSide, thresholds)?.degrees
            val s2 = Geometry.effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSideSq), thresholds)?.pointPx
            val h2 = Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSideSq), thresholds)?.pointPx
            val k2 = Geometry.effectiveJoint2D(f, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSideSq), thresholds)?.pointPx
            val a2 = Geometry.effectiveJoint2D(f, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSideSq), thresholds)?.pointPx
            val h2Deg = if (cameraViewAngle != CameraViewAngle.FRONT_REAR && s2 != null && h2 != null && k2 != null) angle2DPx(s2, h2, k2) else null
            val k2Deg = if (cameraViewAngle != CameraViewAngle.FRONT_REAR && h2 != null && k2 != null && a2 != null) angle2DPx(h2, k2, a2) else null
            var hEff = if (h3 != null && h2Deg != null && h3 >= 145.0) maxOf(h3, h2Deg) else (h3 ?: h2Deg)
            val kEff = if (k3 != null && k2Deg != null && k3 >= 145.0) maxOf(k3, k2Deg) else (k3 ?: k2Deg)
            // On SSB or oblique views, the cambered neck pad + oblique projection foreshortens shoulder-hip-knee by ~10-14 deg
            // even at full standing height; verify full standing hip height + locked knees (>= 168 deg) before flagging SQ-6.
            if ((variant.isSsb || cameraViewAngle == CameraViewAngle.OBLIQUE) &&
                hEff != null && kEff != null && kEff >= 168.0 &&
                setupRefHipY != null && h2 != null && scalePxPerCm > 0.1 &&
                (h2.y - setupRefHipY) <= 3.5 * scalePxPerCm
            ) {
                hEff = maxOf(hEff, thresholds.sq6MinLockoutAngleDeg)
            }
            if (hEff != null && kEff != null) minOf(hEff, kEff) else null
        }
        if (!thresholds.phoneMeasuresSquatLockout) {
            // SQ-6 / CUE-7 (M_CUE2): phone lockout is not measured by default; still preserve the occlusion signal
            // for CUE-7 when hips/knees were unseen at lockout.
            notEval += SquatLockoutNotMeasured.ENTRY
            if (topMinAngles.isEmpty()) {
                notEval += NotEvaluatedReason("SQ-6", "occlusion")
            }
        } else if (topMinAngles.isEmpty()) {
            notEval += NotEvaluatedReason("SQ-6", "occlusion")
        } else {
            val maxTopAngle = topMinAngles.max()
            if (maxTopAngle < thresholds.sq6MinLockoutAngleDeg) {
                faults += DetectedFault(
                    faultId = "SQ-6",
                    severity = 1,
                    confidence = 0.85,
                    phase = RepPhase.LOCKOUT,
                    startFrameIndex = topWindow.first().frameIndex,
                    endFrameIndex = topWindow.last().frameIndex,
                    startTimestampMs = topWindow.first().timestampMs,
                    endTimestampMs = topWindow.last().timestampMs,
                    measuredValue = maxTopAngle,
                    thresholdUsed = thresholds.sq6MinLockoutAngleDeg
                )
            }
        }

        // Camera-angle routing (CUE-7 & PRD Section 0 #4):
        // - In FRONT_REAR view: disable sagittal-only checks (SQ-2, SQ-3, SQ-4, SQ-7) and evaluate true 2D frontal
        //   knee valgus (SQ-8) and lateral left/right hip shift (SQ-11).
        // - In OBLIQUE view: disable sagittal-only and frontal-only landmark checks (Gemini evaluates visually).
        // - In SIDE view: evaluate sagittal checks (SQ-2, SQ-3, SQ-4, SQ-7) and NEVER guess SQ-8/SQ-11 from landmarks.
        if (cameraViewAngle == CameraViewAngle.FRONT_REAR) {
            if (!thresholds.phoneMeasuresSquatHeels) {
                notEval += SquatHeelsNotMeasured.ENTRY
                listOf("SQ-2", "SQ-3", "SQ-7").forEach { id ->
                    notEval += NotEvaluatedReason(id, "front_rear_view")
                }
            } else {
                listOf("SQ-2", "SQ-3", "SQ-4", "SQ-7").forEach { id ->
                    notEval += NotEvaluatedReason(id, "front_rear_view")
                }
            }
            evaluateFrontViewSquatChecks(
                rep = rep,
                bottomTs = bottomTs,
                concentricStartMs = ts.concentricStartMs,
                scalePxPerCm = scalePxPerCm,
                thresholds = thresholds,
                faults = faults,
                notEval = notEval
            )
            return
        }

        if (cameraViewAngle == CameraViewAngle.OBLIQUE) {
            if (!thresholds.phoneMeasuresSquatHeels) {
                notEval += SquatHeelsNotMeasured.ENTRY
                listOf("SQ-2", "SQ-3", "SQ-7").forEach { id ->
                    notEval += NotEvaluatedReason(id, "oblique_view")
                }
            } else {
                listOf("SQ-2", "SQ-3", "SQ-4", "SQ-7").forEach { id ->
                    notEval += NotEvaluatedReason(id, "oblique_view")
                }
            }
            return
        }

        // === SIDE VIEW SAGITTAL CHECKS (SQ-2, SQ-3, SQ-4, SQ-7) ===

        // SQ-2: Hips shoot up out of the hole ("good-morning squat" / rocking off the box, concentric first 50%)
        val concFrames = rep.frames.filter { it.timestampMs in ts.concentricStartMs..ts.lockoutMs }.ifEmpty { rep.frames }
        val firstHalfConc = concFrames.take(maxOf(2, concFrames.size / 2))
        if (firstHalfConc.size >= 2) {
            val startF = firstHalfConc.first()
            val midF = firstHalfConc.last()
            val riseRatio = Geometry.hipShoulderRiseRatio(startF, midF, nearSide, thresholds)
            val winSize = minOf(3, firstHalfConc.size / 2)
            val startWin = firstHalfConc.take(winSize)
            val midWin = firstHalfConc.takeLast(winSize)
            val startBackDeg = startWin.mapNotNull { Geometry.backAngle(it, nearSide, thresholds)?.degrees }
                .takeIf { it.isNotEmpty() }?.let(::median)
            val midBackMedDeg = midWin.mapNotNull { Geometry.backAngle(it, nearSide, thresholds)?.degrees }
                .takeIf { it.isNotEmpty() }?.let(::median)
            val midIncDeg = midWin.mapNotNull { Geometry.trunkInclination(it, nearSide, thresholds)?.degrees }
                .takeIf { it.isNotEmpty() }?.let(::median)
            // M_SQ2: evaluate continuous 3-frame median back-angle drop (requiring non-negative forward lean at mid)
            // rather than single-frame signed trunkInclination endpoints.
            val incIncrease = if (startBackDeg != null && midBackMedDeg != null) {
                if (midIncDeg != null && midIncDeg < 0.0) 0.0 else startBackDeg - midBackMedDeg
            } else {
                null
            }

            // BASE-2: If a personal baseline exists for this squat variant, also check excess forward torso collapse
            val baselineBackMinDeg = if (baseline != null && baseline.liftType == LiftType.BACK_SQUAT &&
                (baseline.variant == null || baseline.variant == variant)
            ) {
                baseline.startBackAngleDeg - thresholds.sqBaselineBackAngleDeltaDeg - 38.0
            } else {
                null
            }
            val midBackDeg = Geometry.backAngle(midF, nearSide, thresholds)?.degrees

            if (riseRatio == null && incIncrease == null) {
                notEval += NotEvaluatedReason("SQ-2", "occlusion")
            } else if (riseRatio != null && riseRatio > thresholds.sq2MaxHipShoulderRiseRatio) {
                faults += DetectedFault(
                    faultId = "SQ-2",
                    severity = 3,
                    confidence = 0.88,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = startF.frameIndex,
                    endFrameIndex = midF.frameIndex,
                    startTimestampMs = startF.timestampMs,
                    endTimestampMs = midF.timestampMs,
                    measuredValue = riseRatio,
                    thresholdUsed = thresholds.sq2MaxHipShoulderRiseRatio,
                    momentTimestampMs = midF.timestampMs,
                    metricUnit = "ratio"
                )
            } else if (incIncrease != null && incIncrease > thresholds.sq2MaxTrunkInclinationIncreaseDeg) {
                faults += DetectedFault(
                    faultId = "SQ-2",
                    severity = 3,
                    confidence = 0.88,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = startF.frameIndex,
                    endFrameIndex = midF.frameIndex,
                    startTimestampMs = startF.timestampMs,
                    endTimestampMs = midF.timestampMs,
                    measuredValue = incIncrease,
                    thresholdUsed = thresholds.sq2MaxTrunkInclinationIncreaseDeg,
                    momentTimestampMs = midF.timestampMs,
                    metricUnit = "deg"
                )
            } else if (baselineBackMinDeg != null && midBackDeg != null && midBackDeg < baselineBackMinDeg) {
                faults += DetectedFault(
                    faultId = "SQ-2",
                    severity = 3,
                    confidence = 0.85,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = startF.frameIndex,
                    endFrameIndex = midF.frameIndex,
                    startTimestampMs = startF.timestampMs,
                    endTimestampMs = midF.timestampMs,
                    measuredValue = midBackDeg,
                    thresholdUsed = baselineBackMinDeg,
                    momentTimestampMs = midF.timestampMs,
                    metricUnit = "deg"
                )
            }
        } else {
            notEval += NotEvaluatedReason("SQ-2", "occlusion")
        }

        // SQ-3: Load center drifts forward of midfoot (> 5 cm forward; occlusion-hardened trajectory for POSE-6/POSE-13)
        // M_SQ2 (FRM-9 / POSE-6 / CUE-7): suppress sagittal midfoot/bar-path checks when both heels are visibly
        // separated horizontally (oblique view passing FramingEvaluator's 0.30 shoulder floor) or when the planted
        // near midfoot slides excessively within a single rep.
        val nearHeelIdx = SideLandmarkIndices.heel(nearSide)
        val nearToeIdx = SideLandmarkIndices.footIndex(nearSide)
        val isObliqueHeelStance = setObliqueHeelStance
            ?: hasObliqueHeelSeparation(rep.frames, nearSide, scalePxPerCm, thresholds)

        val nearMidfootXsCm = if (scalePxPerCm > 0.0 && thresholds.sq3MaxNearFootDriftCm > 0.0) {
            rep.frames.mapNotNull { f ->
                val nh = f.imageLandmark(nearHeelIdx)
                val nt = f.imageLandmark(nearToeIdx)
                if (nh.visibility >= thresholds.minLandmarkVisibility && nt.visibility >= thresholds.minLandmarkVisibility) {
                    0.5 * (nh.x + nt.x) * f.frameWidthPx / scalePxPerCm
                } else null
            }.sorted()
        } else {
            emptyList()
        }
        val nearFootSpanCm = when {
            nearMidfootXsCm.size < 2 -> 0.0
            nearMidfootXsCm.size < 5 -> nearMidfootXsCm.last() - nearMidfootXsCm.first()
            else -> nearMidfootXsCm[(0.95 * nearMidfootXsCm.lastIndex).toInt()] -
                nearMidfootXsCm[(0.05 * nearMidfootXsCm.lastIndex).toInt()]
        }
        val isNearFootUnstable = thresholds.sq3MaxNearFootDriftCm > 0.0 &&
            nearFootSpanCm > thresholds.sq3MaxNearFootDriftCm

        val cleanedTraj = Geometry.cleanSquatLoadTrajectory(rep.frames, nearSide, variant, scalePxPerCm, thresholds)
        val toeSignSq = Geometry.toeDirectionSign(rep.frames.first(), nearSide, thresholds)
        if (isObliqueHeelStance) {
            notEval += NotEvaluatedReason("SQ-3", "oblique_view")
        } else if (isNearFootUnstable) {
            notEval += NotEvaluatedReason("SQ-3", "foot_tracking_unstable")
        } else {
            val midfootXsCm = cleanedTraj.samples.mapNotNull { sample ->
                val mf = Geometry.midfoot(sample.frame, nearSide, scalePxPerCm, profileHeightCm, thresholds)
                    ?: return@mapNotNull null
                mf.pointPx.x / scalePxPerCm
            }
            val anchorMidfootXCm = midfootXsCm.takeIf { it.isNotEmpty() }?.let(::median)
            val rawBarOffsets = if (anchorMidfootXCm != null) {
                cleanedTraj.samples.map { sample -> (sample.absXCm - anchorMidfootXCm) * toeSignSq }
            } else {
                emptyList()
            }
            val barOffsets = rollingMedian3(rawBarOffsets)
            if (barOffsets.isEmpty()) {
                notEval += NotEvaluatedReason("SQ-3", "occlusion")
            } else {
                val maxForward = barOffsets.max()
                if (maxForward > thresholds.sq3MaxBarForwardDriftCm) {
                    faults += DetectedFault(
                        faultId = "SQ-3",
                        severity = 2,
                        confidence = 0.85,
                        phase = RepPhase.CONCENTRIC,
                        startFrameIndex = rep.frames.first().frameIndex,
                        endFrameIndex = rep.frames.last().frameIndex,
                        startTimestampMs = rep.frames.first().timestampMs,
                        endTimestampMs = rep.frames.last().timestampMs,
                        measuredValue = maxForward,
                        thresholdUsed = thresholds.sq3MaxBarForwardDriftCm
                    )
                }
            }
        }

        // SQ-4: Heels rising (near heel y rises relative to foot-index y > 2 cm; high-visibility median at bottom)
        val footVisMin = maxOf(thresholds.minLandmarkVisibility, 0.72)
        val startHeelToeDiffPx = rep.frames.take(6).mapNotNull { f ->
            val heel = f.imageLandmark(SideLandmarkIndices.heel(nearSide))
            val toe = f.imageLandmark(SideLandmarkIndices.footIndex(nearSide))
            if (heel.visibility >= footVisMin && toe.visibility >= footVisMin) {
                toe.toPixelY(f.frameHeightPx) - heel.toPixelY(f.frameHeightPx)
            } else null
        }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
        val heelRisesCm = bottomWindow.mapNotNull { f ->
            val heel = f.imageLandmark(SideLandmarkIndices.heel(nearSide))
            val toe = f.imageLandmark(SideLandmarkIndices.footIndex(nearSide))
            if (heel.visibility >= footVisMin && toe.visibility >= footVisMin && startHeelToeDiffPx != null) {
                val currentDiffPx = toe.toPixelY(f.frameHeightPx) - heel.toPixelY(f.frameHeightPx)
                (currentDiffPx - startHeelToeDiffPx) / scalePxPerCm
            } else null
        }.sorted()
        if (!thresholds.phoneMeasuresSquatHeels) {
            // SQ-4 / CUE-7 (M_CUE2): phone heel lift is not measured by default; preserve occlusion signal for CUE-7.
            notEval += SquatHeelsNotMeasured.ENTRY
            if (heelRisesCm.isEmpty()) {
                notEval += NotEvaluatedReason("SQ-4", "occlusion")
            }
        } else if (heelRisesCm.isEmpty()) {
            notEval += NotEvaluatedReason("SQ-4", "occlusion")
        } else {
            val medianRiseCm = heelRisesCm[heelRisesCm.size / 2]
            if (medianRiseCm > thresholds.sq4MaxHeelRiseCm) {
                faults += DetectedFault(
                    faultId = "SQ-4",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.BOTTOM,
                    startFrameIndex = bottomWindow.first().frameIndex,
                    endFrameIndex = bottomWindow.last().frameIndex,
                    startTimestampMs = bottomWindow.first().timestampMs,
                    endTimestampMs = bottomWindow.last().timestampMs,
                    measuredValue = medianRiseCm,
                    thresholdUsed = thresholds.sq4MaxHeelRiseCm
                )
            }
        }

        // SQ-7: Load-path straightness (informational, flagged if > 6 cm from start vertical line; occlusion-hardened)
        if (isObliqueHeelStance) {
            notEval += NotEvaluatedReason("SQ-7", "oblique_view")
        } else if (cleanedTraj.samples.isEmpty()) {
            notEval += NotEvaluatedReason("SQ-7", "occlusion")
        } else {
            val rawDevs = cleanedTraj.samples.map { abs(it.absXCm - it.refStartXCm) }
            val maxDeviationCm = rollingMedian3(rawDevs).maxOrNull() ?: 0.0
            if (maxDeviationCm > thresholds.sq7BarPathDeviationFlagCm) {
                faults += DetectedFault(
                    faultId = "SQ-7",
                    severity = 0,
                    confidence = 0.85,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = rep.frames.first().frameIndex,
                    endFrameIndex = rep.frames.last().frameIndex,
                    startTimestampMs = rep.frames.first().timestampMs,
                    endTimestampMs = rep.frames.last().timestampMs,
                    measuredValue = maxDeviationCm,
                    thresholdUsed = thresholds.sq7BarPathDeviationFlagCm
                )
            }
        }
    }

    private fun evaluateFrontViewSquatChecks(
        rep: SegmentedRep,
        bottomTs: Long,
        concentricStartMs: Long,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig,
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val topWindow = rep.frames.take(5).ifEmpty { rep.frames }
        val bottomAscentWindow = rep.frames.filter {
            it.timestampMs in (bottomTs - 120L)..(concentricStartMs + 400L)
        }.ifEmpty { rep.frames }

        // 1. SQ-8 (2D Frontal Knee Valgus / Knees Caving Inward)
        val topRatio = topWindow.mapNotNull { Geometry.frontKneeToAnkleWidthRatio(it, thresholds) }.average()
            .takeIf { !it.isNaN() }
        val minBottomRatio = bottomAscentWindow.mapNotNull { Geometry.frontKneeToAnkleWidthRatio(it, thresholds) }
            .minOrNull()
        val maxCollapseCm = bottomAscentWindow.mapNotNull {
            Geometry.frontKneeMedialCollapseCm(it, scalePxPerCm, thresholds)
        }.maxOrNull()

        if (topRatio == null || minBottomRatio == null || maxCollapseCm == null) {
            notEval += NotEvaluatedReason("SQ-8", "occlusion")
        } else {
            val ratioDrop = topRatio - minBottomRatio
            if (ratioDrop > thresholds.sq8FrontKneeValgusDropRatio && maxCollapseCm > 2.0) {
                faults += DetectedFault(
                    faultId = "SQ-8",
                    severity = 3,
                    confidence = 0.87,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = bottomAscentWindow.first().frameIndex,
                    endFrameIndex = bottomAscentWindow.last().frameIndex,
                    startTimestampMs = bottomAscentWindow.first().timestampMs,
                    endTimestampMs = bottomAscentWindow.last().timestampMs,
                    measuredValue = ratioDrop,
                    thresholdUsed = thresholds.sq8FrontKneeValgusDropRatio
                )
            }
        }

        // 2. SQ-11 (2D Frontal Lateral Hip Shift Left or Right) — off by default (M_CUE3 / ADR 19)
        if (!thresholds.phoneMeasuresSquatHipShift) {
            notEval += SquatHipShiftNotMeasured.ENTRY
            return
        }
        val baseStandingShiftCm = topWindow.mapNotNull {
            Geometry.frontLateralHipShiftCm(it, scalePxPerCm, thresholds)
        }.average().takeIf { !it.isNaN() } ?: 0.0
        val signedShiftsCm = bottomAscentWindow.mapNotNull {
            Geometry.frontLateralHipShiftCm(it, scalePxPerCm, thresholds)?.minus(baseStandingShiftCm)
        }
        if (signedShiftsCm.isEmpty()) {
            notEval += NotEvaluatedReason("SQ-11", "occlusion")
        } else {
            val peakSignedShiftCm = signedShiftsCm.maxBy { abs(it) }
            if (abs(peakSignedShiftCm) > thresholds.sq11MaxLateralHipShiftCm) {
                faults += DetectedFault(
                    faultId = "SQ-11",
                    severity = 2,
                    confidence = 0.86,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = bottomAscentWindow.first().frameIndex,
                    endFrameIndex = bottomAscentWindow.last().frameIndex,
                    startTimestampMs = bottomAscentWindow.first().timestampMs,
                    endTimestampMs = bottomAscentWindow.last().timestampMs,
                    measuredValue = peakSignedShiftCm,
                    thresholdUsed = thresholds.sq11MaxLateralHipShiftCm
                )
            }
        }
    }

    private fun evaluateBenchSetup(
        setupFrames: List<PoseFrame>,
        nearSide: BodySide,
        thresholds: ThresholdConfig,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE
    ): Pair<List<DetectedFault>, List<NotEvaluatedReason>> {
        if (cameraViewAngle == CameraViewAngle.FRONT_REAR) {
            return emptyList<DetectedFault>() to listOf(
                NotEvaluatedReason("BP-6", "camera_angle_not_sagittal")
            )
        }
        val faults = mutableListOf<DetectedFault>()
        val notEval = mutableListOf<NotEvaluatedReason>()
        val window = setupFrames.takeLast(12).ifEmpty { setupFrames }
        val wristExts = window.mapNotNull { Geometry.wristExtension(it, nearSide, thresholds)?.degrees }
        if (wristExts.isEmpty()) {
            notEval += NotEvaluatedReason("BP-6", "occlusion")
        } else {
            val peakExt = rollingMedian3Peak(wristExts)
            if (peakExt > thresholds.bp6MaxWristExtensionDeg) {
                faults += DetectedFault(
                    faultId = "BP-6",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.SETUP,
                    startFrameIndex = window.first().frameIndex,
                    endFrameIndex = window.last().frameIndex,
                    startTimestampMs = window.first().timestampMs,
                    endTimestampMs = window.last().timestampMs,
                    measuredValue = peakExt,
                    thresholdUsed = thresholds.bp6MaxWristExtensionDeg
                )
            }
        }
        return faults to notEval
    }

    private fun evaluateBenchRep(
        rep: SegmentedRep,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig,
        variant: LiftVariant,
        cameraViewAngle: CameraViewAngle,
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val ts = rep.phaseTimestamps
        val touchTs = ts.bottomMs ?: ts.midPointMs
        val touchWindow = rep.frames.filter { abs(it.timestampMs - touchTs) <= 120L }
            .ifEmpty { rep.frames }
        val concFrames = rep.frames.filter { it.timestampMs in ts.concentricStartMs..ts.lockoutMs }
            .ifEmpty { rep.frames }
        val lockoutWindow = rep.frames.filter { abs(it.timestampMs - ts.lockoutMs) <= 120L }
            .ifEmpty { rep.frames.takeLast(5) }
            .ifEmpty { rep.frames }
        val farSide = nearSide.opposite()

        // BP-5: Bouncing off chest (dwell < 80 ms AND high reversal accel) OR blown competition pause on PAUSED_BENCH
        val dwellMs = rep.bottomDwellSec * 1000.0
        val peakReversalAccelCmPerS2 = Geometry.benchTouchReversalAccelCmPerS2(
            repFrames = rep.frames,
            touchTimestampMs = touchTs,
            nearSide = nearSide,
            scalePxPerCm = scalePxPerCm,
            thresholds = thresholds
        )
        val bounceTriggered = if (variant.isPausedBench) {
            dwellMs < thresholds.bpPausedBenchMinDwellMs
        } else {
            dwellMs < thresholds.bp5MinTouchDwellMs && peakReversalAccelCmPerS2 > thresholds.bp5MaxReversalAccelCmPerS2
        }
        if (bounceTriggered) {
            val dwellThreshold = if (variant.isPausedBench) thresholds.bpPausedBenchMinDwellMs else thresholds.bp5MinTouchDwellMs
            faults += DetectedFault(
                faultId = "BP-5",
                severity = 2,
                confidence = 0.84,
                phase = RepPhase.TOUCH,
                startFrameIndex = touchWindow.first().frameIndex,
                endFrameIndex = touchWindow.last().frameIndex,
                startTimestampMs = touchWindow.first().timestampMs,
                endTimestampMs = touchWindow.last().timestampMs,
                measuredValue = dwellMs,
                thresholdUsed = dwellThreshold
            )
        }

        if (cameraViewAngle == CameraViewAngle.FRONT_REAR) {
            notEval += NotEvaluatedReason("BP-1", "camera_angle_not_sagittal")
            notEval += NotEvaluatedReason("BP-2", "camera_angle_not_sagittal")
            notEval += NotEvaluatedReason("BP-3", "camera_angle_not_sagittal")
            notEval += NotEvaluatedReason("BP-4", "camera_angle_not_sagittal")
            notEval += NotEvaluatedReason("BP-6", "camera_angle_not_sagittal")

            // BP-7: Soft lockout (< 165 deg elbow)
            val frontLockoutElbows = lockoutWindow.mapNotNull { f ->
                val nearDeg = Geometry.elbowAngle(f, nearSide, thresholds)?.degrees
                val farDeg = Geometry.elbowAngle(f, farSide, thresholds)?.degrees
                when {
                    nearDeg != null && farDeg != null -> minOf(nearDeg, farDeg)
                    nearDeg != null -> nearDeg
                    else -> farDeg
                }
            }
            if (frontLockoutElbows.isEmpty()) {
                notEval += NotEvaluatedReason("BP-7", "occlusion")
            } else {
                val maxElbow = frontLockoutElbows.max()
                if (maxElbow < thresholds.bp7MinLockoutElbowAngleDeg) {
                    faults += DetectedFault(
                        faultId = "BP-7",
                        severity = 1,
                        confidence = 0.85,
                        phase = RepPhase.LOCKOUT,
                        startFrameIndex = lockoutWindow.first().frameIndex,
                        endFrameIndex = lockoutWindow.last().frameIndex,
                        startTimestampMs = lockoutWindow.first().timestampMs,
                        endTimestampMs = lockoutWindow.last().timestampMs,
                        measuredValue = maxElbow,
                        thresholdUsed = thresholds.bp7MinLockoutElbowAngleDeg
                    )
                }
            }

            // BP-8: Bilateral bar tilt / uneven lockout asymmetry in head/foot view
            val upperPressWindow = (concFrames.drop(concFrames.size / 2) + lockoutWindow).distinctBy { it.frameIndex }
                .ifEmpty { lockoutWindow }
            val tiltsCm = upperPressWindow.mapNotNull { f ->
                Geometry.frontPressBarTiltCm(f, scalePxPerCm, thresholds)
            }
            if (tiltsCm.isEmpty()) {
                notEval += NotEvaluatedReason("BP-8", "occlusion")
            } else {
                val peakSignedTiltCm = rollingSignedMedian3Peak(tiltsCm)
                if (abs(peakSignedTiltCm) > thresholds.bp8FrontBarTiltMaxCm) {
                    faults += DetectedFault(
                        faultId = "BP-8",
                        severity = 2,
                        confidence = 0.85,
                        phase = RepPhase.LOCKOUT,
                        startFrameIndex = upperPressWindow.first().frameIndex,
                        endFrameIndex = upperPressWindow.last().frameIndex,
                        startTimestampMs = upperPressWindow.first().timestampMs,
                        endTimestampMs = upperPressWindow.last().timestampMs,
                        measuredValue = peakSignedTiltCm,
                        thresholdUsed = thresholds.bp8FrontBarTiltMaxCm
                    )
                }
            }
            return
        }

        // BP-1: Touch point too high (< 3 cm caudal of shoulder along torso axis on flat bench; < -1.5 cm on incline)
        val caudalOffsetsCm = touchWindow.mapNotNull { f ->
            Geometry.benchCaudalOffsetFromShoulderCm(f, nearSide, scalePxPerCm, thresholds)
        }
        if (caudalOffsetsCm.isEmpty()) {
            notEval += NotEvaluatedReason("BP-1", "occlusion")
        } else {
            val medCaudalCm = median(caudalOffsetsCm)
            val minCaudalCm = if (variant.isInclineBench) -1.5 else thresholds.bp1MinCaudalTouchCm
            if (medCaudalCm < minCaudalCm) {
                faults += DetectedFault(
                    faultId = "BP-1",
                    severity = 3,
                    confidence = 0.85,
                    phase = RepPhase.TOUCH,
                    startFrameIndex = touchWindow.first().frameIndex,
                    endFrameIndex = touchWindow.last().frameIndex,
                    startTimestampMs = touchWindow.first().timestampMs,
                    endTimestampMs = touchWindow.last().timestampMs,
                    measuredValue = medCaudalCm,
                    thresholdUsed = minCaudalCm
                )
            }
        }

        // BP-2: Forearm not vertical at touch (> 15 deg from vertical)
        val forearmAngles = touchWindow.mapNotNull { Geometry.forearmVerticality(it, nearSide, thresholds)?.degrees }
        if (forearmAngles.isEmpty()) {
            notEval += NotEvaluatedReason("BP-2", "occlusion")
        } else {
            val medForearmDeg = median(forearmAngles)
            if (medForearmDeg > thresholds.bp2MaxForearmAngleFromVerticalDeg) {
                faults += DetectedFault(
                    faultId = "BP-2",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.TOUCH,
                    startFrameIndex = touchWindow.first().frameIndex,
                    endFrameIndex = touchWindow.last().frameIndex,
                    startTimestampMs = touchWindow.first().timestampMs,
                    endTimestampMs = touchWindow.last().timestampMs,
                    measuredValue = medForearmDeg,
                    thresholdUsed = thresholds.bp2MaxForearmAngleFromVerticalDeg
                )
            }
        }

        // BP-3: No J-curve (< 3 cm cranial travel from touch to lockout; exempted on incline bench where vertical path is expected)
        if (!variant.isInclineBench) {
            val lockoutCaudalOffsets = lockoutWindow.mapNotNull { f ->
                Geometry.benchCaudalOffsetFromShoulderCm(f, nearSide, scalePxPerCm, thresholds)
            }
            if (caudalOffsetsCm.isNotEmpty() && lockoutCaudalOffsets.isNotEmpty()) {
                val touchCaudalCm = median(caudalOffsetsCm)
                val lockCaudalCm = median(lockoutCaudalOffsets)
                val cranialTravelCm = touchCaudalCm - lockCaudalCm
                if (cranialTravelCm < thresholds.bp3MinCranialTravelCm) {
                    faults += DetectedFault(
                        faultId = "BP-3",
                        severity = 1,
                        confidence = 0.80,
                        phase = RepPhase.CONCENTRIC,
                        startFrameIndex = touchWindow.first().frameIndex,
                        endFrameIndex = lockoutWindow.last().frameIndex,
                        startTimestampMs = touchWindow.first().timestampMs,
                        endTimestampMs = lockoutWindow.last().timestampMs,
                        measuredValue = cranialTravelCm,
                        thresholdUsed = thresholds.bp3MinCranialTravelCm
                    )
                }
            } else {
                notEval += NotEvaluatedReason("BP-3", "occlusion")
            }
        }

        // BP-4: Hips lifting off the bench (> 3 cm sustained rise during concentric relative to touch)
        val touchHipYs = touchWindow.mapNotNull {
            Geometry.effectiveJoint2D(it, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx?.y
        }
        if (thresholds.bp4HipRiseCheckEnabled < 0.5) {
            // Owner decision 2026-11-22: the check is off (CUE-7); see bp4HipRiseCheckEnabled.
            notEval += NotEvaluatedReason("BP-4", "check_switched_off")
        } else if (touchHipYs.isEmpty()) {
            notEval += NotEvaluatedReason("BP-4", "occlusion")
        } else {
            val touchHipY = median(touchHipYs)
            val hipRisesCm = concFrames.mapNotNull { f ->
                Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
                    ?.let { (touchHipY - it.pointPx.y) / scalePxPerCm }
            }
            if (hipRisesCm.isNotEmpty()) {
                val peakHipRiseCm = rollingMedian3Peak(hipRisesCm)
                if (peakHipRiseCm > thresholds.bp4MaxHipRiseCm) {
                    faults += DetectedFault(
                        faultId = "BP-4",
                        severity = 3,
                        confidence = 0.88,
                        phase = RepPhase.CONCENTRIC,
                        startFrameIndex = concFrames.first().frameIndex,
                        endFrameIndex = concFrames.last().frameIndex,
                        startTimestampMs = concFrames.first().timestampMs,
                        endTimestampMs = concFrames.last().timestampMs,
                        measuredValue = peakHipRiseCm,
                        thresholdUsed = thresholds.bp4MaxHipRiseCm
                    )
                }
            }
        }

        // BP-6: Wrist extension (> 30 deg sustained over rolling window so 1-frame plate occlusion glitches never false-fire)
        val wristExts = rep.frames.mapNotNull { Geometry.wristExtension(it, nearSide, thresholds)?.degrees }
        if (wristExts.isEmpty()) {
            notEval += NotEvaluatedReason("BP-6", "occlusion")
        } else {
            val peakWristExt = rollingMedian3Peak(wristExts)
            if (peakWristExt > thresholds.bp6MaxWristExtensionDeg) {
                faults += DetectedFault(
                    faultId = "BP-6",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = rep.frames.first().frameIndex,
                    endFrameIndex = rep.frames.last().frameIndex,
                    startTimestampMs = rep.frames.first().timestampMs,
                    endTimestampMs = rep.frames.last().timestampMs,
                    measuredValue = peakWristExt,
                    thresholdUsed = thresholds.bp6MaxWristExtensionDeg
                )
            }
        }

        // BP-7: Soft lockout (< 165 deg elbow)
        val topElbows = lockoutWindow.mapNotNull { Geometry.elbowAngle(it, nearSide, thresholds)?.degrees }
        if (topElbows.isEmpty()) {
            notEval += NotEvaluatedReason("BP-7", "occlusion")
        } else {
            val maxElbow = topElbows.max()
            if (maxElbow < thresholds.bp7MinLockoutElbowAngleDeg) {
                faults += DetectedFault(
                    faultId = "BP-7",
                    severity = 1,
                    confidence = 0.85,
                    phase = RepPhase.LOCKOUT,
                    startFrameIndex = lockoutWindow.first().frameIndex,
                    endFrameIndex = lockoutWindow.last().frameIndex,
                    startTimestampMs = lockoutWindow.first().timestampMs,
                    endTimestampMs = lockoutWindow.last().timestampMs,
                    measuredValue = maxElbow,
                    thresholdUsed = thresholds.bp7MinLockoutElbowAngleDeg
                )
            }
        }
    }

    private fun evaluateOverheadPressSetup(
        setupFrames: List<PoseFrame>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        thresholds: ThresholdConfig,
        cameraViewAngle: CameraViewAngle = CameraViewAngle.SIDE
    ): Pair<List<DetectedFault>, List<NotEvaluatedReason>> {
        if (cameraViewAngle == CameraViewAngle.FRONT_REAR) {
            return emptyList<DetectedFault>() to listOf(
                NotEvaluatedReason("OP-4", "camera_angle_not_sagittal"),
                NotEvaluatedReason("OP-6", "camera_angle_not_sagittal")
            )
        }
        val faults = mutableListOf<DetectedFault>()
        val notEval = mutableListOf<NotEvaluatedReason>()
        val candidateWindow = setupFrames.takeLast(15).ifEmpty { setupFrames }
        val rackHeights = candidateWindow.mapNotNull { f ->
            val bp = Geometry.barProxy(f, nearSide, thresholds) ?: return@mapNotNull null
            f to ((f.frameHeightPx - bp.pointPx.y) / scalePxPerCm)
        }
        val window = if (rackHeights.isNotEmpty()) {
            val minRackH = rackHeights.minOf { it.second }
            rackHeights.filter { it.second <= minRackH + 2.5 }.map { it.first }.ifEmpty { candidateWindow.take(3) }
        } else {
            candidateWindow
        }
        val farSide = nearSide.opposite()
        val firstF = window.first()
        val lastF = window.last()

        // OP-4: Elbows behind the bar at start (elbow x caudal/behind wrist x along body axis)
        val elbowAheadCmList = window.mapNotNull { f ->
            val elbow = Geometry.effectiveJoint2D(f, SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.elbow(farSide), thresholds) ?: return@mapNotNull null
            val wrist = Geometry.effectiveJoint2D(f, SideLandmarkIndices.wrist(nearSide), SideLandmarkIndices.wrist(farSide), thresholds) ?: return@mapNotNull null
            val toeSign = Geometry.toeDirectionSign(f, nearSide, thresholds)
            ((elbow.pointPx.x - wrist.pointPx.x) * toeSign) / scalePxPerCm
        }
        if (elbowAheadCmList.isEmpty()) {
            notEval += NotEvaluatedReason("OP-4", "occlusion")
        } else {
            val medElbowAhead = median(elbowAheadCmList)
            if (medElbowAhead < thresholds.op4MinElbowAheadOfWristCm) {
                faults += DetectedFault(
                    faultId = "OP-4",
                    severity = 1,
                    confidence = 0.85,
                    phase = RepPhase.SETUP,
                    startFrameIndex = firstF.frameIndex,
                    endFrameIndex = lastF.frameIndex,
                    startTimestampMs = firstF.timestampMs,
                    endTimestampMs = lastF.timestampMs,
                    measuredValue = medElbowAhead,
                    thresholdUsed = thresholds.op4MinElbowAheadOfWristCm
                )
            }
        }

        // OP-6: Rack position drifted forward (horizontal distance bar-proxy <-> shoulder > 8 cm forward)
        val rackForwardList = window.mapNotNull { f ->
            val offset = Geometry.shoulderToBarOffsetCm(f, nearSide, scalePxPerCm, thresholds)
            offset?.let { -it } // positive when bar is ahead of shoulder
        }
        if (rackForwardList.isEmpty()) {
            notEval += NotEvaluatedReason("OP-6", "occlusion")
        } else {
            val medRackForward = median(rackForwardList)
            if (medRackForward > thresholds.op6MaxRackForwardCm) {
                faults += DetectedFault(
                    faultId = "OP-6",
                    severity = 1,
                    confidence = 0.85,
                    phase = RepPhase.SETUP,
                    startFrameIndex = firstF.frameIndex,
                    endFrameIndex = lastF.frameIndex,
                    startTimestampMs = firstF.timestampMs,
                    endTimestampMs = lastF.timestampMs,
                    measuredValue = medRackForward,
                    thresholdUsed = thresholds.op6MaxRackForwardCm
                )
            }
        }

        return faults to notEval
    }

    private fun evaluateOverheadPressRep(
        rep: SegmentedRep,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        baseline: PersonalBaseline?,
        thresholds: ThresholdConfig,
        variant: LiftVariant,
        cameraViewAngle: CameraViewAngle,
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val ts = rep.phaseTimestamps
        val concFrames = rep.frames.filter { it.timestampMs in ts.concentricStartMs..ts.lockoutMs }.ifEmpty { rep.frames }
        val lockoutWindow = rep.frames.filter { it.timestampMs in ts.lockoutMs..ts.eccentricStartMs }
            .ifEmpty { concFrames.takeLast(4) }

        if (cameraViewAngle == CameraViewAngle.FRONT_REAR) {
            notEval += NotEvaluatedReason("OP-1", "camera_angle_not_sagittal")
            notEval += NotEvaluatedReason("OP-2", "camera_angle_not_sagittal")
            notEval += NotEvaluatedReason("OP-4", "camera_angle_not_sagittal")
            notEval += NotEvaluatedReason("OP-6", "camera_angle_not_sagittal")
            if (variant != LiftVariant.PUSH_PRESS) {
                notEval += NotEvaluatedReason("OP-5", "camera_angle_not_sagittal")
            }

            // OP-3: Soft elbow extension at lockout (evaluable in front/rear view)
            val lockoutElbows = lockoutWindow.mapNotNull { f ->
                val nearDeg = Geometry.elbowAngle(f, nearSide, thresholds)?.degrees
                val farDeg = Geometry.elbowAngle(f, nearSide.opposite(), thresholds)?.degrees
                when {
                    nearDeg != null && farDeg != null -> minOf(nearDeg, farDeg)
                    nearDeg != null -> nearDeg
                    else -> farDeg
                }
            }
            if (lockoutElbows.isEmpty()) {
                notEval += NotEvaluatedReason("OP-3", "occlusion")
            } else {
                val maxElbow = lockoutElbows.max()
                if (maxElbow < thresholds.op3MinLockoutElbowAngleDeg) {
                    faults += DetectedFault(
                        faultId = "OP-3",
                        severity = 2,
                        confidence = 0.85,
                        phase = RepPhase.LOCKOUT,
                        startFrameIndex = lockoutWindow.first().frameIndex,
                        endFrameIndex = lockoutWindow.last().frameIndex,
                        startTimestampMs = lockoutWindow.first().timestampMs,
                        endTimestampMs = lockoutWindow.last().timestampMs,
                        measuredValue = maxElbow,
                        thresholdUsed = thresholds.op3MinLockoutElbowAngleDeg
                    )
                }
            }

            // OP-8: Bilateral bar tilt / uneven lockout asymmetry in front/rear view
            val upperPressWindow = (concFrames.drop(concFrames.size / 2) + lockoutWindow).distinctBy { it.frameIndex }
                .ifEmpty { lockoutWindow }
            val tiltsCm = upperPressWindow.mapNotNull { f ->
                Geometry.frontPressBarTiltCm(f, scalePxPerCm, thresholds)
            }
            if (tiltsCm.isEmpty()) {
                notEval += NotEvaluatedReason("OP-8", "occlusion")
            } else {
                val peakSignedTiltCm = rollingSignedMedian3Peak(tiltsCm)
                if (abs(peakSignedTiltCm) > thresholds.op8FrontBarTiltMaxCm) {
                    faults += DetectedFault(
                        faultId = "OP-8",
                        severity = 2,
                        confidence = 0.85,
                        phase = RepPhase.LOCKOUT,
                        startFrameIndex = upperPressWindow.first().frameIndex,
                        endFrameIndex = upperPressWindow.last().frameIndex,
                        startTimestampMs = upperPressWindow.first().timestampMs,
                        endTimestampMs = upperPressWindow.last().timestampMs,
                        measuredValue = peakSignedTiltCm,
                        thresholdUsed = thresholds.op8FrontBarTiltMaxCm
                    )
                }
            }
            return
        }

        val (setupFaults, setupNotEval) = evaluateOverheadPressSetup(
            rep.setupFrames.ifEmpty { rep.frames.take(3) },
            nearSide,
            scalePxPerCm,
            thresholds,
            cameraViewAngle
        )
        faults += setupFaults
        notEval += setupNotEval

        // OP-1: Excessive layback (trunk inclination behind vertical > 15 deg, or BASE-2 calibrated ceiling)
        val effectiveMaxLaybackDeg = if (baseline != null && baseline.liftType == LiftType.OVERHEAD_PRESS) {
            val baseRackInclinationDeg = (90.0 - baseline.startBackAngleDeg).coerceIn(0.0, 12.0)
            (baseRackInclinationDeg + thresholds.opBaselineLaybackDeltaDeg).coerceIn(9.5, 22.0)
        } else {
            thresholds.op1MaxLaybackDeg
        }
        val laybacks = concFrames.mapNotNull { f ->
            Geometry.trunkInclination(f, nearSide, thresholds)?.degrees?.let { -it }
        }
        if (laybacks.isEmpty()) {
            notEval += NotEvaluatedReason("OP-1", "occlusion")
        } else {
            val peakLayback = rollingMedian3Peak(laybacks)
            if (peakLayback > effectiveMaxLaybackDeg) {
                faults += DetectedFault(
                    faultId = "OP-1",
                    severity = 3,
                    confidence = 0.90,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = concFrames.first().frameIndex,
                    endFrameIndex = concFrames.last().frameIndex,
                    startTimestampMs = concFrames.first().timestampMs,
                    endTimestampMs = concFrames.last().timestampMs,
                    measuredValue = peakLayback,
                    thresholdUsed = effectiveMaxLaybackDeg,
                    momentTimestampMs = concFrames.minByOrNull {
                        Geometry.trunkInclination(it, nearSide, thresholds)?.degrees ?: Double.MAX_VALUE
                    }?.timestampMs,
                    metricUnit = "deg"
                )
            }
        }

        // OP-2: Bar drifts forward / loops around the face (> 8 cm forward in head-passage vertical band)
        val farSide = nearSide.opposite()
        val headPassageFrames = concFrames.filter { f ->
            val bar = Geometry.barProxy(f, nearSide, thresholds) ?: return@filter false
            val shoulder = Geometry.effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
                ?: return@filter false
            val barAboveShoulderCm = (shoulder.pointPx.y - bar.pointPx.y) / scalePxPerCm
            val nose = f.imageLandmark(LandmarkIndex.NOSE)
            val belowCrownCap = if (nose.visibility >= thresholds.minLandmarkVisibility) {
                val barAboveNoseCm = (nose.toPixelY(f.frameHeightPx) - bar.pointPx.y) / scalePxPerCm
                barAboveNoseCm <= 18.0
            } else {
                barAboveShoulderCm <= 32.0
            }
            barAboveShoulderCm >= 6.0 && belowCrownCap
        }
        val midRangeFrames = if (headPassageFrames.size >= 3) {
            headPassageFrames
        } else {
            concFrames.subList(concFrames.size / 4, maxOf(1, (concFrames.size * 3) / 4)).ifEmpty { concFrames }
        }
        val midOffsets = midRangeFrames.mapNotNull { f ->
            Geometry.barToMidfootOffsetCm(f, nearSide, scalePxPerCm, profileHeightCm, thresholds)
                ?: Geometry.shoulderToBarOffsetCm(f, nearSide, scalePxPerCm, thresholds)?.let { -it }
        }
        if (midOffsets.isEmpty()) {
            notEval += NotEvaluatedReason("OP-2", "occlusion")
        } else {
            val peakForward = rollingMedian3Peak(midOffsets)
            if (peakForward > thresholds.op2MaxBarForwardMidRangeCm) {
                faults += DetectedFault(
                    faultId = "OP-2",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = midRangeFrames.first().frameIndex,
                    endFrameIndex = midRangeFrames.last().frameIndex,
                    startTimestampMs = midRangeFrames.first().timestampMs,
                    endTimestampMs = midRangeFrames.last().timestampMs,
                    measuredValue = peakForward,
                    thresholdUsed = thresholds.op2MaxBarForwardMidRangeCm
                )
            }
        }

        // OP-3: Lockout not stacked (horizontal distance bar <-> shoulder > 5 cm or elbow < 165 deg)
        val lockoutOffsets = lockoutWindow.mapNotNull { f ->
            Geometry.shoulderToBarOffsetCm(f, nearSide, scalePxPerCm, thresholds)?.let { abs(it) }
        }
        val lockoutElbows = lockoutWindow.mapNotNull { f ->
            Geometry.elbowAngle(f, nearSide, thresholds)?.degrees
        }
        if (lockoutOffsets.isEmpty() && lockoutElbows.isEmpty()) {
            notEval += NotEvaluatedReason("OP-3", "occlusion")
        } else {
            val medOffset = if (lockoutOffsets.isNotEmpty()) median(lockoutOffsets) else 0.0
            val maxElbow = lockoutElbows.maxOrNull() ?: 180.0
            val offsetBad = medOffset > thresholds.op3MaxLockoutOffsetCm
            val elbowBad = maxElbow < thresholds.op3MinLockoutElbowAngleDeg
            if (offsetBad || elbowBad) {
                faults += DetectedFault(
                    faultId = "OP-3",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.LOCKOUT,
                    startFrameIndex = lockoutWindow.first().frameIndex,
                    endFrameIndex = lockoutWindow.last().frameIndex,
                    startTimestampMs = lockoutWindow.first().timestampMs,
                    endTimestampMs = lockoutWindow.last().timestampMs,
                    measuredValue = if (offsetBad) medOffset else maxElbow,
                    thresholdUsed = if (offsetBad) thresholds.op3MaxLockoutOffsetCm else thresholds.op3MinLockoutElbowAngleDeg
                )
            }
        }

        // OP-5: Knee dip (knee angle decrease before bar leaves rack > 10 deg) — exempted on Push Press!
        if (variant != LiftVariant.PUSH_PRESS) {
            val prePressFrames = (rep.setupFrames + concFrames.take(4)).ifEmpty { rep.frames.take(5) }
            val kneeAngles = prePressFrames.mapNotNull { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }
            if (kneeAngles.isEmpty()) {
                notEval += NotEvaluatedReason("OP-5", "occlusion")
            } else {
                val maxKnee = kneeAngles.max()
                val minKnee = kneeAngles.min()
                val dipDeg = maxKnee - minKnee
                if (dipDeg > thresholds.op5MaxKneeDipDeg) {
                    faults += DetectedFault(
                        faultId = "OP-5",
                        severity = 1,
                        confidence = 0.85,
                        phase = RepPhase.CONCENTRIC,
                        startFrameIndex = prePressFrames.first().frameIndex,
                        endFrameIndex = prePressFrames.last().frameIndex,
                        startTimestampMs = prePressFrames.first().timestampMs,
                        endTimestampMs = prePressFrames.last().timestampMs,
                        measuredValue = dipDeg,
                        thresholdUsed = thresholds.op5MaxKneeDipDeg
                    )
                }
            }
        }
    }

    private fun rollingMedian3Peak(values: List<Double>): Double {
        if (values.size < 3) return values.max()
        var best = Double.NEGATIVE_INFINITY
        for (i in 1 until values.lastIndex) {
            val m = medianOf3(values[i - 1], values[i], values[i + 1])
            if (m > best) best = m
        }
        return best
    }

    private fun rollingSignedMedian3Peak(values: List<Double>): Double {
        if (values.size < 3) return values.maxBy { abs(it) }
        var best = 0.0
        for (i in 1 until values.lastIndex) {
            val m = medianOf3(values[i - 1], values[i], values[i + 1])
            if (abs(m) > abs(best)) best = m
        }
        return best
    }

    private fun medianOf3(a: Double, b: Double, c: Double): Double =
        maxOf(minOf(a, b), minOf(maxOf(a, b), c))

    private fun rollingMedian3(values: List<Double>): List<Double> {
        if (values.size < 3) return values
        return List(values.size - 2) { i ->
            medianOf3(values[i], values[i + 1], values[i + 2])
        }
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

    /** DL-7 / CUE-7 (M_DL7): `not_evaluated` reason when a deadlift pull is not filmed from a true side view. */
    const val DL7_OBLIQUE_VIEW_REASON: String = "oblique_camera_view"

    /**
     * DL-7 / CUE-7 (M_DL7): median horizontal shoulder spread `|x_L - x_R| / torsoLen` across [frames] in pixels.
     * Separates true side-view deadlifts (`<= 0.155` in real-gym recordings) from oblique pulls (`>= 0.213`) that
     * `FramingEvaluator.classifyViewAngle` still labels `SIDE` due to its `0.30` floor.
     */
    internal fun medianShoulderXDiffRatio(frames: List<PoseFrame>): Double? {
        val ratios = ArrayList<Double>(frames.size)
        for (f in frames) {
            if (f.numPosesDetected <= 0 || f.imageLandmarks.size <= LandmarkIndex.RIGHT_HIP.index) continue
            val ls = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rs = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lh = f.imageLandmark(LandmarkIndex.LEFT_HIP)
            val rh = f.imageLandmark(LandmarkIndex.RIGHT_HIP)
            val w = f.frameWidthPx.toDouble()
            val h = f.frameHeightPx.toDouble()
            val torsoLenPx = hypot(
                0.5 * (ls.x + rs.x - lh.x - rh.x) * w,
                0.5 * (ls.y + rs.y - lh.y - rh.y) * h
            )
            if (torsoLenPx > 10.0) {
                ratios += abs(ls.x - rs.x) * w / torsoLenPx
            }
        }
        return if (ratios.isEmpty()) null else median(ratios)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }
}
