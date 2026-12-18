package com.example.formcoach.core.gemini

import com.example.formcoach.core.config.ThresholdConfig
import com.example.formcoach.core.state.SegmentedRep
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * REP-AI-1..3: Reconciles on-device rep segmentation with the AI video review's visual rep count.
 *
 * Owner decision 2026-11-22 (PRD REP-AI-2, docs/REP_COUNT_RULE.md): when the AI counts MORE reps than the phone
 * measured and names no phone rep as false, the phone's measured reps are kept; the AI's count is used only
 * when it places at least `gemAiMinRepsOutsidePhoneSpan` reps outside the stretch the phone's reps cover.
 * This replaces "the AI's higher count always wins" below.
 *
 * Policy (owner decisions 2026-11-17):
 * - If the AI saw FEWER reps and identified the exact non-bar/phantom rep(s) in `false_rep_indices`,
 *   drop those flagged reps, renumber the remaining measured reps 1..N, and recalculate speed/fatigue
 *   and form checks from the real reps.
 * - If the AI saw MORE reps (e.g. phone missed occluded reps), convert the whole set to count-only
 *   at the AI's rep count (never mix partial measured reps with unmeasured ones).
 * - If the AI saw FEWER reps without pinpointing which exact reps were false, convert to count-only
 *   at the AI's rep count rather than guessing which measured rep to delete (CUE-7).
 *
 * REP-AI-4 (M_CNT1, owner-approved 2026-12-18): the AI review cannot remove a phone rep that it timed itself.
 * The review lists the times of the reps it counted. Each of those times is given to the phone rep it overlaps
 * most. A phone rep that holds one of them is kept even when the review names it in `false_rep_indices`; the
 * review's count is then shown as a note, like any other count that differs. On the Dec 17 9:38 PM squat the
 * review counted 5 of 6 reps and named rep 4 as a phantom although one of its own rep times lay on it; three
 * repeat reviews named rep 5, rep 4 and rep 5. Of the seven saved sets on which a review named a phone rep as
 * false, that set is the only one the rule changes; the three removals known to be right (Nov 21 7:24 PM,
 * Nov 22 9:18 PM, Dec 17 9:32 PM) still happen.
 */
@Serializable
enum class RepCountReconciliationOutcome {
    UNCHANGED,
    DROPPED_FALSE_REPS,
    CONVERTED_TO_COUNT_ONLY,
    UPDATED_COUNT_ONLY,
    CLEARED_TO_ZERO
}

data class AiRepCountFeedback(
    val observedRepCount: Int?,
    val falseRepIndices: List<Int>,
    val repCountNote: String?
)

data class RepCountReconciliationResult(
    val outcome: RepCountReconciliationOutcome,
    val keptMeasuredReps: List<SegmentedRep>,
    val countOnlyReps: Int,
    val onDeviceRepCount: Int,
    val finalRepCount: Int,
    val droppedOriginalIndices: List<Int> = emptyList(),
    /** Maps original 1-based measured rep index -> new 1-based index after dropping false reps. */
    val repIndexRemap: Map<Int, Int> = emptyMap(),
    val note: String? = null,
    /** REP-AI-4: phone reps the AI review named as false that were kept, because the review had timed a rep there. */
    val keptAlthoughNamedFalse: List<Int> = emptyList()
) {
    val wasAdjusted: Boolean
        get() = outcome != RepCountReconciliationOutcome.UNCHANGED
}

object RepCountReconciler {

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * SEG-2 / CUE-7: a re-scan of the recorded video (offline pose recovery) may only replace the stored
     * tracking when the number of reps it measures is confirmed by a count that did not come from that
     * re-scan: the AI video review's observed count, or the on-device count-only estimate. With no such
     * count, or when none of them equals the re-scan's count, the re-scan is discarded.
     */
    fun isRecoveredRepCountCorroborated(
        recoveredMeasuredReps: Int,
        aiObservedRepCount: Int?,
        countOnlyRepCount: Int?
    ): Boolean {
        if (recoveredMeasuredReps <= 0) return false
        return listOfNotNull(aiObservedRepCount, countOnlyRepCount)
            .any { it > 0 && it == recoveredMeasuredReps }
    }

