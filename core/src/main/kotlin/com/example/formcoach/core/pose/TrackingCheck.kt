package com.example.formcoach.core.pose

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.state.SquatVariantClassifier
import kotlin.math.roundToInt

/** A body part the rep counting and form checks of a lift depend on, named the way it is spoken. */
enum class TrackedPart(val spokenName: String, internal val left: LandmarkIndex, internal val right: LandmarkIndex) {
    SHOULDERS("shoulders", LandmarkIndex.LEFT_SHOULDER, LandmarkIndex.RIGHT_SHOULDER),
    ELBOWS("elbows", LandmarkIndex.LEFT_ELBOW, LandmarkIndex.RIGHT_ELBOW),
    HANDS("hands", LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST),
    HIPS("hips", LandmarkIndex.LEFT_HIP, LandmarkIndex.RIGHT_HIP),
    KNEES("knees", LandmarkIndex.LEFT_KNEE, LandmarkIndex.RIGHT_KNEE),
    FEET("feet", LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE),

    /** No lift is counted from the head; it is named when the form checks cannot see it (FRM-1, TRK-6). */
    HEAD("head", LandmarkIndex.NOSE, LandmarkIndex.NOSE);

    companion object {
        /** The part a landmark belongs to; null for one no check names (eyes, ears, fingers, heels, toes). */
        fun forLandmark(index: LandmarkIndex): TrackedPart? = entries.firstOrNull { it.left == index || it.right == index }
    }
}

enum class TrackingCheckVerdict {
    /** Every part the lift needs was seen from a usable camera angle. */
    GOOD,

    /** The lifter is visible, but the camera angle will break rep tracking during the set (e.g. straight-on bench). */
    BAD_ANGLE,

    /** The lifter is in the picture but some parts the lift needs are hidden. */
    PARTS_HIDDEN,

    /** FRG-5/FRG-6(a): the lifter is in the lifting position but too small in the picture to be followed. */
    TOO_SMALL,

    /** Nobody (or hardly anybody) was tracked. */
    NO_LIFTER,

    /** Too few camera frames to say anything yet. */
    NOT_ENOUGH_FRAMES
}

data class TrackingCheckResult(
    val verdict: TrackingCheckVerdict,
    /** Parts seen in too few frames, worst first. */
    val hiddenParts: List<TrackedPart>,
    /** Share of the frames in which each needed part was seen (0..1). */
    val seenFraction: Map<TrackedPart, Double>,
    /** What is said aloud and shown on screen. */
    val message: String
)

/**
 * TRK-1..4: the spoken tracking check. It answers one question for the lifter at the rack: "can the camera see
 * the parts of me this lift is judged from?" It only knows what the frames it is given show: before the set
 * that is the start position; after the first rep it is that rep.
 *
 * A part counts as seen in a frame when the pose tracker reports the left or the right joint with at least the
 * rules' minimum visibility and inside the picture.
 */
object TrackingCheck {

    const val GOOD_MESSAGE = "Tracking looks good."
    const val SQUAT_SIDE_ON_MESSAGE =
        "I can see you standing. From the side, the plates may hide you as you squat, " +
            "so a 45 degree front angle works best for live cues. Post-set review will still run."
    const val OHP_LOW_HEADROOM_MESSAGE =
        "I can see you, but there isn't enough room above your head for the press. " +
            "Step back or tilt the phone up so the plates stay in the picture."
    const val BENCH_STRAIGHT_ON_MESSAGE =
        "Camera is straight on. Move it to a 45 degree angle toward your feet so knees and plates stay out of the way."
    const val BENCH_SIDE_ON_MESSAGE =
        "Camera is straight from the side, so the plates will hide your arms. Move it to a 45 degree angle toward your feet."
    const val BENCH_TOO_SMALL_MESSAGE = "You look small in the picture. Move the camera closer."
    const val NO_LIFTER_MESSAGE = "I can't see you. Step into the picture."
    const val NOT_ENOUGH_FRAMES_MESSAGE = "Hold still for a moment and ask again."
    const val CHECKING_MESSAGE = "Checking camera..."
    const val BENCH_OFFLINE_NO_LIFTER_MESSAGE =
        "Live tracking can't lock on. If you're on the bench, move closer and slightly higher at a 45 degree angle " +
            "so your head isn't hidden. Post-set review may still work."
    const val GENERIC_OFFLINE_NO_LIFTER_MESSAGE =
        "Live tracking can't lock on. Make sure you're in frame with nothing blocking your head or shoulders. " +
            "Post-set review may still work."
    private const val SOMETHING_IN_THE_WAY = "Something may be in the way."

