package com.example.formcoach.core.overlay

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.Point2D
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.state.RepPhase
import com.example.formcoach.core.state.SegmentedRep
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Torso-normalized 2D joint offset relative to the hip anchor (`(jointPx - hipPx) / torsoLenPx`).
 */
@Serializable
data class RelativeJointOffset(
    val dxByTorso: Double,
    val dyByTorso: Double
)

@Serializable
data class PhasePoseSample(
    val phaseFraction: Double,
    val shoulder: RelativeJointOffset,
    val elbow: RelativeJointOffset,
    val wrist: RelativeJointOffset,
    val knee: RelativeJointOffset,
    val ankle: RelativeJointOffset,
    val heel: RelativeJointOffset? = null,
    val toe: RelativeJointOffset? = null,
    val nose: RelativeJointOffset? = null,
    val hipAngleDeg: Double? = null,
    val kneeAngleDeg: Double? = null,
    val elbowAngleDeg: Double? = null,
    val backAngleDeg: Double? = null
)

@Serializable
data class PhaseNormalizedRepSequence(
    val liftType: LiftType,
    val variant: LiftVariant,
    val nearSide: BodySide,
    val toeDirectionSign: Double,
    val eccentricFirst: Boolean,
    val eccentricSamples: List<PhasePoseSample>,
    val concentricSamples: List<PhasePoseSample>
)

@Serializable
data class GhostJointMarker(
    val jointName: String,
    val position: NormPoint,
    val angleDiffDeg: Double,
    val exceedsMargin: Boolean
)

@Serializable
data class ReferenceGhostBone(
    val name: String,
    val start: NormPoint,
    val end: NormPoint,
    val exceedsMargin: Boolean
)

@Serializable
data class ReferenceRepGhostSpec(
    val phase: RepPhase,
    val phaseFraction: Double,
    val bones: List<ReferenceGhostBone>,
    val joints: List<GhostJointMarker>,
    val maxAngleDiffDeg: Double
)

/**
 * PRD Section 10 (OVL-4):
 * Renders the reference rep (`BASE-3` or stored `BASE-1` Personal Baseline) as a translucent skeleton
 * over the playing rep:
 * - Aligned at the ankle for deadlift & squat (so hip-height differences show), at the hip otherwise
 * - Scaled by the current frame's measured pixel torso length (`hypot(shoulder - hip)`)
 * - Time-normalized per phase (`eccentric 0->1`, `concentric 0->1`) so reps of different tempo align
 * - Color-codes joints whose angle differs from the reference by > [ThresholdConfig.ghostAngleDiffMarginDeg] (default 10°).
 */
object ReferenceRepGhostCalculator {

    fun encodeReferenceSequence(
        rep: SegmentedRep,
        liftType: LiftType,
        variant: LiftVariant = LiftVariant.HIGH_BAR,
        nearSide: BodySide = BodySide.LEFT,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        samplesPerPhase: Int = 16
    ): PhaseNormalizedRepSequence? {
        if (rep.frames.size < 2) return null
        val ts = rep.phaseTimestamps
        val eccentricFirst = liftType == LiftType.BACK_SQUAT || liftType == LiftType.BENCH_PRESS

        val eccStart: Long
        val eccEnd: Long
        val concStart: Long
        val concEnd: Long

        if (eccentricFirst) {
            eccStart = ts.eccentricStartMs
            eccEnd = (ts.bottomMs ?: ts.midPointMs).coerceAtLeast(eccStart)
            concStart = ts.concentricStartMs.coerceAtLeast(eccEnd)
            concEnd = ts.lockoutMs.coerceAtLeast(concStart)
        } else {
            concStart = ts.concentricStartMs
            concEnd = ts.lockoutMs.coerceAtLeast(concStart)
            eccStart = ts.eccentricStartMs.coerceAtLeast(concEnd)
            eccEnd = ts.repEndMs.coerceAtLeast(eccStart)
        }

        val eccFrames = rep.frames.filter { it.timestampMs in eccStart..eccEnd }
            .ifEmpty { listOf(rep.frames.first()) }
        val concFrames = rep.frames.filter { it.timestampMs in concStart..concEnd }
            .ifEmpty { listOf(rep.frames.last()) }

        val toeSign = rep.frames.firstNotNullOfOrNull { f ->
            Geometry.toeDirectionSign(f, nearSide, thresholds).takeIf { it != 0.0 }
        } ?: 1.0

        val n = samplesPerPhase.coerceIn(4, 32)
        val eccSamples = (0 until n).mapNotNull { i ->
            val u = i.toDouble() / (n - 1).coerceAtLeast(1)
            samplePhaseWindowAt(eccFrames, eccStart, eccEnd, u, nearSide, thresholds)
        }
        val concSamples = (0 until n).mapNotNull { i ->
            val u = i.toDouble() / (n - 1).coerceAtLeast(1)
            samplePhaseWindowAt(concFrames, concStart, concEnd, u, nearSide, thresholds)
        }
        if (eccSamples.isEmpty() || concSamples.isEmpty()) return null

        return PhaseNormalizedRepSequence(
            liftType = liftType,
            variant = variant,
            nearSide = nearSide,
            toeDirectionSign = toeSign,
            eccentricFirst = eccentricFirst,
            eccentricSamples = eccSamples,
            concentricSamples = concSamples
        )
    }

