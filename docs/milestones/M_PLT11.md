# Milestone `M_PLT11` — `BarbellPlateTracker.stepFrame` Scratch-Array & Template-Stats Reuse

**Date:** 2026-12-26  
**Owner approval:** Approved in conversation (`"confirmed"` after posting the `M_PLT11` plan).  
**Requirements:** `PLT-2`, `PLT-8`.  
**ADR impact:** None — preserves existing architecture (zero public API, threshold, algorithm, or numerical changes; 100% bit-exact output).

## 1. What was built

Inspection of `BarbellPlateTracker.kt` confirmed that `extractRgbPatch` (line 560) is called only once in `Session.init` (line 281), not per frame; the only per-frame array allocations in `stepFrame` were `pmap = FloatArray(roiW * roiH)` and `fineGrid = FloatArray(fineW * fineH)`. All changes live strictly inside `core/.../pose/BarbellPlateTracker.kt` (`Session`) with zero `:app` production edits:

1. **Per-frame scratch-array reuse (`PLT-2`):**
   - Added grow-only `pmapScratch: FloatArray` (reallocated only when `roiW * roiH` expands, tracked via `internal var pmapAllocCount` for testing; every cell in `0 until roiW * roiH` is written unconditionally before read).
   - Added fixed `fineGridScratch = FloatArray(FINE_GRID_MAX_SIZE)` (`9 × 9 = 81` floats, guarded by `require(fineW * fineH <= fineGridScratch.size)`).
2. **Cached flattened ellipse offsets (`PLT-2`):**
   - Added `ellOffScratch: IntArray` (`ellDy[k] * roiW + ellDx[k]`) keyed on `internal var ellOffRoiW`, rebuilt only when `roiW` changes (e.g. near frame edges).
3. **Cached template stats & pre-centered template (bit-exact, `PLT-2`):**
   - Added `private class TemplateStats` per tracking direction (`fwdTmplStats`, `bwdTmplStats`) storing `nccStep`, `tCount`, `tStd`, `tCentered: DoubleArray` (`tmpl[idx] - mean` in `Double`), and `updateCount`.
   - Recomputed only on `Session.init` (copied to `bwdTmplStats` via `copyFrom`), on `trackBackward` reset, and when `bestScore >= 0.62f` actually blends `tmpl`.
   - Switched `scoreAt`'s `iSum` accumulator from `Double` to exact `Long` before dividing by `max(1, tCount)` (overflow-proof and exact in IEEE-754 `Double`).
4. **Tests (`core/.../BarbellPlateTrackerTest.kt`, +2 tests, `PLT-2` / `PLT-8`):**
   - Edge → center → edge trajectory verifying `pmapAllocCount` grows only when the ROI expands (`0` allocations across subsequent centered and shrunk-ROI frames) and `ellOffRoiW` updates cleanly across edge transitions.
   - Both `nccStep = 1` (`radius = 12`, `≤ 900 px`) and `nccStep = 2` (`radius = 27`, `> 900 px`): verifies `fwdTmplUpdateCount` increments on `bestScore >= 0.62`, stays unchanged on occluded frames, and calling `trackBackward` twice after `bwdTmpl` mutates resets stats and produces identical `allSamples()`.

## 2. Read-only Pixel 9 profile (`M_PLT10` → `M_PLT11`, plus cumulative vs. `M_FRM3`)

Run on Pixel 9 (`2026-12-26`) with the identical read-only headless profiler across `sets 159 / 161 / 163` (`270×480`, 50 ms polling in binary `MiB`, continuous logcat capture; temporary `PlateProfilerScratchTest.kt` deleted and `com.example.formcoach.test` uninstalled afterward). Both `M_PLT10` and `M_PLT11` ran **100% in `Dozing` (`mWakefulness=3`)** (apples-to-apples).

- **DB & DataStore untouched:** `formcoach.db`, `formcoach.db-wal`, and `formcoach_settings.preferences_pb` SHA-256 hashes matched identically before install, after profiling, and after cold launch.
- **3/3 bit-exact rep parity across `M_FRM3` == `M_PLT10` == `M_PLT11`:** `set 161` `hash=270123414` (`3` reps), `set 159` `hash=663501766` (`3` reps), `set 163` `hash=645747800` (`2` reps) — all `lock=1.0000`, identical scales, frame counts, and D-FINE anchors.

