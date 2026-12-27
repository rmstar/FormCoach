package com.example.formcoach.core.cues

import com.example.formcoach.core.config.CueTimingMode
import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.rules.DetectedFault
import com.example.formcoach.core.rules.RepRuleEvaluation
import com.example.formcoach.core.rules.SquatDepthNotMeasured
import com.example.formcoach.core.rules.SquatHeelsNotMeasured
import com.example.formcoach.core.rules.SquatLockoutNotMeasured
import kotlinx.serialization.Serializable
import kotlin.math.roundToLong

@Serializable
data class CueLogEntry(
    val timestampMs: Long,
    val faultIdOrEvent: String,
    val text: String,
    val triggerValues: String,
    /** The arbiter's decision to speak this cue. It does not mean any audio was played. */
    val delivered: Boolean,
    val suppressedReason: String? = null,
    /**
     * CUE-10: true only when the audio engine reported that playback of this cue actually started.
     * Set by the live session after the app confirms playback; never set by a post-set pass.
     */
    val spoken: Boolean = false
)

@Serializable
data class CueDecision(
    val shouldSpeak: Boolean,
    val textToSpeak: String?,
    val repCardCueText: String?,
    val lowConfidenceFlag: Boolean,
    val logEntry: CueLogEntry?
)

/**
 * PRD Section 8 (CUE-1..11):
 * Deterministic cue arbiter handling priority, cooldowns, escalation, confidence gating,
 * pause gating, positive reinforcement ("Good." / "Better."), and timing modes A / B / C.
 */
