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
 * Structured, lift-specific camera placement & angle guidance tailored for MediaPipe BlazePose
 * landmark visibility (avoiding 45 lb bumper-plate occlusion, rack uprights, and mirror ghosts).
 */
data class LiftCameraSetupGuide(
    val liftType: LiftType,
    val optimalAngleBadge: String,
    val quickBannerTip: String,
    val recommendedAngleDegRange: Pair<Float, Float>, // 0° = straight in front of lifter, 90° = pure side profile
    val heightRecommendation: String,
    val distanceRecommendation: String,
    val poseAccuracyReason: String,
    val avoidTip: String,
    val alternateViewNote: String? = null
)

/**
 * Evaluates Section 5.2 Framing Assistant checks (FRM-1..9).
 */
object FramingEvaluator {

    /** The camera screen's hint for a squat seen from the front or behind, with both depth and hip shift on. */
    const val SQUAT_FRONT_REAR_GUIDANCE =
        "Front/rear view — tracking depth, knee cave & hip shift (use 20°–45° front-oblique or side for bar path)."

    /** DPT-4: depth off, hip shift on (ADR 19 opt-in). */
    const val SQUAT_FRONT_REAR_GUIDANCE_DEPTH_NOT_MEASURED =
        "Front/rear view — tracking knee cave & hip shift (use 20°–45° front-oblique or side for bar path)."

    /** M_FRM3 / ADR 19: depth on, hip shift off (default for SQ-11). */
    const val SQUAT_FRONT_REAR_GUIDANCE_HIP_SHIFT_NOT_MEASURED =
        "Front/rear view — tracking depth & knee cave (use 20°–45° front-oblique or side for bar path)."

    /** M_FRM3 / DPT-4 / ADR 19: default when neither squat depth nor lateral hip shift is measured on the phone. */
    const val SQUAT_FRONT_REAR_GUIDANCE_KNEE_CAVE_ONLY =
        "Front/rear view — tracking knee cave (use 20°–45° front-oblique or side for bar path)."

    fun squatFrontRearGuidance(
        phoneMeasuresSquatDepth: Boolean,
        phoneMeasuresSquatHipShift: Boolean = true
    ): String = when {
        phoneMeasuresSquatDepth && phoneMeasuresSquatHipShift -> SQUAT_FRONT_REAR_GUIDANCE
        phoneMeasuresSquatDepth -> SQUAT_FRONT_REAR_GUIDANCE_HIP_SHIFT_NOT_MEASURED
        phoneMeasuresSquatHipShift -> SQUAT_FRONT_REAR_GUIDANCE_DEPTH_NOT_MEASURED
        else -> SQUAT_FRONT_REAR_GUIDANCE_KNEE_CAVE_ONLY
    }