| Clip (`270×480`, `Dozing`) | Java `deltaPeak` (`M_FRM3 → M_PLT10 → M_PLT11`) | vs. `M_PLT10` / `M_FRM3` | Tracker `PSS` peak (`MiB`) | Tracker `PSS` delta (`MiB`) | `track` (`M_PLT10 → M_PLT11`) | `total` (`M_PLT10 → M_PLT11`) |
|---|---|---|---:|---:|---:|---:|
| `set 161` (`37.6 s`, `5ch`) | `+66.6 → +54.7 → +21.2 MiB` | **`-61.2%`** / **`-68.2%`** | `420.5 → 411.7 → 379.9` | `+61.7 → +35.1` | `16,831 → 16,973 ms` (`+0.8%`) | `28,826 → 29,538 ms` |
| `set 159` (`37.4 s`, `12ch`) | `+86.2 → +39.8 → +25.7 MiB` | **`-35.4%`** / **`-70.2%`** | `440.7 → 399.3 → 377.1` | `+40.9 → +23.9` | `11,230 → 10,486 ms` (`-6.6%`) | `27,100 → 26,324 ms` |
| `set 163` (`42.4 s`, `9ch`) | `+83.8 → +61.7 → +28.9 MiB` | **`-53.2%`** / **`-65.5%`** | `437.4 → 417.5 → 379.0` | `+59.3 → +25.5` | `35,165 → 33,363 ms` (`-5.1%`) | `47,416 → 44,538 ms` |
| **3-clip summary** | peak `+86.2 → +61.7 → +28.9 MiB` | **`-53.2%`** / **`-66.5%`** | peak **`379.9 MiB`** (`-60.8`) | `+23.9–35.1` | `63.2 → 60.8 s` (**`-3.8%`**) | `103.3 → 100.4 s` (**`-2.8%`**) |

- **Process peaks (`M_FRM3 → M_PLT10 → M_PLT11`):** peak `PSS` `440.7 → 429.6 → 416.4 MiB` (now peaked during D-FINE inference, not tracking); `VmHWM` `619.1 → 605.1 → 595.9 MiB` (`-23.2 MiB` cumulative); `System.gc()` returned Java heap cleanly to **`2.4 MiB`** before every phase (zero leak).
- **Working set vs. `PLT-2` bound:** `21.2–28.9 MiB` peak Java delta sits right above the `19.3 MiB` live working set (`17.1 MiB` 46-frame Pass-2 pool + `1.8 MiB` YUV plane scratch + `0.4 MiB` Pass-1 buffer), flattening tracker peak `PSS` to `377.1–379.9 MiB` across all three clips.
- **Full suite:** `123.6 s → 121.5 s` (`249.3 s` in `M_FRM3`). As predicted, `M_PLT11` delivered a large RAM-churn drop (`-35%` to `-61%` vs. `M_PLT10`) and a modest `-3.8%` `track` speedup; remaining CPU time inside `stepFrame` is dominated by `rgbToLabBin` (`3 × cbrt`) and the two-pass NCC `scoreAt` loop.
- **Install & cold launch:** Installed `app-debug.apk` (`266,122,876` bytes / `253.8 MiB`, remote SHA-256 `d4433e44acc160e7…`, `versionCode=13`, `lastUpdateTime=2026-12-26 20:09:36`); cold launch `TotalTime = 1,786 ms`, `0` crashes, DB/DataStore hashes unchanged.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 485/485 passed in 66 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.21% (17,262/18,130), INSTRUCTION 91.77% (123,225/134,272), BRANCH 75.40% (10,165/13,482), COMPLEXITY 65.33% (6,157/9,425), METHOD 84.81% (2,848/3,358), CLASS 98.53% (335/340) |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 264/264 passed in 35 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,122,876 bytes (253.8 MiB), SHA-256 `d4433e44acc160e7…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest` (full suite)** — not run (launches `MainActivity` against live Room DB/DataStore; skipped against the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- Further wall-clock speedup of `BarbellPlateTracker.stepFrame` (`10.5–33.4 s` under `Dozing`) would require changing the `rgbToLabBin` (`3 × cbrt`) or two-pass NCC math (no longer strictly bit-exact); left unchanged to keep `M_PLT11` bit-exact.
