# Milestone `M_PLT2` — Decoupled All-Plate-Size Plate-First Kinematics (`PLT-9..PLT-13`)

**Date:** 2026-11-26  
**Owner Approval:** Approved 2026-11-26 following Nov 24 workout review (`set 70` Close-Grip Bench missed Bar Path / Reps & Speed due to MediaPipe `LIFTER_LOST` + Gemini `observed_rep_count` off-by-1 discarding `rep_times`; `set 66` OHP & `set 72` Incline Bench missed plate tracking due to transient single-model locator failure).

---

## 1. What Was Built (by PRD Requirement ID)

- **`PLT-9` — Pure plate-wave rep segmentation (zero MediaPipe, zero Gemini `rep_times` dependency):**
  - Added `BarbellPlateTracker.segmentRepsFromTrajectory(...)` and `segmentRepsFromYCm(...)` in `core/src/main/kotlin/com/example/formcoach/core/pose/BarbellPlateTracker.kt`: detects alternating peaks and valleys on the calibrated 1D vertical plate trajectory `y_cm(t)` using hysteresis (`pltWaveHysteresisCm = 12.0 cm`) and P75 ROM gating (`pltWaveMinRepRomCm = 20.0 cm`, `pltWaveMinRomFractionOfP75 = 0.55`). Automatically distinguishes top-start lifts (Back Squat, Bench Press, RDL) from bottom-start lifts (Overhead Press, floor Deadlift) and rejects short unrack/re-rack jitter.
  - Added `Session.trackBackwardChunk(...)` in `BarbellPlateTracker.kt` and upgraded `AndroidVideoPlateTrackRunner.trackViaMediaCodec(...)` in `app/src/main/java/com/example/formcoach/pipeline/VideoPlateTrackRunner.kt` to a bounded-memory two-pass pipeline: forward from the anchor frame (`<1 MB` single reusable RGB buffer), then chunked `1.5 s` backward passes (`<35 MB` peak RAM) over the full stored clip (capped at `90 s` around anchor for untrimmed videos).
  - Named thresholds `pltSmallPlateTargetWidthPx`, `pltWaveHysteresisCm`, `pltWaveMinRepRomCm`, and `pltWaveMinRomFractionOfP75` added to `ReviewOverlayThresholds`, `toMap()`, `ThresholdConfig`, and `fromMap()` in `core/src/main/kotlin/com/example/formcoach/core/config/Thresholds.kt` (surfaced in Settings).

- **`PLT-10` — Resilient anchor selection & 3-model plate-locator fallback:**
  - `GeminiContract.CoachReportValidationResult` (`core/src/main/kotlin/com/example/formcoach/core/gemini/GeminiContract.kt`) preserves strict `FB-3` `repTimes` (still empty when `observed_rep_count` disagrees) while retaining valid non-backwards ranges in `usableRepTimes` as optional anchor-timestamp hints.
  - Added `AndroidVideoPlateTrackRunner.findPeakMotionAnchorRawMs(...)` (`VideoPlateTrackRunner.kt`): scans the clip at ~2 fps (`90p` luma frame-diff energy) to pick a mid-rep peak-motion anchor frame directly on-device when `rep_times` is empty.
  - Added 3-model fallback chain (`plateLocatorModelId` → `flashModelId` → `debriefModelId`) in `OfflinePosePass.tryPlateTrackAndPersist(...)` (`app/src/main/java/com/example/formcoach/pipeline/OfflinePosePass.kt`), logging per-attempt usage to the Settings ledger and falling back automatically on transient 503/timeout failures.

- **`PLT-11` — One-tap Measure & Re-measure UI for every set with a video:**
  - Removed the `aiRepTimesJson` requirement from `canMeasurePlateSpeed` in `app/src/main/java/com/example/formcoach/ui/FormCoachApp.kt` and from `OfflinePosePass.trackPlateForExistingSet(...)`, enabling 1-tap `MeasureBarSpeedCard` on any unmeasured set with a stored video (including Nov 24 7:11 PM Close-Grip Bench `set 70`).
  - Added **"Re-measure from Barbell Plate"** (`btn_remeasure_from_plate`) inside **More options** in `FormCoachApp.kt` for non-`PLATE_TRACKED` sets with a video (enabling 1-tap plate upgrade on Nov 24 9:04 PM Incline Bench `set 72` and 6:23 PM OHP `set 66` while preserving overlapping MediaPipe joint angles and faults).
  - Updated `MeasureBarSpeedCard` copy (`app/src/main/java/com/example/formcoach/ui/FallbackComponents.kt`) to note support for all plate sizes and added a concise plate-visibility note in `FramingGuideCard` (`app/src/main/java/com/example/formcoach/ui/FramingComponents.kt`), preserving `TRK-3` (`"Tracking looks good."`) intact.

