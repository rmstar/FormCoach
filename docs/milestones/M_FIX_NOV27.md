# Milestone `M_FIX_NOV27` — Bench Foot-End Variant & Zero-Loss Live Recording Fixes

Date: 2026-11-27
Requirements: `VAR-1`, `VAR-2`, `REC-2`, `REC-3`, `CUE-7`

## What Was Built
1. **Bench Press foot-end / low-visibility variant hardening (`VAR-1`, `VAR-2`, `CUE-7`):**
   - `core/src/main/kotlin/com/example/formcoach/core/state/BenchVariantClassifier.kt`:
     - Gated `isInclineDetected` on sufficient torso sample coverage (`>= 10` frames, and either counted reps or `>= 15` frames with `>= 35%` valid-frame coverage) so sparse black-on-black / low-visibility frames do not false-trigger `INCLINE_BENCH`.
     - Added `hasHighConfidenceTorsoTracking` (`SIDE` view + sufficient torso samples + counted reps) to `BenchClassificationResult` and updated `reconcileWithModelVariant` so oblique/foot-end kinematic perspective never overrides an explicit Gemini `FLAT_BENCH`.
   - `core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt`:
     - Added a bench-press prompt caution that foot-end/oblique camera angles foreshorten grip width and torso angle (and dark clothing on a black bench can obscure arm position), defaulting to `FLAT_BENCH` unless the bench backrest is visibly angled upward (`INCLINE_BENCH`) or both hands are unmistakably inside shoulder width (`CLOSE_GRIP_BENCH`).
2. **Zero-loss live recording finalization & warm-process orphan recovery (`REC-2`, `REC-3`):**
   - `app/src/main/java/com/example/formcoach/ui/FormCoachApp.kt` & `FormCoachViewModel.kt`:
     - Handed CameraX `stopRecordingAndAwaitFinalize(3_000L)` directly to `FormCoachController.startBackgroundLiveSetAnalysis` (`SupervisorJob` scope) via `beforeAnalyze`, so leaving/disposing `FramingAndActiveSetScreen` can never cancel MP4 finalization or drop a set.
     - Logged any background analysis failure instead of silently swallowing it.
     - Extracted `recoverOrphanedLiveSetVideosLocked()` and exposed `recoverOrphanedLiveSetVideosAsync()`, triggered on Home/History revisit (in addition to cold start) while respecting `LiveCaptureState.awaitCameraIdle()`.
     - Added an idempotent history repair in `reconcileAndRepairRealWorkoutHistoryLocked()` to restore unpinned `INCLINE_BENCH` sets whose Gemini report explicitly detected `FLAT_BENCH`.

## Gate Results (Section 15.2)
- `:core:test`: PASS (249/249 tests)
- `:core:jacocoTestCoverageVerification`: PASS — LINE **93.85%** (13894/14804, threshold >= 90%), INSTRUCTION **90.23%**, BRANCH **70.43%**, METHOD **81.76%**, CLASS **98.55%**
- `:core:evalSavedSets`: PASS — **0 regressions** against baseline (39/47 rep count, 13/15 bench variation, 0/14 false box squat, 49/49 missed reps)
- `:app:testDebugUnitTest`: PASS (127/127 tests, including new `REC-2 REC-3 VAR-1` controller finalize, flat bench repair, and orphan OHP recovery test)
- `:app:assembleDebug`: PASS
- `:app:verify16KbAlignment`: PASS (all `arm64-v8a` `.so` libraries `p_align=0x4000`, uncompressed)
- `:app:checkNoAgplDependencies`: PASS
- `:app:checkNoRealMediaInRepo`: PASS

## Known Gaps & Open Items (PRD Section 19)
- Foot-end black-on-black bench press still degrades on-device MediaPipe elbow/hand visibility (~41–45%) during `"Coach, check camera"`; offline D-FINE plate tracking already recovers all 4 reps cleanly at set end. Moving the camera slightly toward a 3/4 side angle improves both MediaPipe and Gemini visibility.