    fun extractFeedback(report: CoachReportDto): AiRepCountFeedback = AiRepCountFeedback(
        observedRepCount = report.observedRepCount,
        falseRepIndices = report.falseRepIndices,
        repCountNote = report.repCountNote?.trim()?.takeIf { it.isNotBlank() }
    )

    fun extractFeedbackFromRawJson(rawJson: String?): AiRepCountFeedback? {
        if (rawJson.isNullOrBlank()) return null
        val dto = runCatching {
            lenientJson.decodeFromString(CoachReportDto.serializer(), rawJson)
        }.getOrNull() ?: return null
        if (dto.observedRepCount == null && dto.falseRepIndices.isEmpty()) return null
        return extractFeedback(dto)
    }

    fun reconcile(
        segmentedReps: List<SegmentedRep>,
        existingCountOnlyReps: Int,
        feedback: AiRepCountFeedback?,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS,
        /** The AI review's rep times in raw recording time (start to end), when it gave one per counted rep. */
        aiRepTimesRawMs: List<Pair<Long, Long>> = emptyList(),
        /**
         * REP-AI-4: every valid rep time the review gave in raw recording time (even when their count does not match
         * `observed_rep_count` or `observed_rep_count` is omitted). Defaults to [aiRepTimesRawMs].
         */
        aiTimedRepsRawMs: List<Pair<Long, Long>> = aiRepTimesRawMs
    ): RepCountReconciliationResult {
        val countedMeasured = segmentedReps.filter { it.counted && !it.isFailedRep }
        val measuredCount = countedMeasured.size
        val onDeviceCount = if (measuredCount > 0) measuredCount else existingCountOnlyReps.coerceAtLeast(0)

        if (feedback == null) {
            return RepCountReconciliationResult(
                outcome = RepCountReconciliationOutcome.UNCHANGED,
                keptMeasuredReps = segmentedReps,
                countOnlyReps = if (measuredCount > 0) 0 else existingCountOnlyReps.coerceAtLeast(0),
                onDeviceRepCount = onDeviceCount,
                finalRepCount = onDeviceCount
            )
        }

        val maxPlausible = thresholds.gemAiRepCountMaxPlausibleReps.toInt().coerceAtLeast(1)
        val observed = feedback.observedRepCount?.takeIf { it in 0..maxPlausible }
        val countedIndices = countedMeasured.map { it.repNumber }.toSet()
        val namedFalseIndices = feedback.falseRepIndices.distinct().filter { it in countedIndices }.sorted()
        // REP-AI-4: a phone rep the review timed a rep on is not removed, whatever the review calls it.
        val timedByAi = if (thresholds.aiCannotRemoveRepsItTimed) {
            phoneRepsTimedByAi(countedMeasured, aiTimedRepsRawMs)
        } else {
            emptySet()
        }
        val validFalseIndices = namedFalseIndices.filterNot { it in timedByAi }
        val keptAlthoughNamedFalse = namedFalseIndices.filter { it in timedByAi }

        if (observed == null && validFalseIndices.isEmpty()) {
            return RepCountReconciliationResult(
                outcome = RepCountReconciliationOutcome.UNCHANGED,
                keptMeasuredReps = segmentedReps,
                countOnlyReps = if (measuredCount > 0) 0 else existingCountOnlyReps.coerceAtLeast(0),
                onDeviceRepCount = onDeviceCount,
                finalRepCount = onDeviceCount,
                keptAlthoughNamedFalse = keptAlthoughNamedFalse
            )
        }

        // Case 0: the AI saw no reps and the phone measured none (nothing, or only a count).
        // Owner decision 2026-11-22: when the phone DID measure reps, "0" is treated like any other lower
        // AI count: the reps go only if the AI names them as false (Case 2), otherwise they are kept (Case 3).
        // A review that said 0 had wiped eight correctly measured reps of a close-grip bench set.
        if (observed == 0 && measuredCount == 0) {
            val outcome = if (onDeviceCount == 0) {
                RepCountReconciliationOutcome.UNCHANGED
            } else {
                RepCountReconciliationOutcome.CLEARED_TO_ZERO
            }
            return RepCountReconciliationResult(
                outcome = outcome,
                keptMeasuredReps = emptyList(),
                countOnlyReps = 0,
                onDeviceRepCount = onDeviceCount,
                finalRepCount = 0,
                droppedOriginalIndices = countedIndices.sorted(),
                note = feedback.repCountNote ?: if (outcome != RepCountReconciliationOutcome.UNCHANGED) {
                    "AI video review found 0 completed barbell reps."
                } else null
            )
        }

        // Case 1: Already count-only on-device (no measured reps) -> adopt AI's count if different
        if (measuredCount == 0) {
            val target = observed ?: existingCountOnlyReps.coerceAtLeast(0)
            val outcome = if (target != existingCountOnlyReps.coerceAtLeast(0)) {
                RepCountReconciliationOutcome.UPDATED_COUNT_ONLY
            } else {
                RepCountReconciliationOutcome.UNCHANGED
            }
            return RepCountReconciliationResult(
                outcome = outcome,
                keptMeasuredReps = emptyList(),
                countOnlyReps = target,
                onDeviceRepCount = onDeviceCount,
                finalRepCount = target,
                note = if (outcome != RepCountReconciliationOutcome.UNCHANGED) {
                    feedback.repCountNote ?: "AI video review counted $target ${if (target == 1) "rep" else "reps"}."
                } else null
            )
        }

        // Case 2: Measured reps exist & AI identified exact false/phantom rep(s) to remove. REP-AI-4: a rep the
        // review timed itself is not among them; when leaving it out makes the review's count and its removals
        // disagree, nothing is removed (Case 3 or 4 below).
        val targetFromFalseRemoval = measuredCount - validFalseIndices.size
        if (validFalseIndices.isNotEmpty() && (observed == null || observed == targetFromFalseRemoval)) {
            if (targetFromFalseRemoval <= 0) {
                return RepCountReconciliationResult(
                    outcome = RepCountReconciliationOutcome.CLEARED_TO_ZERO,
                    keptMeasuredReps = emptyList(),
                    countOnlyReps = 0,
                    onDeviceRepCount = onDeviceCount,
                    finalRepCount = 0,
                    droppedOriginalIndices = validFalseIndices,
                    note = feedback.repCountNote ?: "AI video review flagged all detected movements as non-reps."
                )
            }
            val dropSet = validFalseIndices.toSet()
            val remap = linkedMapOf<Int, Int>()
            var nextNum = 1
            val kept = segmentedReps.mapNotNull { rep ->
                if (rep.counted && !rep.isFailedRep && rep.repNumber in dropSet) {
                    null
                } else {
                    val assigned = nextNum++
                    remap[rep.repNumber] = assigned
                    rep.copy(repNumber = assigned)
                }
            }
            val newCounted = kept.count { it.counted && !it.isFailedRep }
            return RepCountReconciliationResult(
                outcome = RepCountReconciliationOutcome.DROPPED_FALSE_REPS,
                keptMeasuredReps = kept,
                countOnlyReps = 0,
                onDeviceRepCount = onDeviceCount,
                finalRepCount = newCounted,
                droppedOriginalIndices = validFalseIndices,
                repIndexRemap = remap,
                note = feedback.repCountNote ?: defaultDroppedNote(validFalseIndices, newCounted),
                keptAlthoughNamedFalse = keptAlthoughNamedFalse
            )
        }

        // Case 3: AI agrees with on-device measured count, OR AI saw fewer >0 reps without pinpointing
        // any non-barbell rep in `false_rep_indices` (e.g. 8-fps AI video sampling under-counted a fast
        // 10-rep touch-and-go set as 8): preserve the cleanly tracked measured reps, speeds, and bar path
        // rather than destroying valid kinematics (CUE-7).
        if (observed == null || observed <= measuredCount) {
            return RepCountReconciliationResult(
                outcome = RepCountReconciliationOutcome.UNCHANGED,
                keptMeasuredReps = segmentedReps,
                countOnlyReps = 0,
                onDeviceRepCount = onDeviceCount,
                finalRepCount = measuredCount,
                keptAlthoughNamedFalse = keptAlthoughNamedFalse
            )
        }

        // Case 4: the AI counted MORE reps than the phone measured and named no phone rep as false.
        // Owner decision 2026-11-22 (replaces "the AI's count always wins"): on the owner's sets the phone's
        // measured reps were right in every plain disagreement of this kind, so they are kept, with their
        // speeds and bar path. The AI's count is used only when it places reps outside the stretch of the
        // recording that the phone's reps cover: the phone then missed part of the set.
        val phoneSpanStartMs = countedMeasured.minOf { it.phaseTimestamps.repStartMs }
        val phoneSpanEndMs = countedMeasured.maxOf { it.phaseTimestamps.repEndMs }
        val aiRepsOutsidePhoneSpan = aiRepTimesRawMs.count { (startMs, endMs) ->
            endMs <= phoneSpanStartMs || startMs >= phoneSpanEndMs
        }
        val minOutside = thresholds.gemAiMinRepsOutsidePhoneSpan.roundToInt().coerceAtLeast(1)
        if (aiRepsOutsidePhoneSpan < minOutside) {
            return RepCountReconciliationResult(
                outcome = RepCountReconciliationOutcome.UNCHANGED,
                keptMeasuredReps = segmentedReps,
                countOnlyReps = 0,
                onDeviceRepCount = onDeviceCount,
                finalRepCount = measuredCount,
                keptAlthoughNamedFalse = keptAlthoughNamedFalse
            )
        }
        return RepCountReconciliationResult(
            outcome = RepCountReconciliationOutcome.CONVERTED_TO_COUNT_ONLY,
            keptMeasuredReps = emptyList(),
            countOnlyReps = observed,
            onDeviceRepCount = onDeviceCount,
            finalRepCount = observed,
            note = feedback.repCountNote
                ?: "AI video review counted $observed reps (camera only tracked $measuredCount)."
        )
    }

