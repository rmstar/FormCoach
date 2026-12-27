# Milestone `M_SQ2` — Squat Sagittal `SQ-2` / `SQ-3` / `SQ-7` Hardening & Front/Rear Banner Copy

**Date:** 2026-12-26  
**Owner approval:** Approved in conversation (`"yes"` to `M_SQ2` Option A + `LiveCheckNotes.kt` banner fix).  
**Requirements:** `SQ-2`, `SQ-3`, `SQ-7`, `CUE-7`, `FRM-9`, `POSE-6`, Section 0 #3.  
**ADR impact:** None — preserves existing architecture (fixes a coordinate-space sign discontinuity in `trunkInclination`, replaces single-frame `SQ-2` endpoints with 3-frame medians, guards `midfoot` far-foot blending and oblique heel separation while keeping both rules active, and aligns `LiveCheckNotes.squatFrontRear` with `ADR 19`).

## 1. Evidence & what was built

Auditing the Dec 25, 2026 front-45° oblique back squat (`set 161`, Gemini `issues: []`) alongside all `166` stored sets in the database showed that `FramingEvaluator.classifyViewAngle` classified `set 161` as `SIDE` (`86.2%` of frames, median `|x_L - x_R| / torsoLen = 0.154` because BlazePose stacked left/right shoulders vertically while standing — so an `M_DL7`-style `0.18` shoulder-spread gate could not separate it from true side-view squats such as `set 2` at `0.187`). Two distinct geometry bugs plus oblique foot projection produced the false flags:

1. **`SQ-2` 3D-magnitude / 2D-sign discontinuity (`Geometry.trunkInclination` & `RulesEngine`):** Across all `166` stored sets, the `deg` branch of `SQ-2` (`thr = 15.0°`) fired on only 4 reps: `set 85` rep 2 (`42.11°`, human-labelled clean in Part 2) and `set 161` reps 1–3 (`63.32° / 75.09° / 75.60°`). `trunkInclination` multiplied the **3D** magnitude `90° - backAngle3D` (`horiz = hypot(dx3, dz3)`, staying `28°–52°` from depth `dz3`) by a **binary 2D sign** (`(s2.x - h2.x) * toeSign`). On `set 161` rep 1, a `1 px` crossing (`dx2: +11.3 px → -1.0 px`, `11,950 → 11,983 ms`) snapped `trunkInclination` from `+42.6°` to `-44.3°` (`86.9°` in 33 ms). Continuous unsigned 3D inclination `(90° - back3)` actually *decreased* (`-19.0°`, `-15.2°`, `-27.9°` on `set 161`; `-23.1°` on `set 85` rep 2 — torso became more upright on 4/4 flagged reps). `RulesEngine` also compared two single raw endpoint frames (`startF` and `midF`) with no median window.
2. **`SQ-3` far-foot teleport & oblique heel separation (`Geometry.midfoot` & `RulesEngine`):** `midfoot` averaged `(near + far) / 2` whenever `farVis >= farSideBlendVisibility` (`0.70`). On `set 161`, the far foot (`R_mf`) teleported `~50 cm` backward to `700–715 px` at `0.85–0.95` visibility (active-rep `R_mf` range `74.5 cm`), dragging the midpoint `~27 cm` backward and inflating reps 2–3 to `30.05` and `31.43 cm`. Even near-only, `set 161`'s front-45° angle separated the heels horizontally (`11.30 cm` set-level median across `158` frames vs. `1.16–7.58 cm` on every other side squat; `set 2` = `1.16 cm`), and near midfoot jittered across active reps (`42.0 cm` full range, `14.79 cm` trimmed on rep 3).
   - *Set-level refinement from replay:* An initial per-rep heel-separation check gated `set 161` reps 1 (`12.14 cm`) and 3 (`12.37 cm`) while letting rep 2 (`7.38 cm`) slip through, and flickered on individual reps of `sets 83`, `84`, and `132`. Because the phone sits on a stationary tripod for the whole set, computing the median heel separation across the entire set in `evaluateSet` eliminated both issues (`set 161` `11.30 cm` → all 3 reps gated uniformly; `sets 83/84/131/132` `3.06–7.58 cm` → zero rep-to-rep flicker).
