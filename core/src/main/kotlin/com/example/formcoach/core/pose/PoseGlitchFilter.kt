package com.example.formcoach.core.pose

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * POSE-13 / SEG-2: drops single frames where the pose tracker momentarily lost the lifter and
 * placed the skeleton somewhere else (typical when a rack post or plates hide part of the body).
 *
 * A frame is a glitch when the middle of the shoulders or the middle of the hips sits further than
 * [ThresholdConfig.segGlitchMaxDeviationToTorso] torso lengths from the frames before it, from the
 * frames after it, and from both together (medians of up to [ThresholdConfig.segGlitchNeighborFrames]
 * frames on each side, within [ThresholdConfig.segGlitchWindowSec]). Real movement, however fast,
 * agrees with where the lifter was just before or just after; a misplaced skeleton agrees with neither.
 *
 * Glitch frames are returned as "no pose" frames (same index and timestamp), so nothing downstream
 * measures speed, lockout or form from them. Needs the following frames, so it runs on recorded
 * streams, not on the live preview.
 */
object PoseGlitchFilter {

    private class TorsoSample(
        val timestampMs: Long,
        val shoulderX: Double,
        val shoulderY: Double,
        val hipX: Double,
        val hipY: Double,
        val shoulderSpanPx: Double,
        val frameHeightPx: Double
    ) {
        val torsoLengthPx: Double get() = hypot(shoulderX - hipX, shoulderY - hipY)
    }