    /** The joints each lift is counted and judged from (the same ones its state machine and rules read). */
    fun requiredParts(liftType: LiftType): List<TrackedPart> = when (liftType) {
        LiftType.BACK_SQUAT -> listOf(TrackedPart.SHOULDERS, TrackedPart.HIPS, TrackedPart.KNEES, TrackedPart.FEET)
        // The plates normally hide the feet in a side-on deadlift, so they are not required.
        LiftType.DEADLIFT -> listOf(TrackedPart.SHOULDERS, TrackedPart.HANDS, TrackedPart.HIPS, TrackedPart.KNEES)
        LiftType.BENCH_PRESS -> listOf(TrackedPart.SHOULDERS, TrackedPart.ELBOWS, TrackedPart.HANDS)
        LiftType.OVERHEAD_PRESS -> listOf(TrackedPart.SHOULDERS, TrackedPart.ELBOWS, TrackedPart.HANDS, TrackedPart.HIPS)
    }

    fun isSeen(frame: PoseFrame, part: TrackedPart, thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS): Boolean {
        if (frame.numPosesDetected < 1) return false
        val minVis = thresholds.frmTrackingCheckMinVisibility
        // M_TRK1: dark shoes/low ankles in side-view racks often report higher heel visibility than ankle visibility.
        val indices = if (part == TrackedPart.FEET) {
            listOf(LandmarkIndex.LEFT_ANKLE, LandmarkIndex.RIGHT_ANKLE, LandmarkIndex.LEFT_HEEL, LandmarkIndex.RIGHT_HEEL)
        } else {
            listOf(part.left, part.right)
        }
        return indices.any { index ->
            val lm = frame.imageLandmark(index)
            lm.visibility >= minVis && lm.x in 0.0..1.0 && lm.y in 0.0..1.0
        }
    }

