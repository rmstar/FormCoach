# Milestone `M_FRM3` — Front/Rear Squat Framing Hint Parity & Pixel 9 Profiling

**Date:** 2026-12-26  
**Owner approval:** Approved in conversation (`"Let's do these 2 firset"` — Pixel 9 RAM/decode-vs-ONNX profile, `FramingEvaluator` hint fix, and `set 161` refresh on Pixel 9).  
**Requirements:** `FRM-4`, `DPT-4`, `SQ-11`, `ADR 19`, `PLT-2` (observability), `POSE-10` / hardware profiling.  
**ADR impact:** None — preserves existing architecture (aligns `FramingEvaluator`'s live camera-setup hint with `ADR 19`'s existing `sq11PhoneHipShiftEnabled` default and adds lightweight `System.nanoTime()` stage-breakdown `Log.i` counters with zero behavior change).

## 1. What was built

1. **Front/rear squat live framing hint parity (`FramingEvaluator.kt`, `FRM-4` / `DPT-4` / `SQ-11` / `ADR 19`):**
   - Added `SQUAT_FRONT_REAR_GUIDANCE_HIP_SHIFT_NOT_MEASURED` (`"Front/rear view — tracking depth & knee cave (use 20°–45° front-oblique or side for bar path)."`) and `SQUAT_FRONT_REAR_GUIDANCE_KNEE_CAVE_ONLY` (`"Front/rear view — tracking knee cave (use 20°–45° front-oblique or side for bar path)."`), matching `M_SQ2`'s `LiveCheckNotes.squatFrontRear` update.
   - Added `phoneMeasuresSquatHipShift: Boolean = true` to `FramingEvaluator.squatFrontRearGuidance` and passed `thresholds.phoneMeasuresSquatHipShift` at the `FramingEvaluator.evaluate` call site so `"& hip shift"` is omitted by default when `sq11PhoneHipShiftEnabled = 0.0`.
   - Kept `alternateViewNote` unchanged (`"Front view (0°) is also supported to check knee cave & hip shift."`) because post-set AI review still evaluates hip shift from front/rear video.
   - Updated `SquatDepthNotMeasuredTest` to cover all four combinations of `sq1PhoneDepthEnabled` × `sq11PhoneHipShiftEnabled`.
2. **Zero-behavior-change stage-timing logs (`OnDevicePlateDetector.kt`, `VideoPlateTrackRunner.kt`, `PLT-2`):**
   - `OnnxDfinePlateDetector.getOrCreateSession`: logs `loadMs` for `env.createSession` (`Loaded offline D-FINE plate detector (41 MB) in Xms`).
   - `OnnxDfinePlateDetector.detectMovingPlate`: accumulates `System.nanoTime()` counters for `decodeCurr`, `decodeNbr` (`±350 ms` neighbors), `tensor`, `onnx` (`session.run`), and `post`, appended to the existing hit `Log.i` and printed on miss.
   - `VideoPlateTrackRunner.trackPlateMediaCodec`: accumulates `System.nanoTime()` counters (`pass1`, `pass2`, `codecDecode~=`, `yuv`, `track`, `extract`, `pass1Frames`, `pass2Frames`, `pass2Chunks`, `maxChunkFrames`) and emits one `PlateTrack profile …` `Log.i` before returning.
3. **Docs:** Updated `docs/TRACEABILITY.md`, `docs/TODO.md`, `docs/system-design/data.js`, and added `docs/milestones/M_FRM3.md`. *(Temporary read-only `PlateProfilerScratchTest.kt` was run against the Pixel 9 and deleted prior to commit; `com.example.formcoach.test` was uninstalled.)*

## 2. Pixel 9 hardware profile (read-only headless harness + live foreground check)

Measured on Pixel 9 (`2026-12-26`, APK `fb0b637efa150ee2…`) via a temporary headless `androidTest` harness that never launched `MainActivity` and never touched Room or DataStore (DB/DataStore SHA-256 verified byte-for-byte identical before and after both runs). Memory snapshots were polled every `50 ms` (`Runtime` Java heap, `Debug.getNativeHeapAllocatedSize`, `Debug.MemoryInfo.totalPss`, and `/proc/self/status` `VmRSS`/`VmHWM`, reported in binary `MiB` = `1024²` bytes).

### A. On-device D-FINE-Small (`41.38 MB` FP32 ONNX, `672×672`, `ALL_OPT`, 4 threads)

