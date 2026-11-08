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
data class FramingStatus(
    val fullBodyVisible: Boolean,
    val sideViewDetected: Boolean,
    val distanceOk: Boolean,
    val cameraHeightOk: Boolean,
    val lightingOk: Boolean,
    val barRegionVisible: Boolean,
    val overallState: FramingOverallState,
    val guidanceMessage: String
) {
    val allPassed: Boolean
        get() = fullBodyVisible && sideViewDetected && distanceOk && cameraHeightOk && lightingOk && barRegionVisible
}

/**
 * Evaluates Section 5.2 Framing Assistant checks (FRM-1..9).
 */
object FramingEvaluator {

    fun liftCameraGuidance(liftType: LiftType): String = when (liftType) {
        LiftType.DEADLIFT, LiftType.BACK_SQUAT, LiftType.OVERHEAD_PRESS ->
            "Place phone on tripod in side view at hip height, 2.5–4 m away."
        LiftType.BENCH_PRESS ->
            "Place phone in side view at bench height, 2–3 m away, showing full bar path and hips."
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

        val sideViewDetected = torsoLenPx > 10.0 &&
            (shoulderDistPx / torsoLenPx) <= thresholds.frmSideViewMaxShoulderTorsoRatio &&
            (shoulderXDiffPx / torsoLenPx) <= thresholds.frmSideViewMaxShoulderXDiffRatio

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

        // FRM-4: Camera height perspective sanity check (hip->knee vs knee->ankle ratio within 15% of world ratio)
        val cameraHeightOk = evaluateCameraHeight(frame, nearSide, thresholds)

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
            !sideViewDetected -> "Rotate the phone so you see me from the side."
            !distanceOk -> if (heightRatio < thresholds.frmMinStandingHeightRatio) {
                "Move the phone closer (2.5–4 m)."
            } else {
                "Move the phone slightly farther back (2.5–4 m)."
            }
            !cameraHeightOk -> "Lower/raise the phone to about hip height."
            !lightingOk -> "Improve lighting or avoid strong backlight behind you."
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
            guidanceMessage = guidance
        )
    }

    private fun evaluateCameraHeight(
        frame: PoseFrame,
        nearSide: BodySide,
        thresholds: ThresholdConfig
    ): Boolean {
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
                val approxArmLenNorm = if (torsoLenPx > 10.0) {
                    (torsoLenPx * 0.48) / frame.frameHeightPx
                } else {
                    hypot(shoulder.x - wrist.x, shoulder.y - wrist.y).coerceAtLeast(0.10)
                }
                val requiredTopClearance = thresholds.frmOhpClearanceArmLengths * approxArmLenNorm
                nose.visibility >= thresholds.frmMinVisibility && nose.y >= requiredTopClearance
            }
            LiftType.BENCH_PRESS -> {
                val shoulder = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
                val hip = frame.imageLandmark(SideLandmarkIndices.hip(nearSide))
                val wrist = frame.imageLandmark(SideLandmarkIndices.wrist(nearSide))
                shoulder.visibility >= thresholds.frmMinVisibility &&
                    hip.visibility >= thresholds.frmMinVisibility &&
                    wrist.visibility >= thresholds.frmMinVisibility &&
                    wrist.y >= thresholds.frmFrameMarginRatio
            }
        }
    }
}
