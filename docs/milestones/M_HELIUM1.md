# Milestone `M_HELIUM1` — Promote `gemini-helium` as Default Post-Set Debrief Model (`ADR 16`)

**Date:** 2026-12-25  
**Owner approval:** Approved in conversation ("flip DEFAULT_DEBRIEF_MODEL_ID to gemini-helium and update TODO.md / System Design? — yes and yes. lets do it!").  
**Requirements:** `GEM-1`, `GEM-8`, Appendix E.  
**ADR impact:** Adds [`ADR 16`](../adr/0016-promote-gemini-helium-as-default-debrief-model.md) (*Promote `gemini-helium` as the Default Post-Set Debrief Model*); complements `ADR 1`, `ADR 6`, `ADR 12`, and `ADR 15` without superseding any existing ADR.

## 1. Evidence & what was built

Following completion of **Stage 1 blind per-rep human fault labelling** on the 14 ground-truth benchmark sets (`labels_part1_test_sets.csv`, `14/14` sets `DONE=yes`, `18` scorable catalog fault positives, `4` clean sets), all saved reviews across `gemini-helium`, `gemini-4-carbon`, `gemini-4-neon`, and `gemini-3.8-flash` were scored head-to-head at `$0.00` extra API spend:

- **`gemini-helium` (`LOW` thinking):** **14/14 (100%)** exact rep count (including `6/6` hard occluded sets vs `2/6` for Carbon `LOW`), **14/14** exact lift, **0** HTTP `503`/`429` busy errors, **highest fault F1 (`40.0%` — Precision `31.2%`, Recall `55.6%`)** vs Carbon `LOW` (`36.0%` F1 — Precision `28.1%`, Recall `50.0%`), faster median total latency (`21.4 s` vs `28.2 s`), and **59% cheaper** (`$0.0769/set` uncached vs Carbon's `$0.1863/set` on the identical `40.8k`-token prompt).
- **`gemini-4-hydrogen` (`LOW` & `MEDIUM`):** `0/28` succeeded (`84/84` HTTP `503 UNAVAILABLE`).

**Code & doc changes:**

- **`core/.../config/Thresholds.kt`:**
  - Updated `ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID` from `"gemini-4-carbon"` to `"gemini-helium"`.
  - Added `LEGACY_CARBON_MODEL_ID = "gemini-4-carbon"` and `val debriefModelUserSelected: Boolean = false` on `ModelAndAppSettings`.
- **`app/.../data/settings/SettingsRepository.kt` & `app/.../ui/FormCoachApp.kt`:**
  - Auto-migrates implicitly persisted `"gemini-4-carbon"` (`!debriefModelUserSelected`) and retired `"gemini-4-argon"` to `"gemini-helium"` on read in `appSettingsFlow`, while preserving any model ID explicitly edited in Settings (`debriefModelUserSelected = true`).
- **ADR & Docs:** Added `docs/adr/0016-promote-gemini-helium-as-default-debrief-model.md`, updated `docs/adr/README.md`, `docs/PRD.md` (Appendix E.1), and `docs/TRACEABILITY.md`.

## 2. Tests and verification

- **Core unit tests (`GeminiPricesTest.kt`, `AskAiFollowUpContractTest.kt`, `CueArbiterGeminiAndTimeTest.kt`):**
  - Verified `ModelAndAppSettings.DEFAULT_DEBRIEF_MODEL_ID == "gemini-helium"` prices at `HELIUM_STANDARD` (`$1.50/$7.50/$0.075`) while explicit `"gemini-4-carbon"` continues pricing at `CARBON_STANDARD` (`$4.00/$20.00/$0.20`).
- **App integration tests (`GeminiContractIntegrationTest.kt`, `GeminiPricingAndMigrationRobolectricTest.kt`):**
  - Verified golden debrief request defaults to `"gemini-helium"`, billing matches exact rates across Carbon/Helium/Flash, implicit legacy `"gemini-4-carbon"` upgrades automatically to `"gemini-helium"`, explicit `debriefModelUserSelected = true` overrides (including `"gemini-4-carbon"`) are preserved, and retired `"gemini-4-argon"` still migrates to `"gemini-helium"`.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 448/448 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.16% (16,544/17,386), INSTRUCTION 91.67% (118,654/129,439), BRANCH 74.75%, METHOD 85.15%, CLASS 99.09% |
| `:core:evalSavedSets` | PASS | 65/71 shown rep count; 0 regressions against baseline v6 |
| `:app:testDebugUnitTest` | PASS | 255/255 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,109,516 bytes (253.8 MiB) |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- **Tail latency outlier on `gemini-helium LOW`:** One of 14 benchmark sets (`set 52`) took `143 s` (`MEDIUM` stayed `≤ 93 s` with 0 retries); users can toggle `thinkingLevel` or switch back to `gemini-4-carbon` in Settings at any time.
- **Phone-rule noise & prompt independence:** Follow-up A/B testing (`BLIND_VIDEO` vs `ADVISORY_NO_FLAGS` on `gemini-helium`) confirmed pure blind video raises precision to `75.0%` (`4/4` clean sets clean) at the cost of fine-geometry recall (`16.7%`); pruning `0%`-precision phone rules and switching `GROUND TRUTH RULE` to visual verification is tracked as the next milestone after labelling the 8-set Part 2 holdout.