- **Cold idle baseline (pre-ONNX):** `java = 2.3 MiB`, `native = 7.1 MiB`, `PSS = 125.4 MiB`, `VmRSS = 295.7 MiB`, `VmHWM = 296.0 MiB`.
- **Cold session load (`env.createSession`):** **`614 ms`** (`6,249 ms` total cold phase including `5,363 ms` `detectMovingPlate` + setup).
- **Resident ONNX native heap (pinned in `cachedSession`):** `native` rose **`7.1 → 327.9 MiB` (`+320.8 MiB`)**, `PSS` rose **`125.4 → 346.9 MiB` (`+221.5 MiB`)**, `VmRSS` rose **`295.7 → 520.0 MiB` (`+224.3 MiB`)**.

| Clip (3 candidates each) | Total | `decodeCurr` | `decodeNbr` (`±350 ms`) | Total `OPTION_CLOSEST` | `tensor` | `onnx` (`session.run`) | `post` | Warm/Cold RAM `deltaPeak` |
|---|---|---|---|---|---|---|---|---|
| `set 161` cold (`37.6 s`) | `5,363 ms` | `872 ms` (`16.3%`) | `1,960 ms` (`36.5%`) | `2,832 ms` (`52.8%`) | `268 ms` (`5.0%`, JIT) | `2,157 ms` (`40.2%`, `719 ms/c`) | `78 ms` (`1.5%`) | `java +20.1`, `native +334.4`, `PSS +251.9 MiB` |
| `set 161` warm (`37.6 s`) | `4,893 ms` (`1,631/c`) | `831 ms` (`17.0%`) | `1,790 ms` (`36.6%`) | **`2,621 ms` (`53.6%`)** | `71 ms` (`1.5%`) | **`2,134 ms` (`43.6%`, `711 ms/c`)** | `35 ms` (`0.7%`) | `java +29.1`, `native +30.2`, `PSS +58.4 MiB` |
| `set 159` warm (`37.4 s`) | `4,856 ms` (`1,619/c`) | `594 ms` (`12.2%`) | `1,898 ms` (`39.1%`) | **`2,492 ms` (`51.3%`)** | `69 ms` (`1.4%`) | **`2,203 ms` (`45.4%`, `734 ms/c`)** | `61 ms` (`1.3%`) | `java +29.2`, `native +25.7`, `PSS +55.2 MiB` |
| `set 163` warm (`42.4 s`) | `5,042 ms` (`1,681/c`) | `721 ms` (`14.3%`) | `2,053 ms` (`40.7%`) | **`2,774 ms` (`55.0%`)** | `72 ms` (`1.4%`) | **`2,122 ms` (`42.1%`, `707 ms/c`)** | `41 ms` (`0.8%`) | `java +29.7`, `native +30.2`, `PSS +58.4 MiB` |

- `decodeNbr` (`597–684 ms` per pair) is `2.2–3.2×` slower than `decodeCurr` (`198–277 ms`) because `curr - 350 ms` forces a backward keyframe seek, and both neighbors are currently decoded even when `decoded.isEmpty()`.

### B. 2D plate tracker (`VideoPlateTrackRunner`, `270×480` = `129,600 px`)

| Clip & mode | Total | Pass 1 | Pass 2 (`maxCh=46f`) | `codecDecode~=` | `yuv` (`yuvImageToUprightRgb`) | `track` (CIE-Lab/NCC) | `extract` | RAM `deltaPeak` (`MiB`) |
|---|---|---|---|---|---|---|---|---|
| `set 161` headless, screen off (`1,137f`) | `64,641 ms` | `52,021 ms` (`953f`) | `12,526 ms` (`184f/5ch`) | `4,785 ms` (`7.4%`) | **`52,199 ms` (`80.8%`)** | `7,563 ms` (`11.7%`) | `94 ms` | `java +58.6`, `native +0.5`, `PSS +68.1` (`417.3` peak) |
| `set 159` headless, screen off (`1,138f`) | `69,527 ms` | `33,522 ms` (`587f`) | `35,996 ms` (`551f/12ch`) | `6,805 ms` (`9.8%`) | **`57,300 ms` (`82.4%`)** | `5,413 ms` (`7.8%`) | `8 ms` | `java +90.7`, `native +0.4`, `PSS +88.3` (`445.5` peak) |
| `set 163` headless, screen off (`1,285f`) | `88,217 ms` | `61,684 ms` (`917f`) | `26,525 ms` (`368f/9ch`) | `5,561 ms` (`6.3%`) | **`59,535 ms` (`67.5%`)** | `23,113 ms` (`26.2%`) | `7 ms` | `java +85.2`, `native +0.3`, `PSS +82.9` (`439.8` peak) |
| `set 161` live foreground, screen awake (`1,139f`) | `39,210 ms` | `9,407 ms` (`308f`) | `29,779 ms` (`831f/19ch`) | `5,340 ms` (`13.6%`) | **`27,703 ms` (`70.7%`)** | `6,143 ms` (`15.7%`) | `24 ms` | *(live app run; not polled)* |

