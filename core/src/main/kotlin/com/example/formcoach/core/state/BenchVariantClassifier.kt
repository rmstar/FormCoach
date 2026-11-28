package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot

@Serializable
data class BenchClassificationResult(
    val detectedVariant: LiftVariant,
    val cameraViewAngle: CameraViewAngle,
    val isInclineDetected: Boolean,
    val isPausedDetected: Boolean,
    val isCloseGripDetected: Boolean,
    val medianTorsoAngleDeg: Double?,
    val medianTouchDwellMs: Double?,
    val hasHighConfidenceTorsoTracking: Boolean = true
)

/**
 * Classifies Bench Press variations (`FLAT_BENCH`, `PAUSED_BENCH`, `CLOSE_GRIP_BENCH`, `INCLINE_BENCH`)
 * and dominant camera view angle (`SIDE`, `OBLIQUE`, `FRONT_REAR`), reconciling with Gemini's `detected_variant`.
 *
 * Precision guardrail (`CUE-7` / `Section 16 M5`):
 * - `INCLINE_BENCH` is detected when the lying torso segment (`hip -> shoulder`) sits elevated at
 *   `>= bpInclineMinTorsoAngleDeg` (`18°`) with shoulders significantly higher than hips, adjusting
 *   upper-chest touch (`BP-1`) and vertical press path (`BP-3`) expectations so clean incline reps never false-flag.
 * - `PAUSED_BENCH` is auto-detected when `>= 2` counted reps consistently hold a deliberate chest pause
 *   (`medianTouchDwellMs >= bpPausedBenchMinDwellMs + 70 ms` and `minDwellMs >= bpPausedBenchMinDwellMs`),
 *   or when pinned by the user.
 */
object BenchVariantClassifier {

