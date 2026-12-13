# Milestone M_TRIM1 — Preserve Trailing Missed Reps in Set Trimming

**Date:** 2026-12-13  
**Requirements implemented:** `REC-2`, `REC-3`, `SEG-4`, Section 0 #3, `CUE-7`  
**Owner approval:** Approved Plan A on 2026-12-13 after Dec 12's 9:54 PM 3-rep paused deadlift (`set 117`) was cut off at `30.602 s` mid-rep 3 (`29.5–34.0 s`), causing both plate tracking and Gemini to count 2 reps.

---

## 1. What was built

- **Named thresholds surfaced in Settings (Section 0 #3):**
  - `core/src/main/kotlin/com/example/formcoach/core/config/Thresholds.kt` (`SegmentationRefinementThresholds`, `ThresholdConfig`): added `segTrailingSetupGapSec` (default `2.0 s`) and `segMissedRepTailSec` (default `10.0 s`), wired through `toMap()`, `fromMap()`, and `DESCRIPTORS` (section `Segmentation`, unit `s`).
- **Missed-rep trailing trim window (`REC-2`, `REC-3`, `SEG-4`):**
  - `core/src/main/kotlin/com/example/formcoach/core/state/SetLocalizer.kt`: when `atBarTimesMs.last()` extends more than `segTrailingSetupGapSec` past `setEndRawMs` (showing the lifter was still setting up for another rep after body tracking stopped counting), `requestedTrimEndRawMs` keeps `max(leadOutMs, segMissedRepTailSec)` past `trimAnchorEndMs` (clamped to `lastRecordingMs`) instead of only `leadOutSec` (`2.0 s`). Healthy sets without a trailing setup gap keep standard `leadOutSec`.
- **Ankle-occluded deadlift start posture (`SEG-4`, `CUE-7`):**
  - `core/src/main/kotlin/com/example/formcoach/core/state/LiftStateMachine.kt` (`isLiftStartPosture`): when large bumper plates hide both ankles (`ankle == null`), floor proximity checks `bar.pointPx.y >= knee.pointPx.y - 2.0 * scalePxPerCm` rather than a brittle `bar.normalizedPoint.y >= 0.58` screen-height fraction that fails when the camera is tilted slightly higher (e.g. `set 117` frames at `bar.y = 0.571–0.579`).

---

## 2. Verification & tests

- **Unit tests (`LiftStateMachineAndLocalizationTest`, 3 new + 1 updated):**
  1. Trailing deadlift setup after missed reps keeps full rep 3 through pause, lockout, and bar-down (`>= rep3FinishMs`) while trimming long walkouts past `segMissedRepTailSec`, and verifies `segTrailingSetupGapSec` / `segMissedRepTailSec` defaults, map round-trip, Settings descriptors, and threshold override behavior.
  2. Healthy set with brief (`1.0 s`) post-rep linger keeps standard `leadOutSec` (`2.0 s`).
  3. Ankle-occluded deadlift `isLiftStartPosture` recognizes floor setup at `bar.y = 0.56` (`< 0.58`) and rejects wrists `10 cm` above the knees.
  4. Updated existing `REC-2 and REC-3` trailing-setup trim test to verify both `>= lastAtBarMs + 10 s` preservation and trimming of a `15 s` untracked walkout.
- **Real-data replay (production `core.jar`):**
  - `set_117_landmarks.json`: `requestedTrimEndRawMs` moved from **`30,602 ms` → `39,170 ms`** (100% of the recording, preserving all of rep 3 through `34.0 s`); production `BarbellPlateTracker` counts exact **3/3 reps** (`100.0%` lock, ROM `51.8 / 50.7 / 50.3 cm`, mean speed `0.20 / 0.21 / 0.20 m/s`) on `set 117`'s untrimmed recording.
  - Across **104** saved eval landmark files: **93/104 (89.4%)** had `0 ms` trim change (zero bloat on healthy sets); the 11 changed sets were trailing missed-rep cases (including deadlift `set_100` where body tracking counted 1 rep, `+4.47 s`).
- **Mutation check:** `7/7` deliberate breaks across `SetLocalizer.kt` (`M1..M3`), `LiftStateMachine.kt` (`M4..M5`), and `Thresholds.kt` (`M6..M7`) caught (`rc=1`).

---

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 300/300 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.03% (14,317/15,226), INSTRUCTION 90.50% (102,369/113,119), BRANCH 71.18%, METHOD 82.81%, CLASS 98.61% |
| `:core:evalSavedSets` | PASS | 0 regressions against baseline (dataset v5; 3/3 previous set; 27/31 AI rep count; 13/13 AI lift) |
| `:app:testDebugUnitTest` | PASS | 182/182 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,816,717 bytes (250.6 MiB), SHA-256 `52b112093dc0d868…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

---

## 4. Pixel 9 install & live verification (2026-12-13, 00:30–00:54 PST) & Not run

- Installed gated debug APK of commit `43af0a5` (`262,816,717` bytes, SHA-256 `52b112093dc0d868…`) onto Pixel 9 (`4B080DLAQ001CS`) via `adb install --no-streaming -r` (`Success`).
- Confirmed live that `M_RET1` kept all **8/8** restored Nov 28 videos (`sets 78..85`) intact across cold starts (`video_uri` non-null on all 8).
- Restored `set 117`'s full unmodified `39.1 s` `REC-6` clip (`12,670,736` bytes, `trimmed_start = 0`, `trimmed_end = 39170`) and updated `set 114` to `HIGH_BAR` (`variant_user_selected = 1`); table-by-table diff across all 15 tables verified 0 other changes and `PRAGMA integrity_check = ok`.
- Re-measured `set 117` on the Pixel 9:
  - First exercised automatic **Re-measure from Barbell Plate**, which counted 3 reps but grabbed an oversized box during walkout (`28 cm` bar travel)—`M_PLT7` immediately caught it live on screen (`Bar travel reads 28 cm here. Your other Conventional Deadlift sets read about 54 cm. The plate may have been picked wrongly. [Pick Barbell Plate Manually]`).
  - Placed the manual plate ring on the 45 cm FringeSport plate via **Pick Barbell Plate Manually (Offline)**: `PlateTrack(set=117, lift=DEADLIFT): usable=true reps=3 lock=1.0 scale=1.33 (standard_45cm)`, writing **3 reps** (`0.21 / 0.22 / 0.21 m/s`, peak `0.49 / 0.43 / 0.46 m/s`, ROM `54.17 / 53.14 / 52.89 cm`, `5%` slowdown) and clearing the `M_PLT7` warning.
  - Verified `set 114` listed under **High Bar Squat** in History and returned the app to the **Record** screen.
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 5. Known gaps & Section 19 items encountered

- `SetLocalizer` still relies on MediaPipe body landmarks to decide trim bounds; if MediaPipe detects `0` poses for the entire trailing portion of a set (never seeing a trailing setup frame), the full recording is already preserved when `hasMeasuredReps == false`, whereas if `>= 1` earlier rep was counted and zero trailing setups were detected, the clip would still end `leadOutSec` after the last counted rep.
- No Section 19 experimental items were modified in this milestone.
