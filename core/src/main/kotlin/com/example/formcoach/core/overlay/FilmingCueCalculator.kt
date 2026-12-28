package com.example.formcoach.core.overlay

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.pose.BodySide
import com.example.formcoach.core.pose.Geometry
import com.example.formcoach.core.pose.LandmarkIndex
import com.example.formcoach.core.pose.PoseFrame
import com.example.formcoach.core.pose.PoseGlitchFilter
import com.example.formcoach.core.pose.SideLandmarkIndices
import com.example.formcoach.core.state.CountOnlyRepCounter
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToLong

/** What the camera lost during the hidden stretch. */
enum class FilmingCueKind {
    /** The whole lifter was not tracked (typical: a rack post or plates between the camera and the body). */
    LIFTER_LOST,

    /** The lifter was tracked but the near arm was not (typical for bench: plates in front of the arm). */
    ARM_HIDDEN
}

/** A rectangle in normalised image coordinates (0..1 across the frame, origin top-left). */
data class NormalizedBox(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width: Double get() = right - left
    val height: Double get() = bottom - top
    val centerX: Double get() = (left + right) / 2.0
    val centerY: Double get() = (top + bottom) / 2.0
}

/**
 * SEG-2 filming cue ("what the camera saw"): the longest stretch of a count-only set in which the camera could
 * not follow the lifter, so the review can show the video still from that moment with the place the lifter was
 * last seen marked on it. All times are raw recording time `t_rec` (REC-4).
 */
data class FilmingCue(
    val kind: FilmingCueKind,
    /** The still to show: the middle of the hidden stretch. */
    val momentMs: Long,
    /** Last frame in which the lifter (or the arm) was seen before the stretch. */
    val hiddenFromMs: Long,
    /** First frame in which it was seen again. */
    val hiddenToMs: Long,
    /** Where the lifter (or the arm) was in the frame at [hiddenFromMs]. */
    val lastSeenBox: NormalizedBox,
    /** Bench only: which counted rep the still comes from (1-based). */
    val repNumber: Int? = null
) {
    val hiddenDurationMs: Long get() = hiddenToMs - hiddenFromMs
}

/**
 * Finds the filming cue for a set. It only reports a stretch that is bounded on both sides by frames in which
 * the lifter was seen, so "you were here, but hidden" is supported by what the camera saw before and after.
 * It does not say what blocked the view: that is for the lifter to see in the still.
 */
object FilmingCueCalculator {

    fun compute(
        frames: List<PoseFrame>,
        liftType: LiftType,
        nearSide: BodySide,
        windowStartMs: Long? = null,
        windowEndMs: Long? = null,
        /**
         * Bench: the rep count shown for the set. When the reps found here do not add up to it, the cue still
         * shows the moment but does not name a rep number.
         */
        countedReps: Int? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        /** FB-3 / M_TRK2: when known (from AI review), reject candidate boxes outside the real lifter region. */
        lifterBox: NormalizedBox? = null
    ): FilmingCue? {
        val inWindow = frames.filter {
            (windowStartMs == null || it.timestampMs >= windowStartMs) &&
                (windowEndMs == null || it.timestampMs <= windowEndMs)
        }
        if (inWindow.size < 3) return null
        // A skeleton drawn somewhere else (or inverted/split on a standing lift) is not a sighting of the lifter.
        val cleaned = PoseGlitchFilter.dropGlitchFrames(inWindow, thresholds, liftType)
        val minHiddenMs = (thresholds.ovlFilmingCueMinHiddenSec * 1000.0).roundToLong()

        return if (liftType == LiftType.BENCH_PRESS) {
            benchRepCue(inWindow, cleaned, nearSide, countedReps, thresholds)
                ?: longestHiddenStretch(cleaned, minHiddenMs, seen = { armSeen(it, nearSide, thresholds) }) { before, _ ->
                    armBox(before, nearSide, thresholds)
                }?.let { (before, after, box) ->
                    FilmingCue(FilmingCueKind.ARM_HIDDEN, midpoint(before, after), before.timestampMs, after.timestampMs, box)
                }
        } else {
            longestHiddenStretch(cleaned, minHiddenMs, seen = { lifterSeen(it, nearSide, thresholds) }) { before, after ->
                val box = bodyBox(before, thresholds) ?: return@longestHiddenStretch null
                val boxAfter = bodyBox(after, thresholds) ?: return@longestHiddenStretch null
                if (lifterBox != null && (!overlapsLifter(box, lifterBox) || !overlapsLifter(boxAfter, lifterBox))) {
                    return@longestHiddenStretch null
                }
                // In about the same place before and after: hidden where they stood, not walked out of the picture.
                val driftPx = hypot(
                    (box.centerX - boxAfter.centerX) * before.frameWidthPx,
                    (box.centerY - boxAfter.centerY) * before.frameHeightPx
                )
                val boxSizePx = max(box.width * before.frameWidthPx, box.height * before.frameHeightPx)
                if (driftPx <= thresholds.ovlFilmingCueMaxDriftToBoxSize * boxSizePx) box else null
            }?.let { (before, after, box) ->
                FilmingCue(FilmingCueKind.LIFTER_LOST, midpoint(before, after), before.timestampMs, after.timestampMs, box)
            }
        }
    }

