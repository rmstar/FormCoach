# Milestone `M_PRICE1` — Dated Gemini API Price Table and December 2026 Cost Correction

**Date:** 2026-12-12  
**Owner approval:** Approved Option 1 (build dated price table and correct stored December 2026 figures) from `price_and_request_plan.md`.  
**Requirements:** `GEM-8`, Appendix E (E.1, E.3).

## 1. What was built

- **`GEM-8`, Appendix E — Dated price table (`core/.../gemini/GeminiPrices.kt`):**
  - Published Standard-tier rates checked on 2026-12-12 against `https://ai.google.dev/gemini-api/docs/pricing` (USD per 1M tokens, input / output incl. thinking / cached input):
    - `gemini-4-carbon` and legacy `gemini-4-argon` (retiring 2026-12-15, routing to Carbon): `$2.00 / $10.00 / $0.10` through 2026-11-30 PST; `$4.00 / $20.00 / $0.20` from `2026-12-01 00:00:00 PST` (`1_796_112_000_000L`).
    - `gemini-3.8-flash`: `$0.75 / $3.75 / $0.075` through 2026-12-31 PST; `$1.50 / $7.50 / $0.15` from `2027-01-01 00:00:00 PST` (`1_798_790_400_000L`).
    - `gemini-4-hydrogen`: `$1.50 / $7.50 / $0.075`.
    - `gemini-4-neon`: `$3.00 / $15.00 / $0.15`.
    - Any unknown model ID is priced conservatively as `gemini-4-carbon`.
  - Pure `GeminiPrices.calculateCostUsd(modelId, usage, atEpochMs)` clamps cached/negative counts safely and bills `(uncached * input + cached * cachedInput + (candidates + thoughts) * output) / 1_000_000`.
- **`GEM-8` — Estimator and call sites (`CostEstimator.kt`, `OfflinePosePass.kt`, `FormCoachViewModel.kt`):**
  - Replaced `CostEstimate.introductoryCostUsd` / `standardCostUsd` and the unused `useStandardPricing` switch with a single `CostEstimate.estimatedCostUsd` priced for the request timestamp (`atEpochMs`).
  - `OfflinePosePass` (set-end debrief, manual re-analysis, and cloud plate search) and `FormCoachController` (Ask AI follow-up) pass the request timestamp from the injected `Clock` (`clock.nowMs()`). Importing an older recording keeps the recording date on `SetEntity.createdAt` while billing and logging the Gemini request at the actual request time.
- **`GEM-8` — One-time December 2026 cost correction (`SettingsRepository.kt`, `FormCoachDao.kt`, `FormCoachViewModel.kt`):**
  - `SettingsRepository.repriceDecember2026UsageIfNeeded(dao)` runs once on `FormCoachController` startup (guarded by `Mutex` and DataStore flag `price_migration_dec_2026_done`).
  - Recomputes cost from stored token counts for every ledger entry with `timestampMs >= 2026-12-01 00:00 PST` and `promptTokens > 0`, shifts `usage_cost_usd` by the exact delta (preserving pre-ledger history), and updates matching non-`rules_only` rows in `coach_reports` via `FormCoachDao.updateRepricedReportCost` (matching `set_id`, `model`, exact token counts, `created_at >= requestTimestampMs`, and `ABS(actual_cost_usd - oldCostUsd) < 1e-9`).
  - November ledger entries and later reconciled copies of November reviews (such as Pixel 9 `coach_reports` row 242, a Dec 5 copy of Nov 30 set 98) are untouched. No Room schema change.
- **Docs:** Updated `docs/PRD.md` (`GEM-8`, Appendix E.1 & E.3) and `docs/TRACEABILITY.md`.

## 2. Tests and verification

- **New unit tests (`core/.../GeminiPricesTest.kt`, 5 tests):** exact Pacific midnight cutoffs, every model on both sides of each date, unknown model fallback, defensive clamping, real Pixel 9 sets (Dec 7 6:01 PM `$0.313868`, Nov 30 9:41 PM `$0.097746`, Dec 5 8:38 PM cached `$0.0421146`, Dec 5 plate locator `$0.0065985`), and dated `CostEstimator.estimateDebriefCost`.
- **Updated core tests:** `AskAiFollowUpContractTest`, `CueArbiterGeminiAndTimeTest`.
- **New app integration tests (`app/.../GeminiPricingAndMigrationRobolectricTest.kt`, 5 tests):**
  - Identical debrief across Nov 30 vs Dec 1 through real `OfflinePosePass`, Room, DataStore, `FakeGeminiClient`, and `FakeClock`.
  - Flash re-review across Dec 31 vs Jan 1 plus importing an older Nov 15 recording billed at Dec 31 request time.
  - Ask AI (Hydrogen cached rate `$0.075` and Carbon on Nov 30) and cloud plate locator fallback (Dec 12 and Nov 30).
  - Option 1 migration shaped like the owner's Pixel 9 DB (pre-ledger balance preserved, Nov 30 set 98 Dec-5 copy untouched, earlier Nov 30 row on set 101 with identical tokens untouched, Dec 6 reconciled copy of set 101 updated, idempotent second run).
  - Automatic execution on `FormCoachController` startup.