- **`PLT-13` — All plate sizes via 3-tier physical ruler & adaptive `360p` decode:**
  - Upgraded `PlateAnchorContract` (`core/src/main/kotlin/com/example/formcoach/core/gemini/PlateAnchorContract.kt`) prompt, schema, and parser with `estimated_diameter_cm` and `diameter_confidence` (`HIGH`/`MEDIUM`/`LOW`), instructing Gemini to box the largest outermost visible plate on the nearest sleeve down to `2.2%` frame height (covering 45 cm bumpers/45 lb iron down to 2.5 lb change plates). Backward-compatible with existing DB v10 `sets.ai_plate_box_json` (no DB migration required).
  - Added `BarbellPlateTracker.resolveScalePxPerCm(...)` implementing the 3-tier ruler:
    1. **Tier 1 (`standard_45cm`):** standard 45 cm Olympic bumper / 45 lb iron plate.
    2. **Tier 2 (`small_plate_estimated` / `small_plate_verified` / `standing_height_override`):** `HIGH`/`MEDIUM` estimated diameter (`10..44.9 cm`), cross-checked against resolution-normalized steady pose standing height (`scalePxPerCm / poseFrameHeightPx`).
    3. **Tier 3 (`standing_height_fallback`):** `LOW` confidence plate backed by steady pose standing height; rejects cleanly (`uncalibrated_non_standard_plate`, `CUE-7`) when neither plate diameter nor steady standing size is reliable.
  - Adaptive resolution in `VideoPlateTrackRunner`: automatically boosts decode short-edge to `pltSmallPlateTargetWidthPx` (`360p`) when the boxed plate height is `< 8%` of frame height.

- **`PLT-12` — Automated & real-video verification:**
  - Added `:core` unit tests in `BarbellPlateTrackerTest.kt` (`PLT-9` wave segmentation + unrack/re-rack rejection + DL/RDL/OHP; `PLT-13` 3-tier ruler & small-plate parsing) and `GeminiFallbackContractTest.kt` (`usableRepTimes` vs strict `FB-3` `repTimes`).
  - Added `:app` Robolectric integration & UI tests in `PipelineIntegrationTest.kt` (zero-`rep_times` wave tracking, 3-model fallback chain, small 10 lb metal plate, CUE-7 rejection, `trackPlateForExistingSet` with `aiRepTimesJson = null`) and `BenchBugsUiAndHistoryRobolectricTest.kt` (`MeasureBarSpeedCard` with `aiRepTimesJson = null`, `btn_remeasure_from_plate` in More options).

---

## 2. Gate Results & Verification Numbers (PRD Section 15.2)

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | **PASS** | 244 / 244 tests passed |
| `:core:jacocoTestCoverageVerification` | **PASS** | Line **93.75%** (`13705/14619`, threshold `>= 90%`), Instruction **90.15%**, Branch **70.34%**, Class **98.52%** |
| `:core:evalSavedSets` | **PASS** | **0 regressions** against baseline (`23/27` AI rep count, `9/9` AI lift across 43 reviewed sets) |
| `:app:testDebugUnitTest` | **PASS** | 125 / 125 tests passed |
| `:app:assembleDebug` | **PASS** | Clean APK build |
| `:app:compileDebugAndroidTestKotlin` | **PASS** | Clean compilation |
| `:app:checkNoAgplDependencies` | **PASS** | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | **PASS** | 0 real media/landmark files in repo |

### Production Pure-Kotlin `BarbellPlateTracker` Real-Video Verification (Zero MediaPipe, Zero Gemini `rep_times`)

Executed via compiled `:core/build/libs/core.jar` (`Session` forward + 1.5 s chunked backward + `extractReps(..., repWindowsRawMs = emptyList(), preferWaveSegmentation = true)`):