    fun cameraSetupGuideFor(liftType: LiftType): LiftCameraSetupGuide = when (liftType) {
        LiftType.BACK_SQUAT -> LiftCameraSetupGuide(
            liftType = LiftType.BACK_SQUAT,
            optimalAngleBadge = "20°–45° Front-Oblique (or 90° Side)",
            quickBannerTip = "Best: 20°–45° front-oblique with 45 lb plates (or 90° side) • Hip height • 2.5–4 m",
            recommendedAngleDegRange = 35f to 80f, // 0°=front, 90°=side -> 35°..80° from front (10°..55° forward of side)
            heightRecommendation = "Hip height (85–100 cm)",
            distanceRecommendation = "2.5–4.0 m away (head to bare feet / shoes visible)",
            poseAccuracyReason = "Large 45 lb bumper plates hide your head and shoulders in a strict 90° side view. Angling 20°–45° toward your front keeps shoulders, chest, knees, and feet unobstructed.",
            avoidTip = "Avoid rack uprights blocking your front foot and wall mirrors directly behind the bar.",
            alternateViewNote = "Front view (0°) is also supported to check knee cave & hip shift."
        )
        LiftType.DEADLIFT -> LiftCameraSetupGuide(
            liftType = LiftType.DEADLIFT,
            optimalAngleBadge = "75°–90° Side View",
            quickBannerTip = "Best: 75°–90° side view (slight front angle with wide plates) • Hip-to-knee height",
            recommendedAngleDegRange = 70f to 90f,
            heightRecommendation = "Hip-to-knee height (70–90 cm)",
            distanceRecommendation = "2.5–4.0 m away (plates on floor to full standing lockout)",
            poseAccuracyReason = "A near-pure side profile lets pose tracking measure exact back angle, hip hinge, shin verticality, and bar-to-shin setup distance without foreshortening.",
            avoidTip = "Avoid filming straight from the front/back or placing the phone flat on the floor tilting sharply upward."
        )
        LiftType.BENCH_PRESS -> LiftCameraSetupGuide(
            liftType = LiftType.BENCH_PRESS,
            optimalAngleBadge = "35°–55° Foot-Side Oblique",
            quickBannerTip = "Best: 35°–55° angle from the foot end • Slightly above bench-pad height • 1.5–2.5 m",
            recommendedAngleDegRange = 35f to 55f,
            heightRecommendation = "Slightly above bench-pad height (angled slightly down so your head stays visible)",
            distanceRecommendation = "1.5–2.5 m away (fill ~38–50% of frame height; shoulders, hips & lockout visible)",
            poseAccuracyReason = "A 35°–55° angle from the foot end, slightly above bench-pad height and close enough to fill ~38–50% of frame height, keeps your head visible above your chest arch and keeps 45–55 lb bumper plates from hiding your wrists, forearms, and elbows.",
            avoidTip = "Avoid filming straight-on from the foot end (knees block your torso and plates sit edge-on) or pure 90° side where plates hide your wrists and forearms.",
            alternateViewNote = null
        )
        LiftType.OVERHEAD_PRESS -> LiftCameraSetupGuide(
            liftType = LiftType.OVERHEAD_PRESS,
            optimalAngleBadge = "70°–90° Side (or Slight Front-Oblique)",
            quickBannerTip = "Best: 70°–90° side view • Chest height • Leave full arm-reach above head",
            recommendedAngleDegRange = 65f to 90f,
            heightRecommendation = "Chest height (110–130 cm)",
            distanceRecommendation = "2.5–4.0 m away (leave ≥ 1.2× arm reach above your head)",
            poseAccuracyReason = "Captures forearm stacking at the rack, bar path around your face, torso layback, and overhead lockout without plates hiding your chin/shoulders.",
            avoidTip = "Avoid standing so close that your hands clip out of the top of the frame at lockout.",
            alternateViewNote = "Front view (0°) is also supported to check uneven arm lockout."
        )
    }

    fun liftCameraGuidance(liftType: LiftType): String = cameraSetupGuideFor(liftType).let { g ->
        "${g.optimalAngleBadge} • ${g.heightRecommendation} • ${g.distanceRecommendation}. ${g.poseAccuracyReason}"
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

        val bilateralUpperVisible = listOf(ls, rs, lh, rh)
            .all { it.visibility >= thresholds.frmMinVisibility }
        val hipXDiffRatio = abs(lh.x - rh.x) * frame.frameWidthPx / torsoLenPx
        val bilateralLowerVisible = bilateralUpperVisible && listOf(lk, rk, la, ra)
            .all { it.visibility >= thresholds.frmMinVisibility }
        val ankleXDiffRatio = abs(la.x - ra.x) * frame.frameWidthPx / torsoLenPx
        val ankleYDiffRatio = abs(la.y - ra.y) * frame.frameHeightPx / torsoLenPx
        val isStandingFrontOrRear = bilateralLowerVisible &&
            (shoulderXDiffPx / torsoLenPx) >= thresholds.frmFrontViewMinShoulderTorsoRatio &&
            ankleXDiffRatio >= 0.30 &&
            ankleYDiffRatio <= 0.15
        // Bench press / seated straight-on views foreshorten the torso vertically so shoulders & hips align
        // vertically along the bench (|shoulderMidX - hipMidX| / torsoLenPx <= frmBenchStraightOnMaxTorsoXRatio),
        // whereas a 35°–55° oblique bench runs diagonally across the frame (> 0.60) even when torsoLenPx is small.
        val torsoHorizAlignRatio = abs(shoulderMidX - hipMidX) / torsoLenPx
        val isBenchStraightOn = bilateralUpperVisible &&
            (shoulderXDiffPx / torsoLenPx) >= thresholds.frmBenchStraightOnMinShoulderTorsoRatio &&
            hipXDiffRatio >= 0.50 &&
            torsoHorizAlignRatio <= thresholds.frmBenchStraightOnMaxTorsoXRatio
        return if (isStandingFrontOrRear || isBenchStraightOn) CameraViewAngle.FRONT_REAR else CameraViewAngle.OBLIQUE
    }

