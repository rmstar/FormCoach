package com.example.formcoach.core.pose

import com.example.formcoach.core.config.ThresholdConfig
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * OPS-5: whether the lifter's size in the picture can be judged at all.
 *
 * Centimetres come from the lifter's standing height in the picture. When a rack post or plates stand in
 * front of the lifter, the tracker can draw the whole body too small for much of the recording; no body
 * measurement then gives the right scale, and every distance and speed is off by the same factor. That
 * cannot be corrected, but it can be seen: on a set that tracks well the standing height is steady from frame
 * to frame, on such a set it is not.
 */
object StandingSize {

    data class Steadiness(
        /** Frames in which the lifter was seen standing upright from head to foot. */
        val standingFrames: Int,
        /** Share of those frames whose standing height is within the tolerance of their median. */
        val fractionNearMedian: Double
    )

    /** Standing height in px when the frame shows the lifter upright from nose to ankle; null otherwise. */
    fun uprightStandingHeightPx(frame: PoseFrame, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Double? {
        if (frame.numPosesDetected < 1) return null
        val height = Geometry.standingPixelHeight(frame, thresholds) ?: return null
        fun y(a: LandmarkIndex, b: LandmarkIndex) = (frame.imageLandmark(a).y + frame.imageLandmark(b).y) / 2.0
        val shoulderY = y(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER)
        val hipY = y(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP)
        val kneeY = maxOf(frame.imageLandmark(LandmarkIndex.LEFT_KNEE).y, frame.imageLandmark(LandmarkIndex.RIGHT_KNEE).y)
        val torso = hipY - shoulderY
        // Upright: hips below the shoulders and the knees a good way below the hips.
        if (torso <= 0.0 || kneeY - hipY < 0.6 * torso) return null
        return height
    }

    fun steadiness(frames: List<PoseFrame>, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Steadiness {
        val heights = frames.mapNotNull { uprightStandingHeightPx(it, thresholds) }.sorted()
        if (heights.isEmpty()) return Steadiness(0, 0.0)
        val median = heights[heights.size / 2]
        val near = heights.count { abs(it - median) <= thresholds.opSizeSteadyTolerance * median }
        return Steadiness(heights.size, near.toDouble() / heights.size)
    }

    /** True when the standing height was seen often enough and was steady enough to trust the scale. */
    fun canBeJudged(frames: List<PoseFrame>, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Boolean {
        val s = steadiness(frames, thresholds)
        return s.standingFrames >= thresholds.opSizeMinStandingFrames.roundToInt() &&
            s.fractionNearMedian >= thresholds.opSizeSteadyMinFraction
    }
}
