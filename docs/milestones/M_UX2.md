# Milestone `M_UX2` — Trends & VBT Core Correctness & Stable Benchmarks

**Date:** 2026-12-28  
**Owner approval:** Approved as Option A (`M_UX1` → `M_UX2` → `M_UX3` → `M_UX4` sequentially; separate commits with tests; hold phone install until `M_UX4` completes).  
**Requirements:** `TRENDS-SUMMARY`, `PLT-4`, `FB-7`; preserves `VAR-3`, `FB-5..6`, `PLT-22`, `DPT-4`, `CUE-7`, `TEST-2`, `TEST-4`, `NFR-10`, Section 0 #3.  
**ADR impact:** Added [ADR 22](../adr/0022-trends-eligibility-mass-bucketing-and-stable-benchmarks.md) (extends ADR 14; refines `PLT-4` speed-line compatibility in Trends; supersedes none). Zero Room schema changes (`SCHEMA_VERSION = 13`, `versionCode = 13`). Zero new Gradle dependencies.

## 1. What was built

- **Provenance, coverage & strict variant parsing (`LongitudinalTrendsCalculator.kt`, `FormCoachApp.kt`):**
  - Extended `TrendRepInput` with `notEvaluatedFaultIds` (`parseNotEvaluatedFaultIds` mapping `"${faultId}:${reason}"` from `RepEntity.notEvaluatedJson`) and `TrendSetInput` with `analysisSource`, `countOnlyReps`, `aiSuggestedVariant`, `variantUserSelected`, `variantValid`, `rawVariantLabel`, and `isTempo`.
  - Stopped silently coercing unparseable stored `variant` strings into `SetProcessingRequest.defaultVariantFor` in `trendSetInputs` and `setVbtSummary` — flagged them as unconfirmed instead.
  - Excluded disputed (`aiSuggestedVariant != null`) and unparseable variants from Trends reports, benchmarks, and same-load series while surfacing `pendingConfirmationSetCount` (and filtering `variantHistory` in `FormCoachApp.kt`).
  - Excluded `AI_ESTIMATE` and `NOT_ANALYZED` (count-only) sets from speed, loss, bar path, e1RM, and strength benchmarks; added nullable `velocityLossPctOrNull` (`null` on single-rep `< 2` or unmeasured sets); guarded `cleanRepCount` and exposed per-fault `checkedSetCount` against `notEvaluatedFaultIds`.
- **Unit-independent physical-mass bucketing (`LoadBucket.kt`, `Thresholds.kt`):**
  - Added canonical `kg` bucket keys governed by `vbtLoadBucketStepKg = 0.5` (`kg`, surfaced in Settings → VBT & Trends) and replaced post-conversion `lb`/`kg` rounding in same-load speed grouping. Toggling `lb ↔ kg` changes displayed labels only and never splits or merges comparison groups.
- **Internal measurement-source separation & separate e1RM methods (`EffortEstimator.kt`):**
  - Separated `SetAnalysisSource.PLATE_TRACKED` and `SetAnalysisSource.MEASURED` internally in `fromLoadVelocityProfile` and `sameLoadSpeedTrend` (picking the compatible group with the most comparable days, tie-break by recency) without exposing sensor-jargon UI labels. Removed the `maxSeries = 3` default (`Int.MAX_VALUE`).
  - Added `dailyTrendByMethod` and single-method `dailyTrend` so `REPS_AND_RPE` and `LOAD_VELOCITY_PROFILE` never mix on one e1RM line (deadlifts remain excluded). Added contextual, neutral `StrengthEstimator.unlockGuidance`. Tagged `rpeSpeedTable` / `personalRpeModel` as all-time calibration over the selected variation and guarded `PersonalRpeCalibrator.usableSets`.
