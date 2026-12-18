package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.ThresholdConfig

/** PLT-21: what is done with the reps a plate track counted. */
enum class PlateCountVerdict {
    /** The set takes the plate's reps, speeds and bar path. */
    USE_PLATE,

    /** The plate's count stands alone against body tracking and the AI review, which agree: the body's reps stay. */
    KEEP_BODY_REPS
}

/**
 * PLT-21 (M_CNT1, owner-approved 2026-12-18): the plate's rep count needs a second counter.
 *
 * A set has up to three counts: the reps body tracking measured (after the AI review's false-rep removal,
 * REP-AI-2 / REP-AI-4), the reps the plate track counted, and the reps the AI review counted. Until M_CNT1 the
 * plate's count won whenever the plate could be followed. On the owner's Dec 17 workout it was wrong on two sets
 * where the other two agreed and were right: a deadlift on which the tracker lost a black plate (4 for 6; PLT-20),
 * and a squat filmed from behind on which it followed an edge-on sliver (5 for 6).
 *
 * The rule: the plate's reps are taken when body tracking or the AI review counted the same number. When the
 * plate's count stands alone and the other two agree with each other, the body's reps are kept. In every other
 * case (no AI review, no measured body reps, or all three different) the plate's reps are taken, as before.
 *
 * On the 71 saved sets with a known count (2026-12-17) this rule and REP-AI-4 together are right on 66; the rules
 * before them were right on 62, and no set gets worse. The rule was shaped on those sets.
 *
 * It applies wherever the phone looks for the plate by itself. A plate the lifter picks by hand (PLT-17) is
 * measured as before: the lifter has looked at the picture.
 */
object PlateCountAgreement {

    /** `PlateTrackAttempt.failureReason` of a plate track that was followed but whose count stood alone. */
    const val STOOD_ALONE_REASON = "plate_count_stood_alone"

    /** The line a set shows while it is measured from the body although the plate was followed. */
    const val SET_NOTE = "Plate tracking counted a different number of reps than body tracking and the AI review, " +
        "which agree. The reps and speeds shown are from body tracking."

    /**
     * What the lifter is told after asking for a measurement from the plate when the plate's count stood alone.
     * @param setNowShowsBodyReps true when the set showed the plate's reps before and shows the body's reps now.
     */
    fun remeasureMessage(plateRepCount: Int, agreedRepCount: Int, setNowShowsBodyReps: Boolean): String {
        val plate = "$plateRepCount ${if (plateRepCount == 1) "rep" else "reps"}"
        val agreed = "$agreedRepCount ${if (agreedRepCount == 1) "rep" else "reps"}"
        val outcome = if (setNowShowsBodyReps) {
            "so the set now shows $agreed from body tracking"
        } else {
            "so the set keeps its $agreed"
        }
        return "The plate was followed, but it counted $plate. Body tracking and the AI review both counted " +
            "$agreedRepCount, $outcome. If the wrong plate was picked, tap Pick Plate Manually."
    }

    /**
     * @param plateRepCount reps a usable plate track counted.
     * @param bodyRepCount measured reps the set holds from body tracking, after the AI review's false-rep
     *   removal; 0 when body tracking measured none (nothing found, or a count only).
     * @param aiObservedRepCount the reps the latest AI review counted; null without a review or without a count.
     */
    fun decide(
        plateRepCount: Int,
        bodyRepCount: Int,
        aiObservedRepCount: Int?,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): PlateCountVerdict {
        if (!thresholds.plateCountNeedsSecondCounter) return PlateCountVerdict.USE_PLATE
        if (plateRepCount == bodyRepCount || plateRepCount == aiObservedRepCount) return PlateCountVerdict.USE_PLATE
        val othersAgree = bodyRepCount > 0 && aiObservedRepCount != null && bodyRepCount == aiObservedRepCount
        return if (othersAgree) PlateCountVerdict.KEEP_BODY_REPS else PlateCountVerdict.USE_PLATE
    }
}
