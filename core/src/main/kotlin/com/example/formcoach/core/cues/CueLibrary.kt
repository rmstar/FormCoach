package com.example.formcoach.core.cues

import com.example.formcoach.core.config.LiftType
import kotlinx.serialization.Serializable

@Serializable
data class CueEntry(
    val faultId: String,
    val liftType: LiftType,
    val priorityRank: Int,
    val liveCue: String? = null,
    val betweenRepCue: String? = null,
    val tip: String? = null,
    val drill: String? = null
)

/**
 * PRD Appendix B & Section 8 (CUE-8, CUE-11):
 * Authoritative cue wording and priority order within each lift.
 */
object CueLibrary {
    const val FRAMING_READY_CUE = "Ready."
    const val SET_READY_CUE = "Set."
    const val RECORDING_START_CUE = "Recording."
    const val RECORDING_STOP_CUE = "Done."
    const val CLEAN_REP_CUE = "Good."
    const val IMPROVED_REP_CUE = "Better."
    const val MISSED_REP_END_SET_NOTE = "Logged a missed rep"

    val ENTRIES: List<CueEntry> = listOf(
        // Deadlift (priority order from Appendix B)
        CueEntry(
            faultId = "DL-7",
            liftType = LiftType.DEADLIFT,
            priorityRank = 1,
            liveCue = null,
            betweenRepCue = "Push the floor away — chest and hips together.",
            tip = "Think leg press off the floor: chest and hips rise together until the bar passes your knees.",
            drill = "Paused deadlifts 2–3 cm off the floor; 3-second tempo pulls"
        ),
        CueEntry(
            faultId = "DL-12",
            liftType = LiftType.DEADLIFT,
            priorityRank = 2,
            liveCue = null,
            betweenRepCue = null,
            tip = "Set your back before you pull: big breath, ribs down, chest up, then take the slack out.",
            drill = "Lighter paused pulls; Romanian deadlifts; bracing drills"
        ),
        CueEntry(
            faultId = "DL-2",
            liftType = LiftType.DEADLIFT,
            priorityRank = 3,
            liveCue = "Drop hips — shoulders over bar.",
            betweenRepCue = null,
            tip = "Drop your hips a touch so your shoulders sit just in front of the bar.",
            drill = null
        ),
        CueEntry(
            faultId = "DL-3",
            liftType = LiftType.DEADLIFT,
            priorityRank = 4,
            liveCue = "Shoulders forward over the bar.",
            betweenRepCue = null,
            tip = "Shift forward until your shoulder blades are above the bar.",
            drill = null
        ),
        CueEntry(
            faultId = "DL-1",
            liftType = LiftType.DEADLIFT,
            priorityRank = 5,
            liveCue = "Bring bar closer to shins.",
            betweenRepCue = "Start bar closer to your shins.",
            tip = "Roll the bar back until it sits about an inch from your shins over mid-foot.",
            drill = "Paused setup checks before each pull"
        ),
        CueEntry(
            faultId = "DL-4",
            liftType = LiftType.DEADLIFT,
            priorityRank = 6,
            liveCue = "Hips a touch lower.",
            betweenRepCue = null,
            tip = "Bend your knees until your shins touch the bar, keeping your chest up.",
            drill = null
        ),
        CueEntry(
            faultId = "DL-5",
            liftType = LiftType.DEADLIFT,
            priorityRank = 7,
            liveCue = "Hips up — hinge, not squat.",
            betweenRepCue = null,
            tip = "Raise your hips until your shoulders are over the bar; it should feel like a hinge.",
            drill = null
        ),
        CueEntry(
            faultId = "DL-6",
            liftType = LiftType.DEADLIFT,
            priorityRank = 8,
            liveCue = null,
            betweenRepCue = "Straight arms — pull the slack out first.",
            tip = "Pull up on the bar until you feel the plates load before you drive.",
            drill = "Slack-pull holds at the start position"
        ),
        CueEntry(
            faultId = "DL-8",
            liftType = LiftType.DEADLIFT,
            priorityRank = 9,
            liveCue = null,
            betweenRepCue = "Keep the bar tight to your legs.",
            tip = "Squeeze your lats — protect your armpits — so the bar drags up your shins.",
            drill = "Band-resisted pulls (band pulling the bar forward)"
        ),
        CueEntry(
            faultId = "DL-9",
            liftType = LiftType.DEADLIFT,
            priorityRank = 10,
            liveCue = null,
            betweenRepCue = "Finish it — squeeze your glutes.",
            tip = "Stand tall and squeeze your glutes to lock the hips; don't lean back.",
            drill = "Lockout holds; hip thrusts"
        ),
        CueEntry(
            faultId = "DL-10",
            liftType = LiftType.DEADLIFT,
            priorityRank = 11,
            liveCue = null,
            betweenRepCue = "Stand tall, don't lean back.",
            tip = "Lock out by squeezing glutes to vertical, then stop.",
            drill = null
        ),
        CueEntry(
            faultId = "DL-11",
            liftType = LiftType.DEADLIFT,
            priorityRank = 12,
            liveCue = null,
            betweenRepCue = "Hips back first on the way down.",
            tip = "Push your hips back and slide the bar down your thighs; bend your knees after it passes them.",
            drill = "Romanian deadlifts"
        ),

        // Back squat (priority order from Appendix B)
        CueEntry(
            faultId = "SQ-2",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 1,
            liveCue = null,
            betweenRepCue = "Chest up out of the hole.",
            tip = "Drive your upper back into the bar as you stand so hips and shoulders rise together.",
            drill = "Pause squats; tempo squats; front squats"
        ),
        CueEntry(
            faultId = "SQ-8",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 2,
            liveCue = null,
            betweenRepCue = "Push your knees out over toes.",
            tip = "Spread the floor and keep your knees tracking over your toes.",
            drill = "Banded squats; tempo squats"
        ),
        CueEntry(
            faultId = "SQ-1",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 3,
            liveCue = null,
            betweenRepCue = "Sit deeper — hips below knees.",
            tip = "Hip crease below the top of the knee; try a slightly wider stance or toes out a touch.",
            drill = "Box or pin squats at depth"
        ),
        CueEntry(
            faultId = "SQ-3",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 4,
            liveCue = null,
            betweenRepCue = "Keep your weight centered over mid-foot.",
            tip = "Keep the weight through your whole foot; don't let the bar drift over your toes.",
            drill = "Tempo squats"
        ),
        CueEntry(
            faultId = "SQ-4",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 5,
            liveCue = "Heels down.",
            betweenRepCue = "Heels down — whole foot.",
            tip = "Spread the floor and keep your heels planted; heeled shoes or a slight toe-out can help.",
            drill = "Heel-elevated squats as a bridge"
        ),
        CueEntry(
            faultId = "SQ-5",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 6,
            liveCue = "Control the descent.",
            betweenRepCue = null,
            tip = "Take 2 seconds down; own the bottom position.",
            drill = "Tempo squats"
        ),
        CueEntry(
            faultId = "SQ-9",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 7,
            liveCue = null,
            betweenRepCue = null,
            tip = "Stop just before your lower back tucks under; work on depth with lighter loads.",
            drill = "Goblet squats; stance adjustments"
        ),
        CueEntry(
            faultId = "SQ-6",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 8,
            liveCue = null,
            betweenRepCue = "Stand all the way up.",
            tip = null,
            drill = null
        ),
        CueEntry(
            faultId = "SQ-11",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 9,
            liveCue = null,
            betweenRepCue = "Drive evenly through both feet.",
            tip = "Keep equal pressure through both feet coming out of the bottom so your hips stay centered.",
            drill = "Paused squats focusing on centered drive"
        ),
        CueEntry(
            faultId = "SQ-12",
            liftType = LiftType.BACK_SQUAT,
            priorityRank = 10,
            liveCue = null,
            betweenRepCue = null,
            tip = "Drive your upper back and elbows up into the bar or pad so your chest stays proud.",
            drill = "Paused SSB or front squats"
        ),

        // Bench press (priority order from Appendix B)
        CueEntry(
            faultId = "BP-4",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 1,
            liveCue = null,
            betweenRepCue = "Keep your glutes on the bench.",
            tip = "Drive your feet into the floor and back toward your shoulders without lifting your hips.",
            drill = "Leg-drive practice with light loads; feet-up bench to feel the difference"
        ),
        CueEntry(
            faultId = "BP-1",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 2,
            liveCue = null,
            betweenRepCue = "Touch lower — elbows about 45.",
            tip = "Bring the bar to your lower chest with elbows tucked about 45° from your torso.",
            drill = "Close-grip bench; paused bench"
        ),
        CueEntry(
            faultId = "BP-2",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 3,
            liveCue = null,
            betweenRepCue = "Stack wrists over elbows.",
            tip = "At the chest, your forearms should be vertical from the side; adjust grip width.",
            drill = "Grip-width check with an empty bar"
        ),
        CueEntry(
            faultId = "BP-6",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 4,
            liveCue = "Straight wrists.",
            betweenRepCue = "Wrists straight — bar over the forearm.",
            tip = "Set the bar low in your palm over the forearm bones, not in your fingers.",
            drill = "Empty-bar grip setup"
        ),
        CueEntry(
            faultId = "BP-5",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 5,
            liveCue = null,
            betweenRepCue = "Touch, don't bounce.",
            tip = "Pause for a beat on the chest and press.",
            drill = "Paused bench"
        ),
        CueEntry(
            faultId = "BP-3",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 6,
            liveCue = null,
            betweenRepCue = "Press back toward the rack.",
            tip = "From the chest, press up and back so the bar finishes over your shoulders.",
            drill = "Light-load bar-path practice"
        ),
        CueEntry(
            faultId = "BP-7",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 7,
            liveCue = null,
            betweenRepCue = "Lock it out.",
            tip = null,
            drill = null
        ),
        CueEntry(
            faultId = "BP-8",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 8,
            liveCue = null,
            betweenRepCue = "Press evenly with both arms.",
            tip = "Press evenly; check grip symmetry on the knurl.",
            drill = "Light-load even pressing"
        ),
        CueEntry(
            faultId = "BP-ECC",
            liftType = LiftType.BENCH_PRESS,
            priorityRank = 9,
            liveCue = "Control the descent.",
            betweenRepCue = null,
            tip = "Lower the bar smoothly onto your lower chest under control.",
            drill = "3-second tempo bench press"
        ),

        // Overhead press (priority order from Appendix B)
        CueEntry(
            faultId = "OP-1",
            liftType = LiftType.OVERHEAD_PRESS,
            priorityRank = 1,
            liveCue = null,
            betweenRepCue = "Ribs down, squeeze your glutes.",
            tip = "Brace abs and glutes before you press; a small lean to clear your face is fine, then get back under the bar.",
            drill = "Z press; seated strict press"
        ),
        CueEntry(
            faultId = "OP-2",
            liftType = LiftType.OVERHEAD_PRESS,
            priorityRank = 2,
            liveCue = null,
            betweenRepCue = "Bar close — chin back.",
            tip = "Pull your chin back, press straight up, and push your head through once the bar clears your forehead.",
            drill = "Pin press; press with a wall just behind you (light)"
        ),
        CueEntry(
            faultId = "OP-3",
            liftType = LiftType.OVERHEAD_PRESS,
            priorityRank = 3,
            liveCue = null,
            betweenRepCue = "Lock out over your ears — head through.",
            tip = "Finish with the bar over your shoulders and midfoot; shrug up at the top.",
            drill = "Overhead holds"
        ),
        CueEntry(
            faultId = "OP-4",
            liftType = LiftType.OVERHEAD_PRESS,
            priorityRank = 4,
            liveCue = "Elbows slightly forward.",
            betweenRepCue = null,
            tip = "Start with your elbows just in front of the bar, bar on your front delts.",
            drill = null
        ),
        CueEntry(
            faultId = "OP-6",
            liftType = LiftType.OVERHEAD_PRESS,
            priorityRank = 5,
            liveCue = "Bar on your shoulders.",
            betweenRepCue = null,
            tip = "Rest the bar on your front delts, not out in front.",
            drill = null
        ),
        CueEntry(
            faultId = "OP-5",
            liftType = LiftType.OVERHEAD_PRESS,
            priorityRank = 6,
            liveCue = null,
            betweenRepCue = "Strict press — no knee dip.",
            tip = "Lock your knees and squeeze your glutes before you press.",
            drill = "Seated press"
        ),
        CueEntry(
            faultId = "OP-8",
            liftType = LiftType.OVERHEAD_PRESS,
            priorityRank = 7,
            liveCue = null,
            betweenRepCue = "Press evenly with both arms.",
            tip = "Drive both hands up at the same speed so the bar stays level.",
            drill = "Single-arm dumbbell overhead press; tempo strict press"
        ),
        CueEntry(
            faultId = "OP-ECC",
            liftType = LiftType.OVERHEAD_PRESS,
            priorityRank = 8,
            liveCue = "Control the descent.",
            betweenRepCue = null,
            tip = "Lower the bar smoothly back to your shoulders under control.",
            drill = "3-second eccentric strict press"
        )
    )

