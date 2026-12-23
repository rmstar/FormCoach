package com.example.formcoach.core.state

import com.example.formcoach.core.config.LiftType
import com.example.formcoach.core.config.LiftVariant
import com.example.formcoach.core.config.ThresholdConfig

/**
 * VAR-3 (M_VAR1): one saved Back Squat set in the workout timeline, as seen by [SquatVariantPolicy].
 */
data class SquatVariantHistoryRef(
    val setId: Long,
    val recordedAtMs: Long,
    val storedVariant: LiftVariant,
    val variantUserSelected: Boolean,
    /** Normalized AI `detected_variant` for this set (`LOW_BAR` normalized to `HIGH_BAR`), or null if none. */
    val aiNormalizedVariant: LiftVariant?,
    val recordingKey: String? = null
)

/**
 * VAR-3 (M_VAR1): result of reconciling an AI review's squat `detected_variant` against consecutive workout sets.
 */
data class SquatVariantDecision(
    /** Variation to persist on the current set. */
    val finalVariant: LiftVariant,
    /** One-tap suggestion to display on Review when a single odd AI review differs; null otherwise. */
    val suggestedVariant: LiftVariant?,
    /** Earlier/adjacent unpinned sets in the same consecutive workout run to backfill to [finalVariant]. */
    val backfillSetIds: List<Long>
)

/**
 * VAR-3 (M_VAR1, owner-approved Option A on 2026-12-18):
 * Controls when an AI review's squat `detected_variant` switches a set's variation automatically vs. showing a
 * one-tap suggestion:
 * - A variation the lifter explicitly picked (`userPinnedVariant = true`, including dismissing a suggestion) is
 *   never overwritten or re-suggested.
 * - `LOW_BAR` is normalized to `HIGH_BAR` (lifter-pick-only, owner decision 2026-11-15) and is never
 *   auto-switched or suggested.
 * - On an unpinned squat set whose AI review returns a different variation (`SSB`, `BOX_BARBELL`, `BOX_SSB`,
 *   or `HIGH_BAR`):
 *   - If at least `thresholds.aiSquatVariantConfirmSets` (default 2) consecutive squat sets within the same
 *     workout (`<= thresholds.sqAiVariantSameWorkoutMaxGapMin`, default 60 min between adjacent sets) got the
 *     same normalized AI variation, switch automatically AND return any unpinned matching sets in that same
 *     consecutive run in [SquatVariantDecision.backfillSetIds] so the workout stays grouped cleanly.
 *   - Otherwise keep the current variation and surface [SquatVariantDecision.suggestedVariant] as a one-tap
 *     suggestion on the Review screen.
 */
object SquatVariantPolicy {

    fun decide(
        currentSetId: Long,
        currentRecordedAtMs: Long,
        currentVariant: LiftVariant,
        userPinnedVariant: Boolean,
        modelDetectedVariantRaw: String?,
        otherSquatSets: List<SquatVariantHistoryRef>,
        currentRecordingKey: String? = null,
        thresholds: ThresholdConfig = ThresholdConfig.DEFAULTS
    ): SquatVariantDecision {
        val safeCurrent = if (currentVariant.liftType == LiftType.BACK_SQUAT) currentVariant else LiftVariant.HIGH_BAR
        if (userPinnedVariant) {
            return SquatVariantDecision(
                finalVariant = safeCurrent,
                suggestedVariant = null,
                backfillSetIds = emptyList()
            )
        }
        val baseVariant = SquatVariantClassifier.lowBarOnlyWhenPicked(safeCurrent, userSelected = false)
        val aiVariant = SquatVariantClassifier.normalizeAiSquatVariant(modelDetectedVariantRaw)
            ?: return SquatVariantDecision(
                finalVariant = baseVariant,
                suggestedVariant = null,
                backfillSetIds = emptyList()
            )
        if (aiVariant == baseVariant) {
            return SquatVariantDecision(
                finalVariant = baseVariant,
                suggestedVariant = null,
                backfillSetIds = emptyList()
            )
        }

        val requiredSets = thresholds.aiSquatVariantConfirmSets
        if (requiredSets <= 1) {
            return SquatVariantDecision(
                finalVariant = aiVariant,
                suggestedVariant = null,
                backfillSetIds = emptyList()
            )
        }

        val maxGapMs = (thresholds.sqAiVariantSameWorkoutMaxGapMin * 60_000.0).toLong().coerceAtLeast(0L)
        val distinctOthers = otherSquatSets.filter { ref ->
            ref.setId != currentSetId &&
                !(
                    (!currentRecordingKey.isNullOrBlank() && ref.recordingKey == currentRecordingKey) ||
                        ref.recordedAtMs == currentRecordedAtMs
                    )
        }

        // Walk backward through immediately preceding squat sets in the same workout.
        val before = distinctOthers
            .filter { it.recordedAtMs < currentRecordedAtMs }
            .sortedWith(compareByDescending<SquatVariantHistoryRef> { it.recordedAtMs }.thenByDescending { it.setId })
        val backwardMatches = mutableListOf<SquatVariantHistoryRef>()
        var anchorMs = currentRecordedAtMs
        for (ref in before) {
            if (anchorMs - ref.recordedAtMs > maxGapMs) break
            if (ref.aiNormalizedVariant != aiVariant) break
            backwardMatches += ref
            anchorMs = ref.recordedAtMs
        }

        // Walk forward through immediately following squat sets (handles queued/out-of-order AI re-analyses).
        val after = distinctOthers
            .filter { it.recordedAtMs > currentRecordedAtMs }
            .sortedWith(compareBy<SquatVariantHistoryRef> { it.recordedAtMs }.thenBy { it.setId })
        val forwardMatches = mutableListOf<SquatVariantHistoryRef>()
        anchorMs = currentRecordedAtMs
        for (ref in after) {
            if (ref.recordedAtMs - anchorMs > maxGapMs) break
            if (ref.aiNormalizedVariant != aiVariant) break
            forwardMatches += ref
            anchorMs = ref.recordedAtMs
        }

        val totalConsecutive = 1 + backwardMatches.size + forwardMatches.size
        return if (totalConsecutive >= requiredSets) {
            val backfill = (backwardMatches + forwardMatches)
                .filter { !it.variantUserSelected && it.storedVariant != aiVariant }
                .map { it.setId }
                .distinct()
            SquatVariantDecision(
                finalVariant = aiVariant,
                suggestedVariant = null,
                backfillSetIds = backfill
            )
        } else {
            SquatVariantDecision(
                finalVariant = baseVariant,
                suggestedVariant = aiVariant,
                backfillSetIds = emptyList()
            )
        }
    }
}

