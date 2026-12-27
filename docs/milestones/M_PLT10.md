# Milestone `M_PLT10` — Fast YUV→RGB Conversion, Chunk Buffer Pooling & Deferred Neighbor Decode

**Date:** 2026-12-26  
**Owner approval:** Approved in conversation (`"M_PLT10 approved. yes, run the read-only Pixel 9 before/after check, install the new build, and push once all gates pass."`).  
**Requirements:** `PLT-2`, `PLT-14`, `PLT-20`.  
**ADR impact:** None — preserves existing architecture (retains pure-Kotlin tracking, `MediaCodec` + `1.5 s` Pass-2 chunking, `YuvToRgb` 8-bit fixed-point math, and `OPTION_CLOSEST` detection; eliminates per-pixel direct `ByteBuffer.get()` calls, per-chunk `ByteArray` allocations, and eager neighbor decodes on empty candidates with zero behavior change).

## 1. What was built

1. **Separable LUT-based `YUV_420_888` → upright RGB converter (`core/.../pose/YuvToRgb.kt`, `PLT-2` / `PLT-20`):**
   - Added five 256-entry `IntArray` lookup tables (`lumaLut` with `+128` rounding bias folded in, `rvLut`, `guLut`, `gvLut`, `buLut`) matching `YuvToRgb.toRgb(y, u, v)` identically for every `(y, u, v)` and every `YuvColorFormat`.
   - Added `YuvUprightPlan` (4 separable 1D byte-offset arrays `yRowOff`, `yColOff`, `uvRowOff`, `uvColOff`, ~6 KB total, cached via `matches(...)` across 11 geometry/stride/rotation fields) and `YuvToRgb.convertUprightRgb(...)`, removing `when (rotationDeg)`, `Double` coordinate math, multiplies, and shifts from the inner pixel loop across rotations `0/90/180/270` (plus `else` fallback).
2. **Bulk plane copy & Pass-2 chunk buffer pooling (`app/.../pipeline/VideoPlateTrackRunner.kt`, `PLT-2`):**
   - Added per-track `YuvConversionScratch` (3 grow-only reusable `ByteArray` plane buffers populated via `buffer.duplicate().apply { rewind(); get(dst, 0, remaining()) }`, preserving `Image` buffer `position`/`limit` and remaining safe on semi-planar UV planes with `rows * stride - 1` trailing-byte boundaries) plus cached `YuvUprightPlan`.
   - Added per-pass `RgbBufferPool` for Pass-2 `1.5 s` backward chunks (capped at `maxChunkFrames`, e.g. `46 × 388 KB = 17.1 MiB`) and reused `reusableRgb` across Pass-1 anchor/fallback frames (`BarbellPlateTracker.Session` copies anchor pixels in `init` and retains no references to `RgbFrame.rgb` after `trackForward` / `trackBackwardChunk`).
3. **Deferred `±350 ms` neighbor decoding (`app/.../pipeline/OnDevicePlateDetector.kt`, `PLT-14`):**
   - Added `internal inline fun <T> withMotionNeighborsIfDetected(...)` and moved `fetchScaledUpright(clipMs ± 350 ms)` inside it after `if (decoded.isEmpty())`, skipping both `OPTION_CLOSEST` neighbor decodes on empty candidates and guaranteeing both acquired bitmaps are recycled on normal return, non-local `break`, or exception (including when the second fetch throws after the first succeeds).
4. **Tests:**
   - `core/.../YuvToRgbTest.kt` (+3 tests): bit-exact parity vs. the legacy per-pixel reference loop across all 4 rotations + `45°` fallback, all 6 `YuvColorFormat`s, planar `I420`, semi-planar `NV12`/`NV21` (with `rows * stride - 1` boundary), `yPixStride = 2`, padded `rowStride`, odd `cropL`/`cropT`, `1280×720 → 270×480` downsampling, `82,944` `(y, u, v)` triples per format (`497,664` total), and `YuvUprightPlan.matches` (all 11 fields) + invalid-argument checks.
   - `core/.../BarbellPlateTrackerTest.kt` (+1 test): confirms `Session` init, `trackForward`, and `trackBackwardChunk` produce identical `allSamples()` when every `RgbFrame.rgb` buffer is immediately scrambled after each call.
   - `app/.../PlateTrackOptimizationTest.kt` (new, 3 tests): verifies `RgbBufferPool` reuse/cap/bounds, `YuvConversionScratch` position/limit preservation + reuse + growth + `NV21` boundary + RGB parity, and `withMotionNeighborsIfDetected` skipping on empty, clamping to `[0, durMs]`, and recycling across normal exit, non-local `break`, second-fetch throw, and block throw.

## 2. Read-only Pixel 9 before/after profile (`M_FRM3` vs. `M_PLT10`)

Run back-to-back on Pixel 9 (`2026-12-26`) with the identical read-only headless profiler across `sets 159 / 161 / 163` (`270×480`, 50 ms RAM polling in binary `MiB`, continuous logcat capture; temporary `PlateProfilerScratchTest.kt` deleted and `com.example.formcoach.test` uninstalled afterward).