| Case | Lift | Ground Truth | Detected | Frame Lock | Scale Source | Runtime (JVM) | ROM / Speed Sample |
|---|---|---:|---:|---:|---|---:|---|
| `set_56` | Back Squat | 6 | **6 (EXACT)** | 100.0% | `standard_45cm` | 6458 ms | 62.0–65.4 cm · 0.45→0.38 m/s |
| `set_57` | Back Squat | 6 | **6 (EXACT)** | 100.0% | `standard_45cm` | 3573 ms | 67.0–70.8 cm · 0.56→0.50 m/s |
| `set_59` | Back Squat | 6 | **6 (EXACT)** | 100.0% | `standard_45cm` | 2092 ms | 64.4–69.4 cm · 0.48→0.41 m/s |
| `set_62` | RDL (`DEADLIFT`) | 8 | **8 (EXACT)** | 100.0% | `standard_45cm` | 3375 ms | 33.9–39.1 cm · 0.45→0.42 m/s |
| `set_63` | RDL (`DEADLIFT`) | 8 | **8 (EXACT)** | 100.0% | `standard_45cm` | 4532 ms | 32.1–38.2 cm · 0.39→0.36 m/s |
| `set_52` (45 cm green) | Floor Deadlift | 3 | **3 (EXACT)** | 100.0% | `standard_45cm` | 912 ms | 27.5–31.4 cm · 0.23/0.20/0.23 m/s |
| `set_52` (**5 lb blue change plate**, 360p) | Floor Deadlift | 3 | **3 (EXACT)** | 100.0% | `small_plate_estimated` | 514 ms | 30.2–32.0 cm · **0.22/0.21/0.22 m/s** |
| `set_54` | Overhead Press | 8 | **8 (EXACT)** | 100.0% | `standard_45cm` | 1404 ms | 45.9–54.3 cm · 0.49→0.33 m/s |
| `set_32` | Flat Bench | 8 | **8 (EXACT)** | 100.0% | `standard_45cm` | 3183 ms | 40.5–45.8 cm · 0.53→0.31 m/s |
| `set_70` (Nov 24 7:11 PM) | Close-Grip Bench | 6 | **6 (EXACT)** | 100.0% | `standard_45cm` | 831 ms | 39.4–43.0 cm · **0.49→0.30 m/s** |
| `set_66` (Nov 24 6:23 PM) | Overhead Press | 6 | **6 (EXACT)** | 100.0% | `standard_45cm` | 1985 ms | 56.1–62.2 cm · **0.36→0.24 m/s** |
| `set_72` (Nov 24 9:04 PM) | Incline Bench | 10 | **10 (EXACT)** | 100.0% | `standard_45cm` | 1412 ms | 39.5–43.3 cm · **0.44→0.21 m/s** |

**Total:** **12 / 12 exact rep counts**, **100.0% frame lock** across all 12 cases (11 real videos, 4 lifts, 4 plate colors + small 5 lb metal change plate agreeing within `0.01 m/s` of the 45 cm plate).

---

## 3. Not Run

- `:app:connectedDebugAndroidTest` — not run on the owner's live Pixel 9 to preserve real workout history (`sets 1–73`). Manual run against a dedicated emulator:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 4. Known Gaps & Open Items (PRD Section 19)

- **Offline-only / no-API-key barbell grounding (future Phase 2, not yet started):** Single-frame plate localization still requires one Gemini API call (~1,500 tokens, ~$0.0005). Fully offline sets (`UploadPolicy.NEVER` or no API key) still fall back to MediaPipe until an on-device plate detector (e.g., TFLite YOLOv8n/SSD) or optional tap-the-plate UI is approved in a future milestone.
- **Unlabeled non-standard plates without steady standing height (`CUE-7`):** If a lifter films an obscure non-standard plate with `LOW` diameter confidence AND MediaPipe cannot observe steady standing height, the app intentionally refuses to invent `m/s` and falls back to `AI_ESTIMATE`.
- **Section 19 corpus / eval:** Expanding real-video coverage to additional small-plate-only sets (e.g., 10 lb / 5 lb warm-up sets on bench/OHP) will further calibrate Gemini's `estimated_diameter_cm` accuracy across brands.
