# Milestone `M_PRICE2` — Latest Active Gemini API Price Table & `gemini-helium`

**Date:** 2026-12-24  
**Owner approval:** Approved in conversation ("Drop legacy historical pricing dates from phone code (`GeminiPrices.kt`): Simplify the on-device pricing catalog to keep only latest active rates rather than historical pre-Dec-2026 / Jan-2027 date brackets").  
**Requirements:** `GEM-8`, Appendix E (E.1, E.3).  
**ADR impact:** None — preserves existing pricing and persistence architecture (`ADR 2` / `ADR 6`).

## 1. What was built

- **`GEM-8`, Appendix E — Flat active price table (`core/.../gemini/GeminiPrices.kt`):**
  - Removed historical pre-December-2026 / pre-January-2027 date brackets (`DEC_1_2026_PST_EPOCH_MS`, `JAN_1_2027_PST_EPOCH_MS`) and the `atEpochMs` timestamp parameter from `GeminiPrices.ratesFor` and `GeminiPrices.calculateCostUsd`.
  - Retained only the latest active published Standard-tier rates (`PRICES_VERIFIED_DATE = "2026-12-24"`, USD per 1M tokens — input / output incl. thinking / cached input):
    - `gemini-4-carbon` and legacy `gemini-4-argon`: `$4.00 / $20.00 / $0.20`
    - `gemini-4-neon`: `$3.00 / $15.00 / $0.15`
    - `gemini-4-hydrogen`: `$1.50 / $7.50 / $0.075`
    - `gemini-helium` / `gemini-4-helium` (added): `$1.50 / $7.50 / $0.075`
    - `gemini-3.8-flash`: `$1.50 / $7.50 / $0.15`
    - Unknown model IDs fall back conservatively to `gemini-4-carbon`.
- **`GEM-8` — Estimator & call-site cleanup (`CostEstimator.kt`, `OfflinePosePass.kt`, `FormCoachViewModel.kt`):**
  - Removed unused `atEpochMs` parameter from `CostEstimator.estimateDebriefCost` and all callers.
- **`GEM-8` — Removal of completed one-time Dec-2026 backfill (`SettingsRepository.kt`, `FormCoachDao.kt`, `FormCoachViewModel.kt`):**
  - Removed `SettingsRepository.repriceDecember2026UsageIfNeeded`, `RepriceMigrationResult`, `priceMigrationMutex`, `KEY_PRICE_MIGRATION_DEC_2026_DONE`, and `FormCoachDao.updateRepricedReportCost` now that the one-time Dec-2026 correction has already run on device.
  - All previously persisted `actual_cost_usd` rows in Room (`coach_reports`) and DataStore ledger entries remain untouched; no Room schema change.
- **Docs:** Updated `docs/PRD.md` (`GEM-8`) and `docs/TRACEABILITY.md` (`M_PRICE2`).

## 2. Tests and verification

- **Core unit tests (`GeminiPricesTest.kt`, `AskAiFollowUpContractTest.kt`, `CueArbiterGeminiAndTimeTest.kt`, `GeminiRequestLayoutAndCacheControlTest.kt`):**
  - Verified all active model rates (including `gemini-helium` / `gemini-4-helium`, `gemini-4-carbon`, `gemini-4-neon`, `gemini-4-hydrogen`, `gemini-3.8-flash`, and unknown-model fallback), defensive token clamping, and `CostEstimator.estimateDebriefCost`.
- **App integration tests (`GeminiPricingAndMigrationRobolectricTest.kt`, `AskAiRobolectricTest.kt`):**
  - Verified live `OfflinePosePass` debriefs (Carbon `$4/$20`, Flash `$1.50/$7.50`, Helium `$1.50/$7.50`), Ask AI follow-up billing, cloud plate locator fallback billing, and preservation of historical stored `actual_cost_usd` rows across controller startup with zero backfill mutation.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 446/446 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.14% (16,482/17,324), INSTRUCTION 91.68% (118,246/128,980), BRANCH 74.71%, METHOD 85.15%, CLASS 99.09% |
| `:core:evalSavedSets` | PASS | 65/71 shown rep count; 0 regressions against baseline v6 |
| `:app:testDebugUnitTest` | PASS | 254/254 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 263,324,621 bytes (251.1 MiB) |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run (no connected Pixel 9 instrumentation run requested in this task). Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- **Hard-coded rate constants:** Future Gemini API pricing changes still require updating `GeminiPrices.kt`.
- **Section 19 open items encountered:** None newly opened.