3. **Stale front/rear banner copy (`LiveCheckNotes` & `FormCueGate`):** After `ADR 19` disabled `SQ-11` by default, the front/rear squat review banner still read `"knee cave and hip shift were checked"`.

**Code & doc changes:**

- **`core/.../config/Thresholds.kt`:** Added three named Settings constants in `ReviewOverlayThresholds` / `ThresholdConfig` (all under **Back Squat**, unit `cm`, `0.0` disables): `sq3MaxFarFootDisagreementCm = 12.0`, `sqSagittalMaxHeelXDiffCm = 8.5`, and `sq3MaxNearFootDriftCm = 18.0`.
- **`core/.../pose/Geometry.kt`:**
  - Updated `trunkInclination` to compute continuous `atan2(dx, |dy|)` in a single coordinate space (3D world when both hip and shoulder are visible, else 2D image fallback), removing the 3D-magnitude / 2D-sign discontinuity across `dx = 0`.
  - Updated `midfoot` to ignore the far-foot blend whenever `|farNx - nearNx| * frameWidthPx > sq3MaxFarFootDisagreementCm * scalePxPerCm` (when `scalePxPerCm > 0` and threshold `> 0`).
- **`core/.../rules/RulesEngine.kt`:**
  - Updated `SQ-2` inclination-increase evaluation to compare non-overlapping 3-frame median `backAngle` windows at the start and end of `firstHalfConc` (`startBackDeg - midBackMedDeg`), returning `0.0` when `midIncDeg < 0.0` (backward lean).
  - Added `hasObliqueHeelSeparation` (true when both heels are visible on `≥ 5` frames and median horizontal heel separation exceeds `sqSagittalMaxHeelXDiffCm`), computed once at the set level in `evaluateSet` (falling back to `rep.frames` in standalone `evaluateRep`).
  - Gated `SQ-3` and `SQ-7` to `oblique_view` when `isObliqueHeelStance` is true (automatically excluding `SQ-3` from `ADR 17` `candidate_flags`), gated `SQ-3` to `foot_tracking_unstable` when the trimmed `p05..p95` near-midfoot span exceeds `sq3MaxNearFootDriftCm`, and anchored `SQ-3` against the rep's median planted midfoot X.
- **`core/.../live/LiveCheckNotes.kt` & `FormCueGate.kt`:** Added `SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED` and `SQUAT_FRONT_REAR_KNEE_CAVE_ONLY` (keeping all four variants in `ALL` for older saved reviews and `≤ 160` chars), added `phoneMeasuresSquatHipShift: Boolean = true` to `squatFrontRear`, and passed `thresholds.phoneMeasuresSquatHipShift` from `FormCueGate.evaluate`.
- **Docs:** Updated `docs/TRACEABILITY.md` and added `docs/milestones/M_SQ2.md`.

## 2. Tests & saved-squat replay

- **New core tests (`SquatSagittalRobustnessTest.kt`, 6 tests):**
  - Settings defaults, `Back Squat` section, `cm` unit, round-trip, and `0.0` disable for all three new thresholds.
  - `trunkInclination` continuity across `dx = 0` with large oblique 3D `dz = 0.42 m` (`< 2°` delta across sign flip), preserved forward-lean/layback magnitudes, and 2D image fallback.
  - `SQ-2` 1 px sign-flip suppression on more-upright ascent, single-frame corrupted endpoint absorption via 3-frame median, genuine good-morning squat (`60° → 38°`, `22°` `deg` fault), and backward-lean suppression without `"occlusion"`.
  - `midfoot` far-foot teleport rejection (`4 cm` blends, `35 cm` stays on near foot, `0.0` disables).
  - `SQ-3`/`SQ-7` oblique heel-separation gating (`oblique_view` + omission from calibrated hybrid `candidate_flags`), sparse 4-frame non-gating, single-frame `40 cm` near-foot outlier trimming, sustained `28 cm` near-foot drift (`foot_tracking_unstable`), and 2-rep set-level consistency (both oblique-set dip and side-set glitch).
  - `LiveCheckNotes.squatFrontRear` 4-state matrix, `STORED_MAX_CHARS`, and `matching` round-trip.