- **Stable benchmark & cue-first selectors (`TrendsBenchmarkSelector.kt`, `TrendsLeadSelector.kt`, `VbtPlainLanguage.kt`):**
  - Added `TrendsBenchmarkSelector` (`performedVariants`, `defaultVariant`, effort-independent `isFirstRecordedAtLoadAndReps`, `select`, and deterministic weekly/monthly `aggregateForChart` governed by `vbtMaxUnbucketedChartPoints = 24.0` while preserving all `bucketSetIds`). Groups eligible non-warm-up sets by comparison signature *before* earliest-per-local-day reduction (using injected `TimeZone`, not `sessionId`), honors pinned benchmark overrides, breaks ties by recency (never biggest gain), emits strictly neutral copy with explicit matched `RIR (RPE)`, and returns the latest set separately.
  - Added `TrendsLeadSelector` returning `STRONG_CUE` (excluding fatigue-only IDs `DL-13`/`SQ-10`/`BP-10`/`OP-7`, using checked-set denominator and exact `targetSetId`/`targetRepIndex`) vs. `CHART_LEAD` with zero layout toggle.
  - Softened slowdown-based rest advice in `VbtPlainLanguage` to optional phrasing (`"Noticeable slowdown"` / `"Large slowdown"`) and suppressed it on singles, unmeasured speed, and tempo sets.
  - Expanded `TrendDateRange` to `DAYS_30` (`30D`), `DAYS_90` (`90D`, `DEFAULT_TRENDS`), `DAYS_180` (`6M`), `DAYS_365` (`1Y`), and `ALL_TIME` (`All`), removing `DAYS_7` and adding `parseOrDefault` (keeping `HistoryScreen` defaulting to `ALL_TIME` until `M_UX3` switches the UI).
- **View-preference persistence (`SettingsRepository.kt`):**
  - Added DataStore UI-only keys and flows (`lastViewedTrendVariantFlow`, `pinnedTrendBenchmarksFlow`, `setLastViewedTrendVariant`, `setPinnedTrendBenchmark`), kept strictly separate from backup-restored training records.

## 2. Tests added / updated

- `core/src/test/kotlin/com/example/formcoach/core/TrendsBenchmarkAndEligibilityTest.kt` (+5 tests): variant/source eligibility, null single-rep loss & rest suppression, `notEvaluatedJson` parsing, unit-invariant `LoadBucket`, `PLATE_TRACKED`/`MEASURED` isolation, separate e1RM methods + unlock guidance, benchmark selection/pin/recency tie-break/effort-independent `isFirstRecorded`/neutral copy/aggregation, `performedVariants`/`defaultVariant`, `TrendsLeadSelector` checked-set denominator, `TrendDateRange` parsing, and `Thresholds` descriptors/overrides.
- Updated `EffortAndStrengthEstimatorTest.kt` (softened `"Noticeable slowdown (25%)"` headline) and `M6TrendsVoiceAndEnrichmentTest.kt` (replaced `TrendDateRange.DAYS_7` with narrow `DAYS_30` anchor).

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` + JaCoCo | PASS | 508/508 passed in 68 classes (0 failures, 0 errors, 0 skipped; +5 new tests); overall LINE 19,111/20,009 (95.51%), `core/trends` LINE 1,643/1,764 (93.14%) |
| `:core:evalSavedSets` | PASS | 66/71 sets right (1 kept against false-rep flag, 4 plate stood alone); 0 regressions vs. `eval/baseline.json` |
| `:app:testDebugUnitTest` | PASS | 276/276 passed in 37 classes (0 failures, 0 errors, 0 skipped) |
| `:app:lintDebug` | PASS | 0 errors, 0 warnings (52 informational `none` SARIF notes) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,436,972 bytes (254.1 MiB), SHA-256 `5040d5f6d5cf90da…` |
| `:app:assembleRelease` | PASS | `app-release-unsigned.apk` 187,806,105 bytes (179.1 MiB), R8 minified & shrunk |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files outside `synthetic_fixtures` |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run (no emulator started; never run against the personal phone DB). Manual: `./gradlew :app:connectedDebugAndroidTest`.
- **`DEV-10` / physical Pixel hardware checks & manual live Gemini smoke test** — not run (no live pipeline or prompt changes; phone install intentionally held until `M_UX4`).

## 5. Known gaps & Section 19 items encountered

- No PRD Section 19 evaluation/ML items encountered (`:core:evalSavedSets` unchanged at 66/71).
- `HistoryScreen` keeps its temporary dark theme and `ALL_TIME` UI default until `M_UX3` replaces the History / Trends & VBT / Compare sets UI.