/**
 * Single place that merges the on-device kinematic variant classification with the AI video review's visual
 * `detected_variant`, for every lift (squat bar/box, sumo vs conventional, close-grip/incline/paused bench,
 * strict vs push press). Used by the first-time pipeline, history repair, and AI re-analysis so a set's label
 * never depends on which path last touched it.
 */
object VariantReconciler {

    /** SEG-8: use only real segmentation, never count-only or plate timing, as variation evidence.
     * A floor start contradicts this classification; a lone bend may just be a rack pickup. */
    fun fromTopStarts(
        lift: LiftType,
        current: LiftVariant,
        pinned: Boolean,
        reps: List<SegmentedRep>,
        thresholds: ThresholdConfig
    ): LiftVariant {
        if (pinned || lift != LiftType.DEADLIFT || current != LiftVariant.CONVENTIONAL) return current
        val minimum = thresholds.segRdlLabelMinReps
        if (!minimum.isFinite() || minimum <= 0.0) return current
        val completed = reps.filter { it.counted && !it.isFailedRep }
        return if (completed.size >= minimum && completed.all { it.startedFromTop }) {
            LiftVariant.STRAIGHT_LEG
        } else current
    }

    fun reconcile(
        liftType: LiftType,
        currentVariant: LiftVariant,
        modelDetectedVariantRaw: String?,
        userPinnedVariant: Boolean,
        squatClassification: SquatClassificationResult? = null,
        ohpClassification: OverheadPressClassificationResult? = null,
        benchClassification: BenchClassificationResult? = null
    ): LiftVariant {
        if (modelDetectedVariantRaw.isNullOrBlank()) {
            return SquatVariantClassifier.lowBarOnlyWhenPicked(currentVariant, userPinnedVariant)
        }
        val reconciled = when {
            liftType == LiftType.BACK_SQUAT && squatClassification != null ->
                SquatVariantClassifier.reconcileWithModelVariant(
                    kinematic = squatClassification,
                    modelDetectedVariantRaw = modelDetectedVariantRaw,
                    userPinnedVariant = userPinnedVariant,
                    pinnedVariant = currentVariant
                )
            liftType == LiftType.OVERHEAD_PRESS && ohpClassification != null ->
                OverheadPressVariantClassifier.reconcileWithModelVariant(
                    kinematic = ohpClassification,
                    modelDetectedVariantRaw = modelDetectedVariantRaw,
                    userPinnedVariant = userPinnedVariant,
                    pinnedVariant = currentVariant
                )
            liftType == LiftType.BENCH_PRESS && benchClassification != null ->
                BenchVariantClassifier.reconcileWithModelVariant(
                    kinematic = benchClassification,
                    modelDetectedVariantRaw = modelDetectedVariantRaw,
                    userPinnedVariant = userPinnedVariant,
                    pinnedVariant = currentVariant
                )
            userPinnedVariant -> currentVariant
            else -> SquatVariantClassifier.parseModelVariant(modelDetectedVariantRaw, liftType) ?: currentVariant
        }
        val sameLift = if (reconciled.liftType == liftType) reconciled else currentVariant
        return SquatVariantClassifier.lowBarOnlyWhenPicked(sameLift, userPinnedVariant)
    }
}
