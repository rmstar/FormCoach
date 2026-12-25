# Milestone `M_TRIM2` — Island-Aware Post-Set Trim Tightening

**Date:** 2026-12-24  
**Owner approval:** Approved in conversation ("Tighten post-set trim lead-in / lead-out padding (`SetLocalizer.kt`) ... proceed with implementing all 3 of these items").  
**Requirements:** `REC-2`, `REC-3`, Section 0 #3.  
**ADR impact:** None — preserves `ADR 3` (canonical raw recording clock `t_rec`, lossless sync-frame trim, 24-hour untrimmed safety backup) and `M_TRIM1`'s trailing missed-rep guard.

## 1. Root cause & what was built

Across the 74-set real-gym evaluation corpus (`eval/dataset/v6/landmarks/`), `6` of `63` measured sets produced trimmed clips exceeding `60 s` (dropping Gemini video sampling from `8 fps` down to `5 fps`) even though `0` of `63` had an active rep span over `60 s` (max `55.7 s`). Inspection of every long set showed two sources of waste in `SetLocalizer.localizeAndSegment`:

1. **Unbroken static pre-rep setup holds (`12–23 s`):** Anchoring `trimAnchorStartMs` to `min(setStartRawMs, atBarTimesMs.firstOrNull())` dragged the clip start back to `0.0 s` whenever the lifter stood in the squat rack (`sets 11, 21`) or bent over strapping into a deadlift (`sets 7, 8, 10, 41, 42`) continuously before Rep 1.
2. **Continuous post-rerack standing / lying stretches (`6–17 s`) and rejected non-rep walkouts:** Anchoring `trimAnchorEndMs` to `max(setEndRawMs, atBarTimesMs.lastOrNull())` kept `7–17 s` of upright standing after re-racking a squat (`sets 11, 20, 21, 44, 46, 98`) or lying on the bench (`set 15`), and `reportedSnap.lastRepEndTimestampMs` could be dragged past the final counted rep by a rejected post-set walk-away (`set 11`: `72.8 s` vs Rep 8 end `65.0 s`).

**Changes implemented:**

- **Named Settings thresholds (`core/.../config/Thresholds.kt`, `SegmentationRefinementThresholds`):**
  - `segTrimIslandGapSec: Double = 0.8` — minimum non-start-posture gap (s) separating distinct start-posture islands (`0.0` disables island filtering and restores the legacy greedy first-to-last start-posture span).
  - `segTrimMinIslandSec: Double = 0.8` — minimum continuous duration (s) of a separate pre-rep or post-rep start-posture island required to pull the trim window outward beyond `[firstRepStartMs - leadIn, lastRepEndMs + leadOut]`.
  - Both keys wired through `toMap()`, `fromMap()`, property delegates, and `DESCRIPTORS` (section `Segmentation`, unit `s`).
- **Island-aware trim anchoring (`core/.../state/SetLocalizer.kt`):**
  - Added `buildStartPostureIslands(atBarTimesMs, gapMs)` to cluster consecutive `isLiftStartPosture` timestamps separated by `<= segTrimIslandGapSec`.
  - Unbroken pre-rep setup holds belonging to the same island as `firstRepStartMs` and continuous post-rerack standing belonging to the same island as `lastRepEndMs` are anchored cleanly to `[firstRepStartMs - leadIn, lastRepEndMs + leadOut]`.
  - Any **separate sustained start-posture island** (`>= segTrimMinIslandSec` separated by `> segTrimIslandGapSec` of movement/occlusion from the measured reps) still pulls the clip outward on either end—preserving missed early reps (`set 50` bench, `set 143` squat) and missed trailing reps (`set 143` squat, `set 117` paused deadlift with `M_TRIM1`'s `segMissedRepTailSec = 10 s`).
  - Sets with `0` measured reps (`hasMeasuredReps == false`) still keep the entire raw recording unchanged (`REC-2` / `REC-5`).
- **Docs:** Updated `docs/PRD.md` (`REC-3`) and `docs/TRACEABILITY.md` (`M_TRIM2`).

## 2. Production 74-set real-gym replay (`eval/dataset/v6/landmarks/`)

Replayed compiled production `SetLocalizer` (`segTrimIslandGapSec = 0.8` vs legacy `0.0`) across all `74` saved landmark streams:

| Scope | Legacy trim | `M_TRIM2` trim | Change | Clips > 60 s (`5 fps`) | Rep clip violations |
|---|---:|---:|---:|---:|---:|
| **All 74 sets** | `2,735.4 s` | `2,352.0 s` | **-14.0%** (`-383.4 s`) | `7 → 1` *(only `set 22`, 0 measured reps)* | `0` |
| **Measured sets (63)** | `2,360.9 s` | `1,977.5 s` | **-16.2%** (`-383.4 s`) | **`6 → 0` (100% at `8 fps`)** | `0` |
| **Already-short measured sets (57)** | `1,937.4 s` | `1,646.7 s` | **-15.0% direct video token cut at `8 fps`** | `0 → 0` | `0` |

**Notable individual sets:**
- Long clips brought cleanly under `60 s` (`5 fps → 8 fps`): `set 8` (`70.9 s → 53.7 s`), `set 10` (`71.8 s → 59.7 s`), `set 11` (`75.1 s → 58.3 s`), `set 21` (`62.7 s → 50.1 s`), `set 41` (`65.3 s → 51.6 s`), `set 42` (`77.7 s → 57.4 s`, all 7 reps intact).
- Missed-rep safety checks 100% preserved: `set 50` bench (missed reps 1–3, `29.5 s → 29.5 s`), `set 143` squat (missed reps before & after, `42.0 s → 42.0 s`), `set 136` RDL (`18.2 s → 18.2 s`), `set 134` bench (missed mid-set rep intact, sit-up trimmed `32.8 s → 25.2 s`).

## 3. Tests and verification

- **New unit tests (`core/.../LiftStateMachineAndLocalizationTest.kt`, +2 tests):**
  - Long `16 s` unbroken pre-rep setup + `0.4 s` walk-in blip + `10 s` post-rerack standing + `0.4 s` walk-out blip trimmed tightly to `[firstRepStart - 3 s, lastRepEnd + 2 s]`, with `segTrimIslandGapSec = 0.0` verified to restore the legacy greedy span.
  - Separate sustained pre-rep missed-rep island (`1.5 s` separated by `3.0 s` occlusion) preserved in full, plus `ThresholdConfig` defaults, `toMap`/`fromMap` round-trip, and Settings `DESCRIPTORS` (`Segmentation`, `s`).
- All existing `M_TRIM1` (`set 117` paused deadlift), `REC-7` (0/15/90 s lead-in), and `DeadliftFromTopTest` tests pass unchanged.

## 4. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 448/448 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.16% (16,543/17,385), INSTRUCTION 91.67% (118,640/129,422), BRANCH 74.75%, METHOD 85.18%, CLASS 99.09% |
| `:core:evalSavedSets` | PASS | 65/71 shown rep count; 0 regressions against baseline v6 |
| `:app:testDebugUnitTest` | PASS | 254/254 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,109,416 bytes (253.8 MiB) |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 5. Not run

- **`:app:connectedDebugAndroidTest`** — not run (no connected Pixel 9 instrumentation run requested in this task). Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 6. Known gaps & Section 19 items encountered

- **Uncounted-set clips (`hasMeasuredReps == false`):** Sets where body tracking measures `0` reps (e.g. `set 22`) intentionally retain the full raw recording so Gemini and post-set plate tracking never lose occluded reps (`REC-2` / `REC-5`).
- **Section 19 open items encountered:** None newly opened.
