# Milestone `M_UX3` — Trends & VBT, History & Compare Sets UI

**Date:** 2026-12-28  
**Owner approval:** Approved as Option A (`M_UX1` → `M_UX2` → `M_UX3` → `M_UX4` sequentially; separate commits with tests; hold phone install until `M_UX4` completes).  
**Requirements:** `TRENDS-SUMMARY`, `VAR-3`, `FB-7`, `DPT-4`, `NFR-9`, `NFR-10`.  
**ADR impact:** None — implements [ADR 21](../adr/0021-editorial-minimal-light-shell-and-dark-capture-boundary.md) and [ADR 22](../adr/0022-trends-eligibility-mass-bucketing-and-stable-benchmarks.md) in `:app` only. Zero Room schema changes (`SCHEMA_VERSION = 13`, `versionCode = 13`). Zero new Gradle dependencies.

## 1. What was built

- **Theme boundary & legacy cleanup (`FormCoachApp.kt`, `TrendsComponents.kt`, `EffortComponents.kt`, `VariationComponents.kt`):**
  - Removed `AppScreen.HISTORY` from `AppScreen.usesDarkTheme()` (leaving `FRAMING_AND_ACTIVE_SET` and temporarily `POST_SET_REVIEW` dark until `M_UX4`).
  - Slimmed `HistoryScreen` in `FormCoachApp.kt` into a thin delegation wrapper to `HistoryAndTrendsScreen` and removed the replaced legacy `HistoryFilterAndModeHeader`, `LongitudinalTrendsHybridSection`, `TrendsVariantOverview`, and `StrengthAndEffortTrendCard` (eliminating the legacy `takeLast(8)` and `take(6)` silent truncation caps). Kept `SetReviewVbtSummaryAndTable`, `OptionalPostSetWeightChipRow`, and the `EffortDetailsSheet` helpers for `PostSetReviewScreen` until `M_UX4`.
  - Migrated `ChangeVariationSheet` (`VariationComponents.kt`) to `LocalFormCoachColors` so it renders with WCAG AA contrast on both light Set Log and dark Set Review.
- **Controller & navigation plumbing (`FormCoachViewModel.kt`, `FormCoachApp.kt`):**
  - Exposed `lastViewedTrendVariantState`, `pinnedTrendBenchmarksState`, `setLastViewedTrendVariant`, `setPinnedTrendBenchmark`, and `resolveSetVariantSuggestion` (updates `variant`, pins `variantUserSelected = true`, clears `aiSuggestedVariant`, and re-runs offline checks without an AI call when switching variants).
  - Added `initialFocusRepIndex` to `PostSetReviewScreen` so tapping **Review rep N** from the Trends cue card jumps straight to the `Video` tab focused on rep `N`.
- **Cue-first Trends & VBT overview (`app/src/main/java/com/example/formcoach/ui/trends/TrendsOverviewScreen.kt`):**
  - `Set Log` / `Trends & VBT` segmented tabs, `30D · 90D · 6M · 1Y · All` date picker defaulting to `90D` (`TrendDateRange.DAYS_90`), no global single-weight filter, **no layout toggle** (`Cue first` / `Speed first` never exposed), and zero `Plate tracked` / `Body tracked` labels or toggles.
  - Default entry resolution: explicit variation (from a set / Set Log) → last deliberately viewed confirmed variation → most recently performed confirmed variation → honest empty state (`Record a set`, or `Confirm variation` when only pending sets exist).
  - Cobalt **Next set** card leads automatically only when `TrendsLeadSelector` returns `STRONG_CUE`, showing checked-set count, `Review rep N` jump, and expandable affected-set evidence.
  - `Strength` vs. `Bar speed` toggle plus plain-language **How this comparison works** dialog (zero sensor jargon): tappable Strength benchmark title opens a benchmark picker sheet with 1-tap **Pin** persistence per variation and explicit matched effort subtitle; separate **Latest set** row whenever the latest set does not match the active benchmark (omitting speed loss on singles/unmeasured sets); `Bar speed` keeps the canonical-mass weight picker here only with `Fastest rep` / `Set average` toggle.
  - Supporting cards: `Compare N sets · All weights` link, `DPT-4` **Squat depth** card hidden unless `phoneMeasuresSquatDepth` is enabled (showing standard, `X of Y measured reps`, excluding unmeasured reps), collapsed `What you did well` disclosure, contextual `Estimated 1RM` unlock card, pending-confirmation banner, and explicitly all-time **Personal speed by effort** table.
