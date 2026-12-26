# Milestone `M_DL7` — True Side-View Gate for `DL-7` & Active-Rep View Angle

**Date:** 2026-12-25  
**Owner approval:** Approved in conversation ("then build M_DL7 as per the plan").  
**Requirements:** `DL-7`, `GEM-2`, `CUE-7`, `REC-7`, Section 0 #3.  
**ADR impact:** None — preserves existing architecture (routine rule-level camera-angle gate and wire-JSON consistency with `not_evaluated`, matching `M_HYBRID1` / `ADR 17` and `M_DEPTH2`).

## 1. Evidence & what was built

Auditing the saved landmark files across all 8 labelled deadlifts (`sets 25, 38, 52` in Part 1 + `sets 78–82` in Part 2) and 10 other `DL-7`-flagged deadlifts exposed two separate causes of `DL-7` firing on the 5 oblique Part 2 deadlifts (`sets 78–82`, all human-labelled `?` — "can't tell from this angle"):

1. **Hardcoded `0.30` floor in `FramingEvaluator.classifyViewAngle`:** `ThresholdConfig.frmSideViewMaxShoulderXDiffRatio` is `0.10`, but `FramingEvaluator.kt` clamps it with `maxOf(..., 0.30)`. Consequently, `sets 78–82` were classified as `SIDE` on `72.1%–89.8%` of frames, so a naive `cameraViewAngle != SIDE` check alone would have had zero effect.
2. **Clean 100% separation on pull-phase horizontal shoulder spread (`|x_L - x_R| / torsoLen`):**
   - **True side-view sets** (`25, 38, 52` TP, plus `8, 10, 115, 116`): **`0.026 – 0.155`** across every rep (`set 52` = `0.099, 0.155, 0.112`).
   - **Oblique `?` sets** (`78–82`, 30 reps): **`0.213 – 0.309`** across every rep.
   - Zero overlap, leaving a clean gap between `0.155` and `0.213` (midpoint `0.184`).
3. **Raw ratio leakage into calibrated hybrid debrief JSON:** On `set 81`, the phone fired `0` `DL-7` flags, yet `CALIBRATED_HYBRID (LOW)` still emitted `DL-7(both)` because `CalibratedHybridRepPayload` sent raw `hip_vs_shoulder_rise_ratio` (`1.68` on rep 2) on every rep.
4. **Bonus `REC-7` lead-in bug caught by `PipelineIntegrationTest`:** `OfflinePosePass` previously passed the entire `localized.smoothedFrames` (including up to 90 s of walk-in facing the tripod) into `SquatVariantClassifier.dominantViewAngle(...)` on deadlifts, flipping a true side-view deadlift out of `SIDE` on 90 s lead-ins.

`FramingEvaluator.classifyViewAngle` itself was left untouched so squat, bench, and overhead-press framing thresholds do not shift.

**Code & doc changes:**

- **`core/.../config/Thresholds.kt`:**
  - Added named Settings threshold `dl7MaxShoulderXDiffRatio = 0.18` (surfaced under **Deadlift**, unit `ratio`; `0.0` disables the oblique gate).
- **`core/.../rules/RulesEngine.kt`:**
  - Added `DL7_OBLIQUE_VIEW_REASON = "oblique_camera_view"` and `internal fun medianShoulderXDiffRatio(frames: List<PoseFrame>): Double?` computing median `|x_L - x_R| / torsoLen` in pixels across pull-phase (`toKneeFrames`) frames with `torsoLenPx > 10.0`.
  - In `evaluateDeadliftRep`, when `dl7MaxShoulderXDiffRatio > 0.0` and either `cameraViewAngle != CameraViewAngle.SIDE` or median pull-phase shoulder spread exceeds `dl7MaxShoulderXDiffRatio`, records `NotEvaluatedReason("DL-7", "oblique_camera_view")` and skips firing `DL-7`.
- **`core/.../gemini/KinematicJsonBuilder.kt`:**
  - In `buildDebriefJsonString`, sets `CalibratedHybridRepPayload.hipVsShoulderRiseRatio = null` (and suppresses any legacy `DL-7` entry from `candidate_flags`) whenever `DL-7` is listed in `rep.notEvaluated`. Leaves Room's `KinematicRepPayload` and the legacy serializer untouched.
- **`app/.../pipeline/OfflinePosePass.kt`:**
  - Updated all 3 `SquatVariantClassifier.dominantViewAngle` fallback call sites to prefer active `segmentedReps.flatMap { it.frames }` (falling back to `localized.smoothedFrames` only when no rep frames exist), preserving `REC-7` lead-in invariance across 0 s / 15 s / 90 s walk-ins.
- **Docs:** Updated `docs/TRACEABILITY.md` and added `docs/milestones/M_DL7.md`.

## 2. Tests & mutation checks

- **Core unit tests (`DeadliftDl7ObliqueGateTest.kt`, 4 tests):**
  - Verified `dl7MaxShoulderXDiffRatio` default `0.18`, map round-trip (`0.0` and custom `0.22`), and `Deadlift` Settings descriptor (`ratio`).
  - Verified `DL-7` fires on true side view (`0.14 <= 0.18`), is suppressed with `oblique_camera_view` on `OBLIQUE` and `FRONT_REAR` angles even at tight spread, is suppressed on `SIDE` angle when pull spread is `0.25 > 0.18` (mirroring `FramingEvaluator`'s `0.30` floor), and fires again when disabled (`0.0`).
  - Verified calibrated hybrid debrief JSON omits `hip_vs_shoulder_rise_ratio` and `DL-7` `candidate_flags` when `DL-7` is in `not_evaluated` while keeping Room `KinematicRepPayload`, the legacy serializer, and evaluated side-view reps intact.
  - Verified `medianShoulderXDiffRatio` on empty and even-length frame lists.
- **App regression:** `PipelineIntegrationTest` verified 0 s / 15 s / 90 s lead-in invariance with close-up walk-ins and passers-by produces identical `[2:DL-7]` faults.
- **Mutation checks:** **6/6 caught** (`M1_default_off`, `M2_raise_threshold_to_0_30`, `M3_drop_angle_check`, `M4_drop_spread_check`, `M5_leak_hip_ratio`, `M6_leak_dl7_candidate`), SHA-256 byte-identical source restore verified across all 3 mutated files.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 463/463 passed in 64 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.11% (16,841/17,706), INSTRUCTION 91.63% (120,519/131,526), BRANCH 74.91% (9,851/13,151), COMPLEXITY 64.86%, METHOD 84.86%, CLASS 98.51% |
| `:core:evalSavedSets` | PASS | 65/71 shown rep count (1 kept against false-rep flag, 4 plate stood alone); 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 260/260 passed in 34 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,108,728 bytes (253.8 MiB), SHA-256 `34f7716d219b0165…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed (`stored=true`) at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run (launches `MainActivity` against the live DB/DataStore; skipped against the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- **Threshold calibration pending Part 3 labels:** `0.18` sits midway between `0.155` (widest observed side-view pull) and `0.213` (narrowest observed `?` oblique pull). Re-check once Part 3's 20 deadlift/RDL sets are labelled, and adjust `dl7MaxShoulderXDiffRatio` in Settings if any genuine side-view pull exceeds `0.18`.
- **Visual-only Gemini `DL-7` calls:** Omitting `DL-7` `candidate_flags` and `hip_vs_shoulder_rise_ratio` removes phone-induced nudges on oblique pulls, while still permitting Gemini to report a visually unmistakable fault if it can clearly see one (a paid re-run on `sets 78–82` was not requested).
