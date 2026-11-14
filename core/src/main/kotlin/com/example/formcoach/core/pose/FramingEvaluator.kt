package com.example.formcoach.core.pose

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot

@Serializable
enum class FramingOverallState {
    RED,
    AMBER,
    GREEN
}

@Serializable
enum class CameraViewAngle {
    SIDE,
    OBLIQUE,
    FRONT_REAR
}

@Serializable
data class FramingStatus(
    val fullBodyVisible: Boolean,
    val sideViewDetected: Boolean,
    val distanceOk: Boolean,
    val cameraHeightOk: Boolean,
    val lightingOk: Boolean,
    val barRegionVisible: Boolean,
    val overallState: FramingOverallState,
    val guidanceMessage: String,
    val viewAngle: CameraViewAngle = CameraViewAngle.SIDE
) {
    val allPassed: Boolean
        get() = fullBodyVisible && sideViewDetected && distanceOk && cameraHeightOk && lightingOk && barRegionVisible
}

/**
 * Evaluates Section 5.2 Framing Assistant checks (FRM-1..9).
 */
object FramingEvaluator {

    fun liftCameraGuidance(liftType: LiftType): String = when (liftType) {
        LiftType.BACK_SQUAT ->
            "Place phone at hip height, 2.5–4 m away (side view for full form, or front/rear for knee cave & hip shift)."
        LiftType.DEADLIFT ->
            "Place phone on tripod in side view at hip height, 2.5–4 m away."
        LiftType.OVERHEAD_PRESS ->
            "Place phone in side view at hip height, 2.5–4 m away, leaving clear room above your head for full lockout."
        LiftType.BENCH_PRESS ->
            "Place phone at bench-pad height (55–75 cm), 2–3.5 m away in side view showing shoulder, hips, and full lockout."
    }

    fun classifyViewAngle(
        frame: PoseFrame,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): CameraViewAngle {
        if (frame.numPosesDetected <= 0) return CameraViewAngle.OBLIQUE
        val ls = frame.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
        val rs = frame.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
        val lh = frame.imageLandmark(LandmarkIndex.LEFT_HIP)
        val rh = frame.imageLandmark(LandmarkIndex.RIGHT_HIP)
        val lk = frame.imageLandmark(LandmarkIndex.LEFT_KNEE)
        val rk = frame.imageLandmark(LandmarkIndex.RIGHT_KNEE)
        val la = frame.imageLandmark(LandmarkIndex.LEFT_ANKLE)
        val ra = frame.imageLandmark(LandmarkIndex.RIGHT_ANKLE)

        val shoulderMidX = (ls.x + rs.x) * 0.5 * frame.frameWidthPx
        val shoulderMidY = (ls.y + rs.y) * 0.5 * frame.frameHeightPx
        val hipMidX = (lh.x + rh.x) * 0.5 * frame.frameWidthPx
        val hipMidY = (lh.y + rh.y) * 0.5 * frame.frameHeightPx
        val torsoLenPx = hypot(shoulderMidX - hipMidX, shoulderMidY - hipMidY)
        if (torsoLenPx <= 10.0) return CameraViewAngle.OBLIQUE

        val shoulderDistPx = hypot(
            (ls.x - rs.x) * frame.frameWidthPx,
            (ls.y - rs.y) * frame.frameHeightPx
        )
        val shoulderXDiffPx = abs(ls.x - rs.x) * frame.frameWidthPx
        val isSide = (shoulderDistPx / torsoLenPx) <= maxOf(thresholds.frmSideViewMaxShoulderTorsoRatio, 0.36) &&
            (shoulderXDiffPx / torsoLenPx) <= maxOf(thresholds.frmSideViewMaxShoulderXDiffRatio, 0.30)
        if (isSide) return CameraViewAngle.SIDE

        val bilateralLowerVisible = listOf(ls, rs, lh, rh, lk, rk, la, ra)
            .all { it.visibility >= thresholds.frmMinVisibility }
        val ankleXDiffRatio = abs(la.x - ra.x) * frame.frameWidthPx / torsoLenPx
        val ankleYDiffRatio = abs(la.y - ra.y) * frame.frameHeightPx / torsoLenPx
        val isFrontOrRear = bilateralLowerVisible &&
            (shoulderXDiffPx / torsoLenPx) >= thresholds.frmFrontViewMinShoulderTorsoRatio &&
            ankleXDiffRatio >= 0.30 &&
            ankleYDiffRatio <= 0.15
        return if (isFrontOrRear) CameraViewAngle.FRONT_REAR else CameraViewAngle.OBLIQUE
    }

