# Milestone `M_COST1` — Cache-Write Opt-Out and Single-Copy Review Request

**Date:** 2026-12-12  
**Owner approval:** Approved both Part A (`cacheControl: OFF`) and Part B (single-copy coaching text with 1 worked example) after reviewing the 8-set paid check report (`m_cost1_paid_check_report.md`).  
**Requirements:** `GEM-19`, Appendix E.

## 1. What was built

- **`GEM-19` Part A — Implicit cache-write opt-out (`GeminiContract.kt`, `GeminiClient.kt`, `FollowUpClient.kt`, `PlateAnchorContract.kt`):**
  - Added named constant `GeminiContract.CACHE_CONTROL_MODE_OFF = "OFF"` and helper `GeminiContract.buildCacheControlOffJson()`.
  - Every Gemini REST request carries top-level `"cacheControl": {"mode": "OFF"}`:
    - Post-set AI review (`GeminiRequestPayloadBuilder.buildGenerateContentJson`)
    - Ask AI follow-up (`FollowUpRequestPayloadBuilder.build`)
    - Single-frame cloud barbell plate locator (`PlateAnchorContract.buildRequestPayload`)
    - Optional post-rep enrichment (`RealGeminiClient.enrichCompletedRep`)
  - `GeminiRequestPayloadBuilder.buildRedactedInspectorPreview` surfaces `"cacheControlMode": "OFF"` in Request Inspector.
  - Prevents the 1.25× Gemini 4 implicit cache-write input surcharge beginning 2027-01-12 on single-turn video reviews.
- **`GEM-19` Part B — Single-copy coaching prompt with 1 worked example (`GeminiContract.kt`, `GeminiClient.kt`):**
  - `GeminiContract.buildStaticCoachingPrefix()` retains every coaching rule, fault catalog definition, and all four lift biomechanics guides with **1** worked reference case (`WORKED REFERENCE CASE #1:`), removing the 17 verbatim repeats (`#2..#18`) that had been added for an implicit-caching floor (`52,894 -> 32,449` chars).
  - `GeminiRequestPayloadBuilder.buildGenerateContentJson` sends the fixed coaching text **once** in `systemInstruction` and removes the duplicate copy from `contents[0].parts`.
  - All per-set content in `contents[0].parts` is unchanged and in the same order: set video (explicit `videoMetadata.fps` and `mediaResolution`), per-rep phase stills (`MEDIUM`), authoritative kinematic JSON + lifter context + `PREVIOUS SET` section, and optional schema-repair instruction.
- **`GEM-19` / Appendix E — Pre-send token estimate (`CostEstimator.kt`):**
  - Added named constants `DEFAULT_STATIC_PREFIX_TOKENS = 8_985` (measured live on `gemini-4-carbon`, 2026-12-12: `8,864` text tokens via `:countTokens`, `8,985` prefix tokens with response schema) and `DEFAULT_DYNAMIC_TEXT_TOKENS = 2_400`.
  - `estimateDebriefCost` uses `DEFAULT_STATIC_PREFIX_TOKENS + DEFAULT_DYNAMIC_TEXT_TOKENS` (`11,385` tokens) when `textWordCount` is not explicitly overridden.
- **Docs:** Rewrote `GEM-19` and updated Appendix E.1 in `docs/PRD.md`; updated `docs/TRACEABILITY.md`.

## 2. Live 8-set paid check & automated verification

- **Live `v1beta` protocol check:**
  - `cacheControl: {"mode": "OFF"}` returned `HTTP 200` on `gemini-4-carbon:streamGenerateContent?alt=sse`, `gemini-4-hydrogen:generateContent`, and `gemini-3.8-flash:streamGenerateContent?alt=sse`.
  - Negative probe with `"cacheControl": {"mode": "BOGUS_MODE_CHECK"}` returned `HTTP 400 Invalid value at 'cache_control.mode'`, proving Google's `v1beta` server actively validates the field.
