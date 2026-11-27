package com.example.formcoach.core.pose

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PLT-14: Single candidate barbell plate detection produced by an on-device detector (e.g. D-FINE ONNX)
 * in upright normalized image coordinates `[0.0, 1.0]`, paired with its local frame-difference [motionEnergy].
 */
data class RawPlateDetection(
    val left: Double,
    val top: Double,
    val right: Double,
    val bottom: Double,
    val score: Double,
    val motionEnergy: Double = 0.0
) {
    val widthFrac: Double get() = (right - left).coerceAtLeast(0.0)
    val heightFrac: Double get() = (bottom - top).coerceAtLeast(0.0)
}

data class ScoredPlateCandidate(
    val detection: RawPlateDetection,
    val rank: Double
)

/**
 * PLT-14 / PLT-15 / PLT-17: Pure-Kotlin post-processing, physical geometry & motion-energy gating,
 * offline plate-diameter calibration, and manual 1-tap anchor box construction.
 *
 * Kept strictly free of Android/ONNX dependencies in `:core` for full JVM unit testing (`>= 90%` coverage).
 */
object OfflinePlateSelector {
    /** Fixed aspect-preserving padded input size for `aguxez/snap-plate-dfine-small-v87-gt25`. */
    const val DFINE_INPUT_SIZE: Int = 672

    private const val MIN_BOX_HEIGHT_FRAC = 0.022
    private const val MAX_BOX_HEIGHT_FRAC = 0.26
    private const val MIN_BOX_WIDTH_FRAC = 0.018
    private const val MAX_BOX_WIDTH_FRAC = 0.34
    private const val MIN_PIXEL_ASPECT_RATIO = 0.28
    private const val MAX_PIXEL_ASPECT_RATIO = 1.45

    /**
     * PLT-14: Decodes raw D-FINE ONNX outputs (`logits` of length `N`, `predBoxes` of length `N * 4` in
     * `cx, cy, w, h` normalized to the top-left-padded `672 x 672` canvas) back into upright source-image
     * normalized coordinates `[0.0, 1.0]`.
     */
    fun decodeDfineOutputs(
        logits: FloatArray,
        predBoxes: FloatArray,
        contentWidthPx: Int,
        contentHeightPx: Int,
        minScore: Double
    ): List<RawPlateDetection> {
        if (logits.isEmpty() || predBoxes.size < logits.size * 4 || contentWidthPx <= 0 || contentHeightPx <= 0) {
            return emptyList()
        }
        val cw = contentWidthPx.toDouble()
        val ch = contentHeightPx.toDouble()
        val inputD = DFINE_INPUT_SIZE.toDouble()
        val out = ArrayList<RawPlateDetection>(8)
        for (i in logits.indices) {
            val score = sigmoid(logits[i].toDouble())
            if (score < minScore) continue
            val base = i * 4
            val cx = predBoxes[base].toDouble()
            val cy = predBoxes[base + 1].toDouble()
            val bw = predBoxes[base + 2].toDouble()
            val bh = predBoxes[base + 3].toDouble()
            if (!cx.isFinite() || !cy.isFinite() || !bw.isFinite() || !bh.isFinite()) continue
            val x1 = ((cx - bw * 0.5) * inputD / cw).coerceIn(0.0, 1.0)
            val y1 = ((cy - bh * 0.5) * inputD / ch).coerceIn(0.0, 1.0)
            val x2 = ((cx + bw * 0.5) * inputD / cw).coerceIn(0.0, 1.0)
            val y2 = ((cy + bh * 0.5) * inputD / ch).coerceIn(0.0, 1.0)
            if (x2 > x1 + 0.01 && y2 > y1 + 0.01) {
                out.add(RawPlateDetection(left = x1, top = y1, right = x2, bottom = y2, score = score))
            }
        }
        out.sortByDescending { it.score }
        return out
    }