    fun computeGhost(
        currentFrame: PoseFrame,
        currentRep: SegmentedRep?,
        referenceSequence: PhaseNormalizedRepSequence,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): ReferenceRepGhostSpec? {
        if (currentFrame.numPosesDetected <= 0) return null
        val w = currentFrame.frameWidthPx.toDouble()
        val h = currentFrame.frameHeightPx.toDouble()
        if (w <= 1.0 || h <= 1.0) return null

        val farSide = nearSide.opposite()
        val curHip = Geometry.effectiveJoint2D(
            currentFrame,
            SideLandmarkIndices.hip(nearSide),
            SideLandmarkIndices.hip(farSide),
            thresholds
        )?.pointPx ?: return null
        val curShoulder = Geometry.effectiveJoint2D(
            currentFrame,
            SideLandmarkIndices.shoulder(nearSide),
            SideLandmarkIndices.shoulder(farSide),
            thresholds
        )?.pointPx ?: return null

        val curTorsoLenPx = hypot(curShoulder.x - curHip.x, curShoulder.y - curHip.y)
        if (curTorsoLenPx < 10.0) return null

        val (phase, fraction, refSample) = resolvePhaseSampleForTimestamp(
            timestampMs = currentFrame.timestampMs,
            currentRep = currentRep,
            referenceSequence = referenceSequence
        ) ?: return null

        val curToeSign = Geometry.toeDirectionSign(currentFrame, nearSide, thresholds)
        val xFlip = if (curToeSign * referenceSequence.toeDirectionSign < 0.0) -1.0 else 1.0

        // Standing lifts are anchored at the ankles (feet don't move), so a hip-height difference such as hips shooting
        // up early is visible against the reference rep. Falls back to the hip anchor when the ankle is hidden (plates).
        val anchorAtAnkle = referenceSequence.liftType == LiftType.DEADLIFT || referenceSequence.liftType == LiftType.BACK_SQUAT
        val curAnkle = if (anchorAtAnkle) {
            Geometry.effectiveJoint2D(
                currentFrame,
                SideLandmarkIndices.ankle(nearSide),
                SideLandmarkIndices.ankle(farSide),
                thresholds
            )?.pointPx
        } else {
            null
        }
        val ghostHip: Point2D = if (curAnkle != null) {
            Point2D(
                curAnkle.x - refSample.ankle.dxByTorso * xFlip * curTorsoLenPx,
                curAnkle.y - refSample.ankle.dyByTorso * curTorsoLenPx
            )
        } else {
            curHip
        }

        fun projectNorm(rel: RelativeJointOffset): NormPoint {
            val pxX = ghostHip.x + rel.dxByTorso * xFlip * curTorsoLenPx
            val pxY = ghostHip.y + rel.dyByTorso * curTorsoLenPx
            return NormPoint(
                x = (pxX / w).coerceIn(0.01, 0.99),
                y = (pxY / h).coerceIn(0.01, 0.99)
            )
        }

        val gHip = NormPoint((ghostHip.x / w).coerceIn(0.01, 0.99), (ghostHip.y / h).coerceIn(0.01, 0.99))
        val gShoulder = projectNorm(refSample.shoulder)
        val gElbow = projectNorm(refSample.elbow)
        val gWrist = projectNorm(refSample.wrist)
        val gKnee = projectNorm(refSample.knee)
        val gAnkle = projectNorm(refSample.ankle)

        val margin = thresholds.ghostAngleDiffMarginDeg
        val curHipDeg = Geometry.hipAngle(currentFrame, nearSide, thresholds)?.degrees
        val curKneeDeg = Geometry.kneeAngle(currentFrame, nearSide, thresholds)?.degrees
        val curElbowDeg = Geometry.elbowAngle(currentFrame, nearSide, thresholds)?.degrees
        val curBackDeg = Geometry.backAngle(currentFrame, nearSide, thresholds)?.degrees

        val hipDiff = if (curHipDeg != null && refSample.hipAngleDeg != null) abs(curHipDeg - refSample.hipAngleDeg) else 0.0
        val kneeDiff = if (curKneeDeg != null && refSample.kneeAngleDeg != null) abs(curKneeDeg - refSample.kneeAngleDeg) else 0.0
        val elbowDiff = if (curElbowDeg != null && refSample.elbowAngleDeg != null) abs(curElbowDeg - refSample.elbowAngleDeg) else 0.0
        val backDiff = if (curBackDeg != null && refSample.backAngleDeg != null) abs(curBackDeg - refSample.backAngleDeg) else 0.0

        val hipExceeds = hipDiff > margin
        val kneeExceeds = kneeDiff > margin
        val elbowExceeds = elbowDiff > margin
        val shoulderExceeds = backDiff > margin

        val joints = listOf(
            GhostJointMarker("shoulder", gShoulder, backDiff, shoulderExceeds),
            GhostJointMarker("elbow", gElbow, elbowDiff, elbowExceeds),
            GhostJointMarker("wrist", gWrist, 0.0, false),
            GhostJointMarker("hip", gHip, hipDiff, hipExceeds),
            GhostJointMarker("knee", gKnee, kneeDiff, kneeExceeds),
            GhostJointMarker("ankle", gAnkle, 0.0, false)
        )

        val bones = listOf(
            ReferenceGhostBone("torso", gHip, gShoulder, hipExceeds || shoulderExceeds),
            ReferenceGhostBone("thigh", gHip, gKnee, hipExceeds || kneeExceeds),
            ReferenceGhostBone("shank", gKnee, gAnkle, kneeExceeds),
            ReferenceGhostBone("upper_arm", gShoulder, gElbow, elbowExceeds),
            ReferenceGhostBone("forearm", gElbow, gWrist, elbowExceeds)
        )

        return ReferenceRepGhostSpec(
            phase = phase,
            phaseFraction = fraction,
            bones = bones,
            joints = joints,
            maxAngleDiffDeg = maxOf(hipDiff, kneeDiff, elbowDiff, backDiff)
        )
    }