- **Mutation check:** 18/18 deliberate breaks across `GeminiPrices.kt`, `CostEstimator.kt`, `OfflinePosePass.kt`, `FormCoachViewModel.kt`, `SettingsRepository.kt`, and `FormCoachDao.kt` caught by the new tests (`M01`–`M14`, `M15b`, `M16`–`M18`; mutating only the outer fast-path flag guard in `SettingsRepository` was still caught by the atomic inner `dataStore.edit` guard, and mutating flag persistence itself failed the idempotence assertion). All files verified byte-identical after restoration.
- **Dry run on a copy of the Pixel 9 files (from backup `db_backup_pre_plt7_20261212_1627`, via real Room + DataStore + `FormCoachController` startup):**
  - Sets `104 -> 104`, Reps `549 -> 549`, Reports `246 -> 246`, request count and token totals unchanged.
  - Ledger: **10 / 117** entries updated (sets `101..110`, all `gemini-4-carbon`, only `costUsd` changed).
  - `coach_reports`: **10 / 246** rows updated (ids `243..252`, only `actualCostUsd` changed). Row `242` (Nov 30 set 98 copy with Dec 5 timestamp) kept `$0.165522`.
  - December ledger sum: **`$1.293436 -> $2.580273`** (`+$1.286837`).
  - All-time total: **`$14.025422 -> $15.312259`** (`+$1.286837`).
  - Second migration call: `RepriceMigrationResult(alreadyCompleted=true, updatedLedgerEntries=0, updatedReportRows=0, deltaUsd=0.0)`.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 294/294 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.01% (14,294/15,204), INSTRUCTION 90.49% (102,245/112,992), BRANCH 71.18%, METHOD 82.74%, CLASS 98.61% |
| `:core:evalSavedSets` | PASS | 0 regressions against baseline (dataset v5; 3/3 previous set; 27/31 AI rep count; 13/13 AI lift) |
| `:app:testDebugUnitTest` | PASS | 177/177 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 265,430,280 bytes (253.1 MiB) |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Pixel 9 install & verification (2026-12-12, 20:01 PST)

- Installed gated debug APK of commit `405afd5` (`M_PRICE1` + `M_COST1`; `265,430,280` bytes, SHA-256 `6cc8bbb68c03668a…`, `versionCode 12`) onto Pixel 9 (`4B080DLAQ001CS`) via `adb install -r` after backing up `formcoach.db` (+ WAL/SHM) and `formcoach_settings.preferences_pb`.
- Cold launch succeeded (`1,373 ms`, 0 crashes).
- Full table-by-table and DataStore diff against pre-install backup:
  - DataStore: `price_migration_dec_2026_done` flipped `false -> true`; **10 / 117** ledger entries updated (`sets 101..110`, only `costUsd` changed); December ledger sum **`$1.293436 -> $2.580273`** (`+$1.286837`); all-time total **`$14.025422 -> $15.312259`** (`+$1.286837`).
  - Room `coach_reports`: **10 / 246** rows updated (`ids 243..252`, only `actual_cost_usd` changed). Row `242` (Dec 5 copy of Nov 30 set 98) untouched (`$0.165522`).
  - All other tables (`reps` 549, `faults` 1,055, `cue_logs` 350, `snippets` 365, `issue_questions` 1, `sessions` 110, `lifter_profiles` 1) identical.
  - Visually verified Settings & **AI Usage & Cost History** screen showing `All-Time: 117 calls • $15.3123 USD`, Set #110 `$0.2673`, Set #109 `$0.2835`, Set #108 `$0.2761`, Set #107 `$0.2123`.
  - **Incidental finding (pre-existing bug outside `M_PRICE1`):** `sets` rows `78` and `79` (Nov 28, 7:50 & 7:56 PM) had `video_uri` cleared by `StorageRetentionManager` on cold start even though `rawVideoRetentionDays = 0` ("Keep forever") is saved on the phone — because `FormCoachController.init` passed `appSettingsState.value` (default `14` before DataStore emits) instead of awaiting `settingsRepository.getAppSettings()`. Both videos are already backed up on the Mac (`scratch/eval_dataset/nov28_new/videos/set_78.mp4` and `set_79.mp4`).

## 5. Not run

- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 6. Known gaps & Section 19 items encountered

- **Time zone of price transitions:** Google's pricing page specifies calendar dates without a time zone; `GeminiPrices` uses Pacific time (`America/Los_Angeles`). Five reviews on the evening of 2026-11-30 fall after midnight UTC; only the owner's actual Google Cloud/AI Studio invoice can confirm whether Google flipped at midnight UTC or midnight Pacific.
- **Unanswered/timed-out attempts:** The app logs only answered requests; timed-out attempts before a retry are not billed in the app's ledger.
- **Jan 12, 2027 1.25× implicit cache-write surcharge:** Rates stay accurate past 2027-01-12 only once requests opt out of implicit cache writes (`"cacheControl": {"mode": "OFF"}`), which is Part A of the next milestone (`M_COST1`).
- **Hard-coded rate constants:** Future Gemini API price changes require a build update.
- **Section 19 open items encountered:** None newly opened; human fault labelling of the 14 test sets remains pending (owner deferred).
