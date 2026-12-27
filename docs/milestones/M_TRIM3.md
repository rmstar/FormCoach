# Milestone `M_TRIM3` — Mid-Descent False `FAILED_REP` & `FRONT_REAR` Squat Trim Preservation

**Date:** 2026-12-26  
**Owner approval:** Approved in conversation ("1. I approve starting M_TRIM3 and proceed straight throught to M_TRK1 and M_CUE3 afterward without pausing.").  
**Requirements:** `SEG-2`, `SEG-4`, `SEG-7`, `REC-2`, `REC-3`, `CUE-11`.  
**ADR impact:** None — preserves existing architecture (fixes a state-machine descent-tracking bug and an edge-case regression in `M_TRIM2`'s start-posture island trim).

## 1. Evidence & what was built

Investigating the Dec 25, 2026 8:36 PM rear-view back squat (`set 159`, 3 actual reps tagged as 2, recorded on `05505c4`) showed the saved clip (`37.43 s` raw) was trimmed to `2,708–27,076 ms`, cutting off rep 3 while the lifter was still rising (~`16 cm` below lockout at `27.8–28.0 s`). Two chained bugs produced that exact cut:

1. **Mid-descent false `FAILED_REP` (`LiftStateMachine.kt`):** At `24,843 ms`, a single-frame BlazePose upward hip jump (`648.0 → 642.9 px`, `1.55 cm` smoothed) tripped the `1.5 cm` `ECCENTRIC → CONCENTRIC` switch while the lifter was still descending. Because `minHipHeightDuringRepCm` kept lowering unconditionally during `CONCENTRIC`, continuing down to `685.3 px` (`42.4 px = 12.86 cm`) artificially inflated `concentricRiseCm = peakConcentricHipHeightCm - minHipHeightDuringRepCm` past `12.0 cm`, firing `failedMidAscent` at `25,076 ms` (`minPhaseDurationMs * 2 = 300 ms`). (`BENCH_PRESS` was inspected and confirmed already guarded by `allowBenchMinUpdate` and the `peakConcentricBarTimestampMs < minBarHeightTimestampMs` reset.)
2. **`M_TRIM2` island merge & short tail on rear-view squat (`SetLocalizer.kt`):** From straight behind (`FRONT_REAR`), projected 2D leg angles stay `≥ 148°` even at the bottom of a squat, so `isLiftStartPosture` remained `true` across `17.5–34.5 s` (no gap `> 0.8 s`), merging the missed rep into `finishIsland`. Additionally, a trailing failed/incomplete rep (`!counted` / `isFailedRep`) used only `leadOutSec` (`2.0 s`) instead of `segMissedRepTailSec` (`10.0 s`), yielding `25,076 + 2,000 = 27,076 ms`. (Disabling island grouping kept the full `41–36,944 ms`.)
3. **Minor `lastRepEndTimestampMs` leak (`LiftStateMachine.kt`):** A discarded post-set micro-movement (`!counted && !isMissedRepAttempt`) still updated `lastRepEndTimestampMs`.

**Code & doc changes:**

- **`core/.../state/LiftStateMachine.kt`:**
  - Added `concentricEntryMinHipHeightCm` (snapshotted on `ECCENTRIC → CONCENTRIC` and `BOTTOM → CONCENTRIC`, reset in `beginRep`).
  - In `BACK_SQUAT` `CONCENTRIC`, if `hipHeightCm` drops more than `0.10 cm` below `concentricEntryMinHipHeightCm` before achieving a meaningful upward rise (`max(12.0, 0.35 * descendedCm)`), transitions back to `RepPhase.ECCENTRIC` and resets concentric peak/angle/top-run state.
  - Computes `concentricRiseCm` relative to `concentricEntryMinHipHeightCm` rather than the continuously updated `minHipHeightDuringRepCm`.
  - Updates `lastRepEndTimestampMs` only when `counted || isMissedRepAttempt(repRomCm)`.
- **`core/.../state/SetLocalizer.kt`:**
  - For `BACK_SQUAT` start-posture island construction (`atBarTimesMs`), filters out frames whose hip height drops more than `max(12.0 cm, 0.45 * medianRepHipRom)` below median standing rep hip height (when `medianRepHipRom >= 15.0 cm`), preventing `FRONT_REAR` squat bottoms from merging missed reps into the standing island while keeping clean post-rerack standing tightly trimmed.
  - Extends `effectiveLeadOutMs` to `max(leadOutMs, missedRepTailMs)` (`10.0 s` default) whenever the final recorded rep is failed or uncounted (`trailingIncompleteRep`).
- **Docs:** Updated `docs/TRACEABILITY.md` and added `docs/milestones/M_TRIM3.md`.

## 2. Tests & saved-set replay

- **Core unit tests (`LiftStateMachineAndLocalizationTest.kt`, 3 new tests):**
  - Single-frame upward hip blip mid-descent on rep 3 resumes `ECCENTRIC`, records `3` counted reps and `0` failed reps, keeps `lastRepEndTimestampMs` aligned with the final recorded rep, and preserves detection of a genuine failed squat rep (`failedRepCount == 1`).
  - Trailing failed squat rep keeps `segMissedRepTailSec` (`10 s`) past `lastRepEndMs` instead of `2 s` `leadOutSec`.
  - Collinear rear-view squat bottom (verified to satisfy raw `isLiftStartPosture`) splits the post-rep standing stretch into a separate island so `requestedTrimEndRawMs` stays past the missed squat.
- **Dec 25 live-workout landmark replay (5 squat sets, Mac, outside git):**
  - `set 159` (8:36 PM): `2` counted / `1` failed, `set=[41, 33543]`, `trim=[2708, 27076]` → **`3` counted / `0` failed, `set=[41, 27810]`, `trim=[2708, 29810]`** (rep 3 `bot=25543`, `lock=27810`, `rom=64.23 cm`, `v=0.28 m/s`).
  - `set 160` (`[11, 31713]`), `set 162` (`[4813, 32649]`, tight trim preserved), `set 163` (`[29, 42466]`): unchanged.
  - `set 161`: `setEnd` cleaned from `39,919` to `32,085` (exact rep 3 lockout); `trim=[6350, 43953]` preserved.
- **Saved-set regression suite (`:core:evalSavedSets`):** Improved from `65/71` to **`66/71`** shown rep counts (0 regressions; `set 98` upgraded `WRONG_COUNT → CORRECT_MEASURED` `4/4`, `shownCountCorrect: false → true`; `set 131` upgraded `WRONG_COUNT → CORRECT_MEASURED` `3/3`). `eval/baseline.json` left unchanged in this milestone (can be bumped once verified on-device).

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 466/466 passed in 64 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.05% (16,886/17,765), INSTRUCTION 91.61% (120,816/131,877), BRANCH 74.88% (9,891/13,209), COMPLEXITY 64.79%, METHOD 84.87%, CLASS 98.51% |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count (1 kept against false-rep flag, 4 plate stood alone); 0 regressions against baseline (`set 98` and `set 131` upgraded to `CORRECT_MEASURED`) |
| `:app:testDebugUnitTest` | PASS | 260/260 passed in 34 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,109,528 bytes (253.8 MiB), SHA-256 `db60286f70e8d9a0…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed (`stored=true`) at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run (launches `MainActivity` against live DB/DataStore; skipped against the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```
- **On-phone `set 159` restore & re-measure (completed 2026-12-26 after installing `a331699`):** Restored the full unmodified `37.43 s` clip (`trimmed_start=0`, `trimmed_end=36,944 ms`, `ai_rep_times_json=NULL`, `ai_plate_box_json=NULL`) and re-ran standard `static_8fps_low` (`gemini-helium`, `8 fps`, `MEDIA_RESOLUTION_LOW`, `ThinkingLevel.LOW`, 12 keyframes) end-to-end on Pixel 9. Verified `3/3` counted `PLATE_TRACKED` reps (`cloud-sized 45cm plate`, `HIGH` confidence via `M_PSZ3`): Rep 1 `70.75 cm` / `0.42 m/s`, Rep 2 `65.34 cm` / `0.39 m/s`, Rep 3 `64.94 cm` / `0.32 m/s` (avg `0.38 m/s`, `24%` slowdown, `0` faults, `SQ-11:hip_shift_not_measured` on all 3 reps, no `PLT-19` bar-travel warning). AI review (`41,806` in / `299` out / `827` thought / `0` cached) cost `$0.0712` (`42.3 s` TTFS, `43.5 s` total, `issues: []`) plus `$0.0049` (`gemini-4-hydrogen` `plate_sizer`, `7.3 s`). `PRAGMA integrity_check = ok`, `0` crashes, and 16-table DB diff touched only `set 159` (`reps 766 → 767`, `faults 1335 → 1333`, `coach_reports 317 → 318`, `sets` row `159`, `sqlite_sequence`).

## 5. Known gaps & Section 19 items encountered

- `eval/baseline.json` updated in the follow-up docs/baseline commit to lock in `66/71` (`set 98` and `set 131` upgraded `WRONG_COUNT → CORRECT_MEASURED`, `set 98` `shownCountCorrect: false → true`, `0` regressions).
- On `set 161` (front-45° oblique squat), BlazePose still reports false `SQ-2`/`SQ-3` when the 45 lb plate occludes the near shoulder/hip at depth; tracked separately outside `M_TRIM3`.