    fun evaluate(
        frame: PoseFrame,
        liftType: LiftType,
        nearSide: BodySide = BodySide.LEFT,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): FramingStatus {
        val margin = thresholds.frmFrameMarginRatio
        val minVis = thresholds.frmMinVisibility

        // FRM-1: All of nose, shoulders, hips, knees, ankles with visibility >= 0.5 and inside frame with >= 5% margin
        val requiredIndices = if (liftType == LiftType.BENCH_PRESS) {
            listOf(
                SideLandmarkIndices.shoulder(nearSide),
                SideLandmarkIndices.elbow(nearSide),
                SideLandmarkIndices.wrist(nearSide),
                SideLandmarkIndices.hip(nearSide),
                SideLandmarkIndices.knee(nearSide)
            )
        } else {
            listOf(
                LandmarkIndex.NOSE,
                SideLandmarkIndices.shoulder(nearSide),
                SideLandmarkIndices.hip(nearSide),
                SideLandmarkIndices.knee(nearSide),
                SideLandmarkIndices.ankle(nearSide)
            )
        }

        val fullBodyVisible = frame.numPosesDetected >= 1 && requiredIndices.all { idx ->
            val lm = frame.imageLandmark(idx)
            lm.visibility >= minVis &&
                lm.x in margin..(1.0 - margin) &&
                lm.y in margin..(1.0 - margin)
        }

        // FRM-2: Side view detected: shoulder-to-shoulder pixel distance to torso length <= 0.35;
        // both shoulders' x within 10% of torso length of each other
        val ls = frame.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
        val rs = frame.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
        val lh = frame.imageLandmark(LandmarkIndex.LEFT_HIP)
        val rh = frame.imageLandmark(LandmarkIndex.RIGHT_HIP)

        val shoulderMidX = (ls.x + rs.x) * 0.5 * frame.frameWidthPx
        val shoulderMidY = (ls.y + rs.y) * 0.5 * frame.frameHeightPx
        val hipMidX = (lh.x + rh.x) * 0.5 * frame.frameWidthPx
        val hipMidY = (lh.y + rh.y) * 0.5 * frame.frameHeightPx
        val torsoLenPx = hypot(shoulderMidX - hipMidX, shoulderMidY - hipMidY)

        val shoulderDistPx = hypot(
            (ls.x - rs.x) * frame.frameWidthPx,
            (ls.y - rs.y) * frame.frameHeightPx
        )
        val shoulderXDiffPx = abs(ls.x - rs.x) * frame.frameWidthPx

        val viewAngle = classifyViewAngle(frame, thresholds)
        val sideViewDetected = viewAngle == CameraViewAngle.SIDE

        // FRM-3: Lifter's standing pixel height between 45% and 85% of frame height (or horizontal body span for bench)
        val heightRatio = if (liftType == LiftType.BENCH_PRESS) {
            val nose = frame.imageLandmark(LandmarkIndex.NOSE)
            val knee = frame.imageLandmark(SideLandmarkIndices.knee(nearSide))
            hypot(nose.x - knee.x, nose.y - knee.y) * 2.0
        } else {
            val standingHeightPx = Geometry.standingPixelHeight(frame, thresholds)
            if (standingHeightPx != null) {
                standingHeightPx / frame.frameHeightPx
            } else {
                val s = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
                val k = frame.imageLandmark(SideLandmarkIndices.knee(nearSide))
                hypot(s.x - k.x, s.y - k.y) * 1.5
            }
        }
        val distanceOk = heightRatio in thresholds.frmMinStandingHeightRatio..thresholds.frmMaxStandingHeightRatio

        // FRM-4: Camera height perspective sanity check (hip->knee vs knee->ankle ratio within 15% of world ratio, or bench-pad level)
        val cameraHeightOk = evaluateCameraHeight(frame, liftType, nearSide, thresholds)

        // FRM-5: Lighting check
        val lightingOk = frame.personBoxLuminance in thresholds.frmMinLuminance..thresholds.frmMaxLuminance &&
            (frame.backgroundLuminance <= 1.0 ||
                (frame.personBoxLuminance / frame.backgroundLuminance) >= thresholds.frmBacklightMinSubjectToBgRatio)

        // FRM-6: Bar/plates region likely visible
        val barRegionVisible = evaluateBarRegionClearance(frame, liftType, nearSide, torsoLenPx, thresholds)

        val overall = when {
            !fullBodyVisible -> FramingOverallState.RED
            !sideViewDetected || !distanceOk || !cameraHeightOk || !lightingOk || !barRegionVisible -> FramingOverallState.AMBER
            else -> FramingOverallState.GREEN
        }

        val guidance = when {
            !fullBodyVisible -> "Step into the frame so your full body is visible with margin."
            !sideViewDetected && liftType == LiftType.BACK_SQUAT && viewAngle == CameraViewAngle.FRONT_REAR ->
                "Front/rear view — tracking depth, knee cave & hip shift (rotate to side view for bar path)."
            !sideViewDetected && liftType == LiftType.BENCH_PRESS && viewAngle == CameraViewAngle.FRONT_REAR ->
                "Head/foot view — tracking bar tilt & lockout symmetry (rotate to bench-side view for bar path & touch point)."
            !sideViewDetected -> "Rotate the phone so you see me from the side."
            !distanceOk -> if (heightRatio < thresholds.frmMinStandingHeightRatio) {
                "Move the phone closer (2.5–4 m)."
            } else {
                "Move the phone slightly farther back (2.5–4 m)."
            }
            !cameraHeightOk -> if (liftType == LiftType.BENCH_PRESS) {
                "Place the phone near bench-pad height (55–75 cm)."
            } else {
                "Lower/raise the phone to about hip height."
            }
            !lightingOk -> "Improve lighting or avoid strong backlight behind you."
            !barRegionVisible && liftType == LiftType.OVERHEAD_PRESS ->
                "Step back or tilt phone slightly up to leave room above your head for full overhead lockout."
            !barRegionVisible && liftType == LiftType.BENCH_PRESS ->
                "Leave clear space above your chest so full bench lockout fits inside the frame."
            !barRegionVisible -> "Adjust framing so the bar path and floor/overhead region are inside the frame."
            else -> "Ready"
        }

        return FramingStatus(
            fullBodyVisible = fullBodyVisible,
            sideViewDetected = sideViewDetected,
            distanceOk = distanceOk,
            cameraHeightOk = cameraHeightOk,
            lightingOk = lightingOk,
            barRegionVisible = barRegionVisible,
            overallState = overall,
            guidanceMessage = guidance,
            viewAngle = viewAngle
        )
    }

