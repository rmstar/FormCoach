package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.CameraViewAngle
import com.example.formcoach.core.pose.FramingEvaluator
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Serializable
data class SquatClassificationResult(
    val detectedVariant: LiftVariant,
    val cameraViewAngle: CameraViewAngle,
    val isSsbDetected: Boolean,
    val isBoxSquatDetected: Boolean,
    val medianForwardHandOffsetCm: Double?,
    val medianBottomDwellSec: Double?,
    val estimatedBoxDepthBelowKneeCm: Double?
)

/**
 * Distinguishes Back Squat variations (`HIGH_BAR`, `LOW_BAR`, `SSB`, `BOX_BARBELL`, `BOX_SSB`) and
 * dominant camera view angle (`SIDE`, `OBLIQUE`, `FRONT_REAR`) from landmark kinematics, and reconciles
 * with Gemini Carbon's visual `detected_variant` when available.
 */
object SquatVariantClassifier {

    fun classify(
        frames: List<PoseFrame>,
        completedReps: List<SegmentedRep>,
        nearSide: BodySide,
        scalePxPerCm: Double,
        fallbackVariant: LiftVariant = LiftVariant.HIGH_BAR,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): SquatClassificationResult {
        val baseFallback = if (fallbackVariant.liftType == LiftType.BACK_SQUAT) {
            fallbackVariant
        } else {
            LiftVariant.HIGH_BAR
        }
        val safeScale = if (scalePxPerCm > 0.2) scalePxPerCm else 3.5

        // 1. Dominant camera view angle across frames with a detected person
        val validFrames = frames.filter { it.numPosesDetected > 0 }
        val viewAngle = dominantViewAngle(validFrames, thresholds)

        // VAR-1 / CUE-7 (M_VAR1): by default (`sqPhoneVariantAutoDetectEnabled = 0.0`), the phone does not
        // auto-guess SSB or Box Squat from landmarks alone (on-device guesses mis-tagged occluded straight bars
        // as SSB and free squats as Box Squats). Preserve the lifter's picked/fallback variation and still
        // compute box height when the fallback itself is a box squat.
        if (!thresholds.phoneAutoDetectsSquatVariant) {
            val countedReps = completedReps.filter { it.counted && !it.isFailedRep }
            val estimatedBoxDepth = if (baseFallback.isBoxSquat) {
                val depths = countedReps.mapNotNull { rep ->
                    val bottomTs = rep.phaseTimestamps.bottomMs ?: rep.phaseTimestamps.midPointMs
                    val bottomFrame = rep.frames.minByOrNull { abs(it.timestampMs - bottomTs) }
                        ?: rep.frames.maxByOrNull { it.imageLandmark(SideLandmarkIndices.hip(nearSide)).y }
                        ?: return@mapNotNull null
                    Geometry.squatHipBelowKneeCm(bottomFrame, nearSide, safeScale, thresholds)
                }
                medianOrNull(depths)
            } else {
                null
            }
            return SquatClassificationResult(
                detectedVariant = baseFallback,
                cameraViewAngle = viewAngle,
                isSsbDetected = baseFallback.isSsb,
                isBoxSquatDetected = baseFallback.isBoxSquat,
                medianForwardHandOffsetCm = null,
                medianBottomDwellSec = null,
                estimatedBoxDepthBelowKneeCm = estimatedBoxDepth
            )
        }

        // 2. SSB vs Straight Barbell detection from sagittal forward hand-grip offset + tucked elbows.
        // Only a side view shows how far the hands sit in front of the shoulders. From an angled, front or rear
        // camera the sideways width of the grip dominates the same measurement (about 25 cm either way on a
        // straight bar), so nothing is inferred there. Likewise, when a side-view clip is heavily occluded by a
        // rack or plates (low pose coverage or a mostly hidden near-side wrist), wrist positions are unreliable
        // (CUE-7: stay silent rather than mis-tag a straight bar as SSB; SSB then comes only from the lifter's
        // pick or the AI review).
        val poseCoverage = if (frames.isNotEmpty()) validFrames.size.toDouble() / frames.size else 0.0
        val nearWristVisibleFraction = if (validFrames.isNotEmpty()) {
            validFrames.count { f ->
                f.imageLandmark(SideLandmarkIndices.wrist(nearSide)).visibility >= thresholds.minLandmarkVisibility
            }.toDouble() / validFrames.size
        } else {
            0.0
        }
        val canMeasureSideSsb = viewAngle == CameraViewAngle.SIDE &&
            poseCoverage >= thresholds.sqSsbMinPoseCoverage &&
            nearWristVisibleFraction >= thresholds.sqSsbMinNearWristVisibleFraction

        val forwardHandOffsetsCm = mutableListOf<Double>()
        val forwardElbowOffsetsCm = mutableListOf<Double>()
        if (canMeasureSideSsb) {
            for (f in validFrames) {
                val sh = Geometry.effectiveJoint2D(
                    f,
                    SideLandmarkIndices.shoulder(nearSide),
                    SideLandmarkIndices.shoulder(nearSide.opposite()),
                    thresholds
                ) ?: continue
                val wr = Geometry.barProxy(f, nearSide, thresholds) ?: continue
                val el = Geometry.effectiveJoint2D(
                    f,
                    SideLandmarkIndices.elbow(nearSide),
                    SideLandmarkIndices.elbow(nearSide.opposite()),
                    thresholds
                )
                // Elbows must not sit above shoulders (rules out overhead/unrack gestures)
                if (el != null && el.pointPx.y < sh.pointPx.y - 4.0 * safeScale) {
                    continue
                }
                val toeSign = Geometry.toeDirectionSign(f, nearSide, thresholds)
                forwardHandOffsetsCm += ((wr.pointPx.x - sh.pointPx.x) * toeSign) / safeScale
                if (el != null) {
                    forwardElbowOffsetsCm += ((el.pointPx.x - sh.pointPx.x) * toeSign) / safeScale
                }
            }
        }

        val medianHandForwardCm = medianOrNull(forwardHandOffsetsCm)
        val medianElbowForwardCm = medianOrNull(forwardElbowOffsetsCm)
        val elbowsNotFarBehind = medianElbowForwardCm == null ||
            medianElbowForwardCm >= thresholds.sqSsbMinElbowForwardOffsetCm
        val isSsb = when {
            baseFallback.isSsb && (medianHandForwardCm == null || medianHandForwardCm >= thresholds.sqSsbMinForwardHandOffsetCm * 0.6) -> true
            medianHandForwardCm != null &&
                medianHandForwardCm >= thresholds.sqSsbMinForwardHandOffsetCm &&
                elbowsNotFarBehind -> true
            else -> false
        }

        // 3. Box Squat vs Free Squat detection from bottom sit-dwell plateau & consistent box-stop height
        val countedReps = completedReps.filter { it.counted && !it.isFailedRep }
        val repBottomMetrics = countedReps.mapNotNull { rep ->
            val bottomTs = rep.phaseTimestamps.bottomMs ?: rep.phaseTimestamps.midPointMs
            val bottomFrame = rep.frames.minByOrNull { abs(it.timestampMs - bottomTs) }
                ?: rep.frames.maxByOrNull { it.imageLandmark(SideLandmarkIndices.hip(nearSide)).y }
                ?: return@mapNotNull null
            val depthCm = Geometry.squatHipBelowKneeCm(bottomFrame, nearSide, safeScale, thresholds) ?: return@mapNotNull null
            val shinDeg = Geometry.shinAngle(bottomFrame, nearSide, thresholds)?.degrees
            Triple(rep.bottomDwellSec, depthCm, shinDeg)
        }

        // Focus on the deepest >= 60% of reps so 1 rep cut high above the box does not mask box consistency
        val sortedByDepthDesc = repBottomMetrics.sortedByDescending { it.second }
        val clusterCount = if (sortedByDepthDesc.size >= 3) {
            ((sortedByDepthDesc.size * 3 + 3) / 4).coerceAtLeast(2)
        } else {
            sortedByDepthDesc.size
        }
        val boxCluster = sortedByDepthDesc.take(clusterCount)
        val clusterMedianDwellSec = medianOrNull(boxCluster.map { it.first })
        val clusterDepthStdDevCm = stdDev(boxCluster.map { it.second })
        val clusterMedianDepthCm = medianOrNull(boxCluster.map { it.second })
        val clusterMedianShinDeg = medianOrNull(boxCluster.mapNotNull { it.third })

        val kinematicBoxDetected = boxCluster.isNotEmpty() &&
            clusterMedianDwellSec != null &&
            clusterMedianDwellSec >= thresholds.sqBoxMinBottomDwellSec &&
            // SQV-1: a box shows as several reps stopping at the same depth; one paused rep is not evidence.
            boxCluster.size >= thresholds.sqBoxMinRepsForKinematicBox.roundToInt().coerceAtLeast(1) &&
            clusterDepthStdDevCm <= thresholds.sqBoxMaxDepthStdDevCm &&
            (clusterMedianShinDeg == null || clusterMedianShinDeg <= 22.0) &&
            // Distinguish box sit from ultra-deep knees-past-toes ATG pause squat (> 12 cm below knee with > 30 deg shin)
            !(clusterMedianDepthCm != null && clusterMedianDepthCm > 12.0 && (clusterMedianShinDeg ?: 0.0) > 30.0)

        val isBox = baseFallback.isBoxSquat || kinematicBoxDetected

        val resolvedVariant = when {
            isBox && isSsb -> LiftVariant.BOX_SSB
            isBox && !isSsb -> LiftVariant.BOX_BARBELL
            !isBox && isSsb -> LiftVariant.SSB
            // Bar position (high vs low) can't be read reliably from a side view: a forward-leaning High Bar squat
            // looks like Low Bar. Low Bar only comes from the lifter's own pick (passed in as the fallback).
            baseFallback == LiftVariant.LOW_BAR -> LiftVariant.LOW_BAR
            else -> LiftVariant.HIGH_BAR
        }

        return SquatClassificationResult(
            detectedVariant = resolvedVariant,
            cameraViewAngle = viewAngle,
            isSsbDetected = isSsb,
            isBoxSquatDetected = isBox,
            medianForwardHandOffsetCm = medianHandForwardCm,
            medianBottomDwellSec = clusterMedianDwellSec,
            estimatedBoxDepthBelowKneeCm = if (isBox) clusterMedianDepthCm else null
        )
    }

