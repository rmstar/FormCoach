# Milestone `M_CUE3` — Directional Asymmetry Cues, `SQ-11` Gate (`ADR 19`), & Option 3A Rep-Card Clarity

**Date:** 2026-12-26  
**Owner approval:** Approved in conversation ("1. ... proceed straight throught to M_TRK1 and M_CUE3 afterward without pausing. 2. go with 3A 3. let's do 4A 4. yes").  
**Requirements:** `CUE-2`, `CUE-7`, `CUE-9`, `SQ-11`, `OP-8`, `BP-8`, `DPT-6`, Section 0 #3.  
**ADR impact:** Added [`ADR 19`](../adr/0019-suppress-unreliable-on-device-squat-hip-shift-check.md) (Accepted) and indexed it in `docs/adr/README.md`. `ADR 13` remains Accepted and unchanged (Option 3A keeps `ADR 13`'s no-depth-praise rule strictly intact).

## 1. Evidence & what was built

1. **Non-directional asymmetry cues (`SQ-11`, `OP-8`, `BP-8`):** `Geometry.frontLateralHipShiftCm` already computed the signed shift (`+` = lifter's anatomical left, `−` = anatomical right, invariant to front vs. rear view), and `FaultDisplayNames` already had directional helpers. However, `CueArbiter`, `LiveCoachingSession`, `RepAnnotationBuilder`, `NextSetFocusBuilder`, `VideoIssueTargets`, and `FormCoachApp` (rep cards, issue cards, voice-cue dialog) omitted `measuredValue` and fell back to `"Drive evenly through both feet."` / `"Hips shifted to one side"`. Additionally, `FaultDisplayNames.directionalCueFor` overwrote AI-supplied `fallbackCue` text with generic even-pressure text whenever `measuredValue == null`.
2. **On-device `SQ-11` false-alarm rate (`ADR 19`):** Across saved recordings, on-device `SQ-11` fired on `75/104` (`72%`) counted rear-view squat reps (`23/25` sets), with spikes up to `+21.86 cm` / `−27.22 cm` from single-frame BlazePose ankle-span collapses/swaps (`−144 px → −48 px` / `+104 px` at `0.92–0.99` visibility) under `maxBy { abs }`, plus sustained bottom hip-dot drift (`+4.69 cm` median on `set 159` rep 2; `+5.39 cm` on `set 162` rep 1) on visually centered squats where independent `gemini-helium` review reported centered hips.
3. **Option 3A rep-card clarity (`SQ-1`, `SQ-4`, `SQ-6`):** Under `ADR 13`, on-device squat depth, heel lift, and lockout stay off by default. On side/oblique sets that completed a real AI video review without flagging those faults, the rep card previously printed `"Depth: not measured"` / `"Heels & stand tall: not measured"`, making it look like nothing had checked them even when Gemini reviewed the video.

**Code & doc changes:**

- **`core/.../config/Thresholds.kt`:** Added `sq11PhoneHipShiftEnabled = 0.0` (and `phoneMeasuresSquatHipShift` getter) surfaced under **Back Squat** (`ratio`).
- **`core/.../rules/RulesEngine.kt`:** Added `SquatHipShiftNotMeasured` (`SQ-11:hip_shift_not_measured`) mirroring `SquatDepthNotMeasured` / `SquatHeelsNotMeasured` / `SquatLockoutNotMeasured`; when `phoneMeasuresSquatHipShift` is `false` on `FRONT_REAR` squats, records `SQ-11:hip_shift_not_measured` and skips emitting `SQ-11`.
- **`core/.../overlay/FaultEvidenceCalculator.kt` & `RepAnnotationBuilder.kt`:** Added `HIP_SHIFT_NOT_MEASURED_REASON`; suppresses pose-derived `SQ-11` drawings (and stored non-visual-only overlays) when `phoneMeasuresSquatHipShift` is `false`; forwards `measuredValue` into `RepAnnotationBuilder.build` / `cueFor`.
- **`core/.../cues/CueLibrary.kt`, `CueArbiter.kt`, & `core/.../live/LiveCoachingSession.kt`:** Added four imperative `≤ 12`-word directional between-rep cues (`SQ11_SHIFT_LEFT_CUE`, `SQ11_SHIFT_RIGHT_CUE`, `UNEVEN_PRESS_RIGHT_LAGGED_CUE`, `UNEVEN_PRESS_LEFT_LAGGED_CUE`) pre-cached in `allCacheablePhrases()` (`SoundPool`, `CUE-9`), plus `directionalBetweenRepCueFor` / `spokenBetweenRepCueFor` wired across live speech, escalation tips, rep cards, and cue logs.
- **`core/.../rules/FaultDisplayNames.kt` & `NextSetFocusBuilder.kt`:** Added `hasExplicitSide`, `consensusSignedValue` (returns max-abs only when all non-zero values share one sign; `null` on mixed sides), and `parseMeasuredValueFromTriggerValues`. Updated `directionalCueFor` to share `CueLibrary`'s directional strings when `measuredValue` is non-zero and preserve explicit `left`/`right` AI fallback cues when `measuredValue == null`. Updated `NextSetFocusBuilder.build` to accept `measuredValuesByFaultId` for `IssueSource.MEASURED` issues while leaving visual AI issues untouched.
- **`core/.../gemini/GeminiContract.kt`:** Added `hipShiftMeasuredOnPhone` to `SquatDepthContext` (default `true` for backward compat, populated from `thresholds.phoneMeasuresSquatHipShift`), appended `SQUAT_HIP_SHIFT_NOT_MEASURED_LINE` when off, and instructed the static coaching prefix to state the lifter's `LEFT` or `RIGHT` side explicitly in both `title` and `correction_cue` for all left/right asymmetry faults (`SQ-11`, `SQ-8`, `BP-8`, `OP-8`).
- **`app/.../ui/FallbackComponents.kt`:** Added Option 3A neutral constants (`DEPTH_NO_AI_FLAG`, `HEELS_NO_AI_FLAG`, `LOCKOUT_NO_AI_FLAG`, `HEELS_AND_LOCKOUT_NO_AI_FLAG`), `hasRealAiReview`, and `aiFlaggedRepIndices`. On side/oblique sets with a real AI review (never `rules_only`, never `FRONT_REAR`), shows `"…: not measured on phone · no AI flag"` only for reps where AI did not flag the corresponding fault (never praises depth).
- **`app/.../ui/VideoIssueTargets.kt` & `FormCoachApp.kt`:** Wired `consensusSignedValue` into grouped video issue targets, `NextSetFocusBuilder`, and measured issue cards; wired per-rep `FaultEntity.measuredValue` into rep-card labels; wired `parseMeasuredValueFromTriggerValues` into the Voice Cues dialog; preserved explicit-side AI cues on Video-tab AI captions; and passed `hasRealAiReview`, `isFrontOrRearView`, and `aiHeelsFlaggedRepIndices` / `aiLockoutFlaggedRepIndices` into `RepCardDepthTexts`.
- **Docs:** Added `docs/adr/0019-suppress-unreliable-on-device-squat-hip-shift-check.md`, updated `docs/adr/README.md`, updated `docs/TRACEABILITY.md`, and added `docs/milestones/M_CUE3.md`.

## 2. Tests

- **New core tests (`DirectionalAsymmetryAndHipShiftTest.kt`, 5 tests):** Word limits/imperative phrasing/`SoundPool` cache inclusion, `CueArbiter` speech & 3rd-rep escalation for `SQ-11`/`OP-8`/`BP-8`, `FaultDisplayNames` AI side preservation / `consensusSignedValue` / `parseMeasuredValueFromTriggerValues`, `NextSetFocusBuilder` & `RepAnnotationBuilder` forwarding, and `sq11PhoneHipShiftEnabled` default-off / round-trip / prompt / `presentable` overlay stripping.
- **Updated core tests:** `SquatVariantAndRulesTest` (default-off `SQ-11:hip_shift_not_measured` + opt-in `1.0`), `SquatTrackingRobustnessTest` (`HIP_SHIFT_NOT_MEASURED_REASON` on `FRONT_REAR` when off, `null` when on), `SquatDepthNotMeasuredTest` (`hipShiftMeasuredOnPhone = false`).
- **New & updated app Robolectric tests:** `DepthStep2AndStillsRobolectricTest` (new `M_CUE3` test covering the Option 3A helper matrix including AI-flagged `SQ-4` suppression of `no AI flag`, `buildVideoIssueTargets` same-sign vs. mixed-sign consensus, and Compose rep-card rendering of `"⚠ Hips shifted toward your left side"`), plus opt-in `sq11PhoneHipShiftEnabled = 1.0` / `DEPTH_NO_AI_FLAG` alignment in `DepthNotMeasuredRobolectricTest`, `FormCoachUiFlowRobolectricTest`, `IssueDrawingGateRobolectricTest`, `PipelineIntegrationTest`, and `RemeasureFromPlateRobolectricTest`.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 473/473 passed in 65 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.07% (16,951/17,830), INSTRUCTION 91.66% (121,343/132,383), BRANCH 75.06% (9,971/13,284), COMPLEXITY 64.99%, METHOD 84.92%, CLASS 98.52% |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 256/261 on initial full run + all 4 updated legacy test classes re-run PASS (zero production code changes; 261/261 across 34 classes) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,122,864 bytes (253.8 MiB), SHA-256 `7d5ac8927f2eec2c…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed (`stored=true`) at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run (launches `MainActivity` against live DB/DataStore; skipped against the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- `SQ-8` (knee cave) still computes `max(left, right)` in `Geometry.kt` without storing a signed left/right side on-device; AI-reported `SQ-8` now prompts explicitly for `LEFT` or `RIGHT`.
- Multi-set trend summaries (`LongitudinalTrendsCalculator`) aggregate across sets without per-set signed directions, so generic titles remain when no directional AI cue is present.
- Re-enabling on-device `SQ-11` by default waits on human-labelled rear-view squats (Part 3) and either a more reliable pose backend or a Stage 4 on-device classifier (`ADR 15`).
