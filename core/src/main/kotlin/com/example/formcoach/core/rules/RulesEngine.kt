package com.example.formcoach.core.rules

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.SquatDepthMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SegmentedRep
import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
data class PersonalBaseline(
    val liftType: LiftType,
    val startBackAngleDeg: Double,
    val startShinAngleDeg: Double,
    val startShoulderToBarOffsetCm: Double,
    val romCm: Double,
    val referenceRepId: Long? = null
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
    val thresholdUsed: Double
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
 * Deterministic rules engine (PRD Section 7: DL-1..13, SQ-1..10, BP-1..9, OP-1..6, BASE-1..3).
 * Respects visibility gating (POSE-5), evaluates checks over phase windows (POSE-13),
 * and never attempts landmark detection for visual-only faults (DL-12, SQ-8, SQ-9, BP-8, BP-9).
 */
object RulesEngine {

    val VISUAL_ONLY_FAULT_IDS: Set<String> = setOf("DL-12", "SQ-8", "SQ-9", "BP-8", "BP-9")

    fun evaluateSetupWindow(
        setupFrames: List<PoseFrame>,
        liftType: LiftType,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        baseline: PersonalBaseline? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Pair<List<DetectedFault>, List<NotEvaluatedReason>> {
        if (setupFrames.isEmpty()) return emptyList<DetectedFault>() to emptyList()
        return when (liftType) {
            LiftType.DEADLIFT -> evaluateDeadliftSetup(setupFrames, nearSide, scalePxPerCm, profileHeightCm, baseline, thresholds)
            LiftType.BACK_SQUAT -> emptyList<DetectedFault>() to emptyList()
            LiftType.BENCH_PRESS -> evaluateBenchSetup(setupFrames, nearSide, thresholds)
            LiftType.OVERHEAD_PRESS -> evaluateOverheadPressSetup(setupFrames, nearSide, scalePxPerCm, thresholds)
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
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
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

        val faults = mutableListOf<DetectedFault>()
        val notEvaluated = mutableListOf<NotEvaluatedReason>()

        when (liftType) {
            LiftType.DEADLIFT -> evaluateDeadliftRep(rep, nearSide, scalePxPerCm, profileHeightCm, baseline, thresholds, faults, notEvaluated)
            LiftType.BACK_SQUAT -> evaluateSquatRep(rep, nearSide, scalePxPerCm, profileHeightCm, squatDepthMode, thresholds, faults, notEvaluated)
            LiftType.BENCH_PRESS -> evaluateBenchRep(rep, nearSide, scalePxPerCm, thresholds, faults, notEvaluated)
            LiftType.OVERHEAD_PRESS -> evaluateOverheadPressRep(rep, nearSide, scalePxPerCm, profileHeightCm, thresholds, faults, notEvaluated)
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
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): SetRuleEvaluation {
        val repEvals = reps.map { rep ->
            evaluateRep(rep, liftType, nearSide, scalePxPerCm, profileHeightCm, baseline, squatDepthMode, thresholds)
        }

        val setFaults = mutableListOf<DetectedFault>()
        val countedReps = reps.filter { it.counted && !it.isFailedRep }
        if (countedReps.size >= 2 && (liftType == LiftType.DEADLIFT || liftType == LiftType.BACK_SQUAT)) {
            val firstVel = countedReps.first().meanConcentricVelocityMpS
            val lastVel = countedReps.last().meanConcentricVelocityMpS
            if (firstVel > 0.05) {
                val dropFraction = (firstVel - lastVel) / firstVel
                val threshold = if (liftType == LiftType.DEADLIFT) {
                    thresholds.dl13VelocityLossWarnFraction
                } else {
                    thresholds.sq10VelocityLossWarnFraction
                }
                if (dropFraction > threshold) {
                    val lastRep = countedReps.last()
                    setFaults += DetectedFault(
                        faultId = if (liftType == LiftType.DEADLIFT) "DL-13" else "SQ-10",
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
        thresholds: ThresholdConfig
    ): Pair<List<DetectedFault>, List<NotEvaluatedReason>> {
        val faults = mutableListOf<DetectedFault>()
        val notEval = mutableListOf<NotEvaluatedReason>()
        val window = setupFrames.take(15).ifEmpty { setupFrames }
        val firstF = window.first()
        val lastF = window.last()

        // DL-1: Bar not over midfoot at start (> 5 cm either direction)
        val barMidfootOffsets = window.mapNotNull {
            Geometry.barToMidfootOffsetCm(it, nearSide, scalePxPerCm, profileHeightCm, thresholds)
        }
        if (barMidfootOffsets.isEmpty()) {
            notEval += NotEvaluatedReason("DL-1", "occlusion")
        } else {
            val medianOffset = median(barMidfootOffsets)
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
                    measuredValue = abs(medianOffset),
                    thresholdUsed = thresholds.dl1BarMidfootMaxOffsetCm
                )
            }
        }

        // DL-2 & DL-3: Shoulders vs bar at start
        val shoulderOffsets = window.mapNotNull {
            Geometry.shoulderToBarOffsetCm(it, nearSide, scalePxPerCm, thresholds)
        }
        if (shoulderOffsets.isEmpty()) {
            notEval += NotEvaluatedReason("DL-2", "occlusion")
            notEval += NotEvaluatedReason("DL-3", "occlusion")
        } else {
            val medShoulderOffset = median(shoulderOffsets)
            if (medShoulderOffset > thresholds.dl2ShoulderAheadMaxCm) {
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
                    thresholdUsed = thresholds.dl2ShoulderAheadMaxCm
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

        // DL-4 & DL-5: Back angle at start
        val backAngles = window.mapNotNull { Geometry.backAngle(it, nearSide, thresholds)?.degrees }
        if (backAngles.isEmpty()) {
            notEval += NotEvaluatedReason("DL-4", "occlusion")
            notEval += NotEvaluatedReason("DL-5", "occlusion")
        } else {
            val medBackAngle = median(backAngles)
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
            if (medBackAngle < minAllowed) {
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
                    thresholdUsed = minAllowed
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
                    thresholdUsed = maxAllowed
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
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val (setupFaults, setupNotEval) = evaluateDeadliftSetup(
            rep.setupFrames.ifEmpty { rep.frames.take(3) },
            nearSide,
            scalePxPerCm,
            profileHeightCm,
            baseline,
            thresholds
        )
        faults += setupFaults
        notEval += setupNotEval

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
        if (toKneeFrames.size >= 2) {
            val startF = toKneeFrames.first()
            val earlyEndIdx = maxOf(1, (toKneeFrames.size * 0.4).toInt().coerceAtMost(toKneeFrames.lastIndex))
            val earlyEndF = toKneeFrames[earlyEndIdx]
            val endKneeF = toKneeFrames.last()

            val riseRatio = Geometry.hipShoulderRiseRatio(startF, earlyEndF, nearSide, thresholds)
            val startBack = Geometry.backAngle(startF, nearSide, thresholds)?.degrees
            val kneeBack = Geometry.backAngle(endKneeF, nearSide, thresholds)?.degrees
            val backDrop = if (startBack != null && kneeBack != null) startBack - kneeBack else null

            if (riseRatio == null && backDrop == null) {
                notEval += NotEvaluatedReason("DL-7", "occlusion")
            } else if (riseRatio != null && riseRatio > thresholds.dl7MaxHipShoulderRiseRatio) {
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
                    thresholdUsed = thresholds.dl7MaxHipShoulderRiseRatio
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
                    thresholdUsed = thresholds.dl7MaxBackAngleDropDeg
                )
            }
        } else {
            notEval += NotEvaluatedReason("DL-7", "occlusion")
        }

        // DL-8: Bar drifts away from the body (max horizontal distance bar-proxy <-> midfoot vertical > 5 cm forward)
        val forwardDrifts = concFrames.mapNotNull {
            Geometry.barToMidfootOffsetCm(it, nearSide, scalePxPerCm, profileHeightCm, thresholds)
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

        // DL-9 (Soft lockout) & DL-10 (Hyperextension at lockout)
        val lockoutWindow = rep.frames.filter { abs(it.timestampMs - ts.lockoutMs) <= 250L }
            .ifEmpty { listOfNotNull(concFrames.lastOrNull()) }
        val lockoutAngles = lockoutWindow.mapNotNull { f ->
            val h = Geometry.hipAngle(f, nearSide, thresholds)?.degrees
            val k = Geometry.kneeAngle(f, nearSide, thresholds)?.degrees
            if (h != null && k != null) minOf(h, k) else null
        }
        if (lockoutAngles.isEmpty()) {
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
        if (lockoutInclinations.isEmpty()) {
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
                    thresholdUsed = thresholds.dl10MaxHyperextensionDeg
                )
            }
        }

        // DL-11: Knees-first descent (knee angle decreases > 15 deg before bar-proxy passes below knee height)
        val eccFrames = rep.frames.filter { it.timestampMs >= ts.eccentricStartMs }.ifEmpty { rep.frames.takeLast(5) }
        val startKneeDeg = lockoutWindow.mapNotNull { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }.maxOrNull()
            ?: eccFrames.firstNotNullOfOrNull { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }
        if (startKneeDeg == null) {
            notEval += NotEvaluatedReason("DL-11", "occlusion")
        } else {
            val aboveKneeEccFrames = eccFrames.filter { f ->
                val bp = Geometry.barProxy(f, nearSide, thresholds)
                val kn = Geometry.effectiveJoint2D(f, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(nearSide.opposite()), thresholds)
                bp != null && kn != null && bp.pointPx.y < kn.pointPx.y
            }
            val maxKneeDropAboveKnee = aboveKneeEccFrames.mapNotNull { f ->
                Geometry.kneeAngle(f, nearSide, thresholds)?.degrees?.let { startKneeDeg - it }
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

    private fun evaluateSquatRep(
        rep: SegmentedRep,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double,
        squatDepthMode: SquatDepthMode,
        thresholds: ThresholdConfig,
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val ts = rep.phaseTimestamps
        val bottomTs = ts.bottomMs ?: ts.midPointMs
        val bottomWindow = rep.frames.filter { abs(it.timestampMs - bottomTs) <= 150L }
            .ifEmpty { rep.frames }

        // SQ-1: Depth short at bottom
        val depthsBelowKnee = bottomWindow.mapNotNull {
            Geometry.squatHipBelowKneeCm(it, nearSide, scalePxPerCm, thresholds)
        }
        val requiredDepthCm = if (squatDepthMode == SquatDepthMode.COMPETITION) {
            thresholds.sq1DepthBelowKneeCm
        } else {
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
                    thresholdUsed = requiredDepthCm
                )
            }
        }

        // SQ-2: Hips shoot up out of the hole ("good-morning squat", concentric first 50%)
        val concFrames = rep.frames.filter { it.timestampMs in ts.concentricStartMs..ts.lockoutMs }.ifEmpty { rep.frames }
        val firstHalfConc = concFrames.take(maxOf(2, concFrames.size / 2))
        if (firstHalfConc.size >= 2) {
            val startF = firstHalfConc.first()
            val midF = firstHalfConc.last()
            val riseRatio = Geometry.hipShoulderRiseRatio(startF, midF, nearSide, thresholds)
            val startInc = Geometry.trunkInclination(startF, nearSide, thresholds)?.degrees
            val midInc = Geometry.trunkInclination(midF, nearSide, thresholds)?.degrees
            val incIncrease = if (startInc != null && midInc != null) midInc - startInc else null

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
                    thresholdUsed = thresholds.sq2MaxHipShoulderRiseRatio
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
                    thresholdUsed = thresholds.sq2MaxTrunkInclinationIncreaseDeg
                )
            }
        } else {
            notEval += NotEvaluatedReason("SQ-2", "occlusion")
        }

        // SQ-3: Bar drifts forward of midfoot (> 5 cm forward)
        val barOffsets = rep.frames.mapNotNull {
            Geometry.barToMidfootOffsetCm(it, nearSide, scalePxPerCm, profileHeightCm, thresholds)
        }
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

        // SQ-4: Heels rising (near heel y rises relative to foot-index y > 2 cm)
        val startHeelToeDiffPx = rep.frames.firstOrNull()?.let { f ->
            val heel = f.imageLandmark(SideLandmarkIndices.heel(nearSide))
            val toe = f.imageLandmark(SideLandmarkIndices.footIndex(nearSide))
            if (heel.visibility >= thresholds.minLandmarkVisibility && toe.visibility >= thresholds.minLandmarkVisibility) {
                toe.toPixelY(f.frameHeightPx) - heel.toPixelY(f.frameHeightPx)
            } else null
        }
        val heelRisesCm = bottomWindow.mapNotNull { f ->
            val heel = f.imageLandmark(SideLandmarkIndices.heel(nearSide))
            val toe = f.imageLandmark(SideLandmarkIndices.footIndex(nearSide))
            if (heel.visibility >= thresholds.minLandmarkVisibility && toe.visibility >= thresholds.minLandmarkVisibility && startHeelToeDiffPx != null) {
                val currentDiffPx = toe.toPixelY(f.frameHeightPx) - heel.toPixelY(f.frameHeightPx)
                (currentDiffPx - startHeelToeDiffPx) / scalePxPerCm
            } else null
        }
        if (heelRisesCm.isEmpty()) {
            notEval += NotEvaluatedReason("SQ-4", "occlusion")
        } else {
            val maxRiseCm = heelRisesCm.max()
            if (maxRiseCm > thresholds.sq4MaxHeelRiseCm) {
                faults += DetectedFault(
                    faultId = "SQ-4",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.BOTTOM,
                    startFrameIndex = bottomWindow.first().frameIndex,
                    endFrameIndex = bottomWindow.last().frameIndex,
                    startTimestampMs = bottomWindow.first().timestampMs,
                    endTimestampMs = bottomWindow.last().timestampMs,
                    measuredValue = maxRiseCm,
                    thresholdUsed = thresholds.sq4MaxHeelRiseCm
                )
            }
        }

        // SQ-5: Uncontrolled descent (eccentric duration < 0.6 s)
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

        // SQ-6: Soft lockout / not standing fully (< 165 deg)
        val topWindow = rep.frames.takeLast(5).ifEmpty { rep.frames }
        val topMinAngles = topWindow.mapNotNull { f ->
            val h = Geometry.hipAngle(f, nearSide, thresholds)?.degrees
            val k = Geometry.kneeAngle(f, nearSide, thresholds)?.degrees
            if (h != null && k != null) minOf(h, k) else null
        }
        if (topMinAngles.isEmpty()) {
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

        // SQ-7: Bar path straightness (informational, flagged if > 6 cm from start vertical line)
        val startBarX = rep.frames.firstNotNullOfOrNull { Geometry.barProxy(it, nearSide, thresholds)?.pointPx?.x }
        if (startBarX == null) {
            notEval += NotEvaluatedReason("SQ-7", "occlusion")
        } else {
            val maxDeviationCm = rep.frames.mapNotNull { f ->
                Geometry.barProxy(f, nearSide, thresholds)?.let { abs(it.pointPx.x - startBarX) / scalePxPerCm }
            }.maxOrNull() ?: 0.0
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

    private fun evaluateBenchSetup(
        setupFrames: List<PoseFrame>,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): Pair<List<DetectedFault>, List<NotEvaluatedReason>> {
        val faults = mutableListOf<DetectedFault>()
        val notEval = mutableListOf<NotEvaluatedReason>()
        val window = setupFrames.takeLast(10).ifEmpty { setupFrames }
        val wristExts = window.mapNotNull { Geometry.wristExtension(it, nearSide, thresholds)?.degrees }
        if (wristExts.isEmpty()) {
            notEval += NotEvaluatedReason("BP-6", "occlusion")
        } else {
            val maxExt = wristExts.max()
            if (maxExt > thresholds.bp6MaxWristExtensionDeg) {
                faults += DetectedFault(
                    faultId = "BP-6",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.SETUP,
                    startFrameIndex = window.first().frameIndex,
                    endFrameIndex = window.last().frameIndex,
                    startTimestampMs = window.first().timestampMs,
                    endTimestampMs = window.last().timestampMs,
                    measuredValue = maxExt,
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
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val ts = rep.phaseTimestamps
        val touchTs = ts.bottomMs ?: ts.midPointMs
        val touchWindow = rep.frames.filter { abs(it.timestampMs - touchTs) <= 120L }
            .ifEmpty { rep.frames }
        val farSide = nearSide.opposite()

        // BP-1: Touch point too high (< 3 cm caudal of shoulder along body axis H->S)
        val caudalOffsetsCm = touchWindow.mapNotNull { f ->
            val bar = Geometry.barProxy(f, nearSide, thresholds) ?: return@mapNotNull null
            val shoulder = Geometry.effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds) ?: return@mapNotNull null
            val hip = Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds) ?: return@mapNotNull null
            val caudalSign = if (hip.pointPx.x >= shoulder.pointPx.x) 1.0 else -1.0
            ((bar.pointPx.x - shoulder.pointPx.x) * caudalSign) / scalePxPerCm
        }
        if (caudalOffsetsCm.isEmpty()) {
            notEval += NotEvaluatedReason("BP-1", "occlusion")
        } else {
            val medCaudalCm = median(caudalOffsetsCm)
            if (medCaudalCm < thresholds.bp1MinCaudalTouchCm) {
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
                    thresholdUsed = thresholds.bp1MinCaudalTouchCm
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

        // BP-3: No J-curve (< 3 cm cranial travel from touch to lockout)
        val touchF = touchWindow.firstOrNull()
        val lockoutF = rep.frames.lastOrNull()
        if (touchF != null && lockoutF != null) {
            val touchBar = Geometry.barProxy(touchF, nearSide, thresholds)
            val lockBar = Geometry.barProxy(lockoutF, nearSide, thresholds)
            val shoulder = Geometry.effectiveJoint2D(touchF, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
            val hip = Geometry.effectiveJoint2D(touchF, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
            if (touchBar != null && lockBar != null && shoulder != null && hip != null) {
                val cranialSign = if (shoulder.pointPx.x <= hip.pointPx.x) -1.0 else 1.0
                val cranialTravelCm = ((lockBar.pointPx.x - touchBar.pointPx.x) * cranialSign) / scalePxPerCm
                if (cranialTravelCm < thresholds.bp3MinCranialTravelCm) {
                    faults += DetectedFault(
                        faultId = "BP-3",
                        severity = 1,
                        confidence = 0.80,
                        phase = RepPhase.CONCENTRIC,
                        startFrameIndex = touchF.frameIndex,
                        endFrameIndex = lockoutF.frameIndex,
                        startTimestampMs = touchF.timestampMs,
                        endTimestampMs = lockoutF.timestampMs,
                        measuredValue = cranialTravelCm,
                        thresholdUsed = thresholds.bp3MinCranialTravelCm
                    )
                }
            } else {
                notEval += NotEvaluatedReason("BP-3", "occlusion")
            }
        }

        // BP-4: Hips lifting off the bench (> 3 cm rise during concentric relative to touch)
        val touchHipY = touchWindow.firstNotNullOfOrNull {
            Geometry.effectiveJoint2D(it, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx?.y
        }
        val concFrames = rep.frames.filter { it.timestampMs in ts.concentricStartMs..ts.lockoutMs }.ifEmpty { rep.frames }
        if (touchHipY == null) {
            notEval += NotEvaluatedReason("BP-4", "occlusion")
        } else {
            val maxHipRiseCm = concFrames.mapNotNull { f ->
                Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
                    ?.let { (touchHipY - it.pointPx.y) / scalePxPerCm }
            }.maxOrNull() ?: 0.0
            if (maxHipRiseCm > thresholds.bp4MaxHipRiseCm) {
                faults += DetectedFault(
                    faultId = "BP-4",
                    severity = 3,
                    confidence = 0.88,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = concFrames.first().frameIndex,
                    endFrameIndex = concFrames.last().frameIndex,
                    startTimestampMs = concFrames.first().timestampMs,
                    endTimestampMs = concFrames.last().timestampMs,
                    measuredValue = maxHipRiseCm,
                    thresholdUsed = thresholds.bp4MaxHipRiseCm
                )
            }
        }

        // BP-5: Bouncing off the chest (dwell time < 80 ms)
        val dwellMs = rep.bottomDwellSec * 1000.0
        if (dwellMs < thresholds.bp5MinTouchDwellMs) {
            faults += DetectedFault(
                faultId = "BP-5",
                severity = 2,
                confidence = 0.80,
                phase = RepPhase.TOUCH,
                startFrameIndex = touchWindow.first().frameIndex,
                endFrameIndex = touchWindow.last().frameIndex,
                startTimestampMs = touchWindow.first().timestampMs,
                endTimestampMs = touchWindow.last().timestampMs,
                measuredValue = dwellMs,
                thresholdUsed = thresholds.bp5MinTouchDwellMs
            )
        }

        // BP-6: Wrist extension (> 30 deg)
        val wristExts = rep.frames.mapNotNull { Geometry.wristExtension(it, nearSide, thresholds)?.degrees }
        if (wristExts.isEmpty()) {
            notEval += NotEvaluatedReason("BP-6", "occlusion")
        } else {
            val maxWristExt = wristExts.max()
            if (maxWristExt > thresholds.bp6MaxWristExtensionDeg) {
                faults += DetectedFault(
                    faultId = "BP-6",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = rep.frames.first().frameIndex,
                    endFrameIndex = rep.frames.last().frameIndex,
                    startTimestampMs = rep.frames.first().timestampMs,
                    endTimestampMs = rep.frames.last().timestampMs,
                    measuredValue = maxWristExt,
                    thresholdUsed = thresholds.bp6MaxWristExtensionDeg
                )
            }
        }

        // BP-7: Soft lockout (< 165 deg elbow)
        val topWindow = rep.frames.takeLast(5).ifEmpty { rep.frames }
        val topElbows = topWindow.mapNotNull { Geometry.elbowAngle(it, nearSide, thresholds)?.degrees }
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
                    startFrameIndex = topWindow.first().frameIndex,
                    endFrameIndex = topWindow.last().frameIndex,
                    startTimestampMs = topWindow.first().timestampMs,
                    endTimestampMs = topWindow.last().timestampMs,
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
        thresholds: ThresholdConfig
    ): Pair<List<DetectedFault>, List<NotEvaluatedReason>> {
        val faults = mutableListOf<DetectedFault>()
        val notEval = mutableListOf<NotEvaluatedReason>()
        val window = setupFrames.take(15).ifEmpty { setupFrames }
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
        thresholds: ThresholdConfig,
        faults: MutableList<DetectedFault>,
        notEval: MutableList<NotEvaluatedReason>
    ) {
        val (setupFaults, setupNotEval) = evaluateOverheadPressSetup(
            rep.setupFrames.ifEmpty { rep.frames.take(3) },
            nearSide,
            scalePxPerCm,
            thresholds
        )
        faults += setupFaults
        notEval += setupNotEval

        val ts = rep.phaseTimestamps
        val concFrames = rep.frames.filter { it.timestampMs in ts.concentricStartMs..ts.lockoutMs }.ifEmpty { rep.frames }

        // OP-1: Excessive layback (trunk inclination behind vertical > 15 deg)
        val laybacks = concFrames.mapNotNull { f ->
            Geometry.trunkInclination(f, nearSide, thresholds)?.degrees?.let { -it }
        }
        if (laybacks.isEmpty()) {
            notEval += NotEvaluatedReason("OP-1", "occlusion")
        } else {
            val maxLayback = laybacks.max()
            if (maxLayback > thresholds.op1MaxLaybackDeg) {
                faults += DetectedFault(
                    faultId = "OP-1",
                    severity = 3,
                    confidence = 0.90,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = concFrames.first().frameIndex,
                    endFrameIndex = concFrames.last().frameIndex,
                    startTimestampMs = concFrames.first().timestampMs,
                    endTimestampMs = concFrames.last().timestampMs,
                    measuredValue = maxLayback,
                    thresholdUsed = thresholds.op1MaxLaybackDeg
                )
            }
        }

        // OP-2: Bar drifts forward / around the face (> 8 cm forward in mid-range)
        val midRangeFrames = concFrames.subList(concFrames.size / 4, maxOf(1, (concFrames.size * 3) / 4))
            .ifEmpty { concFrames }
        val midOffsets = midRangeFrames.mapNotNull { f ->
            Geometry.barToMidfootOffsetCm(f, nearSide, scalePxPerCm, profileHeightCm, thresholds)
                ?: Geometry.shoulderToBarOffsetCm(f, nearSide, scalePxPerCm, thresholds)?.let { -it }
        }
        if (midOffsets.isEmpty()) {
            notEval += NotEvaluatedReason("OP-2", "occlusion")
        } else {
            val maxForward = midOffsets.max()
            if (maxForward > thresholds.op2MaxBarForwardMidRangeCm) {
                faults += DetectedFault(
                    faultId = "OP-2",
                    severity = 2,
                    confidence = 0.85,
                    phase = RepPhase.CONCENTRIC,
                    startFrameIndex = midRangeFrames.first().frameIndex,
                    endFrameIndex = midRangeFrames.last().frameIndex,
                    startTimestampMs = midRangeFrames.first().timestampMs,
                    endTimestampMs = midRangeFrames.last().timestampMs,
                    measuredValue = maxForward,
                    thresholdUsed = thresholds.op2MaxBarForwardMidRangeCm
                )
            }
        }

        // OP-3: Lockout not stacked (horizontal distance bar <-> shoulder > 5 cm or elbow < 165 deg)
        val lockoutWindow = rep.frames.filter { it.timestampMs in ts.lockoutMs..ts.eccentricStartMs }
            .ifEmpty { concFrames.takeLast(4) }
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

        // OP-5: Knee dip (knee angle decrease before bar leaves rack > 10 deg)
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

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }
}
