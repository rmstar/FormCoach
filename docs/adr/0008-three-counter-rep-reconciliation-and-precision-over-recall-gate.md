# ADR 8: Three-Counter Rep Reconciliation and Precision-Over-Recall Trust Gate (`CUE-7`)

Date: 2026-11-22

## Context

FormCoach has up to three independent sources that can count reps on a recorded set:

1. **On-device body tracking (`SetLocalizer` / `LiftStateMachine`):** Fast, offline, and supplies joint angles/form rules, but loses the lifter under plate/rack occlusion or side-view clipping.
2. **On-device barbell plate tracking (`BarbellPlateTracker`):** Resilient to body occlusion, but can track a sliver from behind, a stationary rack plate, or lose a dark plate under wrong color decoding.
3. **Post-set Gemini video review (`observed_rep_count`, `false_rep_indices`, `rep_times`):** Sees the full visual context and catches wrong-lift selections (`FB-4`) or non-bar stand-ups, but occasionally miscounts by ±1 rep or names a rep in `false_rep_indices` that its own `rep_times` overlap.

Early naive policies—where a higher AI count or an AI count of `0` unconditionally wiped measured phone reps, or where any usable automatic plate track unconditionally overruled body tracking—discarded valid measured sets in real workouts (e.g., wiping 6–8 correctly measured bench reps, or overriding agreeing body + AI counts of 6 with a 4- or 5-rep plate error). Conversely, showing bogus speeds or form flags from partially tracked sets destroys lifter trust (`G3`, `CUE-7`).

## Decision

We will govern every set's final rep count, speed measurements, and form feedback with a deterministic, precision-over-recall trust and reconciliation policy (`RepCountReconciler`, `PlateCountAgreement`, `SetTrustCheck`):

1. **Body vs. AI reconciliation (`REP-AI-1`..`REP-AI-4`):**
   - If the AI names specific phone reps in `false_rep_indices` that reduce the count to `observed_rep_count`, we will drop only those reps—**except** any phone rep claimed as the best overlap by one of the AI's own `rep_times` (`REP-AI-4`, `gemAiKeepRepsItTimed`).
   - If the AI counts differently without identifying valid false reps, we will keep the phone's measured reps and display the AI count as a transparent note—**unless** the AI places at least `gemAiMinRepsOutsidePhoneSpan` (default 2) reps outside the phone's tracked time span, in which case the set becomes an `AI_ESTIMATE` with clickable rep timestamps and no invented speeds (`FB-5`).
   - If the AI detects a different lift (`FB-4`), we will automatically re-run on-device analysis under the detected lift with an explicit Undo action and request one corrected review.
2. **Automatic plate vs. body + AI agreement (`PLT-21`):** On automatic plate tracking (never on manual hand picks, `PLT-17`), if the plate count matches neither reconciled body tracking nor the AI review while body tracking (> 0 measured reps) and the AI review agree with each other, we will retain body tracking's reps (`MEASURED`, reason `PLATE_COUNT_DIFFERS`) and display an explanatory note. Otherwise, a valid plate track wins.
3. **Count-only / silence over bad numbers (`CUE-7`, `SEG-2`, `OPS-5`, `PLT-22`):** Whenever tracking coverage is too low, standing height scale cannot be judged on overhead press, or a tracked plate clips the frame edge during reps, we will drop speed/ROM/form measurements and show count-only (or `"AI estimate"`) with a plain-English reason rather than displaying corrupted kinematics.

## Status

Accepted

## Consequences

- **Positive:** Across the 71 lifter-confirmed sets in saved-set eval dataset `v6`, adding `PLT-21` and `REP-AI-4` raised combined shown rep-count accuracy from `60/71` to `65/71` (+5 fixed, 0 regressions) while preserving legitimate removal of trailing re-racks and empty-handed stand-ups.
- **Positive:** Badly occluded sets never pollute Trends, VBT slowdown, or estimated-max calculations with bogus bar speeds.
- **Positive:** Every set transparently reports its provenance (`MEASURED`, `PLATE_TRACKED`, `AI_ESTIMATE`, or `NOT_ANALYZED`) and any discrepancy between counters.
- **Negative:** The multi-counter rules are stateful across set end, landmark re-check, plate re-measure, and AI re-analysis, requiring explicit regression guards so failed re-reviews never clobber previously accepted `PLATE_TRACKED` measurements (`M_PLT8B`).
- **Negative:** Because the AI review receives the phone's kinematic JSON in its prompt, the body and AI counts are not fully independent; and in rare plain disagreements where the phone actually missed 1 rep inside its span, the phone count still takes precedence until the underlying tracker bug is fixed.

## References

- [Phone Count vs. AI Count Rule & Evidence](../REP_COUNT_RULE.md)
- [PRD Sections 5.2.4, 9.1, 9.6, 9.7 (`REP-AI-1`..`4`, `FB-1`..`10`, `PLT-21`, `PLT-22`, `CUE-7`)](../PRD.md)
- [RepCountReconciler.kt](../../core/src/main/kotlin/com/example/formcoach/core/gemini/RepCountReconciler.kt)
- [PlateCountAgreement.kt](../../core/src/main/kotlin/com/example/formcoach/core/gemini/PlateCountAgreement.kt)
- [SetTrustCheck.kt](../../core/src/main/kotlin/com/example/formcoach/core/gemini/SetTrustCheck.kt)
- Milestones [M_CNT1](../milestones/M_CNT1.md), [M_PLT8](../milestones/M_PLT8.md), [M_PLT8B](../milestones/M_PLT8B.md), [M_PLT9](../milestones/M_PLT9.md)