- **Scalable charts & recorded-only picker (`TrendsCharts.kt`, `VariationPickerSheet.kt`):**
  - `TrendSeriesChart` renders line charts and shaded e1RM range bands with horizontal scrolling once `> 5` points exist, `≥ 48 dp` tappable point columns, TalkBack descriptions, and bucket drill-down for `TrendsBenchmarkSelector.aggregateForChart` buckets.
  - `VariationPickerSheet` lists strictly confirmed performed variations across all saved dates sorted by recency (with search when `≥ 5` variations exist); unperformed variants never appear.
- **Compare sets & Set Log (`CompareSetsScreen.kt`, `SetLogSection.kt`):**
  - `CompareSetsScreen` defaults to **All weights** with optional canonical-mass chips, `Speed` / `Technique` / `Effort` segmented tabs, `LazyColumn` over all matching sets, `Date` and `Weight × reps` on every row, clear headers (`Best rep (m/s)`, `Speed loss`, `Reps left`, `Last rep (m/s)`, `Bar path deviation (cm)` omitted for `BENCH_PRESS`), TalkBack descriptions, tap-to-review, and stacked reflow above `1.35×` font scale.
  - `SetLogSection` renders Editorial Minimal hairline rows with plain-language count-only/speed-unavailable status, inline `Confirm variation` callouts (`Keep` / `Switch` / `Choose`), delete confirmation dialog, `Watch video`, and per-set `Trends` jump.

## 2. Tests added / updated

- `app/src/test/java/com/example/formcoach/TrendsRedesignRobolectricTest.kt` (+5 tests): empty state, last-viewed vs. explicit default entry, recorded-only picker omitting unperformed variants, zero forbidden tracking/layout-toggle strings, cue-first vs. chart-lead, `Review rep N` jump, benchmark switching/pinning, separate latest set, Compare sets `All weights` + `Weight × reps` + `Last rep (m/s)` + bench deviation omitted, `> 8` e1RM points & `> 6` bar-path rows accessible, disputed set excluded until confirmed in Set Log, DataStore pin persistence, squat depth hidden when off / shown with coverage when on, `2.0f` font-scale reflow & `≥ 48 dp` targets.
- Updated `HistoryVariantTabsRobolectricTest.kt`, `FormCoachUiFlowRobolectricTest.kt`, `RecordHomeAndThemeRobolectricTest.kt` (`!HISTORY.usesDarkTheme()`), and `FormCoachEmulatorEndToEndTest.kt`.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` + JaCoCo | UNCHANGED (green from `33e01eb`) | 0 `:core` files changed; prior run 508/508, LINE 95.51% (19,111/20,009) |
| `:app:testDebugUnitTest` | PASS | 281/281 passed in 38 classes (0 failures, 0 errors, 0 skipped; +5 new tests) |
| `:app:compileDebugAndroidTestKotlin` | PASS | 0 errors, 0 warnings (`-Werror`) |
| `:app:lintDebug` | PASS | 0 errors, 0 warnings (52 informational `none` SARIF notes) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,093,555 bytes (253.8 MiB), SHA-256 `7a8b312e85ead089…` |
| `:app:assembleRelease` | PASS | `app-release-unsigned.apk` 187,904,461 bytes (179.2 MiB), R8 minified & shrunk |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files outside `synthetic_fixtures` |

## 4. Not run

- **`:core:evalSavedSets` (`DEV-12`)** — not run (no `:core`, segmentation, rep counting, variant, or Gemini changes; last green at `33e01eb` with 66/71).
- **`:app:connectedDebugAndroidTest`** — not run (no emulator started; never run against the personal phone DB). Manual: `./gradlew :app:connectedDebugAndroidTest`.
- **`DEV-10` / physical Pixel hardware checks & manual live Gemini smoke test** — not run (no live pipeline or prompt changes; phone install intentionally held until `M_UX4`).

## 5. Known gaps & Section 19 items encountered

- No PRD Section 19 evaluation/ML items encountered.
- `POST_SET_REVIEW` (and `SetReviewVbtSummaryAndTable` / `OptionalPostSetWeightChipRow` / `EffortDetailsSheet`) intentionally stay on `CaptureDarkColors` until `M_UX4` replaces Set Review.
