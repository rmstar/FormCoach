package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.SideLandmarkIndices
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** One rep found by the count-only fallback, in raw recording time `t_rec` (REC-4). */
@Serializable
data class CountOnlyRep(
    /** Last frame with the hand up before it went down. */
    val startMs: Long,
    /** First frame with the hand back up. */
    val endMs: Long
)

/**
 * Rep count recovered without per-rep measurements. Deliberately carries no speed, range of motion
 * or phase timestamps: nothing here may feed bar-speed numbers, form rules or trends.
 */
@Serializable
data class CountOnlyRepEstimate(
    val repCount: Int,
    val reps: List<CountOnlyRep>,
    /**
     * Set when the count comes from a set whose tracking was too poor to measure: the fraction of frames between
     * the first and last rep in which the lifter was not tracked. Reps done while nothing was tracked are not in
     * [repCount], so the real number can be higher.
     */
    val lostTrackingFraction: Double? = null,
    /**
     * OPS-5: the reps were followed, but the lifter's size in the picture could not be judged, so no distance
     * or speed can be trusted; the count itself stands.
     */
    val sizeNotJudged: Boolean = false
)

/**
 * SEG-2 count-only fallback for bench press.
 *
 * From some camera positions the plates hide the lifter's head, shoulder and arm at the bottom of
 * every rep, so the state machine never sees a complete rep and counts nothing. The hand is still
 * tracked near the top of each rep and is seen low (or misplaced low) at the bottom, which is enough
 * to count the repeated up -> down -> up pattern, but not enough to measure anything.
 *
 * A rep is counted when the hand is seen up, then seen down in at least
 * [ThresholdConfig.segCountOnlyMinArmsDownFrames] frames, then seen up again within a believable
 * time. Losing sight of the arm alone is never a rep (that is what re-racking the bar looks like).
 * A rep whose bottom was seen in fewer frames than that (but at least one) still counts when it takes
 * about as long as the clearly seen reps, and a movement much quicker than the other reps is dropped.
 * The reported count is the longest run of such reps with no long rest between them, so an isolated
 * movement while lying down or settling under the bar is left out.
 */
object CountOnlyRepCounter {

    private enum class HandPosition { UP, DOWN, UNKNOWN }

    private data class Sample(val timestampMs: Long, val heightAboveShoulder: Double, val lying: Boolean)

    fun estimate(
        frames: List<PoseFrame>,
        liftType: LiftType,
        nearSide: BodySide,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): CountOnlyRepEstimate? {
        if (liftType != LiftType.BENCH_PRESS) return null

        val samples = frames.mapNotNull { sampleOf(it, nearSide, thresholds) }
        val reach = fullReach(samples, thresholds) ?: return null
        val upLevel = reach * thresholds.segCountOnlyArmsUpFraction
        val downLevel = reach * thresholds.segCountOnlyArmsDownFraction
        val minDownFrames = thresholds.segCountOnlyMinArmsDownFrames.roundToInt().coerceAtLeast(1)
        val minRepMs = (thresholds.segCountOnlyMinRepSec * 1000.0).toLong()
        val maxRepMs = (thresholds.segCountOnlyMaxRepSec * 1000.0).toLong()

        val clearlySeen = mutableListOf<CountOnlyRep>()
        val barelySeen = mutableListOf<CountOnlyRep>()
        var lastUpMs: Long? = null
        var downFramesSinceUp = 0
        for (s in samples) {
            when (positionOf(s, upLevel, downLevel)) {
                HandPosition.UP -> {
                    val startMs = lastUpMs
                    if (startMs != null && downFramesSinceUp >= 1 && (s.timestampMs - startMs) in minRepMs..maxRepMs) {
                        val candidate = CountOnlyRep(startMs = startMs, endMs = s.timestampMs)
                        if (downFramesSinceUp >= minDownFrames) clearlySeen += candidate else barelySeen += candidate
                    }
                    lastUpMs = s.timestampMs
                    downFramesSinceUp = 0
                }
                HandPosition.DOWN -> if (lastUpMs != null) downFramesSinceUp += 1
                HandPosition.UNKNOWN -> Unit
            }
        }

        // The clearly seen reps set the rhythm of the set.
        val rhythmReps = longestRunWithoutLongRest(clearlySeen, thresholds)
        if (rhythmReps.size < MIN_REPS_FOR_RHYTHM) return null
        val typicalMs = median(rhythmReps.map { (it.endMs - it.startMs).toDouble() })
        val tolerance = thresholds.segCountOnlyRhythmToleranceFraction.coerceIn(0.0, 1.0)
        val shortestMs = typicalMs * (1.0 - tolerance)
        val longestBarelySeenMs = typicalMs * (1.0 + tolerance)
        val accepted = (
            // A real rep can be slower than the others (a grind) but not much quicker.
            clearlySeen.filter { (it.endMs - it.startMs) >= shortestMs } +
                barelySeen.filter { (it.endMs - it.startMs).toDouble() in shortestMs..longestBarelySeenMs }
            ).sortedBy { it.startMs }

        val set = longestRunWithoutLongRest(accepted, thresholds)
        if (set.size < thresholds.segCountOnlyMinReps.roundToInt().coerceAtLeast(1)) return null
        return CountOnlyRepEstimate(repCount = set.size, reps = set)
    }

