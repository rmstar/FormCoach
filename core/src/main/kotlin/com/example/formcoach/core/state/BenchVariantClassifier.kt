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

@Serializable
data class BenchClassificationResult(
    val detectedVariant: LiftVariant,
    val cameraViewAngle: CameraViewAngle,
    val isInclineDetected: Boolean,
    val isPausedDetected: Boolean,
    val isCloseGripDetected: Boolean,
    val medianTorsoAngleDeg: Double?,
    val medianTouchDwellMs: Double?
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

        val sampleFrames = countedReps.flatMap { it.frames }.ifEmpty { validFrames }
        val farSide = nearSide.opposite()
        val inclineBackAngles = sampleFrames.mapNotNull { f ->
            val sh = Geometry.effectiveJoint2D(f, SideLandmarkIndices.shoulder(nearSide), SideLandmarkIndices.shoulder(farSide), thresholds)?.pointPx
                ?: return@mapNotNull null
            val hip = Geometry.effectiveJoint2D(f, SideLandmarkIndices.hip(nearSide), SideLandmarkIndices.hip(farSide), thresholds)?.pointPx
                ?: return@mapNotNull null
            val backDeg = Geometry.backAngle(f, nearSide, thresholds)?.degrees ?: return@mapNotNull null
            if (sh.y < hip.y - 10.0) backDeg else 0.0
        }
        val medianTorsoDeg = medianOrNull(inclineBackAngles)
        val isIncline = viewAngle != CameraViewAngle.FRONT_REAR &&
            medianTorsoDeg != null &&
            medianTorsoDeg in thresholds.bpInclineMinTorsoAngleDeg..55.0

        val repDwellsMs = countedReps.map { it.bottomDwellSec * 1000.0 }
        val medianDwellMs = medianOrNull(repDwellsMs)
        val isPaused = repDwellsMs.size >= 2 &&
            medianDwellMs != null &&
            medianDwellMs >= thresholds.bpPausedBenchMinDwellMs + 60.0 &&
            repDwellsMs.count { it >= thresholds.bpPausedBenchMinDwellMs } >= (repDwellsMs.size - 1).coerceAtLeast(2)

        val closeGripRatios = if (viewAngle == CameraViewAngle.FRONT_REAR) {
            sampleFrames.mapNotNull { f ->
                val ls = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
                val rs = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
                val lw = f.imageLandmark(LandmarkIndex.LEFT_WRIST)
                val rw = f.imageLandmark(LandmarkIndex.RIGHT_WRIST)
                if (minOf(ls.visibility, rs.visibility, lw.visibility, rw.visibility) < thresholds.minLandmarkVisibility) {
                    return@mapNotNull null
                }
                val shSpan = abs(ls.x - rs.x)
                if (shSpan < 0.05) return@mapNotNull null
                abs(lw.x - rw.x) / shSpan
            }
        } else {
            emptyList()
        }
        val medGripRatio = medianOrNull(closeGripRatios)
        val isCloseGrip = medGripRatio != null && medGripRatio <= 1.18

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
            medianTouchDwellMs = medianDwellMs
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
            kinematic.isInclineDetected || modelVariant == LiftVariant.INCLINE_BENCH -> LiftVariant.INCLINE_BENCH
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