    fun classify(
        frames: List<PoseFrame>,
        completedReps: List<SegmentedRep>,
        nearSide: BodySide,
        fallbackVariant: LiftVariant = LiftVariant.FLAT_BENCH,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): BenchClassificationResult {
        val baseFallback = if (fallbackVariant.liftType == LiftType.BENCH_PRESS) {
            fallbackVariant
        } else {
            LiftVariant.FLAT_BENCH
        }
        val validFrames = frames.filter { it.numPosesDetected > 0 }
        val viewAngle = SquatVariantClassifier.dominantViewAngle(validFrames, thresholds)
        val countedReps = completedReps.filter { it.counted && !it.isFailedRep }

        // When 0 measured reps were segmented, restrict fallback frames to actual bench-pressing posture
        // (at least one visible wrist above the visible shoulders) so standing walk-in / sitting-up frames
        // at the start/end of a clip never falsely trigger INCLINE_BENCH.
        val benchPostureFrames = validFrames.filter { f ->
            val ls = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rs = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lw = f.imageLandmark(LandmarkIndex.LEFT_WRIST)
            val rw = f.imageLandmark(LandmarkIndex.RIGHT_WRIST)
            val shY = when {
                ls.visibility >= thresholds.minLandmarkVisibility && rs.visibility >= thresholds.minLandmarkVisibility -> (ls.y + rs.y) * 0.5
                ls.visibility >= thresholds.minLandmarkVisibility -> ls.y
                rs.visibility >= thresholds.minLandmarkVisibility -> rs.y
                else -> return@filter false
            }
            val wrY = when {
                lw.visibility >= thresholds.minLandmarkVisibility && rw.visibility >= thresholds.minLandmarkVisibility -> minOf(lw.y, rw.y)
                lw.visibility >= thresholds.minLandmarkVisibility -> lw.y
                rw.visibility >= thresholds.minLandmarkVisibility -> rw.y
                else -> return@filter false
            }
            wrY < shY - 0.03
        }
        val sampleFrames = countedReps.flatMap { it.frames }.ifEmpty { benchPostureFrames }
        val farSide = nearSide.opposite()
        val inclineBackAngles = sampleFrames.mapNotNull { f ->
            val sh = Geometry.effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)?.pointPx
                ?: return@mapNotNull null
            val hip = Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx
                ?: return@mapNotNull null
            val backDeg = Geometry.backAngle(f, nearSide, thresholds)?.degrees ?: return@mapNotNull null
            if (sh.y < hip.y - 10.0) backDeg else 0.0
        }
        // In 45° oblique flat bench, arch + perspective can push 3D backAngle slightly above 18° while
        // actual world shoulder elevation above hips stays low (7–16 cm vs >= 21 cm on incline).
        val shoulderElevations3DCm = sampleFrames.mapNotNull { f ->
            val s3 = Geometry.effectiveJoint3D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)
                ?: return@mapNotNull null
            val h3 = Geometry.effectiveJoint3D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)
                ?: return@mapNotNull null
            val torsoLenM = kotlin.math.sqrt(
                (s3.x - h3.x) * (s3.x - h3.x) +
                    (s3.y - h3.y) * (s3.y - h3.y) +
                    (s3.z - h3.z) * (s3.z - h3.z)
            )
            if (torsoLenM < 0.15) return@mapNotNull null
            // MediaPipe world Y points downward: shoulders above hips => (h3.y - s3.y) > 0
            (h3.y - s3.y) * 100.0
        }
        val medianTorsoDeg = medianOrNull(inclineBackAngles)
        val medianShoulderElevation3DCm = medianOrNull(shoulderElevations3DCm)
        val torsoTrackingCoverage = if (validFrames.isNotEmpty()) {
            inclineBackAngles.size.toDouble() / validFrames.size.toDouble()
        } else {
            0.0
        }
        // CUE-7: require enough visible shoulder/hip samples so noisy low-visibility / black-on-black frames
        // never trigger a false INCLINE_BENCH label.
        val hasSufficientTorsoSamples = inclineBackAngles.size >= 10 &&
            (countedReps.isNotEmpty() || (inclineBackAngles.size >= 15 && torsoTrackingCoverage >= 0.35))
        val hasHighConfidenceTorsoTracking = hasSufficientTorsoSamples &&
            viewAngle == CameraViewAngle.SIDE &&
            countedReps.isNotEmpty()
        val meetsElevationGate = medianShoulderElevation3DCm == null ||
            medianShoulderElevation3DCm >= thresholds.bpInclineMinShoulderElevationCm
        val isIncline = viewAngle != CameraViewAngle.FRONT_REAR &&
            hasSufficientTorsoSamples &&
            medianTorsoDeg != null &&
            medianTorsoDeg in thresholds.bpInclineMinTorsoAngleDeg..55.0 &&
            meetsElevationGate

        val repDwellsMs = countedReps.map { it.bottomDwellSec * 1000.0 }
        val medianDwellMs = medianOrNull(repDwellsMs)
        val isPaused = repDwellsMs.size >= 2 &&
            medianDwellMs != null &&
            medianDwellMs >= thresholds.bpPausedBenchMinDwellMs + 60.0 &&
            repDwellsMs.count { it >= thresholds.bpPausedBenchMinDwellMs } >= (repDwellsMs.size - 1).coerceAtLeast(2)

        // Measure grip width during the upper-press / lockout portion of the rep where both wrists are clearly
        // above the shoulders. When 2D shoulder span is wide (>= 45% of 2D torso length), use 2D pixel ratio;
        // when steep side-oblique / side foreshortening narrows 2D shoulder span (< 45% of torso), use 3D metric
        // world shoulder (>= 24 cm) vs wrist span so foreshortened shoulders never inflate 2D wr/sh.
        val closeGripRatios = sampleFrames.mapNotNull { f ->
            val ls = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
            val rs = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
            val lw = f.imageLandmark(LandmarkIndex.LEFT_WRIST)
            val rw = f.imageLandmark(LandmarkIndex.RIGHT_WRIST)
            val lh = f.imageLandmark(LandmarkIndex.LEFT_HIP)
            val rh = f.imageLandmark(LandmarkIndex.RIGHT_HIP)
            val minGripVis = minOf(thresholds.minLandmarkVisibility, 0.45)
            if (minOf(ls.visibility, rs.visibility, lw.visibility, rw.visibility) < minGripVis) {
                return@mapNotNull null
            }
            val shMidX = (ls.x + rs.x) * 0.5
            val shMidY = (ls.y + rs.y) * 0.5
            val wrMidY = (lw.y + rw.y) * 0.5
            if (shMidY - wrMidY < 0.05) return@mapNotNull null
            val hpMidX = (lh.x + rh.x) * 0.5
            val hpMidY = (lh.y + rh.y) * 0.5
            val torsoPx = hypot(
                (shMidX - hpMidX) * f.frameWidthPx,
                (shMidY - hpMidY) * f.frameHeightPx
            )
            val shSpanPx = hypot(
                (ls.x - rs.x) * f.frameWidthPx,
                (ls.y - rs.y) * f.frameHeightPx
            )
            val wrSpanPx = hypot(
                (lw.x - rw.x) * f.frameWidthPx,
                (lw.y - rw.y) * f.frameHeightPx
            )
            if (viewAngle != CameraViewAngle.SIDE && shSpanPx >= 0.05 * f.frameWidthPx && shSpanPx >= 0.45 * torsoPx) {
                if (minOf(ls.visibility, rs.visibility, lw.visibility, rw.visibility) < thresholds.minLandmarkVisibility) {
                    return@mapNotNull null
                }
                wrSpanPx / shSpanPx
            } else {
                val wrSpanNorm = hypot(lw.x - rw.x, lw.y - rw.y)
                if (wrSpanNorm < 0.03) return@mapNotNull null
                val ls3 = f.worldLandmark(LandmarkIndex.LEFT_SHOULDER)
                val rs3 = f.worldLandmark(LandmarkIndex.RIGHT_SHOULDER)
                val lw3 = f.worldLandmark(LandmarkIndex.LEFT_WRIST)
                val rw3 = f.worldLandmark(LandmarkIndex.RIGHT_WRIST)
                val sh3 = kotlin.math.sqrt(
                    (ls3.x - rs3.x) * (ls3.x - rs3.x) +
                        (ls3.y - rs3.y) * (ls3.y - rs3.y) +
                        (ls3.z - rs3.z) * (ls3.z - rs3.z)
                )
                if (sh3 < 0.24) return@mapNotNull null
                val wr3 = kotlin.math.sqrt(
                    (lw3.x - rw3.x) * (lw3.x - rw3.x) +
                        (lw3.y - rw3.y) * (lw3.y - rw3.y) +
                        (lw3.z - rw3.z) * (lw3.z - rw3.z)
                )
                wr3 / sh3
            }
        }
        val medGripRatio = if (closeGripRatios.size >= 5) medianOrNull(closeGripRatios) else null
        val isCloseGrip = medGripRatio != null && medGripRatio <= thresholds.bpCloseGripMaxWristToShoulderRatio

        val resolvedVariant = when {
            baseFallback != LiftVariant.FLAT_BENCH -> baseFallback
            isIncline -> LiftVariant.INCLINE_BENCH
            isCloseGrip -> LiftVariant.CLOSE_GRIP_BENCH
            isPaused -> LiftVariant.PAUSED_BENCH
            else -> LiftVariant.FLAT_BENCH
        }

        return BenchClassificationResult(
            detectedVariant = resolvedVariant,
            cameraViewAngle = viewAngle,
            isInclineDetected = isIncline,
            isPausedDetected = isPaused,
            isCloseGripDetected = isCloseGrip,
            medianTorsoAngleDeg = medianTorsoDeg,
            medianTouchDwellMs = medianDwellMs,
            hasHighConfidenceTorsoTracking = hasHighConfidenceTorsoTracking
        )
    }

    fun parseModelVariant(raw: String?): LiftVariant? {
        if (raw.isNullOrBlank()) return null
        val norm = raw.trim().uppercase().replace("-", "_").replace(" ", "_")
        return when {
            norm.contains("INCLINE") -> LiftVariant.INCLINE_BENCH
            norm.contains("CLOSE_GRIP") || norm.contains("NARROW_GRIP") || norm.contains("CLOSE") -> LiftVariant.CLOSE_GRIP_BENCH
            norm.contains("PAUSE") || norm.contains("COMPETITION_BENCH") -> LiftVariant.PAUSED_BENCH
            norm.contains("FLAT") || norm.contains("BENCH") -> LiftVariant.FLAT_BENCH
            else -> null
        }
    }

    fun reconcileWithModelVariant(
        kinematic: BenchClassificationResult,
        modelDetectedVariantRaw: String?,
        userPinnedVariant: Boolean = false,
        pinnedVariant: LiftVariant = LiftVariant.FLAT_BENCH
    ): LiftVariant {
        if (userPinnedVariant && pinnedVariant.liftType == LiftType.BENCH_PRESS) {
            return pinnedVariant
        }
        val modelVariant = parseModelVariant(modelDetectedVariantRaw) ?: return kinematic.detectedVariant
        return when {
            modelVariant == LiftVariant.INCLINE_BENCH -> LiftVariant.INCLINE_BENCH
            // Only let kinematic incline override an explicit Gemini FLAT_BENCH when side-view torso tracking
            // is high-confidence; oblique/foot-end perspective foreshortening must never override Gemini FLAT_BENCH.
            kinematic.isInclineDetected && kinematic.hasHighConfidenceTorsoTracking -> LiftVariant.INCLINE_BENCH
            modelVariant == LiftVariant.CLOSE_GRIP_BENCH || kinematic.isCloseGripDetected -> LiftVariant.CLOSE_GRIP_BENCH
            kinematic.isPausedDetected -> LiftVariant.PAUSED_BENCH
            modelVariant == LiftVariant.PAUSED_BENCH -> {
                val medDwell = kinematic.medianTouchDwellMs ?: 0.0
                if (medDwell >= 200.0) LiftVariant.PAUSED_BENCH else kinematic.detectedVariant
            }
            else -> modelVariant
        }
    }

    private fun medianOrNull(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5
    }
}