    /**
     * PLT-14: Rejects whole-lifter / whole-bench giant boxes and degenerate slivers using real pixel aspect ratio.
     */
    fun isValidPlateGeometry(
        det: RawPlateDetection,
        imageWidthPx: Int,
        imageHeightPx: Int
    ): Boolean {
        if (imageWidthPx <= 0 || imageHeightPx <= 0) return false
        val wFrac = det.widthFrac
        val hFrac = det.heightFrac
        if (hFrac !in MIN_BOX_HEIGHT_FRAC..MAX_BOX_HEIGHT_FRAC) return false
        if (wFrac !in MIN_BOX_WIDTH_FRAC..MAX_BOX_WIDTH_FRAC) return false
        val pixAr = (wFrac * imageWidthPx) / (hFrac * imageHeightPx).coerceAtLeast(1.0)
        return pixAr in MIN_PIXEL_ASPECT_RATIO..MAX_PIXEL_ASPECT_RATIO
    }

    /**
     * PLT-14: Filters candidate detections by confidence, physical plate geometry, and local motion energy
     * (eliminating stationary storage plates on racks/weight trees), then picks the closest moving barbell plate.
     */
    fun selectBestMovingPlate(
        candidates: List<RawPlateDetection>,
        imageWidthPx: Int,
        imageHeightPx: Int,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): ScoredPlateCandidate? {
        var best: ScoredPlateCandidate? = null
        val minScore = thresholds.pltOfflineMinScore
        val minMotion = thresholds.pltOfflineMinMotionEnergy
        for (det in candidates) {
            if (det.score < minScore) continue
            if (det.motionEnergy < minMotion) continue
            if (!isValidPlateGeometry(det, imageWidthPx, imageHeightPx)) continue
            val rank = det.score * min(det.motionEnergy, 35.0) * (0.6 + 2.5 * det.heightFrac)
            if (best == null || rank > best.rank) {
                best = ScoredPlateCandidate(det, rank)
            }
        }
        return best
    }

