# Milestone `M_PLT` — Gemini-Anchored 45 cm Barbell Plate Tracking (`PLT-1..PLT-8`)

**Date:** 2026-11-23  
**Approved plan:** Option A — Gemini (`rep_times` + single-frame `box_2d`) + color-agnostic, rotation-invariant 30 fps on-device 45 cm barbell plate tracking as the primary post-set measurement for every barbell set.

## 1. What Was Built (by Requirement ID)

- **`PLT-1` Single-frame plate localization & DB v10 cache:**
  - `core/.../gemini/PlateAnchorContract.kt`: request payload (`box_2d` `[ymin, xmin, ymax, xmax]` in `0..1000`, `is_standard_45cm`, `label`), response parser, strict box sanity validation, and `chooseAnchorTimestampRawMs(...)` selecting an unobstructed rep-1 frame.
  - `app/.../gemini/GeminiClient.kt`: `locateBarbellPlate(PlateLocatorRequest)` implemented in `RealGeminiClient` (header `x-goog-api-key`, 1 retry on 429/5xx, usage metadata), `RecordingGeminiClient`, and `FakeGeminiClient`.
  - `app/.../data/db/Entities.kt` & `FormCoachDatabase.kt`: `sets.ai_plate_box_json` added in DB v10 via idempotent `MIGRATION_9_10` (rehearsed on a backup of the live 58-set Pixel 9 database).
- **`PLT-2` Color-agnostic, rotation-invariant 30 fps streaming plate tracker:**
  - `core/.../pose/BarbellPlateTracker.kt`: pure-Kotlin `Session` (3D CIE-Lab `8x16x16` center-surround foreground-vs-rim likelihood + adaptively updated inscribed 70% RGB NCC + coarse/fine search + 2D parabolic sub-pixel refinement; `trackBackward` on pre-anchor buffer + `trackForward` streaming). Zero OpenCV dependency.
  - `app/.../pipeline/VideoPlateTrackRunner.kt`: exact-frame anchor JPEG extraction via `MediaMetadataRetriever` (`OPTION_CLOSEST`, never sync frame) + streaming `MediaExtractor`/`MediaCodec` (`YUV_420_888` -> upright 270p `RgbFrame` handling `0/90/180/270` rotation in `<25 MB` RAM) with `MediaMetadataRetriever` fallback.
- **`PLT-3` Per-rep kinematics from tracked 45 cm plate:**
  - `BarbellPlateTracker.extractReps`: `scalePxPerCm = plateHeightPx / pltStandardPlateDiameterCm (45.0)`, raw `t_rec` `PhaseTimestamps` (`REC-4`), durations, ROM (cm), mean concentric velocity over 10–90% upward travel, 0.20 s peak velocity, max horizontal drift (cm), and ~20 Hz `BarPathSampleCm`.
- **`PLT-4` Primary post-set barbell measurement:**
  - `core/.../gemini/SetTrustCheck.kt`: added `SetAnalysisSource.PLATE_TRACKED`, treated identically to `MEASURED`.
  - `app/.../pipeline/OfflinePosePass.kt`: runs plate tracking after Gemini review in `processRecordedSet` and `reanalyzeExistingSet`, writes counted `RepEntity` rows (preserving overlapping MediaPipe joint angles and `FaultEntity` rows), clears `countOnlyReps`, caches `aiPlateBoxJson`, and marks `PLATE_TRACKED`.
  - `app/.../ui/FallbackComponents.kt` & `FormCoachApp.kt`: treat `PLATE_TRACKED` as measured across Reps & Speed, Slowdown %, Effort, Bar Path, and Trends (no count-only card, no unmeasured notice).
- **`PLT-5` Safe fallback (`CUE-7`):**
  - Rejects non-standard plates (`isStandard45cm == false`), missing boxes, rep count mismatch, or `lockedRepFraction < pltMinLockedRepFraction (0.70)`; preserves MediaPipe measured reps or `AI_ESTIMATE`.
- **`PLT-6` Named constants & Settings:**
  - `ModelAndAppSettings.plateLocatorModelId` (default `gemini-4-hydrogen`) surfaced in Settings (`input_plate_locator_model_id`); `pltEnabled`, `pltStandardPlateDiameterCm`, `pltMinTrackConfidence`, `pltMinLockedRepFraction`, `pltTrackTargetWidthPx` in `ReviewOverlayThresholds` (surfaced in Settings › Thresholds). Usage logged in the usage ledger.
