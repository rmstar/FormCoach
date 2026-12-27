package com.example.formcoach.core.overlay

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.Point2D
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.rules.PersonalBaseline
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * PRD Section 10 (OVL-8):
 * Corrected-pose ghost for static setup faults (`DL-1..DL-5`, `OP-4`, `OP-6`, `BP-2`, `BP-6`).
 * Produces a dashed copy of the lifter's OWN skeleton with the offending segment rotated or
 * translated to the nearest acceptable value while strictly preserving the lifter's measured
 * pixel segment lengths. Never returns a generic avatar and never generates a setup ghost
 * for dynamic concentric/eccentric faults.
 */
@Serializable
data class GhostBoneSegment(
    val name: String,
    val start: NormPoint,
    val end: NormPoint,
    val isAdjustedSegment: Boolean
)

@Serializable
data class CorrectedPoseGhostSpec(
    val faultId: String,
    val label: String,
    val segments: List<GhostBoneSegment>,
    val targetBarPoint: NormPoint? = null
)

object CorrectedPoseGhostCalculator {

    val SUPPORTED_STATIC_SETUP_FAULT_IDS: Set<String> = setOf(
        "DL-1", "DL-2", "DL-3", "DL-4", "DL-5",
        "OP-4", "OP-6",
        "BP-2", "BP-6"
    )

