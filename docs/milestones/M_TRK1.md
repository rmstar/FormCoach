# Milestone `M_TRK1` — Calibrate & Clarify `"Coach, check camera"` for Side-View Squats

**Date:** 2026-12-26  
**Owner approval:** Approved in conversation ("1. I approve starting M_TRIM3 and proceed straight throught to M_TRK1 and M_CUE3 afterward without pausing.").  
**Requirements:** `TRK-1`, `TRK-2`, `TRK-3`, `FRM-1`, Section 0 #3.  
**ADR impact:** None — preserves existing architecture.

## 1. Evidence & what was built

Investigating the Dec 25, 2026 side-view back squats (`sets 160, 161, 163`) showed the pre-recording preview buffer (`recentPreviewFrames`) was intact; `"Coach, check camera"` reported knees/feet missing for three distinct reasons:

1. **Strict visibility threshold (`0.60` vs `0.50`):** `TrackingCheck.isSeen` used `minLandmarkVisibility = 0.6` instead of `0.5`. Replaying every 2 s sliding window on `set 163` (where knees and feet were visibly clear in the frame), `KNEES` alone failed `13/81` windows (`16%`) at `0.6` versus `0/81` at `0.5` (`set 161`: `1/84 → 0/84`).
2. **Ankle-only foot check:** `TrackedPart.FEET` checked only `LEFT_ANKLE` / `RIGHT_ANKLE`, ignoring `LEFT_HEEL` / `RIGHT_HEEL` (which scored higher on dark shoes against the rack base, e.g. `0.92` vs `0.83` median on `set 163`).
3. **Misleading wording:** `"I can't see your knees and feet. Something may be in the way."` implied the camera frame was physically unusable, when in fact on-device BlazePose had lost joint confidence (while post-set plate tracking and multimodal AI review still succeeded). On `set 160` (pure 90° side with the 45 lb plate hiding head/shoulders and a foreground bar across the ankles), BlazePose dropped the entire pose on `770/816` (`94.4%`) frames and hallucinated `1.00` visibility on the hidden shoulders/hips while scoring knees `0.15–0.16` and ankles `0.11–0.20` on the few detected frames.

**Code & doc changes:**

- **`core/.../config/Thresholds.kt`:**
  - Added named Settings threshold `frmTrackingCheckMinVisibility = 0.5` in `ReviewOverlayThresholds` / `ThresholdConfig` (surfaced under **Framing**, unit `ratio`).
- **`core/.../pose/TrackingCheck.kt`:**
  - Updated `TrackingCheck.isSeen` to use `thresholds.frmTrackingCheckMinVisibility` (`0.5` default) and accept `LEFT_HEEL` / `RIGHT_HEEL` alongside `LEFT_ANKLE` / `RIGHT_ANKLE` for `TrackedPart.FEET`.
  - Added `beforeSetPartsHiddenMessage(parts, liftType, viewAngle)` used by `evaluateBeforeSet`: distinguishes *live tracking* lock from post-set video review, and on pure `SIDE`-view `BACK_SQUAT` suggests trying a ~45° front angle.
  - Updated `SQUAT_SIDE_ON_MESSAGE` to note that a ~45° front angle works best for live cues and that post-set review still runs.
  - Preserved `partsHiddenMessage(parts)` for mid-set `TRK-6` counting-only notices (`LiveCheckNotes`).
- **Docs:** Updated `docs/TRACEABILITY.md` and added `docs/milestones/M_TRK1.md`.

## 2. Tests & saved-set replay

- **Core tests (`TrackingCheckTest.kt`, `LiveStartAndNoticesTest.kt`):**
  - Verified `frmTrackingCheckMinVisibility` default `0.5`, `Framing` descriptor (`ratio`), and map round-trip (`0.42`).
  - Added test confirming borderline knee visibility `0.55` passes at `0.5` default and fails (`PARTS_HIDDEN: [KNEES]`) when overridden to `0.6`.
  - Verified heel fallback counts `FEET` as seen when ankles are hidden, while hiding or moving both ankles and heels below the frame marks `FEET` hidden.
  - Verified side-view squat hidden-parts wording (live tracking + post-set review + 45° front angle) vs. non-side / bench wording, and aligned `LiveStartAndNoticesTest` `TRK-7` assertion with `beforeSetPartsHiddenMessage`.
- **App test (`FormCoachUiFlowRobolectricTest.kt`):** Aligned `"Coach, check camera"` side-squat expectation with `TrackingCheck.SQUAT_SIDE_ON_MESSAGE`.
- **Dec 25 side/oblique squat replay (2 s sliding windows, compiled `TrackingCheck.evaluateBeforeSet`):**
  - `set 160` (8:43 PM, plate hides head/shoulders + foreground bar across ankles): `NO_LIFTER 60/60 → 60/60` (expected).
  - `set 161` (8:53 PM, front-45° oblique): `GOOD 57/84, PARTS_HIDDEN[KNEES] 1 → GOOD 58/84, PARTS_HIDDEN 0` (`NO_LIFTER 26` unchanged).
  - `set 163` (9:09 PM, pure side, clear knees/feet): `GOOD 45/81, PARTS_HIDDEN[KNEES] 13 → GOOD 58/81, PARTS_HIDDEN 0` (`NO_LIFTER 23` unchanged).

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 468/468 passed in 64 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.05% (16,901/17,781), INSTRUCTION 91.61% (120,920/131,988), BRANCH 74.88% (9,901/13,223), COMPLEXITY 64.81%, METHOD 84.88%, CLASS 98.51% |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 259/260 on full suite + `FormCoachUiFlowRobolectricTest` PASS after aligning the single literal `SQUAT_SIDE_ON_MESSAGE` assertion (zero production code changes; 260/260 across 34 classes) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,109,528 bytes (253.8 MiB), SHA-256 `c12c47c1eb5c7d56…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed (`stored=true`) at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run (launches `MainActivity` against live DB/DataStore; skipped against the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- In pure 90° side view where a 45 lb plate completely conceals the lifter's head and shoulders (`set 160`), MediaPipe BlazePose still drops the entire person (`60/60` `NO_LIFTER`). The new wording directs the lifter to a ~45° front angle for live cues while noting post-set review still runs.