    private val BY_FAULT_ID = ENTRIES.associateBy { it.faultId }

    fun entryFor(faultId: String): CueEntry? = BY_FAULT_ID[faultId]

    fun countWords(text: String): Int =
        text.trim()
            .replace(" — ", "—")
            .split(Regex("\\s+"))
            .count { it.isNotEmpty() }

    /**
     * CUE-9: Complete list of fixed cue phrases to pre-synthesize into local audio files
     * at first launch and whenever the TTS voice changes for sub-100 ms playback.
     */
    // M_CUE3: short imperative directional between-rep cues (<= 12 words, CUE-8) pre-cached in SoundPool (CUE-9).
    const val SQ11_SHIFT_LEFT_CUE = "Push harder through your right foot, hips shifted left."
    const val SQ11_SHIFT_RIGHT_CUE = "Push harder through your left foot, hips shifted right."
    const val UNEVEN_PRESS_RIGHT_LAGGED_CUE = "Drive your right arm faster, it lagged behind."
    const val UNEVEN_PRESS_LEFT_LAGGED_CUE = "Drive your left arm faster, it lagged behind."

    fun directionalBetweenRepCueFor(faultId: String, measuredValue: Double?): String? {
        if (measuredValue == null || !measuredValue.isFinite() || measuredValue == 0.0) return null
        return when (faultId.trim().uppercase()) {
            "SQ-11" -> if (measuredValue > 0.0) SQ11_SHIFT_LEFT_CUE else SQ11_SHIFT_RIGHT_CUE
            "OP-8", "BP-8" -> if (measuredValue > 0.0) UNEVEN_PRESS_RIGHT_LAGGED_CUE else UNEVEN_PRESS_LEFT_LAGGED_CUE
            else -> null
        }
    }

    fun spokenBetweenRepCueFor(faultId: String, measuredValue: Double?): String? =
        directionalBetweenRepCueFor(faultId, measuredValue)
            ?: entryFor(faultId)?.let { it.betweenRepCue ?: it.liveCue }

    fun allCacheablePhrases(maxRepCount: Int = 20): List<String> {
        val phrases = linkedSetOf(
            FRAMING_READY_CUE,
            SET_READY_CUE,
            RECORDING_START_CUE,
            RECORDING_STOP_CUE,
            CLEAN_REP_CUE,
            IMPROVED_REP_CUE,
            MISSED_REP_END_SET_NOTE,
            SQ11_SHIFT_LEFT_CUE,
            SQ11_SHIFT_RIGHT_CUE,
            UNEVEN_PRESS_RIGHT_LAGGED_CUE,
            UNEVEN_PRESS_LEFT_LAGGED_CUE
        )
        for (entry in ENTRIES) {
            entry.liveCue?.let { phrases += it }
            entry.betweenRepCue?.let { phrases += it }
            entry.tip?.let { phrases += it }
        }
        for (rep in 1..maxRepCount) {
            phrases += rep.toString()
        }
        return phrases.toList()
    }
}