    /**
     * TRK-1/2/3: the check asked for before the set ("Coach, check camera"). [frames] are the most recent camera
     * frames, oldest first; only the last [ThresholdConfig.frmTrackingCheckWindowSec] seconds are used.
     */
    fun evaluateBeforeSet(
        frames: List<PoseFrame>,
        liftType: LiftType,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): TrackingCheckResult {
        val newestMs = frames.lastOrNull()?.timestampMs
            ?: return TrackingCheckResult(TrackingCheckVerdict.NOT_ENOUGH_FRAMES, emptyList(), emptyMap(), NOT_ENOUGH_FRAMES_MESSAGE)
        val windowMs = (thresholds.frmTrackingCheckWindowSec * 1000.0).toLong()
        val window = frames.filter { it.timestampMs >= newestMs - windowMs }
        if (window.size < thresholds.frmTrackingCheckMinFrames.roundToInt().coerceAtLeast(1)) {
            return TrackingCheckResult(TrackingCheckVerdict.NOT_ENOUGH_FRAMES, emptyList(), emptyMap(), NOT_ENOUGH_FRAMES_MESSAGE)
        }
        val minSeen = thresholds.frmTrackingCheckMinSeenFraction
        val lifterFraction = window.count { it.numPosesDetected >= 1 }.toDouble() / window.size
        val seen = seenFractions(window, liftType, thresholds)
        if (lifterFraction < minSeen) {
            return TrackingCheckResult(TrackingCheckVerdict.NO_LIFTER, requiredParts(liftType), seen, NO_LIFTER_MESSAGE)
        }
        val hidden = seen.filterValues { it < minSeen }.entries.sortedBy { it.value }.map { it.key }
        if (hidden.isNotEmpty()) {
            val tracked = window.filter { it.numPosesDetected > 0 }
            val dominantView = if (tracked.isNotEmpty()) {
                SquatVariantClassifier.dominantViewAngle(tracked, thresholds)
            } else {
                null
            }
            return TrackingCheckResult(
                TrackingCheckVerdict.PARTS_HIDDEN,
                hidden,
                seen,
                beforeSetPartsHiddenMessage(hidden, liftType, dominantView)
            )
        }
        // TRK-3: seeing a standing lifter from the side does not guarantee visibility at depth.
        // This is still a usable view. Never replace a warning about a part already hidden.
        if (liftType == LiftType.BACK_SQUAT) {
            val tracked = window.filter { it.numPosesDetected > 0 }
            // Use the same dominant view as Review: the angle may flicker even when the lifter
            // is clearly visible. The visibility threshold is for standing, not angle unanimity.
            val upright = tracked.filter { StandingSize.uprightStandingHeightPx(it, thresholds) != null }
            if (upright.isNotEmpty() && upright.size.toDouble() / tracked.size >= minSeen &&
                SquatVariantClassifier.dominantViewAngle(upright, thresholds) == CameraViewAngle.SIDE
            ) {
                return TrackingCheckResult(TrackingCheckVerdict.GOOD, emptyList(), seen, SQUAT_SIDE_ON_MESSAGE)
            }
        }
        // FRM-6 / TRK-3 (M_FRM2): warn before an overhead press when standing headroom above the head is too tight
        // for full lockout and 45 cm plates. Advisory GOOD verdict matching SQUAT_SIDE_ON_MESSAGE; does not block
        // counting, form cues, or override a missing-body/hidden-part warning.
        if (liftType == LiftType.OVERHEAD_PRESS &&
            thresholds.frmOhpMinHeadroomTorsoRatio.isFinite() &&
            thresholds.frmOhpMinHeadroomTorsoRatio > 0.0
        ) {
            val tracked = window.filter { it.numPosesDetected > 0 && it.frameWidthPx > 0 && it.frameHeightPx > 0 }
            val minVis = thresholds.frmMinVisibility
            val standing = tracked.filter { f ->
                val nose = f.imageLandmark(LandmarkIndex.NOSE)
                val ls = f.imageLandmark(LandmarkIndex.LEFT_SHOULDER)
                val rs = f.imageLandmark(LandmarkIndex.RIGHT_SHOULDER)
                val lh = f.imageLandmark(LandmarkIndex.LEFT_HIP)
                val rh = f.imageLandmark(LandmarkIndex.RIGHT_HIP)
                if (nose.visibility < minVis ||
                    (ls.visibility < minVis && rs.visibility < minVis) ||
                    (lh.visibility < minVis && rh.visibility < minVis)
                ) return@filter false
                val dxPx = kotlin.math.abs(((ls.x + rs.x) - (lh.x + rh.x)) * 0.5 * f.frameWidthPx)
                val dyPx = kotlin.math.abs(((ls.y + rs.y) - (lh.y + rh.y)) * 0.5 * f.frameHeightPx)
                if (dyPx <= dxPx || kotlin.math.hypot(dxPx, dyPx) <= 10.0) return@filter false
                val visibleWrists = listOf(LandmarkIndex.LEFT_WRIST, LandmarkIndex.RIGHT_WRIST)
                    .map { f.imageLandmark(it) }
                    .filter { it.visibility >= minVis && it.y.isFinite() }
                // Skip frames where both visible hands are already pressed overhead above the nose.
                visibleWrists.isEmpty() || visibleWrists.maxOf { it.y } >= nose.y - 0.05
            }
            if (tracked.isNotEmpty() && standing.size.toDouble() / tracked.size >= minSeen) {
                val lowCount = standing.count { f ->
                    !FramingEvaluator.hasOverheadPressHeadroom(f, BodySide.LEFT, FramingEvaluator.torsoLengthPx(f), thresholds)
                }
                if (lowCount.toDouble() / standing.size >= minSeen) {
                    return TrackingCheckResult(TrackingCheckVerdict.GOOD, emptyList(), seen, OHP_LOW_HEADROOM_MESSAGE)
                }
            }
        }
        // Bench press straight-on head/foot view causes foreground knees to corrupt wrist tracking, while
        // pure 90° side allows 45–55 lb plates to hide the arms and shoulders mid-rep; warn before the set
        // so the pre-set check matches post-set guidance (TRK-2 / FRM-2).
        if (liftType == LiftType.BENCH_PRESS) {
            val trackedFrames = window.filter { it.numPosesDetected >= 1 }
            if (trackedFrames.isNotEmpty()) {
                val angles = trackedFrames.map { FramingEvaluator.classifyViewAngle(it, thresholds) }
                val straightOnFraction = angles.count { it == CameraViewAngle.FRONT_REAR }.toDouble() / trackedFrames.size
                if (straightOnFraction >= minSeen) {
                    return TrackingCheckResult(
                        TrackingCheckVerdict.BAD_ANGLE,
                        emptyList(),
                        seen,
                        BENCH_STRAIGHT_ON_MESSAGE
                    )
                }
                val sideOnFraction = angles.count { it == CameraViewAngle.SIDE }.toDouble() / trackedFrames.size
                if (sideOnFraction >= minSeen) {
                    return TrackingCheckResult(
                        TrackingCheckVerdict.BAD_ANGLE,
                        emptyList(),
                        seen,
                        BENCH_SIDE_ON_MESSAGE
                    )
                }
                // FRG-5/FRG-6(a): size is only judged in the lifting position (lying under the bar); a lifter
                // standing or sitting in front of the bench says nothing about how large they will be in it.
                val lyingFraction = trackedFrames.count { FollowScoreCalculator.isLying(it, thresholds) == true }
                    .toDouble() / trackedFrames.size
                val height = FollowScoreCalculator.medianLifterHeightFraction(trackedFrames, thresholds)
                if (lyingFraction >= minSeen && FollowScoreCalculator.isTooSmall(liftType, height, thresholds)) {
                    return TrackingCheckResult(
                        TrackingCheckVerdict.TOO_SMALL,
                        emptyList(),
                        seen,
                        BENCH_TOO_SMALL_MESSAGE
                    )
                }
            }
        }
        return TrackingCheckResult(TrackingCheckVerdict.GOOD, emptyList(), seen, GOOD_MESSAGE)
    }

