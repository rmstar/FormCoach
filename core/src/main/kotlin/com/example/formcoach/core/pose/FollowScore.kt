package com.example.formcoach.core.pose

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * FRG-1: how much of a set the camera followed. Stored with the set as JSON.
 *
 * [seenByPart] maps a [TrackedPart] name to the share (0..1) of the frames in which that part was seen;
 * [score] is the lowest of those shares and [leastSeenPart] the part it belongs to.
 */
@Serializable
data class FollowScore(
    val lift: String,
    @SerialName("seen") val seenByPart: Map<String, Double>,
    val score: Double,
    @SerialName("least_seen") val leastSeenPart: String,
    /** Median height of the lifter in the picture as a share of the picture height; null when never tracked. */
    @SerialName("lifter_height") val lifterHeightFraction: Double? = null,
    val frames: Int,
    /** True when the frames run from the first rep to the last; false when no rep was found (whole clip). */
    @SerialName("over_reps") val overReps: Boolean
)

/** FRG-2 */
enum class FollowBand { GOOD, FAIR, POOR }

/**
 * FRG-1/2/3/6: computes the follow score of a set and words what the lifter is told about it. Advice is given
 * only for a poor score, and only from the two fixes of FRG-6; otherwise the score is a plain fact.
 */
object FollowScoreCalculator {

    const val MOVE_CLOSER_FIX = "You were small in the picture. Move the camera closer."
    const val WHOLE_LIFTER_FIX = "Move the camera so nothing is between it and you."

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * The parts each lift is counted from, settled against the saved sets (FRG-1). Not the TRK-2 list: the
     * plates routinely hide the knees in a deadlift without affecting the count, so they are left out.
     */
    fun followedParts(liftType: LiftType): List<TrackedPart> = when (liftType) {
        LiftType.BACK_SQUAT -> listOf(TrackedPart.SHOULDERS, TrackedPart.HIPS, TrackedPart.KNEES, TrackedPart.FEET)
        LiftType.DEADLIFT -> listOf(TrackedPart.SHOULDERS, TrackedPart.HANDS, TrackedPart.HIPS)
        LiftType.BENCH_PRESS -> listOf(TrackedPart.SHOULDERS, TrackedPart.ELBOWS, TrackedPart.HANDS)
        LiftType.OVERHEAD_PRESS -> listOf(TrackedPart.SHOULDERS, TrackedPart.ELBOWS, TrackedPart.HANDS, TrackedPart.HIPS)
    }

    /**
     * [frames] are the raw camera frames of the recording (including frames in which nobody was tracked).
     * With a rep span, only frames from [firstRepStartMs] to [lastRepEndMs] are used; without one, all of
     * them. Null when there are too few frames to say anything.
     */
    fun compute(
        frames: List<PoseFrame>,
        liftType: LiftType,
        firstRepStartMs: Long?,
        lastRepEndMs: Long?,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): FollowScore? {
        val overReps = firstRepStartMs != null && lastRepEndMs != null && lastRepEndMs > firstRepStartMs
        val window = if (overReps) {
            frames.filter { it.timestampMs in firstRepStartMs!!..lastRepEndMs!! }
        } else {
            frames
        }
        if (window.size < thresholds.frmTrackingCheckMinFrames.roundToInt().coerceAtLeast(1)) return null
        val seen = followedParts(liftType).associateWith { part ->
            window.count { TrackingCheck.isSeen(it, part, thresholds) }.toDouble() / window.size
        }
        val least = seen.minByOrNull { it.value } ?: return null
        return FollowScore(
            lift = liftType.name,
            seenByPart = seen.entries.associate { it.key.name to round3(it.value) },
            score = round3(least.value),
            leastSeenPart = least.key.name,
            lifterHeightFraction = medianLifterHeightFraction(window, thresholds)?.let(::round3),
            frames = window.size,
            overReps = overReps
        )
    }

