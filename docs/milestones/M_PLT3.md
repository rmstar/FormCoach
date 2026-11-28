# Milestone `M_PLT3` — Offline On-Device Barbell Plate Detection & 1-Tap Plate Picker (`PLT-14..PLT-18`)

**Date:** 2026-11-26  
**Owner Approval:** Approved 2026-11-26 following `M_PLT2` (`PLT-9..PLT-13`) and the 11/11 real-video offline D-FINE benchmark.

---

## 1. What Was Built (by PRD Requirement ID)

- **`PLT-14` — On-device Apache-2.0 plate detector & motion-gated moving-plate selector:**
  - Added MIT-licensed `com.microsoft.onnxruntime:onnxruntime-android:1.32.0` (`gradle/libs.versions.toml`, `app/build.gradle.kts`, `app/proguard-rules.pro`, `THIRD_PARTY_NOTICES.md`).
  - Added Gradle task `:app:downloadPlateDetectorModel` staging Apache-2.0 `aguxez/snap-plate-dfine-small-v87-gt25` (`plate_detector_dfine.onnx`, 41.38 MB FP32, SHA-256 `b01028663e128c04449daee161c8e60d982b923d413093c293bdc2a9e7dbe084`) into untracked `app/src/main/assets/` (`.gitignore` excludes `*.onnx`).
  - Created `core/src/main/kotlin/com/example/formcoach/core/pose/OfflinePlateSelector.kt` (pure Kotlin, zero Android/ONNX deps): decodes D-FINE `672×672` aspect-preserving padded outputs back to source normalized coordinates, rejects oversized lifter/bench boxes via pixel aspect ratio + physical plate geometry, rejects stationary rack storage plates via local frame-difference motion energy (`pltOfflineMinMotionEnergy = 8.0`), and ranks moving plates to select the nearest outer barbell plate.
  - Created `app/src/main/java/com/example/formcoach/pipeline/OnDevicePlateDetector.kt` (`OfflinePlateDetector` + `OnnxDfinePlateDetector`): lazily memory-maps `plate_detector_dfine.onnx` from `filesDir/models/`, runs D-FINE on up to 3 peak-motion `OPTION_CLOSEST` frames (early-exiting on frame 1 when `score >= 0.35 && motion >= 20.0`), and degrades gracefully when the ONNX asset is absent (`OSS-1`, `NFR-8`).
  - Upgraded `VideoPlateTrackRunner.kt` (`findPeakMotionAnchorCandidatesRawMs` returning up to 3 well-spaced active timestamps + `extractAnchorBitmap`).

- **`PLT-15` — Offline all-plate-size calibration (`CUE-7` compliant):**
  - `OfflinePlateSelector.buildOfflineAnchorBox(...)` cross-checks the detected plate height against steady MediaPipe standing height (`impliedDiameterCm = boxHeightFrac / poseScaleNormPerCm`): `35..55 cm` locks to the exact `45 cm` Olympic plate ruler; `12..34.9 cm` marks a small metal/change plate backed by the steady standing-height ruler (handling 35/25/10/5 lb plates offline). When standing height is unavailable (e.g., occluded bench while offline), uses configurable `pltOfflineDefaultPlateDiameterCm` (`45.0 cm` default; setting `0.0` enforces strict `CUE-7` rejection).

- **`PLT-16` — Offline-first set-end execution & mode setting:**
  - `OfflinePosePass.processRecordedSet` now executes plate tracking at set end **even when completely offline** (`UploadPolicy.NEVER`, airplane mode, or no Gemini API key) without making any cloud network calls (`allowCloudLocator = false`).
  - Added `PlateDetectionMode` (`OFFLINE_FIRST` default → automatic Gemini 3-model fallback only when online and offline detection misses; `GEMINI_FIRST`; `OFFLINE_ONLY`) plus named constants `pltOfflineMinScore`, `pltOfflineMinMotionEnergy`, `pltOfflineEarlyExitScore`, `pltOfflineEarlyExitMotion`, and `pltOfflineDefaultPlateDiameterCm` in `Thresholds.kt` and surfaced in **Settings** (`FormCoachApp.kt`, `"Plate Tracking"` threshold section).

- **`PLT-17` — Offline 1-tap "Pick Plate Manually" & diameter picker:**
  - Unlocked **Measure bar speed & path** (`MeasureBarSpeedCard`) and **Re-measure from Barbell Plate** (`btn_remeasure_from_plate`) without requiring a Gemini API key.
  - Created `app/src/main/java/com/example/formcoach/ui/PlatePickerDialog.kt`: shows an upright `OPTION_CLOSEST` mid-rep frame where the lifter taps the plate center, adjusts the rim ring slider, and chooses the plate diameter (`45 cm / 45 lb`, `36 cm / 35 lb`, `30 cm / 25 lb`, `23 cm / 10 lb`, `20.5 cm / 5 lb`) to measure 100% offline via `OfflinePosePass.trackPlateWithManualAnchor(...)` and `FormCoachViewModel.measurePlateWithManualAnchor(...)`.

- **`PLT-18` — Unit, Robolectric, 16 KB ELF, & real-video verification:**
  - Added `core/src/test/kotlin/com/example/formcoach/core/OfflinePlateSelectorTest.kt`.
  - Extended `PipelineIntegrationTest.kt` (100% offline `UploadPolicy.NEVER` + `geminiClient = null` set-end plate tracking + manual 23 cm 10 lb plate measurement) and `BenchBugsUiAndHistoryRobolectricTest.kt` (offline Measure card & `PlatePickerDialog` with `hasApiKey = false`).

---