    private fun resolvePhaseSampleForTimestamp(
        timestampMs: Long,
        currentRep: SegmentedRep?,
        referenceSequence: PhaseNormalizedRepSequence
    ): Triple<RepPhase, Double, PhasePoseSample>? {
        if (referenceSequence.eccentricSamples.isEmpty() || referenceSequence.concentricSamples.isEmpty()) {
            return null
        }
        if (currentRep == null) {
            return Triple(RepPhase.SETUP, 0.0, referenceSequence.eccentricSamples.first())
        }
        val ts = currentRep.phaseTimestamps
        return if (referenceSequence.eccentricFirst) {
            val bottomTs = (ts.bottomMs ?: ts.midPointMs).coerceAtLeast(ts.eccentricStartMs)
            val concStart = ts.concentricStartMs.coerceAtLeast(bottomTs)
            when {
                timestampMs <= ts.eccentricStartMs ->
                    Triple(RepPhase.SETUP, 0.0, referenceSequence.eccentricSamples.first())
                timestampMs in ts.eccentricStartMs..bottomTs -> {
                    val span = (bottomTs - ts.eccentricStartMs).coerceAtLeast(1L).toDouble()
                    val u = ((timestampMs - ts.eccentricStartMs) / span).coerceIn(0.0, 1.0)
                    Triple(RepPhase.ECCENTRIC, u, interpolateSample(referenceSequence.eccentricSamples, u))
                }
                timestampMs in bottomTs..concStart ->
                    Triple(RepPhase.BOTTOM, 1.0, referenceSequence.eccentricSamples.last())
                timestampMs in concStart..ts.lockoutMs -> {
                    val span = (ts.lockoutMs - concStart).coerceAtLeast(1L).toDouble()
                    val u = ((timestampMs - concStart) / span).coerceIn(0.0, 1.0)
                    Triple(RepPhase.CONCENTRIC, u, interpolateSample(referenceSequence.concentricSamples, u))
                }
                else ->
                    Triple(RepPhase.LOCKOUT, 1.0, referenceSequence.concentricSamples.last())
            }
        } else {
            when {
                timestampMs <= ts.concentricStartMs ->
                    Triple(RepPhase.SETUP, 0.0, referenceSequence.concentricSamples.first())
                timestampMs in ts.concentricStartMs..ts.lockoutMs -> {
                    val span = (ts.lockoutMs - ts.concentricStartMs).coerceAtLeast(1L).toDouble()
                    val u = ((timestampMs - ts.concentricStartMs) / span).coerceIn(0.0, 1.0)
                    Triple(RepPhase.CONCENTRIC, u, interpolateSample(referenceSequence.concentricSamples, u))
                }
                timestampMs in ts.lockoutMs..ts.eccentricStartMs ->
                    Triple(RepPhase.LOCKOUT, 1.0, referenceSequence.concentricSamples.last())
                timestampMs in ts.eccentricStartMs..ts.repEndMs -> {
                    val span = (ts.repEndMs - ts.eccentricStartMs).coerceAtLeast(1L).toDouble()
                    val u = ((timestampMs - ts.eccentricStartMs) / span).coerceIn(0.0, 1.0)
                    Triple(RepPhase.ECCENTRIC, u, interpolateSample(referenceSequence.eccentricSamples, u))
                }
                else ->
                    Triple(RepPhase.RETURN_TO_START, 1.0, referenceSequence.eccentricSamples.last())
            }
        }
    }

