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
    const val SQUAT_FRONT_REAR =
        "Camera was in front or behind: depth, knee cave and hip shift were checked; the side view bar path checks were skipped."
    const val PRESS_FRONT_REAR =
        "Camera was in front or behind: bar tilt and elbow lockout were checked; the side view rack and layback checks were skipped."
    const val BENCH_HEAD_FOOT =
        "Camera was at the head or foot end: bar tilt and elbow lockout were checked; the side view bar path and touch checks were skipped."

    /** The debrief stores camera feedback cut to this length. */
    const val STORED_MAX_CHARS = 160

    val ALL: List<String> = listOf(NOT_IN_PICTURE, SIDE_VIEW_CUES_OFF, SQUAT_FRONT_REAR, PRESS_FRONT_REAR, BENCH_HEAD_FOOT)

    /** The live-check note a stored camera feedback text is, or null when it is something else (e.g. the AI's words). */
    fun matching(storedCameraFeedback: String?): String? {
        val stored = storedCameraFeedback?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return ALL.firstOrNull { it.take(STORED_MAX_CHARS) == stored }
    }
}