    fun compute(
        faultId: String,
        frame: PoseFrame,
        nearSide: BodySide,
        scalePxPerCm: Double,
        profileHeightCm: Double = 175.0,
        baseline: PersonalBaseline? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): CorrectedPoseGhostSpec? {
        if (faultId !in SUPPORTED_STATIC_SETUP_FAULT_IDS) return null
        val w = frame.frameWidthPx.toDouble()
        val h = frame.frameHeightPx.toDouble()
        if (w <= 1.0 || h <= 1.0 || scalePxPerCm <= 0.0) return null

        val far = nearSide.opposite()
        val shoulder = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(far), thresholds)?.pointPx ?: return null
        val elbow = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.elbow(nearSide), SideLandmarkIndices.elbow(far), thresholds)?.pointPx ?: return null
        val wrist = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.wrist(nearSide), SideLandmarkIndices.wrist(far), thresholds)?.pointPx ?: return null
        val hip = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(far), thresholds)?.pointPx ?: return null
        val knee = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.knee(nearSide), SideLandmarkIndices.knee(far), thresholds)?.pointPx
        val ankle = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.ankle(nearSide), SideLandmarkIndices.ankle(far), thresholds)?.pointPx
        val indexFinger = Geometry.effectiveJoint2D(frame, SideLandmarkIndices.indexFinger(nearSide), SideLandmarkIndices.indexFinger(far), thresholds)?.pointPx

        val toeSign = Geometry.toeDirectionSign(frame, nearSide, thresholds)
        val torsoLen = hypot(shoulder.x - hip.x, shoulder.y - hip.y).coerceAtLeast(10.0)
        val upperArmLen = hypot(elbow.x - shoulder.x, elbow.y - shoulder.y).coerceAtLeast(6.0)
        val forearmLen = hypot(wrist.x - elbow.x, wrist.y - elbow.y).coerceAtLeast(6.0)

        fun toNorm(pt: Point2D): NormPoint = NormPoint(
            x = (pt.x / w).coerceIn(0.0, 1.0),
            y = (pt.y / h).coerceIn(0.0, 1.0)
        )

        fun buildFullBodySegments(
            cShoulder: Point2D,
            cElbow: Point2D,
            cWrist: Point2D,
            cHip: Point2D,
            cKnee: Point2D?,
            cAnkle: Point2D?,
            adjustedNames: Set<String>,
            cIndexFinger: Point2D? = null
        ): List<GhostBoneSegment> = buildList {
            add(GhostBoneSegment("torso", toNorm(cHip), toNorm(cShoulder), "torso" in adjustedNames))
            add(GhostBoneSegment("upper_arm", toNorm(cShoulder), toNorm(cElbow), "upper_arm" in adjustedNames))
            add(GhostBoneSegment("forearm", toNorm(cElbow), toNorm(cWrist), "forearm" in adjustedNames))
            if (cIndexFinger != null) {
                add(GhostBoneSegment("hand", toNorm(cWrist), toNorm(cIndexFinger), "hand" in adjustedNames))
            }
            if (cKnee != null) {
                add(GhostBoneSegment("thigh", toNorm(cHip), toNorm(cKnee), "thigh" in adjustedNames))
                if (cAnkle != null) {
                    add(GhostBoneSegment("shank", toNorm(cKnee), toNorm(cAnkle), "shank" in adjustedNames))
                }
            }
        }

        return when (faultId) {
            "DL-1" -> {
                val mf = Geometry.midfoot(frame, nearSide, scalePxPerCm, profileHeightCm, thresholds)?.pointPx ?: return null
                // Nearest acceptable bar X within ±dl1BarMidfootMaxOffsetCm (targeting dead-center over midfoot)
                val targetWrist = Point2D(mf.x, wrist.y)
                val targetElbow = solveTwoLinkJoint(
                    root = shoulder,
                    target = targetWrist,
                    len1 = upperArmLen,
                    len2 = forearmLen,
                    referenceBendHint = elbow
                )
                // Re-project wrist if arm reach was shorter than target distance so forearmLen is exact
                val finalWrist = enforceLength(targetElbow, targetWrist, forearmLen)
                CorrectedPoseGhostSpec(
                    faultId = faultId,
                    label = "Corrected setup: Bar over mid-foot",
                    segments = buildFullBodySegments(
                        cShoulder = shoulder,
                        cElbow = targetElbow,
                        cWrist = finalWrist,
                        cHip = hip,
                        cKnee = knee,
                        cAnkle = ankle,
                        adjustedNames = setOf("upper_arm", "forearm")
                    ),
                    targetBarPoint = toNorm(finalWrist)
                )
            }

            "DL-2", "DL-3" -> {
                val bar = Geometry.barProxy(frame, nearSide, thresholds)?.pointPx ?: wrist
                // OVL-8: Rotate torso about hip until shoulder sits inside 0..8 cm ahead of bar
                val targetAheadCm = if (faultId == "DL-2") {
                    (thresholds.dl2ShoulderAheadMaxCm - 2.0).coerceIn(2.0, 8.0)
                } else {
                    2.0
                }
                val desiredShoulderX = bar.x + toeSign * targetAheadCm * scalePxPerCm
                val clampedDx = (desiredShoulderX - hip.x).coerceIn(-torsoLen * 0.94, torsoLen * 0.94)
                val dyMag = sqrt((torsoLen * torsoLen - clampedDx * clampedDx).coerceAtLeast(1.0))
                val cShoulder = Point2D(hip.x + clampedDx, hip.y - dyMag)
                val cElbow = solveTwoLinkJoint(
                    root = cShoulder,
                    target = bar,
                    len1 = upperArmLen,
                    len2 = forearmLen,
                    referenceBendHint = elbow
                )
                val cWrist = enforceLength(cElbow, bar, forearmLen)
                CorrectedPoseGhostSpec(
                    faultId = faultId,
                    label = if (faultId == "DL-2") "Corrected setup: Shoulders back over bar" else "Corrected setup: Shoulders forward over bar",
                    segments = buildFullBodySegments(
                        cShoulder = cShoulder,
                        cElbow = cElbow,
                        cWrist = cWrist,
                        cHip = hip,
                        cKnee = knee,
                        cAnkle = ankle,
                        adjustedNames = setOf("torso", "upper_arm", "forearm")
                    ),
                    targetBarPoint = toNorm(cWrist)
                )
            }

            "DL-4", "DL-5" -> {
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
                val targetDeg = if (faultId == "DL-4") {
                    (minAllowed + 3.0).coerceAtMost(maxAllowed)
                } else {
                    (maxAllowed - 3.0).coerceAtLeast(minAllowed)
                }
                val rad = targetDeg * PI / 180.0
                // Keep shoulder stacked slightly ahead of bar; adjust hip height/hinge preserving exact torsoLen
                val cShoulder = shoulder
                val cHip = Point2D(
                    x = cShoulder.x - toeSign * torsoLen * cos(rad),
                    y = cShoulder.y + torsoLen * sin(rad)
                )
                val cKnee = if (knee != null && ankle != null) {
                    val thighLen = hypot(knee.x - hip.x, knee.y - hip.y).coerceAtLeast(8.0)
                    val shankLen = hypot(ankle.x - knee.x, ankle.y - knee.y).coerceAtLeast(8.0)
                    solveTwoLinkJoint(
                        root = cHip,
                        target = ankle,
                        len1 = thighLen,
                        len2 = shankLen,
                        referenceBendHint = knee
                    )
                } else knee
                val cAnkle = if (cKnee != null && knee != null && ankle != null) {
                    val shankLen = hypot(ankle.x - knee.x, ankle.y - knee.y).coerceAtLeast(8.0)
                    enforceLength(cKnee, ankle, shankLen)
                } else ankle

                CorrectedPoseGhostSpec(
                    faultId = faultId,
                    label = "Corrected setup: Back angle ${targetDeg.toInt()}°",
                    segments = buildFullBodySegments(
                        cShoulder = cShoulder,
                        cElbow = elbow,
                        cWrist = wrist,
                        cHip = cHip,
                        cKnee = cKnee,
                        cAnkle = cAnkle,
                        adjustedNames = setOf("torso", "thigh", "shank")
                    ),
                    targetBarPoint = toNorm(wrist)
                )
            }

            "OP-4" -> {
                // Elbows slightly forward of wrist in rack
                val targetLeadPx = (thresholds.op4MinElbowAheadOfWristCm.coerceAtLeast(0.0) + 2.5) * scalePxPerCm
                val desiredDx = (toeSign * targetLeadPx).coerceIn(-forearmLen * 0.85, forearmLen * 0.85)
                val dy = sqrt((forearmLen * forearmLen - desiredDx * desiredDx).coerceAtLeast(1.0))
                val cElbow = Point2D(wrist.x + desiredDx, wrist.y + dy)
                val cShoulder = enforceLength(cElbow, shoulder, upperArmLen)
                CorrectedPoseGhostSpec(
                    faultId = faultId,
                    label = "Corrected rack: Elbows slightly ahead of bar",
                    segments = buildFullBodySegments(
                        cShoulder = cShoulder,
                        cElbow = cElbow,
                        cWrist = wrist,
                        cHip = hip,
                        cKnee = knee,
                        cAnkle = ankle,
                        adjustedNames = setOf("upper_arm", "forearm")
                    ),
                    targetBarPoint = toNorm(wrist)
                )
            }

            "OP-6" -> {
                // Bar stacked on front delts within op6MaxRackForwardCm
                val targetRackOffsetPx = (thresholds.op6MaxRackForwardCm * 0.5) * scalePxPerCm
                val targetWrist = Point2D(shoulder.x + toeSign * targetRackOffsetPx, wrist.y)
                val cElbow = solveTwoLinkJoint(
                    root = shoulder,
                    target = targetWrist,
                    len1 = upperArmLen,
                    len2 = forearmLen,
                    referenceBendHint = elbow
                )
                val finalWrist = enforceLength(cElbow, targetWrist, forearmLen)
                CorrectedPoseGhostSpec(
                    faultId = faultId,
                    label = "Corrected rack: Bar on front shoulders",
                    segments = buildFullBodySegments(
                        cShoulder = shoulder,
                        cElbow = cElbow,
                        cWrist = finalWrist,
                        cHip = hip,
                        cKnee = knee,
                        cAnkle = ankle,
                        adjustedNames = setOf("upper_arm", "forearm")
                    ),
                    targetBarPoint = toNorm(finalWrist)
                )
            }

            "BP-2" -> {
                // Stack wrist vertically over elbow at touch (0 deg from vertical)
                val cWrist = Point2D(elbow.x, elbow.y - forearmLen)
                CorrectedPoseGhostSpec(
                    faultId = faultId,
                    label = "Corrected touch: Vertical forearms",
                    segments = buildFullBodySegments(
                        cShoulder = shoulder,
                        cElbow = elbow,
                        cWrist = cWrist,
                        cHip = hip,
                        cKnee = knee,
                        cAnkle = ankle,
                        adjustedNames = setOf("forearm")
                    ),
                    targetBarPoint = toNorm(cWrist)
                )
            }

            "BP-6" -> {
                // Straighten hand continuation along forearm vector E -> W
                val handRef = indexFinger ?: Point2D(wrist.x, wrist.y - 18.0)
                val handLen = hypot(handRef.x - wrist.x, handRef.y - wrist.y).coerceAtLeast(8.0)
                val ux = (wrist.x - elbow.x) / forearmLen
                val uy = (wrist.y - elbow.y) / forearmLen
                val cHand = Point2D(wrist.x + ux * handLen, wrist.y + uy * handLen)
                CorrectedPoseGhostSpec(
                    faultId = faultId,
                    label = "Corrected grip: Straight wrists",
                    segments = buildFullBodySegments(
                        cShoulder = shoulder,
                        cElbow = elbow,
                        cWrist = wrist,
                        cHip = hip,
                        cKnee = knee,
                        cAnkle = ankle,
                        adjustedNames = setOf("hand"),
                        cIndexFinger = cHand
                    ),
                    targetBarPoint = toNorm(wrist)
                )
            }

            else -> null
        }
    }

    /**
     * Analytical 2D two-link inverse kinematics solver finding joint J at exact distance [len1]
     * from [root] and as close as possible to [len2] from [target], choosing the branch closest
     * to [referenceBendHint].
     */
    private fun solveTwoLinkJoint(
        root: Point2D,
        target: Point2D,
        len1: Double,
        len2: Double,
        referenceBendHint: Point2D
    ): Point2D {
        val dx = target.x - root.x
        val dy = target.y - root.y
        val rawDist = hypot(dx, dy)
        if (rawDist < 1e-4) {
            return Point2D(root.x, root.y + len1)
        }
        val minReach = abs(len1 - len2) + 1e-3
        val maxReach = (len1 + len2) - 1e-3
        if (rawDist >= maxReach) {
            return Point2D(root.x + (dx / rawDist) * len1, root.y + (dy / rawDist) * len1)
        }
        val d = rawDist.coerceIn(minReach, maxReach)
        val cosAlpha = ((len1 * len1 + d * d - len2 * len2) / (2.0 * len1 * d)).coerceIn(-1.0, 1.0)
        val alpha = acos(cosAlpha)
        val baseTheta = atan2(dy, dx)

        val candA = Point2D(root.x + len1 * cos(baseTheta + alpha), root.y + len1 * sin(baseTheta + alpha))
        val candB = Point2D(root.x + len1 * cos(baseTheta - alpha), root.y + len1 * sin(baseTheta - alpha))
        val distA = hypot(candA.x - referenceBendHint.x, candA.y - referenceBendHint.y)
        val distB = hypot(candB.x - referenceBendHint.x, candB.y - referenceBendHint.y)
        return if (distA <= distB) candA else candB
    }

    private fun enforceLength(origin: Point2D, target: Point2D, exactLen: Double): Point2D {
        val dx = target.x - origin.x
        val dy = target.y - origin.y
        val dist = hypot(dx, dy)
        if (dist < 1e-4) return Point2D(origin.x, origin.y - exactLen)
        return Point2D(origin.x + (dx / dist) * exactLen, origin.y + (dy / dist) * exactLen)
    }
}
