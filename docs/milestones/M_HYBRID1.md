# Milestone `M_HYBRID1` — Calibrated Hybrid Debrief Prompt & Allowlisted Candidate Flags (`ADR 17`)

**Date:** 2026-12-25  
**Owner approval:** Approved in conversation ("yes, implement M_HYBRID1 and install it on my Pixel phone").  
**Requirements:** `GEM-2`, `GEM-19`, `CUE-7`, Section 0 #3.  
**ADR impact:** Adds [`ADR 17`](../adr/0017-calibrated-hybrid-debrief-prompt-and-candidate-flags.md) (*Calibrated Hybrid Debrief Prompt and Allowlisted Candidate Flags*); complements `ADR 1`, `ADR 12`, `ADR 13`, `ADR 15`, and `ADR 16` without superseding any accepted ADR.

## 1. Evidence & what was built

Following completion of **Stage 1 blind per-rep human fault labelling across all 22 benchmark sets** (`14/14` Part 1 fault-bearing test sets + `8/8` Part 2 clean holdout sets = `234` scorable cells, `19` `?` angle-ambiguous cells, `18` catalog positives, `12` clean sets), a 66-call head-to-head benchmark on `gemini-helium` (`0` busy/503 errors, `$6.0758` total spend) compared today's shipped prompt (`PROD_CURRENT LOW`) against the calibrated hybrid prompt (`LOW` & `MEDIUM`) on identical clips and `M_DEPTH3` phase stills (up to 24/set):

| Arm (`gemini-helium`) | Valid | Exact Reps | True Lift | TP | FP | FN | Precision | Recall | **F1** | Clean Sets Clean | Med TTFS | Med Total | Avg In Tok | Avg Cost/Set |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `PROD_CURRENT` (`LOW`) | 21/22 | 20/21 | 21/21 | 9 | 28 | 9 | 24.3% | 50.0% | **32.7%** | 1/11 (9%) | 14.1 s | 18.4 s | 51,874 | $0.0941 |
| **`CALIBRATED_HYBRID` (`LOW`)** | **22/22** | 21/22 | **22/22** | 5 | **2** | 13 | **71.4%** | 27.8% | **40.0%** | **11/12 (92%)** | **11.2 s** | **13.0 s** | **46,123** | **$0.0830** |
| `CALIBRATED_HYBRID` (`MEDIUM`) | 22/22 | 22/22 | 22/22 | 6 | 5 | 12 | 54.5% | 33.3% | **41.4%** | 8/12 (67%) | 18.8 s | 20.5 s | 46,123 | $0.0983 |

Key results on the 8-set clean Part 2 holdout: `CALIBRATED_HYBRID (LOW)` produced **0 scorable FPs (`8/8` clean sets kept clean)** vs `9` FPs (`1/7` clean) for `PROD_CURRENT (LOW)`, and eliminated **5/5** SSB box-squat `SQ-12` visual false positives.

**Code & doc changes:**

- **`core/.../config/Thresholds.kt`:**
  - Added named Settings threshold `gemCalibratedHybridPromptEnabled = 1.0` (`calibratedHybridPromptEnabled`, surfaced under **Gemini & Storage**).
- **`core/.../gemini/KinematicJsonBuilder.kt`:**
  - Left `KinematicSetPayload` / `KinematicRepPayload` untouched so Room DB persistence, bar-path overlays, History, Trends, and corpus export preserve all data.
  - Added `CalibratedHybridSetPayload` / `CalibratedHybridRepPayload`, `CALIBRATED_HYBRID_CANDIDATE_FLAG_ALLOWLIST = setOf("BP-6", "SQ-3", "DL-7")`, and `buildDebriefJsonString(payload, thresholds)` omitting `bar_path_cm`, raw `key_angles`, and unfiltered `fault_flags` (emitting `candidate_flags` only for allowlisted IDs, plus `SQ-1` and `squat_depth_relative_to_knee_cm` only when `sq1PhoneDepthEnabled` is explicitly turned on; falling back byte-for-byte to `buildJsonString` when disabled).