    private fun evaluateCameraHeight(
        frame: PoseFrame,
        liftType: LiftType,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): Boolean {
        if (liftType == LiftType.BENCH_PRESS) {
            val s2 = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
            val h2 = frame.imageLandmark(SideLandmarkIndices.hip(nearSide))
            if (s2.visibility < thresholds.frmMinVisibility || h2.visibility < thresholds.frmMinVisibility) {
                return false
            }
            // Bench-height check without requiring ankle visibility (ankles are often behind rack uprights/plates):
            // torso lies horizontal or inclined (<= 50 deg) and sits within comfortable mid-frame vertical bounds.
            val dxPx = abs(s2.x - h2.x) * frame.frameWidthPx
            val dyPx = abs(s2.y - h2.y) * frame.frameHeightPx
            val benchAngleReasonable = dxPx <= 8.0 || dyPx <= dxPx * 1.25
            return benchAngleReasonable && s2.y in 0.12..0.90 && h2.y in 0.12..0.92
        }
        val h2 = frame.imageLandmark(SideLandmarkIndices.hip(nearSide))
        val k2 = frame.imageLandmark(SideLandmarkIndices.knee(nearSide))
        val a2 = frame.imageLandmark(SideLandmarkIndices.ankle(nearSide))
        if (h2.visibility < thresholds.frmMinVisibility ||
            k2.visibility < thresholds.frmMinVisibility ||
            a2.visibility < thresholds.frmMinVisibility
        ) {
            return false
        }
        val pxHipToKnee = abs(k2.y - h2.y) * frame.frameHeightPx
        val pxKneeToAnkle = abs(a2.y - k2.y) * frame.frameHeightPx
        if (pxKneeToAnkle < 5.0) return false
        val pixelRatio = pxHipToKnee / pxKneeToAnkle

        val h3 = frame.worldLandmark(SideLandmarkIndices.hip(nearSide))
        val k3 = frame.worldLandmark(SideLandmarkIndices.knee(nearSide))
        val a3 = frame.worldLandmark(SideLandmarkIndices.ankle(nearSide))
        val worldHipToKneeVert = abs(k3.y - h3.y)
        val worldKneeToAnkleVert = abs(a3.y - k3.y)
        val worldRatio = if (worldKneeToAnkleVert > 1e-3) worldHipToKneeVert / worldKneeToAnkleVert else pixelRatio

        val relDiff = abs(pixelRatio - worldRatio) / worldRatio.coerceAtLeast(0.1)
        return relDiff <= thresholds.frmPerspectiveRatioTolerance
    }