    /** Returns true when a single frame already has a crisp, high-motion plate hit and no more frames need scanning. */
    fun shouldEarlyExit(
        candidate: ScoredPlateCandidate,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Boolean = candidate.detection.score >= thresholds.pltOfflineEarlyExitScore &&
        candidate.detection.motionEnergy >= thresholds.pltOfflineEarlyExitMotion

    /**
     * PLT-15: Converts an offline-detected moving plate box into a calibrated [PlateAnchorBox] supporting
     * ALL plate sizes (45 cm bumpers/45 lb iron AND smaller 35/25/10/5 lb metal plates):
     * - When steady standing pose scale is available (`poseSizeReliable`), computes `impliedDiameterCm`:
     *   - `35..55 cm` -> locks onto the exact `45 cm` Olympic plate ruler (`isStandard45cm = true`).
     *   - `12..34.9 cm` -> marks small plate (`MEDIUM`) so Tier 2/3 uses the verified standing-height scale.
     *   - Outside `12..55 cm` -> marks `LOW` so Tier 3 falls back to steady standing-height scale.
     * - When standing height is unavailable (e.g., occluded bench while offline), uses the configurable
     *   Settings default (`pltOfflineDefaultPlateDiameterCm`, default `45.0 cm`; `0.0` enables strict CUE-7 rejection).
     */
    fun buildOfflineAnchorBox(
        timestampMs: Long,
        candidate: RawPlateDetection,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PlateAnchorBox {
        val stdCm = thresholds.pltStandardPlateDiameterCm
        if (poseSizeReliable && poseScaleNormPerCm != null && poseScaleNormPerCm.isFinite() && poseScaleNormPerCm > 0.0005) {
            val impliedCm = candidate.heightFrac / poseScaleNormPerCm
            return when {
                impliedCm in 35.0..55.0 -> PlateAnchorBox(
                    timestampMs = timestampMs,
                    left = candidate.left,
                    top = candidate.top,
                    right = candidate.right,
                    bottom = candidate.bottom,
                    isStandard45cm = true,
                    label = "on-device 45cm plate",
                    estimatedDiameterCm = stdCm,
                    diameterConfidence = "HIGH"
                )
                impliedCm in 12.0..34.9 -> PlateAnchorBox(
                    timestampMs = timestampMs,
                    left = candidate.left,
                    top = candidate.top,
                    right = candidate.right,
                    bottom = candidate.bottom,
                    isStandard45cm = false,
                    label = "on-device small plate (~${impliedCm.roundToInt()}cm)",
                    estimatedDiameterCm = impliedCm,
                    diameterConfidence = "MEDIUM"
                )
                else -> PlateAnchorBox(
                    timestampMs = timestampMs,
                    left = candidate.left,
                    top = candidate.top,
                    right = candidate.right,
                    bottom = candidate.bottom,
                    isStandard45cm = false,
                    label = "on-device plate (standing height)",
                    estimatedDiameterCm = null,
                    diameterConfidence = "LOW"
                )
            }
        }
        val defaultCm = thresholds.pltOfflineDefaultPlateDiameterCm
        if (!defaultCm.isFinite() || defaultCm <= 0.0) {
            return PlateAnchorBox(
                timestampMs = timestampMs,
                left = candidate.left,
                top = candidate.top,
                right = candidate.right,
                bottom = candidate.bottom,
                isStandard45cm = false,
                label = "on-device plate (uncalibrated)",
                estimatedDiameterCm = null,
                diameterConfidence = "LOW"
            )
        }
        val isStd = abs(defaultCm - stdCm) <= 1.0
        return PlateAnchorBox(
            timestampMs = timestampMs,
            left = candidate.left,
            top = candidate.top,
            right = candidate.right,
            bottom = candidate.bottom,
            isStandard45cm = isStd,
            label = if (isStd) "on-device 45cm plate" else "on-device ${defaultCm.roundToInt()}cm plate",
            estimatedDiameterCm = if (isStd) stdCm else defaultCm.coerceIn(10.0, 44.9),
            diameterConfidence = "HIGH"
        )
    }

    /**
     * PLT-17: Constructs a clamped [PlateAnchorBox] from the lifter's manual 1-tap center + rim radius + plate
     * diameter selection on an upright still frame (`aspectRatioWOverH = frameWidth / frameHeight`).
     */
    fun buildManualAnchorBox(
        timestampMs: Long,
        centerXNorm: Double,
        centerYNorm: Double,
        radiusYNorm: Double,
        aspectRatioWOverH: Double,
        diameterCm: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PlateAnchorBox {
        val ry = radiusYNorm.coerceIn(0.015, 0.22)
        val ar = aspectRatioWOverH.coerceIn(0.3, 3.0)
        // A circular plate viewed slightly obliquely has horizontal radius <= vertical radius / ar
        val rx = (ry / ar).coerceIn(0.012, 0.28)
        val cx = centerXNorm.coerceIn(rx, 1.0 - rx)
        val cy = centerYNorm.coerceIn(ry, 1.0 - ry)
        val stdCm = thresholds.pltStandardPlateDiameterCm
        val isStd = abs(diameterCm - stdCm) <= 1.0
        val clampedDiam = if (isStd) stdCm else diameterCm.coerceIn(10.0, 44.9)
        return PlateAnchorBox(
            timestampMs = timestampMs,
            left = (cx - rx).coerceIn(0.0, 0.98),
            top = (cy - ry).coerceIn(0.0, 0.98),
            right = (cx + rx).coerceIn(0.02, 1.0),
            bottom = (cy + ry).coerceIn(0.02, 1.0),
            isStandard45cm = isStd,
            label = "manual ${clampedDiam.roundToInt()}cm plate",
            estimatedDiameterCm = clampedDiam,
            diameterConfidence = "HIGH"
        )
    }

    private fun sigmoid(x: Double): Double = when {
        x >= 0.0 -> 1.0 / (1.0 + exp(-x))
        else -> {
            val e = exp(x)
            e / (1.0 + e)
        }
    }
}
