# Milestone `M_PLT12` — Outward Plateau Anchoring for Plate-Tracked Rep Boundaries & Lockout

**Date:** 2026-12-26  
**Owner approval:** Approved in conversation (`"I approve"` after posting the `M_PLT12` plan).  
**Requirements:** `PLT-3`, `PLT-8`, `PLT-9`, Section 0 #3.  
**ADR impact:** None — preserves existing architecture (keeps `segmentRepsFromYCm` hysteresis/P75 detection, `10% → 90%` `meanVel`, `REC-4` raw `t_rec` timestamps, and all `PhaseTimestamps` schemas; zero `:app` production changes).

## 1. Root cause & what was built

On top-first plate-tracked lifts (especially back squats), `Speed m/s` (`meanVel`) is measured strictly across `10% → 90%` of upward travel, while `Up Time` (`concentric_s`) ran from `b10Idx` (`10%`) to `lockoutMs = after.maxByOrNull { yCm[it] }` (the single highest pixel anywhere in the rep window). Because `segmentRepsFromYCm` previously walked *backward* from the next peak `c.i2` and stopped once `ySm[c.i2] - ySm[e] >= 2.5 cm`, a normal 3–5 s standing rest at lockout (dipping `~2–4 cm` while exhaling) followed by a `> 2.5 cm` pre-rep breath/brace spike trapped the entire standing rest inside `Up Time` (e.g. `set 163` R1 `0.38 m/s` / `6.50 s`, R2 `0.33 m/s` / `6.23 s`, while last rep R3 `0.26 m/s` read `3.00 s` only because there was no next-rep brace). The same symmetry affected `eccentric_s` on the opening stand (e.g. `set 160` R1 `8.33 s`), depressed `meanVel` on RDL last reps where a `+5 cm` re-rack shrug pushed `90%` ROM above the lockout plateau (`set 136` R6 `0.17 m/s`, `set 158` R5 `0.31 m/s`), and inflated OHP front-rack/J-hook pauses.