class CueArbiter(
    private val cueTimingMode: CueTimingMode = CueTimingMode.MODE_A,
    private val positiveReinforcementEnabled: Boolean = true,
    private val thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
    private val mutedFaultIds: Set<String> = emptySet()
) {
    private val cueLog = mutableListOf<CueLogEntry>()
    private var lastSetupCueTimestampMs: Long? = null
    private var setupCleanSinceMs: Long? = null
    private var setAnnounced: Boolean = false

    private var lastSpokenRepFaultId: String? = null
    private val faultOccurrencesInSet = mutableMapOf<String, Int>()
    private val silencedFaultsInSet = mutableSetOf<String>()
    private val lastSeenRepIndexForFault = mutableMapOf<String, Int>()
    private var previousRepFaultIds: Set<String> = emptySet()
    private val betterAnnouncedForFault = mutableSetOf<String>()

    fun getCueLog(): List<CueLogEntry> = cueLog.toList()

    /**
     * Evaluates setup cues (CUE-1, CUE-2, CUE-3, CUE-7).
     */
    fun onSetupEvaluated(
        timestampMs: Long,
        setupFaults: List<DetectedFault>,
        framingGreen: Boolean,
        poseFps: Double,
        landmarksValid: Boolean
    ): CueDecision {
        // CUE-7: Confidence gate
        if (!framingGreen || !landmarksValid || poseFps < thresholds.minPoseFpsForCue) {
            val reason = when {
                !framingGreen -> "framing_not_green"
                !landmarksValid -> "low_landmark_visibility"
                else -> "low_pose_fps"
            }
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = setupFaults.firstOrNull()?.faultId ?: "SETUP",
                text = "",
                triggerValues = "fps=$poseFps",
                delivered = false,
                suppressedReason = reason
            )
            cueLog += entry
            return CueDecision(
                shouldSpeak = false,
                textToSpeak = null,
                repCardCueText = null,
                lowConfidenceFlag = true,
                logEntry = entry
            )
        }

        if (setupFaults.isEmpty()) {
            val cleanStart = setupCleanSinceMs ?: timestampMs.also { setupCleanSinceMs = it }
            val holdMs = (thresholds.setupPassHoldSec * 1000.0).roundToLong()
            if (!setAnnounced && (timestampMs - cleanStart) >= holdMs) {
                setAnnounced = true
                val speak = cueTimingMode != CueTimingMode.MODE_C
                val entry = CueLogEntry(
                    timestampMs = timestampMs,
                    faultIdOrEvent = "SET_READY",
                    text = CueLibrary.SET_READY_CUE,
                    triggerValues = "all_setup_checks_passed",
                    delivered = speak,
                    suppressedReason = if (speak) null else "mode_c_silent"
                )
                cueLog += entry
                return CueDecision(
                    shouldSpeak = speak,
                    textToSpeak = if (speak) CueLibrary.SET_READY_CUE else null,
                    repCardCueText = CueLibrary.SET_READY_CUE,
                    lowConfidenceFlag = false,
                    logEntry = entry
                )
            }
            return CueDecision(false, null, null, false, null)
        }

        setupCleanSinceMs = null
        val cooldownMs = (thresholds.setupCueRepeatCooldownSec * 1000.0).roundToLong()
        val lastSpoken = lastSetupCueTimestampMs
        if (lastSpoken != null && (timestampMs - lastSpoken) < cooldownMs) {
            return CueDecision(false, null, null, false, null)
        }

        val activeSetupFaults = setupFaults.filter { it.faultId !in mutedFaultIds }
        val chosen = selectHighestPriorityFault(activeSetupFaults) { CueLibrary.entryFor(it.faultId)?.liveCue != null }
        if (chosen == null) {
            val mutedSetup = selectHighestPriorityFault(setupFaults.filter { it.faultId in mutedFaultIds }) {
                CueLibrary.entryFor(it.faultId)?.liveCue != null
            } ?: return CueDecision(false, null, null, false, null)
            val cardText = CueLibrary.spokenLiveCueFor(mutedSetup.faultId, mutedSetup.measuredValue)
                ?: return CueDecision(false, null, null, false, null)
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = mutedSetup.faultId,
                text = cardText,
                triggerValues = "measured=${mutedSetup.measuredValue}, threshold=${mutedSetup.thresholdUsed}",
                delivered = false,
                suppressedReason = FeedbackCuePolicy.SUPPRESSED_REASON
            )
            cueLog += entry
            return CueDecision(false, null, cardText, false, entry)
        }
        val cueText = CueLibrary.spokenLiveCueFor(chosen.faultId, chosen.measuredValue)
            ?: return CueDecision(false, null, null, false, null)

        lastSetupCueTimestampMs = timestampMs
        val speak = cueTimingMode != CueTimingMode.MODE_C
        val entry = CueLogEntry(
            timestampMs = timestampMs,
            faultIdOrEvent = chosen.faultId,
            text = cueText,
            triggerValues = "measured=${chosen.measuredValue}, threshold=${chosen.thresholdUsed}",
            delivered = speak,
            suppressedReason = if (speak) null else "mode_c_silent"
        )
        cueLog += entry
        return CueDecision(
            shouldSpeak = speak,
            textToSpeak = if (speak) cueText else null,
            repCardCueText = cueText,
            lowConfidenceFlag = false,
            logEntry = entry
        )
    }

    /**
     * Evaluates mid-rep eccentric cues (CUE-1: only spoken in Mode B; never during concentric).
     */
    fun onEccentricFaultDetected(
        timestampMs: Long,
        eccentricFaults: List<DetectedFault>,
        framingGreen: Boolean,
        poseFps: Double,
        landmarksValid: Boolean
    ): CueDecision {
        if (!framingGreen || !landmarksValid || poseFps < thresholds.minPoseFpsForCue) {
            return CueDecision(false, null, null, lowConfidenceFlag = true, logEntry = null)
        }
        val activeEcc = eccentricFaults.filter { it.faultId !in mutedFaultIds }
        val chosen = selectHighestPriorityFault(activeEcc) { CueLibrary.entryFor(it.faultId)?.liveCue != null }
        if (chosen == null) {
            val mutedEcc = selectHighestPriorityFault(eccentricFaults.filter { it.faultId in mutedFaultIds }) {
                CueLibrary.entryFor(it.faultId)?.liveCue != null
            } ?: return CueDecision(false, null, null, false, null)
            val cardText = CueLibrary.spokenLiveCueFor(mutedEcc.faultId, mutedEcc.measuredValue)
                ?: return CueDecision(false, null, null, false, null)
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = mutedEcc.faultId,
                text = cardText,
                triggerValues = "measured=${mutedEcc.measuredValue}, threshold=${mutedEcc.thresholdUsed}",
                delivered = false,
                suppressedReason = FeedbackCuePolicy.SUPPRESSED_REASON
            )
            cueLog += entry
            return CueDecision(false, null, cardText, false, entry)
        }
        val text = CueLibrary.spokenLiveCueFor(chosen.faultId, chosen.measuredValue)
            ?: return CueDecision(false, null, null, false, null)
        val speak = cueTimingMode == CueTimingMode.MODE_B
        val entry = CueLogEntry(
            timestampMs = timestampMs,
            faultIdOrEvent = chosen.faultId,
            text = text,
            triggerValues = "measured=${chosen.measuredValue}, threshold=${chosen.thresholdUsed}",
            delivered = speak,
            suppressedReason = if (speak) null else "not_mode_b"
        )
        cueLog += entry
        return CueDecision(
            shouldSpeak = speak,
            textToSpeak = if (speak) text else null,
            repCardCueText = text,
            lowConfidenceFlag = false,
            logEntry = entry
        )
    }

    /**
     * Evaluates between-rep cues at rep end (CUE-2, CUE-4, CUE-5, CUE-6, CUE-7, CUE-11).
     */
    fun onRepCompleted(
        timestampMs: Long,
        repEval: RepRuleEvaluation,
        inDetectedPause: Boolean,
        framingGreen: Boolean,
        poseFps: Double,
        landmarksValid: Boolean,
        heldFaultIds: Set<String> = emptySet()
    ): CueDecision {
        // CUE-11 & SEG-7: If a rep is failed, say nothing until set end
        if (repEval.isFailedRep || !repEval.counted) {
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = "FAILED_REP",
                text = CueLibrary.MISSED_REP_END_SET_NOTE,
                triggerValues = "rep=${repEval.repNumber}",
                delivered = false,
                suppressedReason = "failed_rep_silent_until_set_end"
            )
            cueLog += entry
            return CueDecision(false, null, CueLibrary.MISSED_REP_END_SET_NOTE, false, entry)
        }

        // CUE-7: Confidence gate
        if (!framingGreen || !landmarksValid || poseFps < thresholds.minPoseFpsForCue) {
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = "LOW_CONFIDENCE",
                text = "",
                triggerValues = "framingGreen=$framingGreen, valid=$landmarksValid, fps=$poseFps",
                delivered = false,
                suppressedReason = "confidence_gate"
            )
            cueLog += entry
            return CueDecision(false, null, null, lowConfidenceFlag = true, logEntry = entry)
        }

        // CUE-7: a fault flagged from a camera view where the phone's measurement is not trusted ([heldFaultIds])
        // is never spoken, counted or escalated. It stays on the rep card.
        val flaggedFaults = repEval.faults.filter { it.severity > 0 }
        val heldFaults = flaggedFaults.filter { it.faultId in heldFaultIds }
        val mutedFaults = flaggedFaults.filter { it.faultId !in heldFaultIds && it.faultId in mutedFaultIds }
        val actionableFaults = flaggedFaults.filter { it.faultId !in heldFaultIds && it.faultId !in mutedFaultIds }
        val currentFaultIds = actionableFaults.map { it.faultId }.toSet()

        // Track occurrences per set for CUE-5 escalation
        for (f in actionableFaults) {
            faultOccurrencesInSet[f.faultId] = (faultOccurrencesInSet[f.faultId] ?: 0) + 1
        }

        if (actionableFaults.isEmpty() && heldFaults.isNotEmpty()) {
            // The rep is not known to be clean, so it gets no "Good." or "Better." either: nothing is said.
            previousRepFaultIds = emptySet()
            lastSpokenRepFaultId = null
            val top = selectHighestPriorityFault(heldFaults) { true }!!
            val cardText = CueLibrary.spokenBetweenRepCueFor(top.faultId, top.measuredValue)
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = top.faultId,
                text = cardText ?: "",
                triggerValues = "measured=${top.measuredValue}, threshold=${top.thresholdUsed}",
                delivered = false,
                suppressedReason = LiveCueViewHolds.SUPPRESSED_REASON
            )
            cueLog += entry
            return CueDecision(false, null, cardText, false, entry)
        }

        if (actionableFaults.isEmpty() && mutedFaults.isNotEmpty()) {
            // CUE-12 (M_FB1): user-muted cue stays on the rep card and skips spoken correction and "Good." praise.
            previousRepFaultIds = emptySet()
            lastSpokenRepFaultId = null
            val top = selectHighestPriorityFault(mutedFaults) { true }!!
            val cardText = CueLibrary.spokenBetweenRepCueFor(top.faultId, top.measuredValue)
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = top.faultId,
                text = cardText ?: "",
                triggerValues = "measured=${top.measuredValue}, threshold=${top.thresholdUsed}",
                delivered = false,
                suppressedReason = FeedbackCuePolicy.SUPPRESSED_REASON
            )
            cueLog += entry
            return CueDecision(false, null, cardText, false, entry)
        }

        if (actionableFaults.isEmpty()) {
            // CUE-6: Check if a previously flagged fault was fixed -> say "Better." (once per fault per set)
            val fixedFaultId = previousRepFaultIds.firstOrNull { it !in betterAnnouncedForFault }
            previousRepFaultIds = emptySet()
            lastSpokenRepFaultId = null

            // DPT-5 / M_CUE2: while the phone does not measure squat depth, heels, or lockout, a squat rep with no
            // flag is not known to be clean, so it is not called "Good.". "Better." stays for fixed checked faults.
            val cleanRepUnknownReason = when {
                SquatDepthNotMeasured.appliesTo(repEval.notEvaluated) -> SquatDepthNotMeasured.REASON
                SquatHeelsNotMeasured.appliesTo(repEval.notEvaluated) -> SquatHeelsNotMeasured.REASON
                SquatLockoutNotMeasured.appliesTo(repEval.notEvaluated) -> SquatLockoutNotMeasured.REASON
                else -> null
            }
            if (fixedFaultId == null && cleanRepUnknownReason != null && positiveReinforcementEnabled) {
                val entry = CueLogEntry(
                    timestampMs = timestampMs,
                    faultIdOrEvent = "CLEAN_REP",
                    text = CueLibrary.CLEAN_REP_CUE,
                    triggerValues = "rep=${repEval.repNumber}",
                    delivered = false,
                    suppressedReason = cleanRepUnknownReason
                )
                cueLog += entry
                return CueDecision(false, null, null, false, entry)
            }
            val reinforcementText = when {
                fixedFaultId != null -> {
                    betterAnnouncedForFault += fixedFaultId
                    CueLibrary.IMPROVED_REP_CUE
                }
                positiveReinforcementEnabled -> CueLibrary.CLEAN_REP_CUE
                else -> null
            } ?: return CueDecision(false, null, null, false, null)

            val canSpeak = cueTimingMode != CueTimingMode.MODE_C && inDetectedPause
            val suppressedReason = when {
                cueTimingMode == CueTimingMode.MODE_C -> "mode_c_silent"
                !inDetectedPause -> "no_between_rep_pause"
                else -> null
            }
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = if (fixedFaultId != null) "IMPROVED:$fixedFaultId" else "CLEAN_REP",
                text = reinforcementText,
                triggerValues = "rep=${repEval.repNumber}",
                delivered = canSpeak,
                suppressedReason = suppressedReason
            )
            cueLog += entry
            return CueDecision(
                shouldSpeak = canSpeak,
                textToSpeak = if (canSpeak) reinforcementText else null,
                repCardCueText = reinforcementText,
                lowConfidenceFlag = false,
                logEntry = entry
            )
        }

        previousRepFaultIds = currentFaultIds

        // Filter out faults silenced for the remainder of the set (after 3rd occurrence tip)
        val unsilenced = actionableFaults.filter { it.faultId !in silencedFaultsInSet }
        if (unsilenced.isEmpty()) {
            val top = selectHighestPriorityFault(actionableFaults) { true }!!
            val cardText = CueLibrary.spokenBetweenRepCueFor(top.faultId, top.measuredValue)
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = top.faultId,
                text = cardText ?: "",
                triggerValues = "measured=${top.measuredValue}, threshold=${top.thresholdUsed}",
                delivered = false,
                suppressedReason = "silenced_after_tip_escalation"
            )
            cueLog += entry
            return CueDecision(false, null, cardText, false, entry)
        }

        // CUE-5: Check if any fault just hit its 3rd occurrence -> escalate to tip, then silence for rest of set
        val thirdOccurrenceCandidate = selectHighestPriorityFault(
            unsilenced.filter { (faultOccurrencesInSet[it.faultId] ?: 0) >= 3 }
        ) { CueLibrary.entryFor(it.faultId)?.tip != null || CueLibrary.entryFor(it.faultId)?.betweenRepCue != null }

        if (thirdOccurrenceCandidate != null) {
            val tipText = CueLibrary.spokenTipFor(
                thirdOccurrenceCandidate.faultId,
                thirdOccurrenceCandidate.measuredValue
            ) ?: ""
            silencedFaultsInSet += thirdOccurrenceCandidate.faultId
            lastSpokenRepFaultId = thirdOccurrenceCandidate.faultId
            lastSeenRepIndexForFault[thirdOccurrenceCandidate.faultId] = repEval.repNumber

            val canSpeak = cueTimingMode != CueTimingMode.MODE_C && inDetectedPause
            val suppressed = when {
                cueTimingMode == CueTimingMode.MODE_C -> "mode_c_silent"
                !inDetectedPause -> "no_between_rep_pause"
                else -> null
            }
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = thirdOccurrenceCandidate.faultId,
                text = tipText,
                triggerValues = "occurrence=3, measured=${thirdOccurrenceCandidate.measuredValue}",
                delivered = canSpeak,
                suppressedReason = suppressed
            )
            cueLog += entry
            return CueDecision(
                shouldSpeak = canSpeak,
                textToSpeak = if (canSpeak) tipText else null,
                repCardCueText = tipText,
                lowConfidenceFlag = false,
                logEntry = entry
            )
        }

        // CUE-5: The same fault cue is not repeated on consecutive reps
        val nonConsecutiveCandidates = unsilenced.filter { it.faultId != lastSpokenRepFaultId }
        if (nonConsecutiveCandidates.isEmpty()) {
            val suppressedFault = unsilenced.first()
            val cardText = CueLibrary.spokenBetweenRepCueFor(suppressedFault.faultId, suppressedFault.measuredValue) ?: ""
            lastSpokenRepFaultId = null
            val entry = CueLogEntry(
                timestampMs = timestampMs,
                faultIdOrEvent = suppressedFault.faultId,
                text = cardText,
                triggerValues = "measured=${suppressedFault.measuredValue}",
                delivered = false,
                suppressedReason = "consecutive_rep_repeat_suppressed"
            )
            cueLog += entry
            return CueDecision(false, null, cardText, false, entry)
        }

        val chosen = selectHighestPriorityFault(nonConsecutiveCandidates) {
            val e = CueLibrary.entryFor(it.faultId)
            e?.betweenRepCue != null || e?.liveCue != null
        } ?: return CueDecision(false, null, null, false, null)

        val cueText = CueLibrary.spokenBetweenRepCueFor(chosen.faultId, chosen.measuredValue)
            ?: return CueDecision(false, null, null, false, null)

        lastSeenRepIndexForFault[chosen.faultId] = repEval.repNumber
        val canSpeak = cueTimingMode != CueTimingMode.MODE_C && inDetectedPause
        if (canSpeak) {
            lastSpokenRepFaultId = chosen.faultId
        }
        val suppressedReason = when {
            cueTimingMode == CueTimingMode.MODE_C -> "mode_c_silent"
            !inDetectedPause -> "no_between_rep_pause"
            else -> null
        }

        val entry = CueLogEntry(
            timestampMs = timestampMs,
            faultIdOrEvent = chosen.faultId,
            text = cueText,
            triggerValues = "measured=${chosen.measuredValue}, threshold=${chosen.thresholdUsed}",
            delivered = canSpeak,
            suppressedReason = suppressedReason
        )
        cueLog += entry
        return CueDecision(
            shouldSpeak = canSpeak,
            textToSpeak = if (canSpeak) cueText else null,
            repCardCueText = cueText,
            lowConfidenceFlag = false,
            logEntry = entry
        )
    }

    /**
     * CUE-2: Choose highest severity, then most recently-unseen fault, ties broken by lift's priority order.
     */
    private fun selectHighestPriorityFault(
        faults: List<DetectedFault>,
        filter: (DetectedFault) -> Boolean
    ): DetectedFault? {
        return faults.filter(filter).minWithOrNull(
            compareByDescending<DetectedFault> { it.severity }
                .thenBy { lastSeenRepIndexForFault[it.faultId] ?: -1 }
                .thenBy { CueLibrary.entryFor(it.faultId)?.priorityRank ?: Int.MAX_VALUE }
        )
    }
}

