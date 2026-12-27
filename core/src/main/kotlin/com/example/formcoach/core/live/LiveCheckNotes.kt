package com.example.formcoach.core.live

/**
 * FRM-9 / FRG-10: what the debrief says when the camera angle at the start of a set turned live checks off or
 * limited them. Each sentence is a fact about the set, never camera advice; the review screen shows it as its
 * own line whatever the follow score.
 */
object LiveCheckNotes {
    const val NOT_IN_PICTURE =
        "Live cues were off for this set: your whole body was not in the picture when the set started."
    const val SIDE_VIEW_CUES_OFF =
        "Live cues that need a side view were off for this set: the camera was not side-on."
    /** With both the phone's squat depth and lateral hip-shift readings switched on (DPT-1, ADR 19 opt-in). */
    const val SQUAT_FRONT_REAR =
        "Camera was in front or behind: depth, knee cave and hip shift were checked; the side view bar path checks were skipped."

    /** DPT-4: depth off, hip shift on (kept in [ALL] for older saved reviews and ADR 19 opt-in). */
    const val SQUAT_FRONT_REAR_DEPTH_NOT_MEASURED =
        "Camera was in front or behind: knee cave and hip shift were checked; the side view bar path checks were skipped."

    /** M_SQ2 / ADR 19: depth on, hip shift off (default for SQ-11). */
    const val SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED =
        "Camera was in front or behind: depth and knee cave were checked; the side view bar path checks were skipped."

    /** M_SQ2 / DPT-4 / ADR 19: default when neither squat depth nor lateral hip shift is measured on the phone. */
    const val SQUAT_FRONT_REAR_KNEE_CAVE_ONLY =
        "Camera was in front or behind: knee cave was checked; the side view bar path checks were skipped."
    const val PRESS_FRONT_REAR =
        "Camera was in front or behind: bar tilt and elbow lockout were checked; the side view rack and layback checks were skipped."
    const val BENCH_HEAD_FOOT =
        "Camera was at the head or foot end: bar tilt and elbow lockout were checked; the side view bar path and touch checks were skipped."

    /** The debrief stores camera feedback cut to this length. */
    const val STORED_MAX_CHARS = 160

    val ALL: List<String> = listOf(
        NOT_IN_PICTURE,
        SIDE_VIEW_CUES_OFF,
        SQUAT_FRONT_REAR,
        SQUAT_FRONT_REAR_DEPTH_NOT_MEASURED,
        SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED,
        SQUAT_FRONT_REAR_KNEE_CAVE_ONLY,
        PRESS_FRONT_REAR,
        BENCH_HEAD_FOOT
    )

    /** The note for a squat filmed from the front or behind. Names depth and hip shift only when measured on the phone. */
    fun squatFrontRear(
        phoneMeasuresSquatDepth: Boolean,
        phoneMeasuresSquatHipShift: Boolean = true
    ): String = when {
        phoneMeasuresSquatDepth && phoneMeasuresSquatHipShift -> SQUAT_FRONT_REAR
        phoneMeasuresSquatDepth -> SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED
        phoneMeasuresSquatHipShift -> SQUAT_FRONT_REAR_DEPTH_NOT_MEASURED
        else -> SQUAT_FRONT_REAR_KNEE_CAVE_ONLY
    }

    /** The live-check note a stored camera feedback text is, or null when it is something else (e.g. the AI's words). */
    fun matching(storedCameraFeedback: String?): String? {
        val stored = storedCameraFeedback?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return ALL.firstOrNull { it.take(STORED_MAX_CHARS) == stored }
    }
}

/** TRK-6 / TRK-7: something the live coach tells the lifter because it cannot coach as usual. */
@kotlinx.serialization.Serializable
data class LiveNotice(
    /** [LiveNotices.COUNTING_ONLY_EVENT] or [LiveNotices.START_NOT_FOUND_EVENT]. */
    val eventId: String,
    /** The whole sentence; shown on screen. */
    val text: String,
    /** What is said aloud: the sentence, or its short form; null in silent mode. */
    val spokenText: String?
)

/**
 * TRK-6 / TRK-7: what the live coach says when it cannot coach. The owner approved this wording on 2026-12-15;
 * every sentence says what to change.
 *
 * TRK-6 ("Counting only."): the coach has found the lifter and counts reps, but form cues are off for the set
 * (FRM-9). TRK-7: some seconds after Start the coach has still not found the start position.
 */
object LiveNotices {
    const val COUNTING_ONLY_EVENT = "TRK-6"
    const val START_NOT_FOUND_EVENT = "TRK-7"

    /** Said alone when the lifter's previous set, a short while ago, got the same notice. */
    const val COUNTING_ONLY_SHORT = "Counting only."
    const val AT_EDGE = "Counting only. You're at the edge of the picture. Move the phone back."
    const val DEADLIFT_NOT_FROM_SIDE = "Counting only. For form cues, film deadlifts from the side."
    const val PRESS_AT_AN_ANGLE = "Counting only. For form cues, film the press from the side."
    const val SQUAT_AT_AN_ANGLE = "Counting only. For knee and hip cues, film from straight in front or behind."
    const val START_NOT_FOUND = "I can't find your start position. Check the lift selected."

    fun partsHidden(parts: List<com.example.formcoach.core.pose.TrackedPart>): String =
        "$COUNTING_ONLY_SHORT ${com.example.formcoach.core.pose.TrackingCheck.partsHiddenMessage(parts)}"

    /**
     * TRK-6: the sentence for a closed form-cue gate; null when there is nothing approved to say (an open gate,
     * or a case the gate cannot produce, such as a bench press view).
     */
    fun countingOnly(liftType: com.example.formcoach.core.config.LiftType, gate: FormCueGateResult): String? {
        if (gate.cuesOn) return null
        return when (gate.offCause) {
            FormCuesOffCause.AT_EDGE -> AT_EDGE
            FormCuesOffCause.PARTS_HIDDEN -> gate.hiddenParts.takeIf { it.isNotEmpty() }?.let(::partsHidden)
            FormCuesOffCause.VIEW -> when (liftType) {
                com.example.formcoach.core.config.LiftType.DEADLIFT -> DEADLIFT_NOT_FROM_SIDE
                com.example.formcoach.core.config.LiftType.OVERHEAD_PRESS -> PRESS_AT_AN_ANGLE
                com.example.formcoach.core.config.LiftType.BACK_SQUAT -> SQUAT_AT_AN_ANGLE
                com.example.formcoach.core.config.LiftType.BENCH_PRESS -> null
            }
            null -> null
        }
    }

    /**
     * TRK-7: the sentence when the start position has not been found, from the camera check over the last
     * seconds (TRK-2); null while there are too few frames to say. Whatever the check would say about the camera
     * angle, a lifter the coach sees whole is told to check the lift: the angle advice belongs to the lift that
     * is selected, and that may be the wrong one.
     */
    fun startNotFound(check: com.example.formcoach.core.pose.TrackingCheckResult): String? = when (check.verdict) {
        com.example.formcoach.core.pose.TrackingCheckVerdict.NOT_ENOUGH_FRAMES -> null
        com.example.formcoach.core.pose.TrackingCheckVerdict.NO_LIFTER -> com.example.formcoach.core.pose.TrackingCheck.NO_LIFTER_MESSAGE
        com.example.formcoach.core.pose.TrackingCheckVerdict.PARTS_HIDDEN -> check.message
        else -> START_NOT_FOUND
    }
}