- **Live 8-set paid check on saved sets (`81, 98, 97, 40, 52, 49, 31, 53`, sent through production `OfflinePosePass` + `GeminiRequestPayloadBuilder` + `RealGeminiClient`):**
  - **Spend:** `$1.5773` total of `$3.00` cap (average `$0.197`/review at December Carbon `$4/$20` rates; vs ~$0.28 previously).
  - **Token savings:** `19,148–20,684` input tokens saved per review (median `20,500`, ~$0.082/review) on the 6 sets whose phone review already had measured reps + stills (`81, 98, 97, 40, 52, 53`); `20,094` saved on `set 31` vs the Nov 29 untrimmed `V0` run (`65,326 -> 45,232`).
  - **Quality & latency:** `8/8` valid JSON (0 schema failures, 0 retries; TTFS `12.2–19.9 s`, total `17.7–30.1 s`), `8/8` right `detected_lift`, `2/2` specific grounded `progress_vs_previous` sentences (`set 81` ← `80`, `set 98` ← `97`), `6/6` clean `null` when no previous set, `7/8` rep counts matching ground truth and stored review (`set 31`, occluded close-grip bench, counted `9` vs stored `8` / GT `8`; the same trimmed request counted `8` in the Nov 29 `ONCE_DEDUP` run; owner reviewed and approved proceeding with both parts).
- **New unit tests (`core/.../GeminiRequestLayoutAndCacheControlTest.kt`, 3 tests):**
  - Verifies every coaching rule and all four lift guides remain intact with exactly 1 worked reference case (`#2` absent).
  - Verifies `GeminiContract.buildCacheControlOffJson()` and `PlateAnchorContract.buildRequestPayload(...)` carry `"cacheControl": {"mode": "OFF"}`.
  - Verifies `CostEstimator.estimateDebriefCost` default text tokens match `DEFAULT_STATIC_PREFIX_TOKENS + DEFAULT_DYNAMIC_TEXT_TOKENS` and explicit `textWordCount` overrides cleanly.
- **Updated/new integration tests (`CueArbiterGeminiAndTimeTest`, `GeminiContractIntegrationTest`):**
  - Verifies fixed text is sent once in `systemInstruction` and absent from `contents[0].parts`, exact order of all per-set parts (video, stills, kinematic JSON + previous set, repair instruction), `cacheControlMode: OFF` in inspector preview, and `"cacheControl": {"mode": "OFF"}` on review, Ask AI, and live wire bodies of `locateBarbellPlate` and `enrichCompletedRep`.
- **Mutation check:** `10/10` deliberate breaks across `GeminiContract.kt`, `PlateAnchorContract.kt`, `CostEstimator.kt`, `GeminiClient.kt`, and `FollowUpClient.kt` caught by the new tests; all files verified byte-identical after restoration.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 297/297 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.02% (14,300/15,209), INSTRUCTION 90.49% (102,263/113,005), BRANCH 71.18%, METHOD 82.79%, CLASS 98.61% |
| `:core:evalSavedSets` | PASS | 0 regressions against baseline (dataset v5; 3/3 previous set; 27/31 AI rep count; 13/13 AI lift) |
| `:app:testDebugUnitTest` | PASS | 178/178 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 265,430,280 bytes (253.1 MiB) |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Pixel 9 install (2026-12-12, 20:01 PST) & Not run

- Installed gated debug APK of commit `405afd5` (`M_PRICE1` + `M_COST1`; `265,430,280` bytes, SHA-256 `6cc8bbb68c03668a…`) onto Pixel 9 (`4B080DLAQ001CS`) via `adb install -r`; cold launch succeeded with 0 crashes (see `docs/milestones/M_PRICE1.md` Section 4 for full DB/DataStore diff).
- **Not yet exercised on the Pixel 9:** a live gym recording sending the new single-copy `cacheControl: OFF` request from the phone itself (next workout is its first on-phone check).
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- **Fault accuracy without human labels (Section 19):** Whether the trimmed single-copy prompt names faults as accurately as the older two-copy prompt remains unmeasured until the 14 test sets are labelled by the owner (the same is true of the old prompt; both runs are already saved and can be scored at $0 once labelled).
- **Jan 12, 2027 cache-write billing verification:** Google's `v1beta` server validates and accepts `"cacheControl": {"mode": "OFF"}` today, and docs state it takes effect on 2027-01-12; actual 1.0× vs 1.25× billing behavior cannot be observed on an invoice until after 2027-01-12.
- **Reversibility:** `M_COST1` is a single self-contained commit and can be reverted cleanly if any regression appears in real workouts.