    private fun evaluateBarRegionClearance(
        frame: PoseFrame,
        liftType: LiftType,
        nearSide: BodySide,
        torsoLenPx: Double,
        thresholds: ThresholdConfig
    ): Boolean {
        return when (liftType) {
            LiftType.DEADLIFT, LiftType.BACK_SQUAT -> {
                val ankle = frame.imageLandmark(SideLandmarkIndices.ankle(nearSide))
                ankle.visibility >= thresholds.frmMinVisibility &&
                    (1.0 - ankle.y) >= thresholds.frmBottomMarginRatio
            }
            LiftType.OVERHEAD_PRESS -> {
                val nose = frame.imageLandmark(LandmarkIndex.NOSE)
                val shoulder = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
                val wrist = frame.imageLandmark(SideLandmarkIndices.wrist(nearSide))
                val measuredReachPx = Geometry.measuredArmSegmentReachPx(frame, nearSide, thresholds)
                val approxArmLenNorm = when {
                    torsoLenPx > 10.0 && measuredReachPx != null ->
                        (maxOf(torsoLenPx * 0.48, minOf(measuredReachPx, torsoLenPx * 0.62))) / frame.frameHeightPx.coerceAtLeast(1)
                    torsoLenPx > 10.0 ->
                        (torsoLenPx * 0.48) / frame.frameHeightPx.coerceAtLeast(1)
                    else ->
                        hypot(shoulder.x - wrist.x, shoulder.y - wrist.y).coerceAtLeast(0.10)
                }
                val requiredTopClearance = thresholds.frmOhpClearanceArmLengths * approxArmLenNorm
                nose.visibility >= thresholds.frmMinVisibility && nose.y >= requiredTopClearance
            }
            LiftType.BENCH_PRESS -> {
                val shoulder = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
                val hip = frame.imageLandmark(SideLandmarkIndices.hip(nearSide))
                val wrist = frame.imageLandmark(SideLandmarkIndices.wrist(nearSide))
                val approxLockoutTopY = if (torsoLenPx > 10.0) {
                    shoulder.y - ((torsoLenPx * 0.85) / frame.frameHeightPx.coerceAtLeast(1))
                } else {
                    wrist.y
                }
                shoulder.visibility >= thresholds.frmMinVisibility &&
                    hip.visibility >= thresholds.frmMinVisibility &&
                    wrist.visibility >= thresholds.frmMinVisibility &&
                    wrist.y >= thresholds.frmFrameMarginRatio &&
                    approxLockoutTopY >= thresholds.frmFrameMarginRatio * 0.5
            }
        }
    }
}
