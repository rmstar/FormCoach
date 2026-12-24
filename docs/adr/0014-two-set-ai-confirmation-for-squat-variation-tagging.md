# ADR 14: Two-Set AI Confirmation for Squat Variation Tagging

Date: 2026-12-18

## Context

FormCoach groups History, VBT Trends, bar-travel checks (`PLT-19`), and same-day set comparisons (`S2S-1`) strictly by `(lift, variant)` so that fundamentally different movements (e.g., High Bar Squat vs. SSB Box Squat) are never mixed. Lifters rarely want to manually pick the squat variation before every set, so FormCoach initially relied on two automated taggers:

1. **On-device `SquatVariantClassifier`:** Inferred `SSB` from forward wrist-to-shoulder offset and `BOX_BARBELL` / `BOX_SSB` from bottom dwell pauses. Across 47 real saved squats, the classifier achieved **0/9 recall + 1 false positive** on box squats and **1/9 recall + 2 false positives** on SSB (where occluded side-view hands read +12 cm forward).
2. **Immediate single-set AI override (`VariantReconciler`):** Accepted any single Gemini `detected_variant` immediately. On real sets, sending the phone's false `"SSB"` guess primed Gemini to echo `SSB` and hallucinate cambered-bar faults (`SQ-12`) on straight-bar squats; meanwhile, even without priming, Gemini occasionally mistook a rack attachment behind the legs for a box (`1/3` runs) or mislabelled High Bar as Low Bar (`8/9` side-view runs).

Unpinned mis-tagging corrupted both the review text and longitudinal Trends grouping.

## Decision

We will disable on-device squat bar/box auto-guessing by default and adopt a **two-set AI confirmation policy** (`VAR-1`..`VAR-4`, `M_VAR1`):

1. **Disable phone squat auto-guessing by default (`SQV-1`):** We will gate `SquatVariantClassifier` behind `sqPhoneVariantAutoDetectEnabled` (default `0.0` = off; `1.0` restores kinematic detection). `LOW_BAR` remains lifter-pick-only (normalized to `HIGH_BAR` when unpinned).
2. **Withhold unpicked guesses from Gemini (`VAR-4`):** Whenever `!variantUserSelected`, we will emit `"variant": "UNSPECIFIED"` in the kinematic JSON and state `Lift: Back Squat (not specified — judge from video)` in the prompt header, explicitly instructing Gemini to require visible glute/hamstring contact on a box underneath the lifter for `BOX_*` and to forbid guessing `SSB` when plates or the rack hide shoulders/hands.
3. **Require 2 consecutive matching AI sets to auto-switch (`VAR-3`):** On an unpinned Back Squat set, `SquatVariantPolicy.decide` will automatically change the stored variation only when at least `sqAiVariantConfirmSets` (default `2`) consecutive squat sets within the same workout (`≤ sqAiVariantSameWorkoutMaxGapMin`, default `60 min`) receive the same normalized AI variation, backfilling the first set in that run so the workout stays grouped cleanly.
4. **One-tap suggestion for single odd answers (`VAR-3`):** A single differing AI verdict leaves the stored variation unchanged and persists `sets.ai_suggested_variant` (Room `v13`), surfacing a one-tap **`Switch to …` / `Keep …`** card on the Review screen. Either tap pins `variantUserSelected = true` so future re-analyses never override or re-suggest it.

*(For Deadlifts, consistent top-start `SEG-8` kinematics remain an independent local signal: `M_RDL3` infers `STRAIGHT_LEG` offline when ≥ `segRdlLabelMinReps` counted body reps all start from the top, respecting explicit pins and AI corrections.)*

## Status

Accepted

## Consequences

- **Positive:** Chronological replay across all 47 saved squats produced **0 false auto-switches**, cleanly auto-confirmed and backfilled **8/8** multi-set `BOX_SSB` workout runs, and surfaced a safe one-tap suggestion on the single standalone `BOX_SSB` set.
- **Positive:** Withholding unpicked guesses eliminated priming-induced `SSB` fault hallucinations in Gemini reviews.
- **Negative:** A single-set workout of a real `SSB` or `Box Squat` requires one tap (`Switch to …`) to retag rather than switching automatically.
- **Negative:** Adds one nullable Room column (`sets.ai_suggested_variant`, `MIGRATION_12_13`) and requires querying recent same-workout squat sets during post-set reconciliation.

## References

- [PRD Section 5.2.3 (`SQV-1`..`SQV-3`, `VAR-3`, `VAR-4`), Section 6.1 (`SEG-8` / `M_RDL3`)](../PRD.md)
- [VariantReconciler.kt](../../core/src/main/kotlin/com/example/formcoach/core/state/VariantReconciler.kt)
- [SquatVariantClassifier.kt](../../core/src/main/kotlin/com/example/formcoach/core/state/SquatVariantClassifier.kt)
- [FallbackComponents.kt](../../app/src/main/java/com/example/formcoach/ui/FallbackComponents.kt)
- Milestones [M_SQV2](../milestones/M_SQV2.md), [M_VAR1](../milestones/M_VAR1.md), [M_RDL3](../milestones/M_RDL3.md)