    /**
     * TRK-4: the check made once, right after the first rep. [repFrames] are all camera frames from the start to
     * the end of that rep, including frames in which nobody was tracked. Returns null when the rep was followed
     * well (nothing is said), otherwise what was lost.
     */
    fun evaluateFirstRep(
        repFrames: List<PoseFrame>,
        liftType: LiftType,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): TrackingCheckResult? {
        if (repFrames.size < thresholds.frmTrackingCheckMinFrames.roundToInt().coerceAtLeast(1)) return null
        val maxLost = thresholds.frmFirstRepMaxLostFraction
        val seen = seenFractions(repFrames, liftType, thresholds)
        val lifterLostFraction = repFrames.count { it.numPosesDetected < 1 }.toDouble() / repFrames.size
        if (lifterLostFraction >= maxLost) {
            return TrackingCheckResult(
                TrackingCheckVerdict.NO_LIFTER,
                requiredParts(liftType),
                seen,
                "I lost sight of you on that rep. $SOMETHING_IN_THE_WAY"
            )
        }
        val lost = seen.filterValues { 1.0 - it >= maxLost }.entries.sortedBy { it.value }.map { it.key }
        if (lost.isEmpty()) return null
        return TrackingCheckResult(
            TrackingCheckVerdict.PARTS_HIDDEN,
            lost,
            seen,
            "I lost sight of your ${spokenList(lost)} on that rep. $SOMETHING_IN_THE_WAY"
        )
    }

    private fun seenFractions(frames: List<PoseFrame>, liftType: LiftType, thresholds: ThresholdConfig): Map<TrackedPart, Double> =
        requiredParts(liftType).associateWith { part ->
            if (frames.isEmpty()) 0.0 else frames.count { isSeen(it, part, thresholds) }.toDouble() / frames.size
        }

    /** "I can't see your knees. Something may be in the way." (TRK-6 mid-set counting-only notice) */
    fun partsHiddenMessage(parts: List<TrackedPart>): String = "I can't see your ${spokenList(parts)}. $SOMETHING_IN_THE_WAY"

    /**
     * TRK-2 / TRK-3 (M_TRK1): clarifies that "Coach, check camera" measures live on-device joint tracking
     * (not pixel readability for post-set review) and suggests a ~45° front angle on pure side-on squats.
     */
    fun beforeSetPartsHiddenMessage(
        parts: List<TrackedPart>,
        liftType: LiftType,
        viewAngle: CameraViewAngle?
    ): String = if (liftType == LiftType.BACK_SQUAT && viewAngle == CameraViewAngle.SIDE) {
        "Live tracking can't lock onto your ${spokenList(parts)} from the side. " +
            "Post-set review can still work, or try a 45 degree front angle."
    } else {
        "Live tracking can't lock onto your ${spokenList(parts)}. " +
            "Post-set review can still work, or move what's in the way."
    }

    /**
     * TRK-2 / TRK-3 (M_TRK3, ADR 24): spoken by pre-set `"Coach, check camera"` when on-device tracking
     * returns [TrackingCheckVerdict.NO_LIFTER] and the online visual fallback cannot run (offline, disabled,
     * missing key, timeout, or error). Keeps [NO_LIFTER_MESSAGE] unchanged for `TRK-7` and confirmed empty frames.
     */
    fun beforeSetOfflineNoLifterMessage(liftType: LiftType): String =
        if (liftType == LiftType.BENCH_PRESS) BENCH_OFFLINE_NO_LIFTER_MESSAGE else GENERIC_OFFLINE_NO_LIFTER_MESSAGE

    /** "knees", "knees and feet", "hands, hips and knees". */
    internal fun spokenList(parts: List<TrackedPart>): String {
        val names = parts.map { it.spokenName }
        return when (names.size) {
            0 -> ""
            1 -> names[0]
            else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
    }
}