    fun parseModelVariant(raw: String?, liftType: LiftType): LiftVariant? {
        if (raw.isNullOrBlank()) return null
        val norm = raw.trim().uppercase()
            .replace("-", "_")
            .replace(" ", "_")
        LiftVariant.entries.firstOrNull { it.liftType == liftType && it.name == norm }?.let { return it }
        if (liftType == LiftType.BACK_SQUAT) {
            val mentionsBox = norm.contains("BOX")
            val mentionsSsb = norm.contains("SSB") || norm.contains("SAFETY_SQUAT") || norm.contains("SAFETY_BAR")
            return when {
                mentionsBox && mentionsSsb -> LiftVariant.BOX_SSB
                mentionsBox -> LiftVariant.BOX_BARBELL
                mentionsSsb -> LiftVariant.SSB
                norm.contains("LOW_BAR") -> LiftVariant.LOW_BAR
                norm.contains("HIGH_BAR") -> LiftVariant.HIGH_BAR
                else -> null
            }
        }
        if (liftType == LiftType.DEADLIFT) {
            return when {
                norm.contains("SUMO") -> LiftVariant.SUMO
                norm.contains("STRAIGHT") || norm.contains("STIFF") || norm.contains("RDL") || norm.contains("ROMANIAN") -> LiftVariant.STRAIGHT_LEG
                norm.contains("CONVENTIONAL") -> LiftVariant.CONVENTIONAL
                else -> null
            }
        }
        if (liftType == LiftType.OVERHEAD_PRESS) {
            return OverheadPressVariantClassifier.parseModelVariant(raw)
        }
        if (liftType == LiftType.BENCH_PRESS) {
            return BenchVariantClassifier.parseModelVariant(raw)
        }
        return null
    }