    /** A rhythm needs at least two clearly seen reps to compare against. */
    private const val MIN_REPS_FOR_RHYTHM: Int = 2

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private fun sampleOf(frame: PoseFrame, nearSide: BodySide, thresholds: ThresholdConfig): Sample? {
        if (frame.numPosesDetected < 1) return null
        val wrist = frame.imageLandmark(SideLandmarkIndices.wrist(nearSide))
        if (wrist.visibility < thresholds.minLandmarkVisibility) return null
        val shoulder = Geometry.effectiveJoint2D(
            frame,
            SideLandmarkIndices.shoulder(nearSide),
            SideLandmarkIndices.shoulder(nearSide.opposite()),
            thresholds
        ) ?: return null
        val backAngleDeg = Geometry.backAngle(frame, nearSide, thresholds)?.degrees
        return Sample(
            timestampMs = frame.timestampMs,
            // Image y grows downward, so a positive value means the hand is above the shoulder.
            heightAboveShoulder = shoulder.normalizedPoint.y - wrist.y,
            lying = backAngleDeg != null && backAngleDeg <= thresholds.segCountOnlyMaxLyingBackAngleDeg
        )
    }

    /** The hand's height above the shoulder with the arms extended, taken while the lifter is lying down. */
    private fun fullReach(samples: List<Sample>, thresholds: ThresholdConfig): Double? {
        val heights = samples.filter { it.lying && it.heightAboveShoulder > 0.0 }
            .map { it.heightAboveShoulder }
            .sorted()
        if (heights.isEmpty()) return null
        val percentile = thresholds.segCountOnlyReachPercentile.coerceIn(0.0, 1.0)
        val reach = heights[((heights.size - 1) * percentile).roundToInt()]
        return reach.takeIf { it > 0.0 }
    }

    private fun positionOf(sample: Sample, upLevel: Double, downLevel: Double): HandPosition = when {
        sample.lying && sample.heightAboveShoulder >= upLevel -> HandPosition.UP
        // No posture requirement: at the bottom of a hidden rep the tracker often misplaces the torso too.
        sample.heightAboveShoulder <= downLevel -> HandPosition.DOWN
        else -> HandPosition.UNKNOWN
    }

    private fun longestRunWithoutLongRest(
        candidates: List<CountOnlyRep>,
        thresholds: ThresholdConfig
    ): List<CountOnlyRep> {
        val maxRestMs = (thresholds.segCountOnlyMaxRestSec * 1000.0).toLong()
        var best: List<CountOnlyRep> = emptyList()
        var current = mutableListOf<CountOnlyRep>()
        for (rep in candidates) {
            val previous = current.lastOrNull()
            if (previous != null && rep.startMs - previous.endMs > maxRestMs) {
                if (current.size > best.size) best = current
                current = mutableListOf()
            }
            current += rep
        }
        if (current.size > best.size) best = current
        return best
    }
}
