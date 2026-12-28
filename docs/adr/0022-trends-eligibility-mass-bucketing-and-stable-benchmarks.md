# ADR 22: Variant-Isolated Trends Eligibility, Physical-Mass Bucketing, and Stable Benchmarks

Date: 2026-12-28

## Context

Auditing FormCoach's Trends & VBT engine (`LongitudinalTrendsCalculator`, `EffortEstimator`, and `FormCoachApp.kt`) ahead of the Trends UI redesign exposed several accuracy gaps:

1. **Silent variant fallback & disputed-set mixing:** `FormCoachApp.kt` mapped unparseable `sets.variant` strings to `SetProcessingRequest.defaultVariantFor(...)`, and `TrendSetInput` did not carry `ai_suggested_variant` (`VAR-3`, [ADR 14](./0014-two-set-ai-confirmation-for-squat-variation-tagging.md)). Pending or corrupt labels could silently enter a variation's charts.
2. **Unit-switch bucketing drift:** `EffortEstimator.sameLoadSpeedTrend` rounded loads *after* converting to display units (`5 lb` vs. `2.5 kg`), allowing loads like `315 lb` and `317 lb` to group together in `lb` mode and split apart in `kg` mode.
3. **Mixed measurement rulers & missing provenance:** `PLT-4` originally treated `PLATE_TRACKED` and `MEASURED` identically in Trends, even though `PLT-19` already separates them because they use different physical rulers. `TrendSetInput` also omitted `analysisSource` and `notEvaluatedJson`, counting unchecked sets as "clean" and emitting phantom `0.0%` velocity loss on single-rep sets.
4. **Mid-line e1RM method switching & artificial caps:** `EffortEstimator.dailyTrend` picked the narrowest `halfWidthPct` per day, potentially switching between `REPS_AND_RPE` and `LOAD_VELOCITY_PROFILE` within one line; `sameLoadSpeedTrend` capped series at `maxSeries = 3` and `TrendDateRange` stopped at `7D/30D/90D/All`.
5. **Latest-set-only instability:** Anchoring the strength graph strictly to the latest set caused a non-matching set (e.g., a triple, unrated set, or lighter day) to wipe out an established historical line. `OfflinePosePass` also inserts one `SessionEntity` per set, so `sessionId` cannot be used as a training-day boundary.

## Decision

We will enforce strict Trends eligibility, canonical mass bucketing, separate e1RM series, and stable benchmark selection in pure-Kotlin `:core` (`M_UX2`), with zero Room schema changes (`SCHEMA_VERSION = 13`):

1. **Extend [ADR 14](./0014-two-set-ai-confirmation-for-squat-variation-tagging.md) to exclude pending/unparseable variants:** Carry `aiSuggestedVariant`, `variantValid`, `rawVariantLabel`, `analysisSource`, `countOnlyReps`, and `notEvaluatedFaultIds` in `TrendSetInput`. Exclude sets with `aiSuggestedVariant != null` or `!variantValid` from Trends charts and calibration until confirmed (`Keep`/`Switch` in Set Log), surfacing `pendingConfirmationSetCount`. Exclude `AI_ESTIMATE` and `NOT_ANALYZED` sets from speed, loss, bar path, e1RM, and matched strength lines (`FB-5..7`, `PLT-22`). Record `velocityLossPctOrNull = null` on single-rep and unmeasured sets, and compute honest per-fault `checkedSetCount` denominators from `notEvaluatedFaultIds`.
2. **Unit-independent canonical load bucketing (`LoadBucket`):** Replace post-conversion rounding with a canonical `kg` bucket key controlled by named Settings threshold `vbtLoadBucketStepKg` (default `0.5 kg`). Switching `lb ↔ kg` changes displayed labels only and never alters bucket membership.
3. **Refine `PLT-4` for internal speed-series compatibility:** Keep `PLATE_TRACKED` and `MEASURED` separate internally inside same-load speed series and single-day load-velocity profiles (selecting the compatible group with the most local training days, tie-breaking by recency) **without** exposing tracking-method toggles or sensor badges in the user-facing Trends/Compare/Review UI (`FB-7` remains fulfilled via plain-language measured vs. estimated/unavailable status).
4. **Separate e1RM methods & all-time RPE calibration scope:** Expose `e1rmTrendByMethod` (`REPS_AND_RPE` vs. `LOAD_VELOCITY_PROFILE` never mixed in one line; deadlift excluded), add neutral `StrengthEstimator.unlockGuidance`, soften slowdown-based rest advice to optional phrasing (suppressed on singles/unmeasured/tempo), and explicitly label `PersonalRpeCalibrator` as all-time ratings for the selected variation.
5. **Stable benchmark & cue-first selectors (`TrendsBenchmarkSelector`, `TrendsLeadSelector`):** Group eligible non-warm-up sets by comparison signature *before* reducing to the earliest eligible set per local training day. Honor user-pinned benchmark keys stored in `SettingsRepository` DataStore (alongside `lastViewedTrendVariant`); otherwise pick the most frequently repeated candidate, tie-breaking by recency (never by largest gain). Keep non-matching latest sets separate with an effort-independent `isFirstRecorded` check and strictly neutral, factual copy. Provide `performedVariants` (confirmed sets across all dates, sorted by recency) for the recorded-only picker. Expand `TrendDateRange` to `30D · 90D · 6M · 1Y · All` (default `90D`), remove the `maxSeries = 3` cap, and add deterministic weekly/monthly aggregation above `vbtMaxUnbucketedChartPoints` (default `24`) retaining all underlying set IDs.

## Status

Accepted

## Consequences

- **Positive:** Eliminates unit-switch grouping drift, mid-line e1RM method switching, phantom single-rep `0%` loss, inflated clean-rep counts on unchecked sets, and disputed-variant pollution.
- **Positive:** Extends [ADR 14](./0014-two-set-ai-confirmation-for-squat-variation-tagging.md) without superseding it or modifying Room `SCHEMA_VERSION` (`13`).
- **Negative:** A variation that transitioned from body tracking to plate tracking at the same weight displays only its larger compatible subset on one speed line rather than chaining both rulers together (explained in plain language inside the comparison info sheet).
- **Negative:** Without a dedicated `set_role` column in Room, warm-up filtering relies on `user_rpe <= 5.0` (`RpeScale.WARM_UP_RPE`).

## References

- [PRD Section 9.5 (`FB-7`), Section 9.7 (`PLT-4`, `PLT-19`, `PLT-22`), Section 11 (`TRENDS-SUMMARY`), Section 14 (`NFR-10`)](../PRD.md)
- [ADR 14](./0014-two-set-ai-confirmation-for-squat-variation-tagging.md)
- `core/src/main/kotlin/com/example/formcoach/core/trends/` (`LoadBucket`, `LongitudinalTrendsCalculator`, `EffortEstimator`, `TrendsBenchmarkSelector`, `TrendsLeadSelector`, `VbtPlainLanguage`)
- [SettingsRepository.kt](../../app/src/main/java/com/example/formcoach/data/settings/SettingsRepository.kt)
- Milestone [M_UX2](../milestones/M_UX2.md)