    /**
     * Bench: the counted rep in which the arm was seen in the smallest share of frames, provided that share is at
     * most [ThresholdConfig.ovlFilmingCueBenchMaxSeenFraction]. The still is the middle of that rep's longest
     * stretch without the arm; the box is the arm at the top of the rep, where the counter did see it.
     */
    private fun benchRepCue(
        frames: List<PoseFrame>,
        cleaned: List<PoseFrame>,
        nearSide: BodySide,
        countedReps: Int?,
        thresholds: ThresholdConfig
    ): FilmingCue? {
        val reps = CountOnlyRepCounter.estimate(frames, LiftType.BENCH_PRESS, nearSide, thresholds)?.reps.orEmpty()
        val repNumbersMatch = countedReps == null || countedReps == reps.size
        var best: FilmingCue? = null
        var bestSeenFraction = thresholds.ovlFilmingCueBenchMaxSeenFraction
        reps.forEachIndexed { index, rep ->
            val inRep = cleaned.filter { it.timestampMs > rep.startMs && it.timestampMs < rep.endMs }
            if (inRep.isEmpty()) return@forEachIndexed
            val seenFraction = inRep.count { armSeen(it, nearSide, thresholds) }.toDouble() / inRep.size
            if (seenFraction > bestSeenFraction || (best != null && seenFraction == bestSeenFraction)) return@forEachIndexed
            val topFrame = frames.lastOrNull { it.timestampMs <= rep.startMs } ?: return@forEachIndexed
            val box = armBox(topFrame, nearSide, thresholds) ?: return@forEachIndexed

            var longestMs = 0L
            var momentMs = (rep.startMs + rep.endMs) / 2L
            var lastSeenMs = rep.startMs
            for (frame in inRep + listOfNotNull(cleaned.firstOrNull { it.timestampMs >= rep.endMs })) {
                val isEnd = frame.timestampMs >= rep.endMs
                if (!isEnd && !armSeen(frame, nearSide, thresholds)) continue
                if (frame.timestampMs - lastSeenMs > longestMs) {
                    longestMs = frame.timestampMs - lastSeenMs
                    momentMs = (frame.timestampMs + lastSeenMs) / 2L
                }
                lastSeenMs = frame.timestampMs
            }
            best = FilmingCue(FilmingCueKind.ARM_HIDDEN, momentMs, rep.startMs, rep.endMs, box, repNumber = (index + 1).takeIf { repNumbersMatch })
            bestSeenFraction = seenFraction
        }
        return best
    }

    private fun midpoint(before: PoseFrame, after: PoseFrame): Long = (before.timestampMs + after.timestampMs) / 2L