- **Updated core tests:** `SquatDepthNotMeasuredTest`, `LiveStartAndNoticesTest`, `FormCueGateAndViewHoldTest` aligned with `SQUAT_FRONT_REAR_KNEE_CAVE_ONLY` (default) and `SQUAT_FRONT_REAR_HIP_SHIFT_NOT_MEASURED` (depth on, hip shift off).
- **1:1 compiled-Kotlin replay across 47 saved `BACK_SQUAT` landmark files (`8` `SIDE` with counted reps > 0; `fa9e2d3` vs. `M_SQ2`):**
  - `set 161` (Dec 25 front-45° oblique, 3 reps): `9` hits (`r1: SQ-2 63.32°, SQ-3 7.92, SQ-7 7.78`; `r2: SQ-2 75.09°, SQ-3 30.05, SQ-7 7.86`; `r3: SQ-2 75.60°, SQ-3 31.43, SQ-7 6.70`) → **`0` hits** (`r1–r3` `SQ-3:oblique_view`, `SQ-7:oblique_view`; `SQ-2` cleanly silent).
  - `set 85` (Nov 28 Box SSB, 6 reps, Part 2 human-labelled clean): `r2 SQ-2 42.11°` → **`0` `SQ-2` hits** (`SQ-7` on `r1/r5/r6` unchanged).
  - `set 2` (Nov 13 High Bar, 5 reps, sole human-confirmed `SQ-3 = all` TP in Parts 1–2): `14.25 / 12.16 / 14.51 / 13.39 / 13.00 cm` → **`5/5` preserved** (`13.85 / 11.93 / 12.91 / 11.81 / 13.14 cm`, `gated=[]`).
  - `set 38` (6 reps): `r1 SQ-3` noise trimmed `25.78 → 17.28 cm` (all 6 reps preserved, `0` `SQ-2`).
  - `sets 83, 84` (6 reps each): unchanged (`gated=[]`, `0` `SQ-2`/`SQ-3`, no rep-to-rep flicker).
  - `sets 131, 132` (3 reps each, set-level heel separation `7.00` / `7.58 cm`): all 3 reps consistently evaluated (`gated=[]`, median-anchored `SQ-3` `12.97–18.54 cm` vs. `16.11–20.66 cm` previously).

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 479/479 passed in 66 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.18% (17,081/17,946), INSTRUCTION 91.74% (122,095/133,093), BRANCH 75.20% (10,060/13,378), COMPLEXITY 65.10% (6,080/9,340), METHOD 84.94% (2,825/3,326), CLASS 98.52% (332/337) |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count (1 kept against false-rep flag, 4 plate stood alone); 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 261/261 passed in 34 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,122,864 bytes (253.8 MiB), SHA-256 `2f2f7fe9e88be311…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed (`stored=true`) at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run (launches `MainActivity` against live DB/DataStore; skipped against the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- `FramingEvaluator.SQUAT_FRONT_REAR_GUIDANCE_DEPTH_NOT_MEASURED` (the live camera-setup hint, outside `LiveCheckNotes.kt`) still mentions `"knee cave & hip shift"`; can be updated alongside `LiveCheckNotes` in a future framing pass if desired.
- `sets 131` and `132` (slightly oblique `7.00` / `7.58 cm` set-level heel separation) remain below `sqSagittalMaxHeelXDiffCm = 8.5 cm` and still report `SQ-3`; once labelled in Part 3, `sqSagittalMaxHeelXDiffCm` can be tuned with zero code changes if needed.
- On-device `SQ-3` re-analysis of stored `set 161` on the Pixel 9 waits for APK install and owner approval.