- **`PLT-7` No silent startup API backfill + one-tap on-demand backfill:**
  - Landmark-only `repairSetSegmentationFromLandmarks` never calls Gemini and preserves existing `PLATE_TRACKED` `RepEntity` rows.
  - Added `OfflinePosePass.trackPlateForExistingSet` + `MeasureBarSpeedCard` on older `AI_ESTIMATE` sets with stored `ai_rep_times_json` (reuses saved rep times with 0 full-video re-uploads, ~5 s).
  - Fixed Post-Set Review layout so `Reps & Speed`, `Bar Path`, and `Video` get full viewport height (moved `"Your Reps"` + legend inside `LazyColumn`, moved camera-follow / live-check notes into the `Coach` tab, and suppressed stale `"missed all reps"` AI count note on `PLATE_TRACKED` sets).

## 2. Offline Real-Video Verification (`PLT-8`, Pure-Kotlin `BarbellPlateTracker`)

Verified streaming pure-Kotlin `BarbellPlateTracker` on 6 real gym videos (270p upright RGB, single-frame `gemini-4-hydrogen` `box_2d` + `rep_times`, `<20 MB` RAM):

| Set | Lift & Angle | Plate Color | Frames | Lock % | Runtime (JVM) | Mean Speeds (m/s) | ROM (cm) |
|---|---|---|---|---|---|---|---|
| `set_56` | Back Squat (side; MediaPipe 0 reps) | Yellow | 1,284 | **100.0%** | 4.2 s | 0.46, 0.43, 0.44, 0.39, 0.42, 0.38 | 60.5–65.4 |
| `set_57` | Back Squat (oblique; MediaPipe 0 reps) | Yellow | 1,248 | **100.0%** | 3.1 s | 0.56, 0.53, 0.59, 0.56, 0.48, 0.50 | 65.8–70.0 |
| `set_59` | Back Squat (rear 3/4) | Yellow | 1,165 | **100.0%** | 1.3 s | 0.48, 0.53, 0.57, 0.50, 0.48, 0.41 | 63.2–67.6 |
| `set_62` | RDL (side; MediaPipe 0 reps) | Yellow | 810 | **100.0%** | 2.7 s | 0.45, 0.41, 0.45, 0.42, 0.44, 0.44, 0.45, 0.44 | 33.9–38.9 |
| `set_54` | OHP (front-oblique; MediaPipe `SIZE_UNKNOWN`) | Yellow | 655 | **100.0%** | 1.2 s | 0.50, 0.55, 0.54, 0.43, 0.43, 0.39, 0.37, 0.34 | 45.8–54.3 |
| `set_32` | Bench Press (pure side) | **Red** | 671 | **100.0%** | 3.0 s | 0.53, 0.49, 0.48, 0.44, 0.43, 0.44, 0.32, 0.31 | 40.5–45.8 |

Gemini 1-frame `box_2d` call (`gemini-4-hydrogen`): 6/6 succeeded in 3.6–15 s (~1,478 input tokens, ~72 output tokens, ~213–319 thought tokens).

## 3. Section 15.2 Gate Results

- `:core:test` — **PASS** (including 5 new tests in `BarbellPlateTrackerTest`).
- `:core:jacocoTestCoverageVerification` — **PASS**: Line coverage **93.75%** (13,487/14,386; gate ≥ 90%), Instruction coverage **90.16%** (96,081/106,564), Branch **70.36%**.
- `:core:evalSavedSets` — **PASS**: 0 regressions against baseline v4 (49 sets).
- `:app:testDebugUnitTest` — **PASS** (including new `PLT-1/4/5` pipeline integration test, `MIGRATION_9_10`, migration chain 1→10, and `PLT-4` Compose review screen test).
- `:app:assembleDebug` — **PASS**.
- `:app:compileDebugAndroidTestKotlin` — **PASS**.
- `:app:checkNoAgplDependencies` — **PASS**.
- `:app:checkNoRealMediaInRepo` — **PASS**.

### Not Run
- `:app:connectedDebugAndroidTest` — not run on the owner's Pixel 9 (would wipe live workout database). To run on an isolated emulator:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 4. Known Gaps & Open Items (PRD Section 19)

- Steep front/rear camera angles (`set_57`, `set_59`) have mild perspective foreshortening (~0.06–0.08 m/s absolute speed offset, while relative slowdown % across reps remains accurate).
- Non-45 cm plates (e.g. 10 lb/25 lb small-diameter iron plates) intentionally fall back (`PLT-5`) unless a future setting allows specifying custom plate diameter.
- Main post-set video review model remains `gemini-4-carbon`; switching the main video review model to `gemini-4-hydrogen` or another model remains gated by `FB-9`.