    /**
     * The longest run of not-seen frames with a seen frame directly before and after it, lasting at least
     * [minHiddenMs] and for which [boxOf] can place the last-seen box.
     */
    private fun longestHiddenStretch(
        frames: List<PoseFrame>,
        minHiddenMs: Long,
        seen: (PoseFrame) -> Boolean,
        boxOf: (before: PoseFrame, after: PoseFrame) -> NormalizedBox?
    ): Triple<PoseFrame, PoseFrame, NormalizedBox>? {
        var best: Triple<PoseFrame, PoseFrame, NormalizedBox>? = null
        var lastSeen: PoseFrame? = null
        var hiddenSinceLastSeen = false
        for (frame in frames) {
            if (!seen(frame)) {
                hiddenSinceLastSeen = true
                continue
            }
            val before = lastSeen
            if (before != null && hiddenSinceLastSeen) {
                val durationMs = frame.timestampMs - before.timestampMs
                val bestDurationMs = best?.let { it.second.timestampMs - it.first.timestampMs } ?: 0L
                if (durationMs >= minHiddenMs && durationMs > bestDurationMs) {
                    boxOf(before, frame)?.let { best = Triple(before, frame, it) }
                }
            }
            lastSeen = frame
            hiddenSinceLastSeen = false
        }
        return best
    }

    /** Same test the set localizer uses to decide a squat frame was tracked. */
    private fun lifterSeen(frame: PoseFrame, nearSide: BodySide, thresholds: ThresholdConfig): Boolean =
        frame.numPosesDetected >= 1 && Geometry.effectiveJoint2D(
            frame,
            SideLandmarkIndices.hip(nearSide),
            SideLandmarkIndices.hip(nearSide.opposite()),
            thresholds
        ) != null

    /** Same test the count-only bench counter uses to decide it can see the hand. */
    private fun armSeen(frame: PoseFrame, nearSide: BodySide, thresholds: ThresholdConfig): Boolean =
        frame.numPosesDetected >= 1 &&
            frame.imageLandmark(SideLandmarkIndices.wrist(nearSide)).visibility >= thresholds.minLandmarkVisibility &&
            Geometry.effectiveJoint2D(
                frame,
                SideLandmarkIndices.shoulder(nearSide),
                SideLandmarkIndices.shoulder(nearSide.opposite()),
                thresholds
            ) != null

    private fun overlapsLifter(candidate: NormalizedBox, lifterBox: NormalizedBox): Boolean {
        val area = candidate.width * candidate.height
        if (area <= 0.0) return false
        val ix = (kotlin.math.min(candidate.right, lifterBox.right) - max(candidate.left, lifterBox.left)).coerceAtLeast(0.0)
        val iy = (kotlin.math.min(candidate.bottom, lifterBox.bottom) - max(candidate.top, lifterBox.top)).coerceAtLeast(0.0)
        return (ix * iy) / area >= 0.15
    }

    private fun bodyBox(frame: PoseFrame, thresholds: ThresholdConfig): NormalizedBox? =
        paddedBox(frame, LandmarkIndex.values().toList(), thresholds)

    private fun armBox(frame: PoseFrame, nearSide: BodySide, thresholds: ThresholdConfig): NormalizedBox? =
        paddedBox(
            frame,
            listOf(
                SideLandmarkIndices.shoulder(nearSide),
                SideLandmarkIndices.elbow(nearSide),
                SideLandmarkIndices.wrist(nearSide)
            ),
            thresholds
        )

    private fun paddedBox(frame: PoseFrame, joints: List<LandmarkIndex>, thresholds: ThresholdConfig): NormalizedBox? {
        val visible = joints.map { frame.imageLandmark(it) }.filter { it.visibility >= thresholds.minLandmarkVisibility }
        if (visible.size < 2) return null
        val left = visible.minOf { it.x }
        val right = visible.maxOf { it.x }
        val top = visible.minOf { it.y }
        val bottom = visible.maxOf { it.y }
        // Pad by the larger side so a straight arm (a box with almost no width) still gets a visible box.
        val pad = thresholds.ovlFilmingCueBoxPaddingFraction * max(right - left, bottom - top)
        val box = NormalizedBox(
            left = (left - pad).coerceIn(0.0, 1.0),
            top = (top - pad).coerceIn(0.0, 1.0),
            right = (right + pad).coerceIn(0.0, 1.0),
            bottom = (bottom + pad).coerceIn(0.0, 1.0)
        )
        return box.takeIf { it.width > 0.0 && it.height > 0.0 }
    }
}
