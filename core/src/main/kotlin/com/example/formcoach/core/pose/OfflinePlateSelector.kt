package com.example.formcoach.core.pose

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.gemini.PlateAnchorBox
import com.example.formcoach.core.gemini.PlateAnchorContract
import com.example.formcoach.core.gemini.PlateSizeResult
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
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
 * PLT-14: where the tracked lifter's shoulders, hips, knees and ankles are in the upright stored video
 * (normalized `[0.0, 1.0]`, the coordinates of [RawPlateDetection]). A group is empty when none of its joints was seen.
 */
data class LifterJointPoints(
    val shoulders: List<Point2D> = emptyList(),
    val hips: List<Point2D> = emptyList(),
    val knees: List<Point2D> = emptyList(),
    val ankles: List<Point2D> = emptyList()
) {
    val groups: List<List<Point2D>> get() = listOf(shoulders, hips, knees, ankles)

    /** True when at least one shoulder, one hip, one knee and one ankle were seen. */
    val allGroupsSeen: Boolean get() = groups.all { it.isNotEmpty() }
}

/**
 * PLT-14: what one candidate frame offers: its best moving plate, and how many moving plate-shaped boxes were
 * dropped because they are the lifter or bigger than any plate.
 */
data class PlateFrameSelection(
    val best: ScoredPlateCandidate?,
    val droppedAsNotPlate: Int
) {
    /** True when those checks removed every moving plate-shaped box of the frame. */
    val emptiedByChecks: Boolean get() = best == null && droppedAsNotPlate > 0
}

/**
 * PLT-14: the order in which candidate frames are looked at. It starts with the first
 * [OfflinePlateSelector.MAX_INITIAL_CANDIDATE_FRAMES] candidates. When the lifter/size checks leave one of those
 * frames without a plate ([retryLater]), the frames `pltOfflineRetryStepMs` and twice that later are looked at next,
 * up to `pltOfflineMaxExtraFrames` extra frames in total and never past [lastUsableTimestampMs].
 */
class PlateCandidateFrameQueue(
    candidateTimestampsMs: List<Long>,
    private val lastUsableTimestampMs: Long,
    private val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
) {
    private val initial: Set<Long> = candidateTimestampsMs.take(OfflinePlateSelector.MAX_INITIAL_CANDIDATE_FRAMES).toSet()
    private val queue: MutableList<Long> = candidateTimestampsMs.take(OfflinePlateSelector.MAX_INITIAL_CANDIDATE_FRAMES).toMutableList()
    private var nextIndex = 0
    private var extraLeft = thresholds.pltOfflineMaxExtraFrames.toInt().coerceAtLeast(0)

    /** How many frames have been handed out so far. */
    val framesLookedAt: Int get() = nextIndex

    /** The next frame to look at, or null when there is none left. */
    fun next(): Long? = queue.getOrNull(nextIndex)?.also { nextIndex++ }

    /** Call for the frame just handed out when the checks removed all of its moving plate-shaped boxes. */
    fun retryLater(timestampMs: Long) {
        if (timestampMs !in initial || extraLeft <= 0) return
        val stepMs = thresholds.pltOfflineRetryStepMs.toLong()
        if (stepMs <= 0L) return
        val extras = (1..OfflinePlateSelector.RETRY_STEPS_PER_FRAME)
            .map { timestampMs + it * stepMs }
            .filter { it <= lastUsableTimestampMs && it !in queue }
            .take(extraLeft)
        extraLeft -= extras.size
        queue.addAll(nextIndex, extras)
    }
}