    /** Height of the tracked lifter (lowest to highest visible joint) as a share of the picture height. */
    fun lifterHeightFraction(frame: PoseFrame, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Double? {
        if (frame.numPosesDetected < 1) return null
        val ys = frame.imageLandmarks
            .filter { it.visibility >= thresholds.minLandmarkVisibility && it.x in 0.0..1.0 && it.y in 0.0..1.0 }
            .map { it.y }
        if (ys.size < 2) return null
        return ys.max() - ys.min()
    }

    fun medianLifterHeightFraction(frames: List<PoseFrame>, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Double? {
        val heights = frames.mapNotNull { lifterHeightFraction(it, thresholds) }.sorted()
        if (heights.isEmpty()) return null
        return heights[heights.size / 2]
    }

    /**
     * Whether the lifter is lying down (bench position): the line from the shoulders to the hips rises by at
     * most [ThresholdConfig.frgLyingMaxTorsoRiseFraction] of its length. Null when shoulders or hips are not seen.
     */
    fun isLying(frame: PoseFrame, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Boolean? {
        if (frame.numPosesDetected < 1) return null
        fun mid(a: LandmarkIndex, b: LandmarkIndex): Point2D? {
            val pts = listOf(a, b)
                .filter { frame.imageLandmark(it).visibility >= thresholds.minLandmarkVisibility }
                .map { frame.pixelPoint(it) }
            if (pts.isEmpty()) return null
            return Point2D(pts.sumOf { it.x } / pts.size, pts.sumOf { it.y } / pts.size)
        }
        val shoulders = mid(LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER) ?: return null
        val hips = mid(LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP) ?: return null
        val length = hypot(shoulders.x - hips.x, shoulders.y - hips.y)
        if (length < 1.0) return null
        return abs(shoulders.y - hips.y) <= thresholds.frgLyingMaxTorsoRiseFraction * length
    }

    fun band(score: FollowScore, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): FollowBand = when {
        score.score >= thresholds.frgGoodMinSeenFraction -> FollowBand.GOOD
        score.score < thresholds.frgPoorBelowSeenFraction -> FollowBand.POOR
        else -> FollowBand.FAIR
    }

    /** Parts seen for less than the poor line, worst first. */
    fun hiddenParts(score: FollowScore, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): List<TrackedPart> =
        score.seenByPart.entries
            .filter { it.value < thresholds.frgPoorBelowSeenFraction }
            .sortedBy { it.value }
            .mapNotNull { e -> runCatching { TrackedPart.valueOf(e.key) }.getOrNull() }

    /** FRG-6(a): the lifter was too small in the picture for this lift (bench press only, per the saved sets). */
    fun isTooSmall(liftType: LiftType?, lifterHeightFraction: Double?, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Boolean =
        liftType == LiftType.BENCH_PRESS &&
            lifterHeightFraction != null &&
            lifterHeightFraction < thresholds.frgBenchMinLifterHeightFraction

    /** FRG-3: the score as a plain fact, e.g. "The camera saw your hands for 94% of this set." */
    fun factSentence(score: FollowScore): String {
        val part = runCatching { TrackedPart.valueOf(score.leastSeenPart).spokenName }.getOrDefault("body")
        val scope = if (score.overReps) "this set" else "this recording"
        return "The camera saw your $part for ${percent(score.score)}% of $scope."
    }

    /**
     * FRG-3/FRG-6: the one thing to change, only when the score is poor and a fix of FRG-6 applies; null
     * otherwise (nothing is said).
     */
    fun fixSentence(score: FollowScore, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): String? {
        if (band(score, thresholds) != FollowBand.POOR) return null
        val lift = runCatching { LiftType.valueOf(score.lift) }.getOrNull()
        if (isTooSmall(lift, score.lifterHeightFraction, thresholds)) return MOVE_CLOSER_FIX
        val hidden = hiddenParts(score, thresholds)
        if (hidden.isEmpty()) return null
        // Every part the lift is counted from was lost: the whole lifter was hidden, not one part.
        if (hidden.size == score.seenByPart.size) return WHOLE_LIFTER_FIX
        return "Move the camera so nothing is between it and your ${TrackingCheck.spokenList(hidden)}."
    }

    fun percent(share: Double): Int = (share * 100.0).roundToInt().coerceIn(0, 100)

    fun encode(score: FollowScore): String = json.encodeToString(FollowScore.serializer(), score)

    fun decode(raw: String?): FollowScore? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString(FollowScore.serializer(), raw) }.getOrNull()
    }

    private fun round3(v: Double): Double = (v * 1000.0).roundToInt() / 1000.0
}