1. **Named Settings thresholds (`core/.../config/Thresholds.kt`, Section 0 #3, under **Plate Tracking**):**
   - `pltWavePlateauMinRomFraction = 0.88` (`ratio`)
   - `pltWavePlateauMaxVelCmPerS = 6.0` (`cm/s`)
   - `pltWavePlateauHoldSec = 0.20` (`s`)
   - Setting any of the three to `0.0` disables plateau anchoring and restores the exact legacy `2.5 cm` trim and global extremum.
2. **Symmetric outward plateau anchoring (`core/.../pose/BarbellPlateTracker.kt`, zero `:app` edits):**
   - Added `isPlateauTrimEnabled` and `internal fun findPlateauIndex(tsMs, yCm, midIdx, boundIdx, goingUp, thresholds)`: walks outward from the inner turning point toward `boundIdx` and returns the local extremum within `[i - step, j]` at the first arrival where signed excursion is `≥ pltWavePlateauMinRomFraction` of the arm's span and signed progress toward the extremum stays `≤ pltWavePlateauMaxVelCmPerS` over `pltWavePlateauHoldSec` (or the remaining short tail `< 0.08 s`).
   - Replaced the `2.5 cm` backward trim in `segmentRepsFromYCm` with `findPlateauIndex` for both `s` and `e` (excluding standing/rack rests from rep windows and from `pltWaveMaxRepDurationMs`).
   - Anchored `startIdx` and `topIdx` (for `!startsLow`) or `botIdx` and `endIdx` (for `startsLow`) inside `extractReps`, scoped `activeIdxs` (lock fraction, edge-clip count, bottom dwell, and `barPathCm`) to the trimmed span, and computed `pauseAfterSec` in a post-loop pass from `next.repStartMs - cur.repEndMs` so standing/rack rests land in `pauseAfterSec` for both wave-segmented and caller-supplied windows.
   - No automatic startup DB backfill (`PLT-7`).
3. **Tests (`core/.../BarbellPlateTrackerTest.kt`, +5 tests):**
   - Settings defaults, `"Plate Tracking"` section, units (`ratio`, `cm/s`, `s`), `toMap`/`fromMap` round-trip, and `0.0` disable for all three thresholds.
   - Squat standing rest + `+4 cm` pre-rep brace spike (`set 163` pattern): monotonic `concentricSec`, opening stand excluded from `eccentricSec`, `~4 s` rest moved to `pauseAfterSec`, `romCm` ignores brace spike, strict timestamp ordering preserved.
   - RDL last-rep `+5 cm` re-rack shrug (`set 136` R6 pattern): `romCm` and `meanConcentricVelocityMpS` stay consistent with the prior rep.
   - Mid-rep sticking point (`0.4 s` stall at `55%` ROM) and steady `10 cm/s` linear grinder above `88%` ROM are not cut early.
   - Bottom-first OHP trims `2.0 s` pre-press and `2.5 s` post-rep front-rack pauses before a `-5 cm` J-hook drop; clean 2-rep floor deadlift stays intact with `pauseAfterSec` capturing the floor reset.

## 2. Compiled 1:1 Kotlin replay across 416 saved plate-tracked reps (`89` sets)

Replayed through compiled `BarbellPlateTracker.extractReps` on every counted `PLATE_TRACKED` rep's stored `~20 Hz` `bar_path` (`pltWavePlateauMinRomFraction = 0.0` vs. default `0.88`): **`416/416` replayed, `0` dropped**.

| Lift / direction | Reps | `concentric_s > 3.5 s` (off → on) | `eccentric_s > 4.5 s` (off → on) |
|---|---:|---:|---:|
| `BACK_SQUAT` (top-first) | `153` | **`44 → 0`** *(45 in stored 30 Hz DB)* | **`6 → 0`** |
| `DEADLIFT` / RDL (top-first) | `42` | `0 → 0` | **`1 → 0`** |
| `BENCH_PRESS` (top-first) | `87` | `0 → 0` | `0 → 0` |
| `OVERHEAD_PRESS` (bottom-first) | `57` | **`1 → 0`** | **`4 → 1`** |
| `DEADLIFT` floor (bottom-first) | `77` | `1 → 1` | `0 → 0` |

**Dec 25, 2026 squats (`sets 159–163`, stored → replayed):**
- `set 159`: `v 0.42/0.39/0.31 m/s` · `Up 6.00/1.60/1.90 → 1.53/1.67/2.00 s` · `Down 2.67/2.63/2.60 → 1.80/1.67/1.54 s` · `ROM 70.8/65.3/64.9 → 63.4/64.3/63.8 cm`
- `set 160`: `v 0.40/0.36/0.32 m/s` · `Up 4.47/4.90/2.47 → 1.53/1.73/1.93 s` · `Down 8.33/2.57/2.47 → 1.86/1.39/1.46 s`
- `set 161`: `v 0.34/0.33/0.26 m/s` · `Up 5.83/5.73/3.77 → 1.80/1.87/2.14 s` · `Down 3.00/2.63/2.53 → 1.94/1.60/1.47 s`
- `set 162`: `v 0.33/0.35/0.27 m/s` · `Up 5.99/5.41/2.10 → 1.73/1.80/2.20 s` · `Down 2.73/2.53/2.53 → 1.87/1.46/1.47 s`
- `set 163`: `v 0.37/0.32/0.25 m/s` · `Up 6.50/6.23/3.00 → 1.80/2.13/2.53 s` · `Down 2.90/2.60/2.53 → 1.80/1.46/1.46 s`

**Notable rescues:** `set 133` OHP R1 (`v 0.05 → 0.62 m/s`, `Up 8.90 → 0.87 s`), `set 136` RDL R6 (`v 0.17 → 0.57 m/s`, `ROM 43.6 → 37.5 cm`), `set 157` RDL R5 (`v 0.24 → 0.58 m/s`), `set 158` RDL R5 (`v 0.31 → 0.67 m/s`), `set 140` Squat R4 (`Up 4.03 → 1.07 s`, `ROM 80.0 → 69.5 cm`), `set 154` OHP R5 (`Down 5.07 → 1.00 s`), `set 155` OHP R5 (`Down 4.53 → 1.00 s`).

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 490/490 passed in 66 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.20% (17,338/18,212), INSTRUCTION 91.76% (123,703/134,812), BRANCH 75.37% (10,228/13,570), COMPLEXITY 65.34% (6,184/9,464), METHOD 84.97% (2,860/3,366), CLASS 98.53% (335/340) |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 264/264 passed in 35 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,122,876 bytes (253.8 MiB), SHA-256 `7d9b341c59459761…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest` (full suite)** — not run (launches `MainActivity` against live Room DB/DataStore; skipped against the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- `set 93` R1 (floor deadlift, `conc = 8.0 s`) has a `~20 cm` pre-pull pickup bump below the `88%` threshold (`~83%` below peak) and stays unchanged.
- Existing stored sets on the phone keep their original timestamps until manually re-measured (`PLT-7`).