    fun reconcileWithModelVariant(
        kinematic: SquatClassificationResult,
        modelDetectedVariantRaw: String?,
        userPinnedVariant: Boolean = false,
        pinnedVariant: LiftVariant = LiftVariant.HIGH_BAR
    ): LiftVariant {
        val modelVariant = parseModelVariant(modelDetectedVariantRaw, LiftType.BACK_SQUAT)
        if (userPinnedVariant && pinnedVariant.liftType == LiftType.BACK_SQUAT) {
            // The lifter's pick sets the bar type (straight bar vs SSB); a box the AI can SEE in the video is added on top
            // so an "SSB" pick performed onto a box is labeled "SSB Box Squat" (not comparable to free SSB squats).
            return if (modelVariant != null && modelVariant.isBoxSquat && !pinnedVariant.isBoxSquat) {
                if (pinnedVariant.isSsb) LiftVariant.BOX_SSB else LiftVariant.BOX_BARBELL
            } else {
                pinnedVariant
            }
        }
        if (modelVariant == null) return lowBarOnlyWhenPicked(kinematic.detectedVariant, userSelected = false)
        // Combine visual + kinematic signals:
        // - Box: either signal detects a box (e.g. quick touch-and-go box seen visually).
        // - Bar type (SSB vs straight barbell): when the AI review explicitly names a bar type
        //   (HIGH_BAR, LOW_BAR, BOX_BARBELL, SSB, BOX_SSB, or mentions barbell/straight/SSB), trust its visual
        //   verdict over an on-device kinematic guess so a false SSB tag is cleared (VAR-2 / CUE-7).
        //   When the model only says a generic "box squat" without naming the bar, keep kinematic SSB.
        // - Neither signal may label a squat Low Bar: bar position is the lifter's pick (owner decision 2026-11-15).
        val finalBox = kinematic.isBoxSquatDetected || modelVariant.isBoxSquat
        val finalSsb = if (modelSpecifiesSquatBarType(modelDetectedVariantRaw)) {
            modelVariant.isSsb
        } else {
            kinematic.isSsbDetected
        }
        return when {
            finalBox && finalSsb -> LiftVariant.BOX_SSB
            finalBox -> LiftVariant.BOX_BARBELL
            finalSsb -> LiftVariant.SSB
            else -> LiftVariant.HIGH_BAR
        }
    }

