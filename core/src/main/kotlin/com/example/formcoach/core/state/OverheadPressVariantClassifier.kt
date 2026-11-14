package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PoseFrame
import kotlinx.serialization.Serializable

@Serializable
data class OverheadPressClassificationResult(
    val detectedVariant: LiftVariant,
    val cameraViewAngle: CameraViewAngle,
    val isConsistentLegDriveDetected: Boolean,
    val medianPrePressKneeDipDeg: Double?
)

/**
 * Distinguishes Overhead Press variations (`STRICT_PRESS` vs `PUSH_PRESS`) and dominant camera view
 * angle (`SIDE`, `OBLIQUE`, `FRONT_REAR`), reconciling with Gemini Carbon's `detected_variant`.
 *
 * Important precision rule (`CUE-7`): Isolated or modest knee dips on a Strict Press set must NOT
 * reclassify the set as `PUSH_PRESS` (otherwise `OP-5` would be masked on tired reps). Auto-upgrade
 * to `PUSH_PRESS` occurs only when >= 3 counted reps ALL exhibit a deliberate deep leg-drive dip
 * (`>= op5MinPushPressDipDeg`, default 22°), when the user selects `PUSH_PRESS`, or when Gemini
 * visually confirms `PUSH_PRESS` alongside measurable leg drive.
 */
object OverheadPressVariantClassifier {

    fun classify(
        frames: List<PoseFrame>,
        completedReps: List<SegmentedRep>,
        nearSide: BodySide,
        fallbackVariant: LiftVariant = LiftVariant.STRICT_PRESS,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): OverheadPressClassificationResult {
        val baseFallback = if (fallbackVariant.liftType == LiftType.OVERHEAD_PRESS) {
            fallbackVariant
        } else {
            LiftVariant.STRICT_PRESS
        }
        val validFrames = frames.filter { it.numPosesDetected > 0 }
        val viewAngle = SquatVariantClassifier.dominantViewAngle(validFrames, thresholds)

        val countedReps = completedReps.filter { it.counted && !it.isFailedRep }
        val repDipsDeg = countedReps.mapNotNull { rep ->
            val concFrames = rep.frames.filter {
                it.timestampMs in rep.phaseTimestamps.concentricStartMs..rep.phaseTimestamps.lockoutMs
            }
            val prePressWindow = (rep.setupFrames + concFrames.take(5)).ifEmpty { rep.frames.take(6) }
            val kneeAngles = prePressWindow.mapNotNull { Geometry.kneeAngle(it, nearSide, thresholds)?.degrees }
            if (kneeAngles.size >= 2) (kneeAngles.max() - kneeAngles.min()) else null
        }

        val medianDip = medianOrNull(repDipsDeg)
        val consistentDeepDrive = repDipsDeg.size >= 3 &&
            repDipsDeg.all { it >= thresholds.op5MinPushPressDipDeg }

        val resolvedVariant = when {
            baseFallback == LiftVariant.PUSH_PRESS -> LiftVariant.PUSH_PRESS
            consistentDeepDrive -> LiftVariant.PUSH_PRESS
            else -> LiftVariant.STRICT_PRESS
        }

        return OverheadPressClassificationResult(
            detectedVariant = resolvedVariant,
            cameraViewAngle = viewAngle,
            isConsistentLegDriveDetected = consistentDeepDrive,
            medianPrePressKneeDipDeg = medianDip
        )
    }

    fun parseModelVariant(raw: String?): LiftVariant? {
        if (raw.isNullOrBlank()) return null
        val norm = raw.trim().uppercase().replace("-", "_").replace(" ", "_")
        return when {
            norm.contains("PUSH_PRESS") || norm.contains("PUSH") -> LiftVariant.PUSH_PRESS
            norm.contains("STRICT") || norm.contains("OVERHEAD") || norm.contains("MILITARY") -> LiftVariant.STRICT_PRESS
            else -> null
        }
    }

    fun reconcileWithModelVariant(
        kinematic: OverheadPressClassificationResult,
        modelDetectedVariantRaw: String?,
        userPinnedVariant: Boolean = false,
        pinnedVariant: LiftVariant = LiftVariant.STRICT_PRESS
    ): LiftVariant {
        if (userPinnedVariant && pinnedVariant.liftType == LiftType.OVERHEAD_PRESS) {
            return pinnedVariant
        }
        val modelVariant = parseModelVariant(modelDetectedVariantRaw) ?: return kinematic.detectedVariant
        if (modelVariant == LiftVariant.PUSH_PRESS) {
            val medDip = kinematic.medianPrePressKneeDipDeg ?: 0.0
            // Only upgrade to PUSH_PRESS if kinematics show real knee bend (prevents model hallucinating Push Press on a rock-solid strict press)
            return if (kinematic.isConsistentLegDriveDetected || medDip >= 12.0) {
                LiftVariant.PUSH_PRESS
            } else {
                kinematic.detectedVariant
            }
        }
        return modelVariant
    }

    private fun medianOrNull(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5
    }
}