    /** FRM-1: the landmarks that must be seen, inside the picture's margin, for the whole body to count as in the picture. */
    fun requiredBodyLandmarks(liftType: LiftType, nearSide: BodySide): List<LandmarkIndex> =
        if (liftType == LiftType.BENCH_PRESS) {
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

    /** FRM-1 (TRK-6): why the whole body does not count as in the picture. */
    data class BodyVisibilityProblems(
        /** Needed landmarks inside the margin at the picture's edge, or outside the picture. */
        val atEdge: List<LandmarkIndex>,
        /** Needed landmarks inside the picture that the tracker reports below the minimum visibility. */
        val hidden: List<LandmarkIndex>
    )

    /**
     * FRM-1 (TRK-6): which needed landmarks keep the body from counting as fully in the picture, and how. A
     * landmark past the margin counts as at the edge whatever its visibility: the tracker usually reports a part
     * that left the picture as hard to see too, and the fix is the edge.
     */
    fun bodyVisibilityProblems(
        frame: PoseFrame,
        liftType: LiftType,
        nearSide: BodySide = BodySide.LEFT,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): BodyVisibilityProblems {
        val margin = thresholds.frmFrameMarginRatio
        val atEdge = mutableListOf<LandmarkIndex>()
        val hidden = mutableListOf<LandmarkIndex>()
        if (frame.numPosesDetected >= 1) {
            for (idx in requiredBodyLandmarks(liftType, nearSide)) {
                val lm = frame.imageLandmark(idx)
                val insideMargin = lm.x in margin..(1.0 - margin) && lm.y in margin..(1.0 - margin)
                if (!insideMargin) atEdge += idx else if (lm.visibility < thresholds.frmMinVisibility) hidden += idx
            }
        }
        return BodyVisibilityProblems(atEdge, hidden)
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
        val requiredIndices = requiredBodyLandmarks(liftType, nearSide)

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
        // Bench press tracks best from a 35°–55° foot-side oblique (plates stay clear of wrists/elbows);
        // pure 90° side allows 45–55 lb plates to hide wrists/head/shoulders, while straight-on head/foot views
        // cause foreground knees to corrupt wrist tracking.
        val sideViewDetected = if (liftType == LiftType.BENCH_PRESS) {
            viewAngle == CameraViewAngle.OBLIQUE
        } else {
            viewAngle == CameraViewAngle.SIDE
        }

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
                squatFrontRearGuidance(
                    phoneMeasuresSquatDepth = thresholds.phoneMeasuresSquatDepth,
                    phoneMeasuresSquatHipShift = thresholds.phoneMeasuresSquatHipShift
                )
            !sideViewDetected && liftType == LiftType.BACK_SQUAT && viewAngle == CameraViewAngle.OBLIQUE ->
                "Oblique angle — good plate visibility (tracks reps, speed & AI video; 90° side adds sagittal angles)."
            !sideViewDetected && liftType == LiftType.BENCH_PRESS && viewAngle == CameraViewAngle.FRONT_REAR ->
                "Camera is straight on — move to a 35°–55° angle toward the foot end so knees and plates stay clear of your arms."
            !sideViewDetected && liftType == LiftType.BENCH_PRESS && viewAngle == CameraViewAngle.SIDE ->
                "Camera is straight from the side — move to a 35°–55° angle toward the foot end so plates don't hide your arms."
            !sideViewDetected && liftType == LiftType.OVERHEAD_PRESS && viewAngle == CameraViewAngle.FRONT_REAR ->
                "Front/rear view — tracking bar tilt & lockout symmetry (use 70°–90° side view for bar path & layback)."
            !sideViewDetected -> "Rotate toward a 70°–90° side view for best joint-angle accuracy."
            !barRegionVisible && liftType == LiftType.OVERHEAD_PRESS ->
                "Step back or tilt phone slightly up to leave room above your head for full overhead lockout."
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
            LiftType.OVERHEAD_PRESS -> hasOverheadPressHeadroom(frame, nearSide, torsoLenPx, thresholds)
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

    /**
     * FRM-6 (M_FRM2): true when there is enough space above the lifter's nose for full overhead press lockout
     * including a standard 45 cm plate. Combines the legacy arm-length clearance check with the torso-ratio
     * threshold `frmOhpMinHeadroomTorsoRatio` (0.0 disables the torso-ratio floor).
     */
    fun hasOverheadPressHeadroom(
        frame: PoseFrame,
        nearSide: BodySide,
        torsoLenPx: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Boolean {
        val nose = frame.imageLandmark(LandmarkIndex.NOSE)
        if (nose.visibility < thresholds.frmMinVisibility || !nose.y.isFinite()) return false
        val frameH = frame.frameHeightPx.coerceAtLeast(1)
        val shoulder = frame.imageLandmark(SideLandmarkIndices.shoulder(nearSide))
        val wrist = frame.imageLandmark(SideLandmarkIndices.wrist(nearSide))
        val measuredReachPx = Geometry.measuredArmSegmentReachPx(frame, nearSide, thresholds)
        val approxArmLenNorm = when {
            torsoLenPx > 10.0 && measuredReachPx != null ->
                (maxOf(torsoLenPx * 0.48, minOf(measuredReachPx, torsoLenPx * 0.62))) / frameH
            torsoLenPx > 10.0 ->
                (torsoLenPx * 0.48) / frameH
            else ->
                hypot(shoulder.x - wrist.x, shoulder.y - wrist.y).coerceAtLeast(0.10)
        }
        val legacyRequired = thresholds.frmOhpClearanceArmLengths * approxArmLenNorm
        val ratio = thresholds.frmOhpMinHeadroomTorsoRatio
        val torsoRequired = if (ratio.isFinite() && ratio > 0.0 && torsoLenPx > 10.0 && frame.frameHeightPx > 0) {
            (ratio * torsoLenPx) / frame.frameHeightPx
        } else {
            0.0
        }
        return nose.y >= maxOf(legacyRequired, torsoRequired)
    }

    /** Pixel distance between the shoulder midpoint and hip midpoint in [frame]. */
    fun torsoLengthPx(frame: PoseFrame): Double {
        val ls = frame.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
        val rs = frame.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
        val lh = frame.imageLandmark(LandmarkIndex.LEFT_HIP)
        val rh = frame.imageLandmark(LandmarkIndex.RIGHT_HIP)
        val dx = ((ls.x + rs.x) - (lh.x + rh.x)) * 0.5 * frame.frameWidthPx
        val dy = ((ls.y + rs.y) - (lh.y + rh.y)) * 0.5 * frame.frameHeightPx
        return hypot(dx, dy)
    }
}