- **DB & DataStore untouched:** `formcoach.db`, `formcoach.db-wal`, and `formcoach_settings.preferences_pb` SHA-256 hashes were byte-for-byte identical before `M_FRM3`, after `M_FRM3`, after `M_PLT10`, and after cold launch.
- **Bit-exact output parity on live device (3/3 clips):** `set 161` `reps=3 lock=1.0000 hash=270123414 == 270123414`; `set 159` `reps=3 lock=1.0000 hash=663501766 == 663501766`; `set 163` `reps=2 lock=1.0000 hash=645747800 == 645747800`. All 3 D-FINE anchors, scores, and motion energies matched identically.
- **Wakefulness note:** `before_m_frm3` started `Awake` (screen off mid-run, `Dozing` at end); `after_m_plt10` ran 100% in `Dozing` (`mWakefulness=3`) immediately after 4 minutes of continuous load. Consequently, untouched `BarbellPlateTracker.stepFrame` (`track`) and `codecDecode~=` ran at slightly lower CPU clocks in `after_m_plt10`, making the measured `yuv` speedup conservative.

| Clip (`270×480`) | `yuv` before → after | `yuv` speedup | `track` before → after | `total` before → after | `total` speedup | Java `deltaPeak` (`MiB`) | Peak `PSS` (`MiB`) |
|---|---|---:|---|---|---:|---|---|
| `set 161` (`37.6 s`, `1,137f`, `5ch`) | `53,130 → 5,922 ms` | **`8.97×`** (`-88.9%`) | `7,597 → 16,831 ms` | `65,626 → 28,826 ms` | **`2.28×`** (`-56.1%`) | `+66.6 → +54.7` (`-11.9`) | `420.5 → 411.7` |
| `set 159` (`37.4 s`, `1,138f`, `12ch`) | `58,900 → 8,576 ms` | **`6.87×`** (`-85.4%`) | `5,511 → 11,230 ms` | `71,284 → 27,100 ms` | **`2.63×`** (`-62.0%`) | `+86.2 → +39.8` (`-46.4`) | `440.7 → 399.3` |
| `set 163` (`42.4 s`, `1,285f`, `9ch`) | `62,880 → 5,661 ms` | **`11.11×`** (`-91.0%`) | `23,619 → 35,165 ms` | `92,638 → 47,416 ms` | **`1.95×`** (`-48.8%`) | `+83.8 → +61.7` (`-22.1`) | `437.4 → 417.5` |
| **3-clip total** | **`174.9 → 20.2 s`** | **`8.68×`** (`-88.5%`) | `36.7 → 63.2 s` | **`229.5 → 103.3 s`** | **`2.22×`** (`-55.0%`) | peak `+86.2 → +61.7` | `440.7 → 417.5` |

- **Full instrumentation suite:** `249.3 s → 123.6 s` (**`2.02×` faster**); process `VmHWM` `619.1 → 605.1 MiB` (`-14.0 MiB`); `System.gc()` returned Java heap to **`2.4 MiB`** before every phase (zero leak).
- **Remaining Java delta above `17.1 MiB` live chunk:** Pass-2 chunk pooling cut `set 159` (12 chunks) by **`-46.4 MiB`** (`-53.8%`). The remaining `+22–44 MiB` above the `17.1 MiB` pool is short-lived per-frame allocation inside untouched `BarbellPlateTracker.stepFrame` (`pmap`, `fineGrid`, `extractRgbPatch` `FloatArray`s — scaling with plate box size, smallest on `set 159` `h=0.120` and largest on `set 163` `h=0.176`).
- **D-FINE `decodeNbr`:** `set 161` `1,741 → 1,496 ms`, `set 159` `2,182 → 1,664 ms`, `set 163` `2,073 → 1,883 ms` (warm totals `4,827–5,016 ms` vs. `4,932–5,175 ms`; these 3 clips have raw detections on candidates, while the full `~600–685 ms/candidate` skip applies to empty/occluded frames).
- **Install & cold launch:** Installed `app-debug.apk` (`266,122,876` bytes / `253.8 MiB`, remote SHA-256 `2267c48d9f43d7d9…`, `versionCode=13`, `lastUpdateTime=2026-12-26 19:03:16`); cold launch `TotalTime = 1,760 ms`, `0` crashes, DB/DataStore hashes unchanged.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 483/483 passed in 66 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.21% (17,216/18,083), INSTRUCTION 91.77% (122,979/134,014), BRANCH 75.37% (10,154/13,472), COMPLEXITY 65.24% (6,138/9,408), METHOD 84.73% (2,835/3,346), CLASS 98.53% (334/339) |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 264/264 passed in 35 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,122,876 bytes (253.8 MiB), SHA-256 `2267c48d9f43d7d9…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest` (full suite)** — not run (launches `MainActivity` against live Room DB/DataStore; skipped against the owner's personal Pixel 9). Only the temporary read-only `PlateProfilerScratchTest` was executed via `-e class` before deletion. Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- With `yuv` reduced from `67.5–82.4%` down to `11.9–31.6%`, `BarbellPlateTracker.stepFrame` (`track`) is now the largest remaining share of 2D tracking time (`41.4–74.2%` under `Dozing`) and allocates per-frame `pmap`, `fineGrid`, and `extractRgbPatch` `FloatArray`s. Pooling/optimizing `stepFrame` can be tackled in a separate future milestone if desired.