    /**
     * REP-AI-4: the phone reps the AI review timed a rep on. Each of the review's rep times (raw recording time)
     * is given to the one phone rep it overlaps most; a rep time that overlaps no phone rep is given to none.
     * Giving each time to one rep only matters: a review's last rep time often runs on into the re-rack that the
     * phone counted as a further rep, and that further rep must stay removable (Nov 22 9:18 PM press).
     */
    fun phoneRepsTimedByAi(
        countedMeasuredReps: List<SegmentedRep>,
        aiRepTimesRawMs: List<Pair<Long, Long>>
    ): Set<Int> {
        val timed = mutableSetOf<Int>()
        for ((aiStartMs, aiEndMs) in aiRepTimesRawMs) {
            var best: SegmentedRep? = null
            var bestOverlapMs = 0L
            for (rep in countedMeasuredReps) {
                val overlapMs = minOf(aiEndMs, rep.phaseTimestamps.repEndMs) - maxOf(aiStartMs, rep.phaseTimestamps.repStartMs)
                if (overlapMs > bestOverlapMs) {
                    bestOverlapMs = overlapMs
                    best = rep
                }
            }
            best?.let { timed += it.repNumber }
        }
        return timed
    }

    /**
     * Updates an AI report's `issues[].reps` after dropping phantom reps so issue badges stay aligned
     * with the renumbered real reps (e.g., if rep 1 was a walk-out and dropped, old rep 2 -> rep 1).
     */
    fun remapIssueReps(
        issues: List<CoachReportIssueDto>,
        result: RepCountReconciliationResult
    ): List<CoachReportIssueDto> {
        if (result.outcome != RepCountReconciliationOutcome.DROPPED_FALSE_REPS || result.repIndexRemap.isEmpty()) {
            return issues
        }
        val validFinalRange = 1..result.finalRepCount.coerceAtLeast(1)
        return issues.map { issue ->
            val remapped = issue.reps.mapNotNull { r ->
                result.repIndexRemap[r] ?: r.takeIf { it in validFinalRange && r !in result.droppedOriginalIndices }
            }.distinct().sorted()
            if (remapped.isNotEmpty()) issue.copy(reps = remapped) else issue
        }
    }

    private fun defaultDroppedNote(dropped: List<Int>, finalCount: Int): String {
        val droppedLabel = if (dropped.size == 1) "Rep ${dropped.first()}" else "Reps ${dropped.joinToString(", ")}"
        val repWord = if (finalCount == 1) "rep" else "reps"
        return "$droppedLabel removed after AI video review ($finalCount $repWord counted)."
    }
}
