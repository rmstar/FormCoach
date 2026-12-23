package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.LiftType
import kotlinx.serialization.Serializable

/** FB-7: how a set's reps were arrived at. Stored with the set and shown on it. */
@Serializable
enum class SetAnalysisSource {
    /** Reps, speeds and bar path measured on the phone from body landmarks. */
    MEASURED,

    /** PLT-4: Reps, speeds and bar path measured on the phone by tracking the 45 cm barbell plate. */
    PLATE_TRACKED,

    /** Rep count (and rep times, when given) from the AI review of the video; nothing was measured. */
    AI_ESTIMATE,

    /** Could not be measured on the phone and no AI review has succeeded yet. */
    NOT_ANALYZED
}

/** FB-1: why a set was not measured on the phone. */
@Serializable
enum class SetAnalysisReason {
    NONE,

    /** Someone was in the picture but no rep was found. */
    NO_REPS_FOUND,

    /** The lifter, or a body part the lift is counted from, was out of view for too much of the set. */
    LIFTER_LOST,

    /** OPS-5: the reps were followed, but the lifter's size in the picture could not be judged. */
    SIZE_UNKNOWN,

    /** The AI review counted a different number of reps and could not say which on-device reps were wrong. */
    AI_COUNT_DIFFERS,

    /** The AI review saw a different lift from the one the set was filmed as. */
    DIFFERENT_LIFT,

    /**
     * PLT-21: the set is measured from body tracking although the plate was followed. The plate's rep count
     * stood alone against body tracking and the AI review, which agreed, so the body's reps were kept.
     */
    PLATE_COUNT_DIFFERS,

    /**
     * PLT-22: the tracked barbell plate reached a frame edge during counted reps, so bar speed and travel
     * were dropped while keeping the rep count.
     */
    PLATE_EDGE_CLIPPED
}

/** FB-5/FB-8: one rep the AI review counted, in raw recording time (REC-4). */
@Serializable
data class AiRepTime(val startMs: Long, val endMs: Long)

data class SetTrustVerdict(
    val source: SetAnalysisSource,
    val reason: SetAnalysisReason
) {
    val measuredOnDevice: Boolean get() = source == SetAnalysisSource.MEASURED || source == SetAnalysisSource.PLATE_TRACKED
}

/**
 * FB-1: decides whether the on-device analysis of a set stands. Pure and lift-independent: the same rules for
 * all four lifts and their variations.
 */
object SetTrustCheck {

    /**
     * @param measuredRepCount reps the on-device pass measured, before any AI rep-count fixup.
     * @param keptMeasuredRepCount measured reps still kept after the AI rep-count fixup (REP-AI-2).
     * @param lifterLost the on-device pass itself judged the lifter lost (count-only, or tracking lost in the reps).
     * @param lifterSeen a person was in the picture for at least part of the recording.
     * @param aiReviewed an AI review of the video succeeded.
     * @param aiObservedRepCount the reps the AI review counted; null when it did not say.
     * @param aiDetectedLift the lift the AI review saw; null when it did not say or said "other".
     */
    fun evaluate(
        selectedLift: LiftType,
        measuredRepCount: Int,
        keptMeasuredRepCount: Int,
        lifterLost: Boolean,
        lifterSeen: Boolean,
        aiReviewed: Boolean,
        aiObservedRepCount: Int?,
        aiDetectedLift: LiftType?,
        /** OPS-5: the on-device pass counted the reps but could not judge the lifter's size in the picture. */
        sizeUnknown: Boolean = false,
        /** PLT-4: true when plate tracking produced usable per-rep measurements for the set. */
        plateTracked: Boolean = false,
        /** PLT-21: true when the plate was followed but its rep count stood alone and the body's reps were kept. */
        plateCountStoodAlone: Boolean = false,
        /** PLT-22: true when the plate reached a frame edge during counted reps; speed/travel dropped, count kept. */
        plateEdgeClipped: Boolean = false
    ): SetTrustVerdict {
        val reason = when {
            aiReviewed && aiDetectedLift != null && aiDetectedLift != selectedLift -> SetAnalysisReason.DIFFERENT_LIFT
            plateTracked && keptMeasuredRepCount > 0 -> SetAnalysisReason.NONE
            // PLT-21: measured from the body; the set says that the plate counted differently.
            keptMeasuredRepCount > 0 && plateCountStoodAlone -> SetAnalysisReason.PLATE_COUNT_DIFFERS
            // Measured reps are shown: the set is measured, whatever the AI counted (its count is a note).
            keptMeasuredRepCount > 0 -> SetAnalysisReason.NONE
            plateEdgeClipped -> SetAnalysisReason.PLATE_EDGE_CLIPPED
            sizeUnknown -> SetAnalysisReason.SIZE_UNKNOWN
            lifterLost -> SetAnalysisReason.LIFTER_LOST
            measuredRepCount == 0 && lifterSeen -> SetAnalysisReason.NO_REPS_FOUND
            // The phone measured reps but the AI's count replaced them (it saw reps the phone missed).
            measuredRepCount > 0 -> SetAnalysisReason.AI_COUNT_DIFFERS
            else -> SetAnalysisReason.NONE
        }
        val source = when {
            reason == SetAnalysisReason.NONE -> if (plateTracked && keptMeasuredRepCount > 0) SetAnalysisSource.PLATE_TRACKED else SetAnalysisSource.MEASURED
            reason == SetAnalysisReason.PLATE_COUNT_DIFFERS -> SetAnalysisSource.MEASURED
            // PLT-22: rep count is kept on-device in countOnlyReps; nothing was measured and it is not an AI estimate.
            reason == SetAnalysisReason.PLATE_EDGE_CLIPPED -> SetAnalysisSource.NOT_ANALYZED
            // A different lift is settled by re-running the on-device analysis as that lift (FB-4), not here.
            reason == SetAnalysisReason.DIFFERENT_LIFT -> SetAnalysisSource.NOT_ANALYZED
            aiReviewed && aiObservedRepCount != null -> SetAnalysisSource.AI_ESTIMATE
            else -> SetAnalysisSource.NOT_ANALYZED
        }
        return SetTrustVerdict(source, reason)
    }
}