- **Peak RAM vs. `< 35 MB` analytical bound:** Live Pass-2 chunk buffer is `46 × 270 × 480 × 3 = 17,884,800` bytes (**`17.1 MiB`** / `17.9 MB`), matching the `< 35 MB` analytical bound, with flat native delta (`+0.3–0.5 MiB`). Peak Java delta reaches `+58.6 to +90.7 MiB` because ART's lazy GC retains `~3–5` freshly allocated `17.1 MiB` dead chunk arrays between collections; `System.gc()` before every phase returned Java heap cleanly to **`2.4 MiB`** (zero leak). Overall process peak: **`445.5 MiB` PSS**, **`624.5 MiB` `VmHWM`**.
- **Bottleneck (deferred to a future approved milestone):** `yuvImageToUprightRgb` (`VideoPlateTrackRunner.kt`) executes 3 indexed direct `ByteBuffer.get(index)` calls per pixel (`388,800` calls/frame) plus per-pixel `when (rotationDeg)` and `Double` coordinate math, consuming `67.5–82.4%` of headless runtime (`70.7%` in the awake foreground run).

## 3. On-device install & `set 161` refresh (Pixel 9)

- Installed `app-debug.apk` (`266,122,876` bytes / `253.8 MiB`, remote SHA-256 `fb0b637efa150ee2…`, `versionCode=13`, `lastUpdateTime=2026-12-26 18:20:12`).
- Cold launch check: `Status: ok`, `LaunchState: COLD`, `TotalTime: 1,701 ms`, `0` crashes, DB/DataStore hashes identical prior to refresh.
- Triggered `set 161` (Dec 25 `8:53 PM` front-45° oblique High Bar Squat) refresh via `Request Inspector` → `static_8fps_low` → `Re-Send Selected Variant`:
  - Reused stored `cloud-sized 45cm plate` anchor with **`0` `M_PSZ3` cloud-sizing calls** (`PlateTrack: usable=true reps=3 lock=1.0 scale=1.4`).
  - `coach_reports` row `329`: `gemini-helium`, `deep`, `42,132` prompt / `437` output / `1,027` thought / `0` cached tokens, **`$0.0742`**, TTFS `20,791 ms`, latency `22,538 ms`, `observed_rep_count: 3`, `issues: []`, `compared_with_set_id: 160`.
  - `reps` (3/3 counted `PLATE_TRACKED`, matching prior plate metrics): Rep 1 `61.67 cm` / `0.34 m/s`, Rep 2 `61.90 cm` / `0.34 m/s`, Rep 3 `60.75 cm` / `0.26 m/s`; all 3 reps gated `SQ-3:oblique_view`, `SQ-7:oblique_view` alongside `SQ-1`/`SQ-4`/`SQ-6` not-measured entries.
  - `faults`: **`9 → 0`** (all 9 stale pre-`M_SQ2` `SQ-2`/`SQ-3`/`SQ-7` fault rows cleared).
  - 16-table SQLite diff: `PRAGMA integrity_check = ok`, `video_uri` `86 → 86`, `0` crashes, and **0 diffs outside `set 161`** (`sets` `-1/+1`, `reps` `-3/+3`, `faults` `-9/+0`, `coach_reports` `+1`, `sqlite_sequence` updated).

## 4. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 479/479 passed in 66 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.17% (17,088/17,955), INSTRUCTION 91.73% (122,108/133,116), BRANCH 75.21% (10,066/13,384), COMPLEXITY 65.10%, METHOD 84.91%, CLASS 98.52% |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 261/261 passed in 34 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,122,876 bytes (253.8 MiB), SHA-256 `fb0b637efa150ee2…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries aligned at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 5. Not run

- **`:app:connectedDebugAndroidTest` (full suite)** — not run (launches `MainActivity` against live Room DB/DataStore; skipped against the owner's personal Pixel 9). Only the temporary read-only `PlateProfilerScratchTest` methods were invoked via `-e class` before deletion. Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 6. Known gaps & Section 19 items encountered

- `yuvImageToUprightRgb` (`67.5–82.4%` headless / `70.7%` foreground of 2D tracker time) and eager `decodeNbr` (`±350 ms` `OPTION_CLOSEST` before checking `decoded.isEmpty()`) were intentionally left unchanged in `M_FRM3` and added to `docs/TODO.md` for a separate approved milestone.
- 60-minute continuous tripod battery & thermal soak (`adb shell dumpsys batterystats --reset`) remains pending.