    /**
     * POSE-13 / SEG-8 (M_RDL2): true when a standing-lift frame shows an upside-down pose-tracker glitch where the
     * shoulders drop well below the hips (`(shoulderY - hipY) / torsoLenPx > segGlitchMaxTorsoInvertSin`).
     * Never fires on [LiftType.BENCH_PRESS] or when `segGlitchMaxTorsoInvertSin <= 0.0`.
     */
    fun isInvertedStandingTorso(
        frame: PoseFrame,
        liftType: LiftType,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Boolean {
        val maxSin = thresholds.segGlitchMaxTorsoInvertSin
        if (liftType == LiftType.BENCH_PRESS || maxSin <= 0.0) return false
        val sample = torsoSampleOf(frame, thresholds) ?: return false
        val torsoLen = sample.torsoLengthPx
        if (torsoLen < 10.0) return false
        // Image y increases downward: positive (shoulderY - hipY) means shoulders are below hips.
        return (sample.shoulderY - sample.hipY) / torsoLen > maxSin
    }

    /** Reject contradictory skeletons before smoothing, without waiting for a future frame. */
    fun dropStandingGlitch(
        frame: PoseFrame,
        liftType: LiftType,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PoseFrame {
        if (isInvertedStandingTorso(frame, liftType, thresholds)) return frame.asNoPose()
        if (liftType != LiftType.OVERHEAD_PRESS || frame.numPosesDetected == 0) return frame
        val shoulders = thresholds.segPressShoulderSplitRatio
        val elbows = thresholds.segPressElbowSplitRatio
        if (shoulders <= 0.0 || elbows <= 0.0) return frame

        // POSE-13: on reacquisition the tracker can draw one arm hanging straight down
        // while the opposite elbow is overhead. Require both shoulders and elbows to
        // disagree in the same direction. No speed limit or reliance on the hidden wrist.
        fun contradictory(side: BodySide): Boolean {
            val other = side.opposite()
            val wrist = frame.imageLandmark(SideLandmarkIndices.wrist(side))
            val elbow = frame.imageLandmark(SideLandmarkIndices.elbow(side))
            val shoulder = frame.imageLandmark(SideLandmarkIndices.shoulder(side))
            val otherElbow = frame.imageLandmark(SideLandmarkIndices.elbow(other))
            val otherShoulder = frame.imageLandmark(SideLandmarkIndices.shoulder(other))
            val seen = thresholds.minLandmarkVisibility
            return wrist.visibility >= seen && elbow.visibility >= seen && shoulder.visibility >= seen &&
                otherElbow.visibility >= seen && otherShoulder.visibility >= seen &&
                wrist.y > elbow.y && elbow.y > shoulder.y && otherElbow.y < otherShoulder.y &&
                shoulder.y - otherShoulder.y > shoulders && elbow.y - otherElbow.y > elbows
        }
        return if (contradictory(BodySide.LEFT) || contradictory(BodySide.RIGHT)) frame.asNoPose() else frame
    }

    fun dropGlitchFrames(
        frames: List<PoseFrame>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        liftType: LiftType? = null
    ): List<PoseFrame> {
        val anchorFilter = AnchorJumpFilter(thresholds)
        var changed = false
        val preCleaned = ArrayList<PoseFrame>(frames.size)
        for (frame in frames) {
            val upright = if (liftType != null) dropStandingGlitch(frame, liftType, thresholds) else frame
            val anchored = anchorFilter.filter(upright)
            if (anchored !== frame) changed = true
            preCleaned += anchored
        }
        val base = if (changed) preCleaned else frames
        val glitchIndices = glitchFrameIndices(base, thresholds)
        if (glitchIndices.isEmpty()) return base
        return base.mapIndexed { i, frame -> if (i in glitchIndices) frame.asNoPose() else frame }
    }

    /**
     * POSE-13 (M_TRK2): Streaming/offline spatial anchor filter. Once `segPoseReacquireHoldFrames` consecutive
     * tracked frames establish the lifter's torso center, any sudden jump beyond `segMaxPoseJumpToFrameWidth`
     * (Euclidean distance in normalized 0..1 coordinates) is suppressed as no-pose until that many consecutive
     * frames hold near the new spot. Rejects brief background-object hallucinations (e.g. a rack upright or
     * cable trolley) without blocking a genuine continuous walk. Disabled when either threshold is `<= 0`.
     */
    class AnchorJumpFilter(private val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS) {
        private var anchorX: Double = 0.0
        private var anchorY: Double = 0.0
        private var anchorLocked: Boolean = false
        private var anchorRunCount: Int = 0
        private var pendingX: Double = 0.0
        private var pendingY: Double = 0.0
        private var pendingCount: Int = 0

        fun filter(frame: PoseFrame): PoseFrame {
            val maxJump = thresholds.segMaxPoseJumpToFrameWidth
            val holdFrames = thresholds.segPoseReacquireHoldFrames.roundToInt()
            if (maxJump <= 0.0 || holdFrames < 1) return frame
            val center = relaxedTorsoCenter(frame, thresholds)
            if (center == null) {
                if (!anchorLocked) anchorRunCount = 0
                pendingCount = 0
                return frame
            }
            val (cx, cy) = center
            if (!anchorLocked) {
                if (anchorRunCount == 0 || hypot(cx - anchorX, cy - anchorY) <= maxJump) {
                    anchorRunCount += 1
                    if (anchorRunCount >= holdFrames) anchorLocked = true
                } else {
                    anchorRunCount = 1
                }
                anchorX = cx
                anchorY = cy
                return frame
            }
            if (hypot(cx - anchorX, cy - anchorY) <= maxJump) {
                anchorX = cx
                anchorY = cy
                pendingCount = 0
                return frame
            }
            if (pendingCount == 0 || hypot(cx - pendingX, cy - pendingY) <= maxJump) {
                pendingX = cx
                pendingY = cy
                pendingCount += 1
                if (pendingCount >= holdFrames) {
                    anchorX = cx
                    anchorY = cy
                    pendingCount = 0
                    return frame
                }
            } else {
                pendingX = cx
                pendingY = cy
                pendingCount = 1
            }
            return frame.asNoPose()
        }
    }

    fun glitchFrameIndices(
        frames: List<PoseFrame>,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): Set<Int> {
        val samples = frames.map { torsoSampleOf(it, thresholds) }
        val tracked = samples.indices.filter { samples[it] != null }
        val neighborsEachSide = thresholds.segGlitchNeighborFrames.roundToInt().coerceAtLeast(1)
        if (tracked.size <= neighborsEachSide) return emptySet()
        val typicalTorsoPx = median(tracked.map { samples[it]!!.torsoLengthPx })
        if (typicalTorsoPx <= 0.0) return emptySet()
        // Floor reference body scale against a foreshortened lying torso on oblique bench press so
        // normal landmark jitter is never misclassified as a skeleton teleport (POSE-13).
        val typicalShoulderSpanPx = median(tracked.map { samples[it]!!.shoulderSpanPx })
        val typicalFrameHeightPx = median(tracked.map { samples[it]!!.frameHeightPx })
        val referenceScalePx = maxOf(
            typicalTorsoPx,
            typicalShoulderSpanPx,
            typicalFrameHeightPx * thresholds.segGlitchMinReferenceHeightRatio
        )
        val maxDeviationPx = thresholds.segGlitchMaxDeviationToTorso * referenceScalePx
        val windowMs = (thresholds.segGlitchWindowSec * 1000.0).toLong()

        val glitches = mutableSetOf<Int>()
        for ((k, index) in tracked.withIndex()) {
            val sample = samples[index]!!
            fun near(indices: List<Int>) = indices.map { samples[it]!! }
                .filter { abs(it.timestampMs - sample.timestampMs) <= windowMs }
            val before = near(tracked.subList(maxOf(0, k - neighborsEachSide), k))
            val after = near(tracked.subList(k + 1, minOf(tracked.size, k + 1 + neighborsEachSide)))
            // Needs frames on both sides to say where the lifter really was.
            if (before.isEmpty() || after.isEmpty()) continue
            val around = before + after
            val misplaced = COORDINATES.any { coordinate ->
                val value = coordinate(sample)
                // Away from the frames around it, and from the frames before it, and from the frames after it.
                // A position the lifter moved to and stayed at agrees with the frames after it, so it is kept.
                abs(value - median(around.map(coordinate))) > maxDeviationPx &&
                    abs(value - median(before.map(coordinate))) > maxDeviationPx &&
                    abs(value - median(after.map(coordinate))) > maxDeviationPx
            }
            if (misplaced) glitches += index
        }
        return glitches
    }

    private val COORDINATES: List<(TorsoSample) -> Double> = listOf(
        { it.shoulderX },
        { it.shoulderY },
        { it.hipX },
        { it.hipY }
    )

    private fun torsoSampleOf(frame: PoseFrame, thresholds: ThresholdConfig): TorsoSample? {
        if (frame.numPosesDetected < 1) return null
        val joints = listOf(
            LandmarkIndex.LEFT_SHOULDER,
            LandmarkIndex.RIGHT_SHOULDER,
            LandmarkIndex.LEFT_HIP,
            LandmarkIndex.RIGHT_HIP
        ).map { frame.imageLandmark(it) }
        if (joints.any { it.visibility < thresholds.minLandmarkVisibility }) return null
        val (leftShoulder, rightShoulder, leftHip, rightHip) = joints
        return TorsoSample(
            timestampMs = frame.timestampMs,
            shoulderX = (leftShoulder.x + rightShoulder.x) * 0.5 * frame.frameWidthPx,
            shoulderY = (leftShoulder.y + rightShoulder.y) * 0.5 * frame.frameHeightPx,
            hipX = (leftHip.x + rightHip.x) * 0.5 * frame.frameWidthPx,
            hipY = (leftHip.y + rightHip.y) * 0.5 * frame.frameHeightPx,
            shoulderSpanPx = hypot(
                (leftShoulder.x - rightShoulder.x) * frame.frameWidthPx,
                (leftShoulder.y - rightShoulder.y) * frame.frameHeightPx
            ),
            frameHeightPx = frame.frameHeightPx.toDouble()
        )
    }

    /** Uses any visible hip (and shoulder when visible) so side-on poses still yield a center. */
    private fun relaxedTorsoCenter(frame: PoseFrame, thresholds: ThresholdConfig): Pair<Double, Double>? {
        if (frame.numPosesDetected < 1) return null
        val minVis = thresholds.minLandmarkVisibility
        val hips = listOf(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP)
            .map { frame.imageLandmark(it) }
            .filter { it.visibility >= minVis }
        if (hips.isEmpty()) return null
        val hx = hips.map { it.x }.average()
        val hy = hips.map { it.y }.average()
        val shoulders = listOf(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER)
            .map { frame.imageLandmark(it) }
            .filter { it.visibility >= minVis }
        if (shoulders.isEmpty()) return hx to hy
        return ((hx + shoulders.map { it.x }.average()) * 0.5) to ((hy + shoulders.map { it.y }.average()) * 0.5)
    }

    private fun PoseFrame.asNoPose(): PoseFrame = copy(
        imageLandmarks = imageLandmarks.map { it.copy(visibility = 0.0) },
        worldLandmarks = worldLandmarks.map { it.copy(visibility = 0.0) },
        numPosesDetected = 0
    )

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }
}