- **`core/.../gemini/GeminiContract.kt`:**
  - Parameterized `buildStaticCoachingPrefix(calibratedHybrid = ThresholdConfig.DEFAULTS.calibratedHybridPromptEnabled)` with `VISUAL VERIFICATION RULE`, clean-set `0 to 3 issues` `SCOPE RULE`, updated `Step 1`, and the SSB / box-squat `SQ-12` visual guard while retaining the legacy prefix when `calibratedHybrid = false`.
  - Added `CALIBRATED_KINEMATICS_HEADER`, `LEGACY_KINEMATICS_HEADER`, and `GeminiDynamicPromptParams.calibratedHybridPrompt`.
- **`app/.../gemini/GeminiClient.kt` & `app/.../pipeline/OfflinePosePass.kt`:**
  - Wired `DebriefRequest.calibratedHybridPrompt` through `buildGenerateContentJson`, `buildRedactedInspectorPreview` (including `"calibratedHybridPrompt"` in preview JSON), and all debrief JSON construction paths (`KinematicJsonBuilder.buildDebriefJsonString`).
- **ADR & Docs:** Added `docs/adr/0017-calibrated-hybrid-debrief-prompt-and-candidate-flags.md`, updated `docs/adr/README.md` and `docs/TRACEABILITY.md`.

## 2. Tests & mutation checks

- **Core unit tests (`CalibratedHybridPromptTest.kt`, `GeminiRequestLayoutAndCacheControlTest.kt`, `PreviousSetRuleTest.kt`):**
  - Verified `gemCalibratedHybridPromptEnabled` default, Settings descriptor, and map round-trip; verified compact JSON omits `bar_path_cm` / `key_angles` / noisy flags, retains allowlisted `candidate_flags`, honors `sq1PhoneDepthEnabled` opt-in, restores full legacy JSON when disabled, and preserves Room `KinematicSetPayload`; verified `VISUAL VERIFICATION RULE`, SSB `SQ-12` guard, and dynamic headers.
- **App integration / Robolectric tests (`GeminiContractIntegrationTest.kt`, `DepthNotMeasuredRobolectricTest.kt`):**
  - Verified request payload & Request Inspector preview switch cleanly between calibrated hybrid and legacy modes; verified `DepthNotMeasuredRobolectricTest` under both calibrated hybrid default (filtering noisy `SQ-2` and omitting `bar_path_cm`) and legacy override.
- **Mutation checks:** **6/6 caught** (`M1_default_off`, `M2_invert_hybrid_json`, `M3_leak_noisy_dl10`, `M4_drop_sq1_optin`, `M5_ignore_prefix_flag`, `M6_ignore_dynamic_header`), byte-identical source restore verified via SHA-256.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 452/452 passed in 62 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.15% (16,643/17,491), INSTRUCTION 91.65% (119,272/130,138), BRANCH 74.79%, METHOD 85.04%, CLASS 99.10% |
| `:core:evalSavedSets` | PASS | 65/71 shown rep count; 0 regressions against baseline v6 |
| `:app:testDebugUnitTest` | PASS | 256/256 passed in 34 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,109,516 bytes (253.8 MiB), SHA-256 `d0fd2d2407c9826b…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- **Recall vs. precision trade-off (`CUE-7`):** Removing noisy phone rules cut false positives by `93%` (`28 → 2`, `71.4%` precision) while lowering recall from `50.0%` to `27.8%` on subtle low-resolution visual faults (`OP-4/6` front rack, mild `DL-10` lockout lean, `DL-12` rounding). Expanding human-labelled sets (Part 3+) toward Stage 3 fine-tuning remains the path to recover recall without reintroducing false alarms.
- **Oblique deadlift `DL-7` candidates:** On Part 2's 5 oblique deadlifts (`sets 78–82`), `DL-7` fired on `?` angle-ambiguous cells via `candidate_flags` and `hip_vs_shoulder_rise_ratio`. Future calibration can gate `DL-7` strictly to true side-view angles.