    private fun modelSpecifiesSquatBarType(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val norm = raw.trim().uppercase()
            .replace("-", "_")
            .replace(" ", "_")
        return norm.contains("SSB") ||
            norm.contains("SAFETY_SQUAT") ||
            norm.contains("SAFETY_BAR") ||
            norm.contains("HIGH_BAR") ||
            norm.contains("LOW_BAR") ||
            norm.contains("BARBELL") ||
            norm.contains("STRAIGHT")
    }

    /**
     * Low Bar can't be told apart from a forward-leaning High Bar squat by the camera or the AI review, so it is only
     * kept when the lifter picked it (setup pin or "Change variation"); otherwise the straight-bar default applies.
     */
    fun lowBarOnlyWhenPicked(variant: LiftVariant, userSelected: Boolean): LiftVariant =
        if (variant == LiftVariant.LOW_BAR && !userSelected) LiftVariant.HIGH_BAR else variant

    /**
     * VAR-3 (M_VAR1): parses the AI review's `detected_variant` for Back Squat and normalizes `LOW_BAR` to
     * `HIGH_BAR` (Low Bar is lifter-pick-only). Returns null when blank or not a Back Squat variation.
     */
    fun normalizeAiSquatVariant(raw: String?): LiftVariant? {
        val parsed = parseModelVariant(raw, LiftType.BACK_SQUAT) ?: return null
        return lowBarOnlyWhenPicked(parsed, userSelected = false)
    }

    /**
     * Starting point when a saved set is checked again. A stored variation the lifter did not pick is only an
     * earlier guess, so the parts the camera cannot confirm by itself are dropped before re-checking: Low Bar
     * always, and the safety bar (SSB) because only a side view or the AI video review can confirm it. A box
     * (SQV-2) is kept only when the latest AI review saw one ([aiSawBox]); otherwise it too was only the
     * phone's guess and is re-derived from the reps.
     */
    fun fallbackForRecheck(variant: LiftVariant, userSelected: Boolean, aiSawBox: Boolean): LiftVariant = when {
        userSelected -> variant
        variant.isBoxSquat -> if (aiSawBox) LiftVariant.BOX_BARBELL else LiftVariant.HIGH_BAR
        variant == LiftVariant.LOW_BAR || variant == LiftVariant.SSB -> LiftVariant.HIGH_BAR
        else -> variant
    }

    fun dominantViewAngle(
        frames: List<PoseFrame>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): CameraViewAngle {
        if (frames.isEmpty()) return CameraViewAngle.SIDE
        val sample = if (frames.size <= 30) frames else frames.filterIndexed { idx, _ -> idx % (frames.size / 25).coerceAtLeast(1) == 0 }
        var sideCount = 0
        var frontCount = 0
        var obliqueCount = 0
        for (f in sample) {
            when (FramingEvaluator.classifyViewAngle(f, thresholds)) {
                CameraViewAngle.SIDE -> sideCount++
                CameraViewAngle.FRONT_REAR -> frontCount++
                CameraViewAngle.OBLIQUE -> obliqueCount++
            }
        }
        return when {
            sideCount >= frontCount && sideCount >= obliqueCount -> CameraViewAngle.SIDE
            frontCount >= obliqueCount -> CameraViewAngle.FRONT_REAR
            else -> CameraViewAngle.OBLIQUE
        }
    }

    private fun medianOrNull(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5
    }

    private fun stdDev(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val mean = values.average()
        val variance = values.sumOf { (it - mean) * (it - mean) } / values.size
        return sqrt(variance)
    }
}