    private fun interpolateSample(samples: List<PhasePoseSample>, u: Double): PhasePoseSample {
        if (samples.size == 1) return samples.first()
        val clamped = u.coerceIn(0.0, 1.0)
        val scaled = clamped * (samples.size - 1)
        val idx0 = scaled.toInt().coerceIn(0, samples.lastIndex)
        val idx1 = (idx0 + 1).coerceAtMost(samples.lastIndex)
        val alpha = scaled - idx0
        if (idx0 == idx1 || alpha <= 1e-6) return samples[idx0]
        val a = samples[idx0]
        val b = samples[idx1]

        fun lerpRel(r0: RelativeJointOffset, r1: RelativeJointOffset): RelativeJointOffset = RelativeJointOffset(
            dxByTorso = r0.dxByTorso + (r1.dxByTorso - r0.dxByTorso) * alpha,
            dyByTorso = r0.dyByTorso + (r1.dyByTorso - r0.dyByTorso) * alpha
        )

        fun lerpNullable(v0: Double?, v1: Double?): Double? = when {
            v0 != null && v1 != null -> v0 + (v1 - v0) * alpha
            v0 != null -> v0
            else -> v1
        }

        return PhasePoseSample(
            phaseFraction = clamped,
            shoulder = lerpRel(a.shoulder, b.shoulder),
            elbow = lerpRel(a.elbow, b.elbow),
            wrist = lerpRel(a.wrist, b.wrist),
            knee = lerpRel(a.knee, b.knee),
            ankle = lerpRel(a.ankle, b.ankle),
            hipAngleDeg = lerpNullable(a.hipAngleDeg, b.hipAngleDeg),
            kneeAngleDeg = lerpNullable(a.kneeAngleDeg, b.kneeAngleDeg),
            elbowAngleDeg = lerpNullable(a.elbowAngleDeg, b.elbowAngleDeg),
            backAngleDeg = lerpNullable(a.backAngleDeg, b.backAngleDeg)
        )
    }

    private fun samplePhaseWindowAt(
        windowFrames: List<PoseFrame>,
        startMs: Long,
        endMs: Long,
        u: Double,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): PhasePoseSample? {
        val targetMs = startMs + ((endMs - startMs).coerceAtLeast(0L) * u).toLong()
        val frame = windowFrames.minByOrNull { abs(it.timestampMs - targetMs) } ?: return null
        val farSide = nearSide.opposite()

        fun jointPx(nearIdx: com.example.formcoach.core.pose.LandmarkIndex, farIdx: com.example.formcoach.core.pose.LandmarkIndex): Point2D? {
            return Geometry.effectiveJoint2D(frame, nearIdx, farIdx, thresholds)?.pointPx ?: run {
                val lm = frame.imageLandmark(nearIdx)
                if (lm.visibility > 0.2) Point2D(lm.x * frame.frameWidthPx, lm.y * frame.frameHeightPx) else null
            }
        }

        val hip = jointPx(SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide)) ?: return null
        val sh = jointPx(SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide)) ?: return null
        val torsoLen = hypot(sh.x - hip.x, sh.y - hip.y)
        if (torsoLen < 10.0) return null

        val el = jointPx(SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.elbow(farSide)) ?: sh
        val wr = jointPx(SideLandmarkIndices.wrist(nearSide), SideLandmarkIndices.wrist(farSide)) ?: el
        val kn = jointPx(SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(farSide))
            ?: Point2D(hip.x, hip.y + torsoLen * 0.8)
        val an = jointPx(SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(farSide))
            ?: Point2D(kn.x, kn.y + torsoLen * 0.8)

        fun rel(pt: Point2D): RelativeJointOffset = RelativeJointOffset(
            dxByTorso = (pt.x - hip.x) / torsoLen,
            dyByTorso = (pt.y - hip.y) / torsoLen
        )

        return PhasePoseSample(
            phaseFraction = u,
            shoulder = rel(sh),
            elbow = rel(el),
            wrist = rel(wr),
            knee = rel(kn),
            ankle = rel(an),
            hipAngleDeg = Geometry.hipAngle(frame, nearSide, thresholds)?.degrees,
            kneeAngleDeg = Geometry.kneeAngle(frame, nearSide, thresholds)?.degrees,
            elbowAngleDeg = Geometry.elbowAngle(frame, nearSide, thresholds)?.degrees,
            backAngleDeg = Geometry.backAngle(frame, nearSide, thresholds)?.degrees
        )
    }
}