/**
 * CUE-7: form checks whose spoken cue is held from a camera view where the phone's measurement has not held up.
 * The fault is still flagged on the rep card and in the review; it is only never said aloud.
 *
 * Squat depth (SQ-1) is held from every view until the depth reading is fixed (owner decision 2026-12-16).
 * - From the front or back (held since 2026-12-15): seen from there the thigh is foreshortened and reads as too
 *   high. On the owner's saved sets since 2026-11-28 the phone flagged depth on 10 squat sets filmed from the
 *   front or back; the AI review disputed 8 of them, and the owner, asked about two (2026-12-12 8:48 PM and
 *   2026-12-13 10:35 PM), found both deep enough.
 * - From the side: the owner judged the two side-view sets of 2026-12-14 by eye. 11:46 PM ("just above parallel,
 *   not deep enough") was flagged on all three reps, rightly. 11:45 PM ("barely at parallel, OK") was flagged on
 *   two of three, with the hip read 14 to 16 cm above the knee: no different from the set that was too high (15
 *   to 19 cm). Since 2026-11-30 the phone flagged depth on 39 of the owner's 43 straight-bar squat reps.
 */
object LiveCueViewHolds {
    const val SUPPRESSED_REASON = "held_for_camera_view"

    /** The camera views from which the squat depth cue (SQ-1) is held: all of them, until the reading is fixed. */
    val SQUAT_DEPTH_CUE_HELD_FROM: Set<com.example.formcoach.core.pose.CameraViewAngle> =
        com.example.formcoach.core.pose.CameraViewAngle.entries.toSet()

    fun heldFaultIds(
        liftType: com.example.formcoach.core.config.LiftType,
        viewAngle: com.example.formcoach.core.pose.CameraViewAngle
    ): Set<String> =
        if (liftType == com.example.formcoach.core.config.LiftType.BACK_SQUAT && viewAngle in SQUAT_DEPTH_CUE_HELD_FROM) {
            setOf("SQ-1")
        } else {
            emptySet()
        }
}