## 2. Gate Results & Verification Numbers (PRD Section 15.2)

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | **PASS** | 248 / 248 tests passed (`+4` in `OfflinePlateSelectorTest`) |
| `:core:jacocoTestCoverageVerification` | **PASS** | Line **93.83%** (`13878/14791`, threshold `>= 90%`), Instruction **90.22%**, Branch **70.35%**, Class **98.55%** |
| `:core:evalSavedSets` | **PASS** | **0 regressions** against baseline |
| `:app:testDebugUnitTest` | **PASS** | 126 / 126 tests passed |
| `:app:assembleDebug` | **PASS** | Clean APK with staged `plate_detector_dfine.onnx` |
| `:app:compileDebugAndroidTestKotlin` | **PASS** | Clean compilation |
| `:app:verify16KbAlignment` | **PASS** | All `arm64-v8a` `.so` libraries (including `libonnxruntime.so` and `libonnxruntime4j_jni.so`) `stored=true`, `PT_LOAD p_align=0x4000` (16 KB aligned) |
| `:app:checkNoAgplDependencies` | **PASS** | 0 AGPL/GPL dependencies (ONNX Runtime is MIT; D-FINE model is Apache-2.0) |
| `:app:checkNoRealMediaInRepo` | **PASS** | 0 real media/landmark files in repo (`*.onnx` excluded via `.gitignore`) |

### 100% Offline End-to-End Real-Video Benchmark (Zero Gemini, Zero MediaPipe, Production Kotlin `BarbellPlateTracker`)

| Set | Lift | Ground Truth | Detected | Frame Lock | Detection Latency | ROM / Speed Sample |
|---|---|---:|---:|---:|---:|---|
| `set_56` | Back Squat | 6 | **6 (EXACT)** | 100.0% | 63 ms | 57.2–59.9 cm · 0.41→0.35 m/s |
| `set_57` | Back Squat | 6 | **6 (EXACT)** | 100.0% | 60 ms | 58.1–61.6 cm · 0.48→0.43 m/s |
| `set_59` | Back Squat | 6 | **6 (EXACT)** | 100.0% | 152 ms | 59.7–62.5 cm · 0.46→0.39 m/s |
| `set_62` | RDL (`DEADLIFT`) | 8 | **8 (EXACT)** | 100.0% | 164 ms | 32.0–37.6 cm · 0.42→0.40 m/s |
| `set_63` | RDL (`DEADLIFT`) | 8 | **8 (EXACT)** | 100.0% | 60 ms | 36.4–43.5 cm · 0.44→0.38 m/s |
| `set_52` | Floor Deadlift | 3 | **3 (EXACT)** | 100.0% | 57 ms | 44.9–45.8 cm · 0.36/0.30/0.37 m/s |
| `set_54` | Overhead Press | 8 | **8 (EXACT)** | 100.0% | 123 ms | 40.4–48.2 cm · 0.49→0.29 m/s |
| `set_32` | Flat Bench | 8 | **8 (EXACT)** | 100.0% | 110 ms | 38.4–43.7 cm · 0.51→0.30 m/s |
| `set_70` (Nov 24 7:11 PM) | Close-Grip Bench | 6 | **6 (EXACT)** | 100.0% | 57 ms | 34.3–37.7 cm · 0.42→0.24 m/s |
| `set_66` (Nov 24 6:23 PM) | Overhead Press | 6 | **6 (EXACT)** | 100.0% | 55 ms | 56.5–63.2 cm · 0.39→0.24 m/s |
| `set_72` (Nov 24 9:04 PM) | Incline Bench | 10 | **10 (EXACT)** | 100.0% | 56 ms | 39.4–42.0 cm · 0.43→0.21 m/s |

**Total:** **11 / 11 exact rep counts**, **100.0% frame lock**, **55–164 ms** detection latency (development Mac CPU, not the Pixel 9), **0 Gemini API calls**, **0 MediaPipe landmarks**.

> [!NOTE]
> Correction (2026-11-28): in this benchmark the detection step was a Python copy of the selector run with ONNX Runtime on the development Mac; only the tracker was the production Kotlin `BarbellPlateTracker`. The latency figures are Mac CPU timings. Detection latency on the Pixel 9 has not been measured.

---

## 3. Not Run

- `:app:connectedDebugAndroidTest` — not run on the owner's live Pixel 9 to preserve real workout history (`sets 1–73`). Manual command on a dedicated emulator:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 4. Known Gaps & Open Items (PRD Section 19)

- **APK size impact:** Staging `plate_detector_dfine.onnx` adds ~41 MB to the APK (kept out of git via `.gitignore` and staged via `:app:downloadPlateDetectorModel`). Dynamic INT8 quantization was benchmarked (`11.9 MB`) but lowered confidence (`0.47→0.25`) and ran slower on CPU (`88 ms` vs `58 ms`); static QDQ INT8 quantization with a gym calibration set or FP16 NNAPI/GPU EP could shrink APK size in a future optimization pass.
- **Small metal plates when completely occluded AND strictly offline:** If the lifter uses small 5 lb / 10 lb metal plates while completely offline AND MediaPipe cannot see steady standing height, `pltOfflineDefaultPlateDiameterCm` defaults to `45.0 cm` until the user either adjusts the default in Settings or taps **Pick Plate Manually** to choose `23 cm (10 lb)` / `20.5 cm (5 lb)` (or sets `pltOfflineDefaultPlateDiameterCm = 0.0` for strict `CUE-7` rejection).
- **Live in-set real-time plate tracking:** Currently runs post-set on the recorded video (~1–2 s total); live 30 fps camera-preview plate tracking (replacing MediaPipe's live rep counter during occluded sets) remains a potential future milestone.