/**
 * PLT-14 / PLT-15 / PLT-17: Pure-Kotlin post-processing, physical geometry & motion-energy gating, the
 * "this box is the lifter" and size checks, offline plate-diameter calibration, and manual 1-tap anchor box
 * construction.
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

    /** PLT-14: candidate frames a plate search starts with (before any retry frames). */
    const val MAX_INITIAL_CANDIDATE_FRAMES: Int = 3

    /** PLT-14: later frames tried for each candidate frame the lifter/size checks left empty (one and two steps on). */
    const val RETRY_STEPS_PER_FRAME: Int = 2

    /** PLT-17: label prefix of a pick the lifter made by hand; such a pick is never second-guessed. */
    const val MANUAL_ANCHOR_LABEL_PREFIX: String = "manual "

    /** PLT-15: label prefix of every pick the phone found by itself ([buildOfflineAnchorBox]). */
    const val ON_DEVICE_LABEL_PREFIX: String = "on-device"

    /** PLT-13 / PLT-15 (M_PSZ3, ADR 18): label prefix of an on-device box whose diameter was verified online by Gemini. */
    const val CLOUD_SIZED_LABEL_PREFIX: String = "cloud-sized "

    /** PLT-13 / M_PSZ3: max relative diameter delta to reuse early offline plate tracking without re-tracking. */
    const val CLOUD_SIZE_FAST_PATH_REL_TOLERANCE: Double = 0.02

    /** PLT-15: label of a plate found on the phone and measured with the standard plate diameter. */
    const val STANDARD_PLATE_LABEL: String = "on-device 45cm plate"

    /** PLT-15: label of a pick without a usable plate ruler; the tracker then uses the lifter's standing height. */
    const val STANDING_HEIGHT_LABEL: String = "on-device plate (standing height)"

    /** PLT-14: the box holds the lifter's shoulders, hips, knees and ankles. */
    const val REJECTION_LIFTER_BOX: String = "lifter_box"

    /** PLT-14: the box works out taller than any plate at the lifter's known size. */
    const val REJECTION_OVERSIZE_BOX: String = "oversize_box"

    /** A pose scale below this (frame-height fraction per cm) is treated as unknown. */
    private const val MIN_USABLE_POSE_SCALE_NORM_PER_CM = 0.0005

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
        imageHeightPx: Int,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Boolean {
        if (imageWidthPx <= 0 || imageHeightPx <= 0) return false
        val wFrac = det.widthFrac
        val hFrac = det.heightFrac
        val maxW = thresholds.pltOfflineMaxBoxWidthFrac.takeIf { it.isFinite() && it > 0.0 } ?: MAX_BOX_WIDTH_FRAC
        if (hFrac !in MIN_BOX_HEIGHT_FRAC..MAX_BOX_HEIGHT_FRAC) return false
        if (wFrac !in MIN_BOX_WIDTH_FRAC..maxW) return false
        val pixAr = (wFrac * imageWidthPx) / (hFrac * imageHeightPx).coerceAtLeast(1.0)
        return pixAr in MIN_PIXEL_ASPECT_RATIO..MAX_PIXEL_ASPECT_RATIO
    }

    /**
     * PLT-14: the tracked lifter's shoulders, hips, knees and ankles from the pose frame nearest [timestampRawMs]
     * (raw recording time, REC-4), mapped into the upright stored video. The pose frame and the video share the same
     * centre and the same scale along the side both show in full, so a wider pose frame (the 4:3 analysis stream
     * beside a 9:16 recording) is cropped left and right, and a taller one top and bottom.
     * Null when no frame with a lifter lies within `pltOfflineLifterPoseMaxGapMs`.
     */
    fun lifterJointsAt(
        frames: List<PoseFrame>,
        timestampRawMs: Long,
        videoAspectWOverH: Double,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): LifterJointPoints? {
        if (!videoAspectWOverH.isFinite() || videoAspectWOverH <= 0.0) return null
        val maxGapMs = thresholds.pltOfflineLifterPoseMaxGapMs
        var nearest: PoseFrame? = null
        var nearestGapMs = Long.MAX_VALUE
        for (f in frames) {
            if (f.numPosesDetected < 1 || f.imageLandmarks.isEmpty() || f.frameWidthPx <= 0 || f.frameHeightPx <= 0) continue
            val gapMs = abs(f.timestampMs - timestampRawMs)
            if (gapMs <= maxGapMs && gapMs < nearestGapMs) {
                nearest = f
                nearestGapMs = gapMs
            }
        }
        val frame = nearest ?: return null
        val poseAspect = frame.frameWidthPx.toDouble() / frame.frameHeightPx.toDouble()
        val xScale = if (poseAspect > videoAspectWOverH) poseAspect / videoAspectWOverH else 1.0
        val yScale = if (poseAspect < videoAspectWOverH) videoAspectWOverH / poseAspect else 1.0
        val minVisibility = thresholds.pltOfflineLifterJointMinVisibility
        fun seen(vararg joints: LandmarkIndex): List<Point2D> = joints.mapNotNull { joint ->
            val lm = frame.imageLandmarks.getOrNull(joint.index) ?: return@mapNotNull null
            if (lm.visibility < minVisibility || !lm.x.isFinite() || !lm.y.isFinite()) {
                null
            } else {
                Point2D(0.5 + (lm.x - 0.5) * xScale, 0.5 + (lm.y - 0.5) * yScale)
            }
        }
        return LifterJointPoints(
            shoulders = seen(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER),
            hips = seen(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP),
            knees = seen(LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE),
            ankles = seen(LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE)
        )
    }

    /**
     * PLT-14: a box that holds a shoulder, a hip, a knee and an ankle of the tracked lifter is the lifter, not a
     * plate. A plate is centred on the bar, so it can cover part of the body (a squat plate the shoulders, hips and
     * knees; a deadlift plate the hips, knees and ankles) but not all four. False when any of the four was not seen.
     */
    fun isLifterBox(left: Double, top: Double, right: Double, bottom: Double, lifterJoints: LifterJointPoints?): Boolean {
        if (lifterJoints == null || !lifterJoints.allGroupsSeen) return false
        return lifterJoints.groups.all { group -> group.any { it.x in left..right && it.y in top..bottom } }
    }

    /**
     * PLT-14 / PLT-15: why a detected box cannot be a plate ([REJECTION_LIFTER_BOX] or [REJECTION_OVERSIZE_BOX]),
     * or null when it can. The size check needs the lifter's standing size (`poseSizeReliable`).
     */
    fun plateBoxRejection(
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
        lifterJoints: LifterJointPoints?,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): String? {
        if (isLifterBox(left, top, right, bottom, lifterJoints)) return REJECTION_LIFTER_BOX
        if (poseSizeReliable && poseScaleNormPerCm != null && poseScaleNormPerCm.isFinite() &&
            poseScaleNormPerCm > MIN_USABLE_POSE_SCALE_NORM_PER_CM
        ) {
            val impliedHeightCm = (bottom - top).coerceAtLeast(0.0) / poseScaleNormPerCm
            if (impliedHeightCm > thresholds.pltOfflineMaxPlateHeightCm) return REJECTION_OVERSIZE_BOX
        }
        return null
    }

    /** PLT-17: true for a pick the lifter made by hand ([buildManualAnchorBox]). */
    fun isManualAnchor(anchor: PlateAnchorBox): Boolean = anchor.label.startsWith(MANUAL_ANCHOR_LABEL_PREFIX)

    /** PLT-15: true for a pick the phone found by itself ([buildOfflineAnchorBox]), not the cloud locator or the lifter. */
    fun isOnDeviceAnchor(anchor: PlateAnchorBox): Boolean = anchor.label.startsWith(ON_DEVICE_LABEL_PREFIX)

    /** PLT-13 / M_PSZ3: true for an on-device box whose diameter was visually calibrated online by Gemini. */
    fun isCloudSizedAnchor(anchor: PlateAnchorBox): Boolean = anchor.label.startsWith(CLOUD_SIZED_LABEL_PREFIX)

    /**
     * PLT-13 / PLT-15 / PLT-23 (M_PSZ3, ADR 18): true when [anchor] was found on-device AND does NOT carry a
     * verified offline [PlateFaceMatcher] visual match (nor a manual, cloud-located, or already cloud-sized label).
     * Only unverified on-device anchors are eligible for online Gemini visual sizing.
     */
    fun isUnverifiedOnDeviceAnchor(
        anchor: PlateAnchorBox,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Boolean = isOnDeviceAnchor(anchor) && PlateFaceMatcher.configuredDiameterForLabel(anchor.label, thresholds) == null

    /**
     * PLT-13 / PLT-15 / CUE-7 (M_PSZ3, ADR 18): merges a validated online Gemini [result] onto an unverified
     * on-device [anchor], preserving D-FINE's exact box coordinates and timestamp while updating only the
     * physical diameter, `isStandard45cm`, confidence, and label (`cloud-sized <N>cm plate (...)`).
     * Returns null if [anchor] is not an unverified on-device anchor or [result] is `LOW` confidence / out of range.
     */
    fun applyCloudVisualSize(
        anchor: PlateAnchorBox,
        result: PlateSizeResult,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PlateAnchorBox? {
        if (!isUnverifiedOnDeviceAnchor(anchor, thresholds)) return null
        val conf = result.diameterConfidence.trim().uppercase()
        if (conf != "HIGH" && conf != "MEDIUM") return null
        val rawDiam = result.estimatedDiameterCm
        if (!rawDiam.isFinite() ||
            rawDiam < PlateAnchorContract.MIN_SIZING_DIAMETER_CM ||
            rawDiam > PlateAnchorContract.MAX_SIZING_DIAMETER_CM
        ) return null
        val stdCm = thresholds.pltStandardPlateDiameterCm
        val effectiveIsStd = result.isStandard45cm || abs(rawDiam - stdCm) <= 1.0 || rawDiam > 44.9
        val effectiveDiam = if (effectiveIsStd) stdCm else (rawDiam * 10.0).roundToInt() / 10.0
        val desc = result.label.trim().replace(Regex("\\s+"), " ").take(48)
        val roundedCm = effectiveDiam.roundToInt()
        val label = if (desc.isNotEmpty()) {
            "$CLOUD_SIZED_LABEL_PREFIX${roundedCm}cm plate ($desc)"
        } else {
            "$CLOUD_SIZED_LABEL_PREFIX${roundedCm}cm plate"
        }
        return anchor.copy(
            isStandard45cm = effectiveIsStd,
            label = label,
            estimatedDiameterCm = effectiveDiam,
            diameterConfidence = conf
        )
    }

    /**
     * PLT-13 / M_PSZ3: true when [oldAnchor] and [newAnchor] both have calibrated diameters that agree within
     * [tolerance] (default 2%), allowing `measurePlate` to reuse early offline-tracked reps without re-tracking.
     */
    fun matchesDiameterWithinTolerance(
        oldAnchor: PlateAnchorBox,
        newAnchor: PlateAnchorBox,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        tolerance: Double = CLOUD_SIZE_FAST_PATH_REL_TOLERANCE
    ): Boolean {
        val oldCm = PlateAnchorContract.effectiveDiameterCm(oldAnchor, thresholds) ?: return false
        val newCm = PlateAnchorContract.effectiveDiameterCm(newAnchor, thresholds) ?: return false
        if (oldCm <= 0.0 || newCm <= 0.0) return false
        return abs(newCm - oldCm) / max(newCm, oldCm) <= tolerance
    }

    /**
     * PLT-15 / PLT-16: true when the set was measured with the lifter's standing height although a plate had been
     * found on the phone ([STANDING_HEIGHT_LABEL]). Until 2026-12-11 that happened to every plate that worked out
     * bigger than 55 cm, which is any plate nearer the camera than the lifter; such a set reads too fast and is
     * offered a re-measure.
     */
    fun wasMeasuredWithStandingHeight(anchor: PlateAnchorBox?): Boolean =
        anchor != null && anchor.label == STANDING_HEIGHT_LABEL && !anchor.isStandard45cm && anchor.estimatedDiameterCm == null

    /**
     * PLT-15: a saved pick that the phone found by itself gets its ruler worked out again with the current rule
     * before it is used again, so a ruler chosen by an older rule is not carried forward. The box and its time are
     * kept. Picks from the cloud locator, cloud-sized picks (M_PSZ3), and picks made by hand are returned as they are.
     */
    fun withCurrentRuler(
        anchor: PlateAnchorBox,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PlateAnchorBox {
        if (!isOnDeviceAnchor(anchor)) return anchor
        // A visually identified face is stronger evidence than a body-derived size estimate.
        val visualCm = PlateFaceMatcher.configuredDiameterForLabel(anchor.label, thresholds)
        if (visualCm != null) {
            return anchor.copy(estimatedDiameterCm = visualCm)
        }
        return buildOfflineAnchorBox(
            timestampMs = anchor.timestampMs,
            candidate = RawPlateDetection(anchor.left, anchor.top, anchor.right, anchor.bottom, score = 1.0, motionEnergy = 0.0),
            poseScaleNormPerCm = poseScaleNormPerCm,
            poseSizeReliable = poseSizeReliable,
            thresholds = thresholds
        )
    }

    /**
     * PLT-15 / PLT-16: the same checks for a pick that was found automatically (saved earlier, on-device or by the
     * cloud locator). A pick made by hand is always kept.
     */
    fun automaticAnchorRejection(
        anchor: PlateAnchorBox,
        lifterJoints: LifterJointPoints?,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): String? = if (isManualAnchor(anchor)) {
        null
    } else {
        plateBoxRejection(
            anchor.left, anchor.top, anchor.right, anchor.bottom,
            lifterJoints, poseScaleNormPerCm, poseSizeReliable, thresholds
        )
    }

    /**
     * PLT-14: Filters one frame's detections by confidence, physical plate geometry and local motion energy
     * (eliminating stationary storage plates on racks/weight trees), drops moving plate-shaped boxes that are the
     * lifter or bigger than any plate ([plateBoxRejection]), then picks the closest moving barbell plate.
     */
    fun selectMovingPlateInFrame(
        candidates: List<RawPlateDetection>,
        imageWidthPx: Int,
        imageHeightPx: Int,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        lifterJoints: LifterJointPoints? = null,
        poseScaleNormPerCm: Double? = null,
        poseSizeReliable: Boolean = false
    ): PlateFrameSelection {
        var best: ScoredPlateCandidate? = null
        var dropped = 0
        val minScore = thresholds.pltOfflineMinScore
        val minMotion = thresholds.pltOfflineMinMotionEnergy
        for (det in candidates) {
            if (det.score < minScore) continue
            if (det.motionEnergy < minMotion) continue
            if (!isValidPlateGeometry(det, imageWidthPx, imageHeightPx, thresholds)) continue
            val rejection = plateBoxRejection(
                det.left, det.top, det.right, det.bottom,
                lifterJoints, poseScaleNormPerCm, poseSizeReliable, thresholds
            )
            if (rejection != null) {
                dropped++
                continue
            }
            val rank = det.score * min(det.motionEnergy, 35.0) * (0.6 + 2.5 * det.heightFrac)
            if (best == null || rank > best.rank) {
                best = ScoredPlateCandidate(det, rank)
            }
        }
        return PlateFrameSelection(best, dropped)
    }

    /** PLT-14: [selectMovingPlateInFrame] without the lifter/size checks; returns only the chosen plate. */
    fun selectBestMovingPlate(
        candidates: List<RawPlateDetection>,
        imageWidthPx: Int,
        imageHeightPx: Int,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): ScoredPlateCandidate? = selectMovingPlateInFrame(candidates, imageWidthPx, imageHeightPx, thresholds).best

    /**
     * PLT-23: Lower-confidence / slightly slower candidates eligible ONLY for visual-face-confirmed small-plate
     * rescue (never accepted on D-FINE score alone). When [primaryBox] is present, rejects tiny candidates strictly
     * smaller than `65%` of [primaryBox]'s height so an inner change plate never replaces an outer 45 cm bumper.
     */
    fun selectFaceRescueCandidates(
        candidates: List<RawPlateDetection>,
        imageWidthPx: Int,
        imageHeightPx: Int,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        lifterJoints: LifterJointPoints? = null,
        poseScaleNormPerCm: Double? = null,
        poseSizeReliable: Boolean = false,
        primaryBox: RawPlateDetection? = null
    ): List<RawPlateDetection> {
        val minScore = thresholds.pltOfflineFaceRescueMinScore
        if (!minScore.isFinite() || minScore <= 0.0 || !PlateFaceMatcher.isAnyEnabled(thresholds)) return emptyList()
        val minMotion = thresholds.pltOfflineFaceRescueMinMotion.takeIf { it.isFinite() && it > 0.0 }
            ?: thresholds.pltOfflineMinMotionEnergy
        val minHeightFrac = primaryBox?.let { it.heightFrac * 0.65 } ?: 0.0
        return candidates
            .filter { det ->
                det.score >= minScore &&
                    det.motionEnergy >= minMotion &&
                    det.heightFrac >= minHeightFrac &&
                    isValidPlateGeometry(det, imageWidthPx, imageHeightPx, thresholds) &&
                    plateBoxRejection(
                        det.left, det.top, det.right, det.bottom,
                        lifterJoints, poseScaleNormPerCm, poseSizeReliable, thresholds
                    ) == null
            }
            .sortedByDescending { it.score * min(it.motionEnergy, 35.0) }
    }

    /** Returns true when a single frame already has a crisp, high-motion plate hit and no more frames need scanning. */
    fun shouldEarlyExit(
        candidate: ScoredPlateCandidate,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Boolean = candidate.detection.score >= thresholds.pltOfflineEarlyExitScore &&
        candidate.detection.motionEnergy >= thresholds.pltOfflineEarlyExitMotion

    /**
     * PLT-15: turns a moving plate box found on the phone into a [PlateAnchorBox] with its ruler.
     *
     * The plate itself is the ruler: a plate found automatically is taken as a standard plate
     * (`pltStandardPlateDiameterCm`, 45 cm). The lifter's standing size cannot settle the plate's size, because the
     * plate is not at the lifter's distance from the camera: the near plate is closer and looks bigger, a plate on the
     * far end of the bar looks smaller (real 45 cm plates worked out at 34 to 84 cm on the owner's sets). The standing
     * size is therefore used only to catch a box that is clearly too small:
     * - at or above `pltOfflineSmallPlateBelowCm` (30 cm): a standard plate, whatever it works out at;
     * - from `pltOfflineMinPlateCm` (12 cm) up to that: a small plate of the size it works out at, as before;
     * - below `pltOfflineMinPlateCm`: no usable ruler (`LOW`), so the tracker falls back to the standing-height scale.
     *
     * When the standing size is not known (e.g. an occluded bench set), the Settings default
     * (`pltOfflineDefaultPlateDiameterCm`, 45 cm; `0.0` enables strict CUE-7 rejection) is used, as before.
     *
     * Until 2026-12-11 a plate that worked out bigger than 55 cm was measured with the lifter's standing height
     * ([STANDING_HEIGHT_LABEL]), which stretched every distance and speed by how much nearer the plate was.
     */
    fun buildOfflineAnchorBox(
        timestampMs: Long,
        candidate: RawPlateDetection,
        poseScaleNormPerCm: Double?,
        poseSizeReliable: Boolean,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PlateAnchorBox {
        val stdCm = thresholds.pltStandardPlateDiameterCm
        if (poseSizeReliable && poseScaleNormPerCm != null && poseScaleNormPerCm.isFinite() &&
            poseScaleNormPerCm > MIN_USABLE_POSE_SCALE_NORM_PER_CM
        ) {
            val impliedCm = candidate.heightFrac / poseScaleNormPerCm
            return when {
                impliedCm >= thresholds.pltOfflineSmallPlateBelowCm -> PlateAnchorBox(
                    timestampMs = timestampMs,
                    left = candidate.left,
                    top = candidate.top,
                    right = candidate.right,
                    bottom = candidate.bottom,
                    isStandard45cm = true,
                    label = STANDARD_PLATE_LABEL,
                    estimatedDiameterCm = stdCm,
                    diameterConfidence = "HIGH"
                )
                impliedCm >= thresholds.pltOfflineMinPlateCm -> PlateAnchorBox(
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
                    label = STANDING_HEIGHT_LABEL,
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
            label = if (isStd) STANDARD_PLATE_LABEL else "on-device ${defaultCm.roundToInt()}cm plate",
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
            label = "$MANUAL_ANCHOR_LABEL_PREFIX${clampedDiam.roundToInt()}cm plate",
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
