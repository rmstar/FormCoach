# Milestone M_RDL2 — After-Set RDL Counting from the Top, Rep-1 Trim Preservation & Inverted-Torso Glitch Filter (`SEG-8`, `POSE-13`, `REC-2`, `REC-3`, `CUE-7`)

**Date:** 2026-12-18  
**Owner approval:** 2026-12-18, 3:49 PM ("2. approved" on the Build 4 plan).  
**Requirement IDs:** `SEG-8`, `POSE-13`, `REC-2`, `REC-3`, `SEG-2`, `SEG-4`, `CUE-7`, `DEV-12`, Section 0 #3.

---

## 1. Root-Cause Discovery on Dec 17 9:29 PM RDL (`set 136`)

Video frame inspection (`scratch/m_rdl2/set136_rep1_rep6.jpg`) and raw landmark tracing (`scratch/m_rdl2/trace_135_136.txt`) uncovered **two distinct bugs**:

1. **After-set pass was floor-only (`SetLocalizer`):** `M_RDL1` turned on `deadliftFromTopEnabled` only in `LiveCoachingSession`. After the set ended, `SetLocalizer` waited for a floor deadlift setup posture, skipped rep 1 (bottom at `5.5 s`), and anchored the trim clip at `6.234 s` — chopping rep 1 out of the trimmed video before plate tracking and Gemini ever saw it.
2. **Rep 6 was dropped by an upside-down MediaPipe skeleton flip, not re-racking:** On the video, the lifter finished rep 6 cleanly and stood tall (`19.0 s -> 20.5 s`) before walking to the rack (`20.5 s -> 21.6 s`). However, at the bottom of rep 6 (`18.034–18.334 s`), four MediaPipe frames flipped the torso upside down (`shoulderY` dropped 26–39 cm below `hipY`, `sin_below = (shoulderY - hipY) / torsoLen = 0.73–0.97`, wrists teleported to ankle level). Two of those frames survived `PoseGlitchFilter` (whose neighbor-median window got poisoned and dropped the real sandwiched frame at `18.234 s`), spiking measured depth to `52.6 cm` vs earlier reps' `37.0 cm` median (`+15.6 cm > segTopPutDownDeeperCm = 12.0 cm`), causing `endDeadliftTopCycleAtTheTop` to discard rep 6 as `barWasPutDown`.

Across all 92 non-bench saved sets (`scratch/m_rdl2/check_inverted_v6.py`), real deep RDLs/deadlifts reach at most `sin_below = +0.37` (one frame at `+0.48` on `set 100`), while upside-down skeleton flips sit at `+0.73..+1.00`. A dimensionless threshold of `0.55` (~33° below horizontal) separates them cleanly both live and offline with zero latency.

---

## 2. What was built

### 1. Named Settings thresholds (`Section 0 #3`, `Thresholds.kt`)
- `segOfflineDeadliftFromTopEnabled = 1.0` (Segmentation, `offlineDeadliftFromTopEnabled = >= 0.5`): enables `SEG-8` top-start RDL segmentation in the after-set `SetLocalizer` pass (`0.0` restores pre-`M_RDL2` floor-only post-set segmentation).
- `segGlitchMaxTorsoInvertSin = 0.55` (Segmentation): drops standing-lift frames where `(shoulderY - hipY) / torsoLen > 0.55` (`0.0` disables).
- Both are exposed in Settings → Threshold Editor under **Segmentation** and reset cleanly via **Reset to Defaults**.

### 2. Inverted standing-torso glitch drop (`POSE-13`, `PoseGlitchFilter.kt`, `SetLocalizer.kt`, `LiveCoachingSession.kt`)
- Added `PoseGlitchFilter.isInvertedStandingTorso(frame, liftType, thresholds)` (exempting `LiftType.BENCH_PRESS` and disabled when `<= 0.0`) and `dropInvertedStandingTorso(frame, liftType, thresholds)`.
- Updated `PoseGlitchFilter.dropGlitchFrames(frames, thresholds, liftType = null)` to clear inverted standing-torso frames **before** `glitchFrameIndices` computes neighbor medians so flipped frames cannot poison adjacent real frames.
- `SetLocalizer` passes `liftType` into `dropGlitchFrames(...)`.
- `LiveCoachingSession` feeds `dropInvertedStandingTorso(rawFrame, liftType, thresholds)` into `smoother.smooth(...)` while preserving untouched `rawFrame` in `recordedFrames` (`REC-4`), fixing the glitch both live and offline.

### 3. After-set RDL from the top & honest display (`SEG-8`, `REC-2`, `REC-3`, `CUE-7`, `SetLocalizer.kt`, `RulesEngine.kt`, `FaultDisplayNames.kt`, `GeminiClient.kt`, `FormCoachApp.kt`)
- `SetLocalizer.localizeAndSegment` constructs `LiftStateMachine` with `deadliftFromTopEnabled = thresholds.offlineDeadliftFromTopEnabled`. Because rep 1 is now detected from the top, `SetLocalizer` anchors the trim window before rep 1 with its lead-in preserved.
- Added `RulesEngine.COUNTED_FROM_TOP_STORED_ENTRY = "DL:counted_from_top"`.
- `FaultDisplayNames.positiveHighlightsForSet`, `RulesOnlyReportBuilder` (`GeminiClient.kt`), and `PostSetReviewScreen` fallback positives (`FormCoachApp.kt`) omit off-the-floor deadlift praise when `DL:counted_from_top` is present.
- `PostSetReviewScreen` rep cards treat `DL:counted_from_top` as unchecked (`anyCheckNotMeasured`), showing `"No flags"` instead of `"✓ Clean rep"`.
- Upgraded `eval/baseline.json` on `123`, `124`, and `136` from `WRONG_COUNT` to `CORRECT_MEASURED`.

---

## 3. Verification, 37-Set Mac Replay & Mutation Check

- **37-set deadlift/RDL Mac replay (`scratch/m_rdl2/Rdl2Verify.java`, `scratch/m_rdl2/rdl2_verify_37.txt`):**
  - **25/25 floor deadlifts:** 100% byte-identical offline counts (`top=0`), exact trim start/end ms, and live counts.
  - **11/11 visible RDLs (`sets 23, 24, 25, 62, 63, 64, 99, 100, 123, 124, 136`):** offline body-tracked count **`2/11 -> 11/11` exact**; live count **`10/11 -> 11/11` exact**.
  - **Dec 17 9:29 PM RDL (`set 136`):** live `5 -> 6`, offline `4 -> 6`, trim window `[6234, 20501] -> [2700, 20934]` ms (rep 1 and full lead-in/lead-out kept).
  - **Dec 17 9:27 PM RDL (`set 135`, half out of frame):** stays `0` offline, `1` live, AI estimate `6`.
- **Core tests (`DeadliftFromTopTest`, 2 new + 2 updated):** default after-set RDL counts from top & keeps rep 1 + `>= 1.5 s` lead-in while floor deadlift stays unchanged and `segOfflineDeadliftFromTopEnabled = 0.0` restores floor-only; `set 136` rep 6 inverted-torso glitch reproducer (`5 -> 6` live & offline, `BENCH_PRESS` exempt, real horizontal RDL preserved, `0.0` disable); no floor praise on top-start RDLs; named Settings descriptors.
- **App Robolectric tests (`RdlAfterSetRobolectricTest`, 2 new):** end-to-end `OfflinePosePass` + Room + Compose Review UI on a 6-rep RDL with 4.5 s lead-in & rep 6 bottom glitches (`6` stored reps, rep 1 in trim window, `DL:counted_from_top`, no floor praise in rules-only report or empty-positives Review fallback card, `"No flags"` on rep card); floor deadlift non-regression + DataStore persist & reset of both switches.
- **Mutation check (`scratch/m_rdl2/mutate.py`, `scratch/m_rdl2/mutation_summary.txt`):** **`13/13`** non-equivalent breaks caught across `Thresholds.kt` (M1–M2), `PoseGlitchFilter.kt` (M3–M6), `SetLocalizer.kt` (M7–M8), `LiveCoachingSession.kt` (M9), `FaultDisplayNames.kt` (M10), `GeminiClient.kt` (M11), and `FormCoachApp.kt` (M12–M13), with SHA-256 byte-identical restore verified.

---

## 4. Section 15.2 Gate Results

All eight gates run together with `--rerun-tasks --no-daemon` (`BUILD SUCCESSFUL in 3m 4s`, `61 actionable tasks: 61 executed`; log `scratch/m_rdl2/gates.log`):

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | **PASS** | **412/412** passed in 53 classes (0 failures, 0 errors, 0 skipped; +2 new vs `M_CUE2`'s 410) |
| `:core:jacocoTestCoverageVerification` + report | **PASS** | **LINE 94.96%** (15,663/16,494), INSTRUCTION 91.42% (111,603/122,082), BRANCH 74.09% (8,920/12,039), COMPLEXITY 63.91% (5,413/8,470), METHOD 84.50% (2,557/3,026), CLASS 99.05% (312/315) |
| `:core:evalSavedSets` | **PASS** | **No regressions** against `v6` baseline (`74` sets / `71` scored; body-tracked rep count **56/71**, +3 RDLs `123, 124, 136` locked in; shown rep count **65/71**) |
| `:app:testDebugUnitTest` | **PASS** | **224/224** passed in 30 classes (0 failures, 0 errors, 0 skipped; +2 new vs `M_CUE2`'s 222) |
| `:app:assembleDebug` | **PASS** | `app-debug.apk` **263,062,477 bytes (250.9 MiB)**, SHA-256 `3d1070737fc893f20b61e5e9ed10e89d9b8521166c5226c36d83beaa82daeb79` (copied to `scratch/m_rdl2/app-debug-m_rdl2.apk`) |
| `:app:verify16KbAlignment` | **PASS** | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, `PT_LOAD p_align=0x4000` |
| `:app:checkNoAgplDependencies` | **PASS** | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | **PASS** | 0 real media files in git |

---

## 5. Known gaps & Not run

### Known gaps
1. **Saved Dec 17 9:29 PM RDL (`set 136`) on the phone still holds its old trimmed 5-rep clip until repaired.** Installing `M_RDL2` does not rewrite stored sets. The full untrimmed video (`live_set_1797571751464_deadlift.mp4`, `8.1 MB`) is backed up on the Mac (`scratch/dec17_gym/videos/set_136_full.mp4`) and can be restored/re-run on the phone if the owner wants.
2. **Eval `v6` manifest `shownCount` on `set 136`:** the captured `v6` manifest stores `plateReps = 5` and `aiReps = 5` from the old trimmed clip, so `PlateCountAgreement` keeps `5` on the frozen manifest while `bodyRaw` upgraded `4 -> 6` (`CORRECT_MEASURED`).
3. **Half-out-of-frame RDLs (`set 135`)** still fall back to the AI review (`0` body-tracked reps), and on-device RDL form rules remain intentionally absent per owner decision (2026-12-15).

### Not run (manual steps)
1. **Pixel 9 install & live gym RDL check (awaits owner approval):**
   - Pull pre-install backup, install `scratch/m_rdl2/app-debug-m_rdl2.apk` via `adb install --no-streaming -r`, launch cold and verify 0 crashes and 0 DB/file/settings diffs.
   - Next gym workout: record a 6-rep RDL starting at the top (or from knee-height J-cups), verify live count reaches 6, after-set History shows 6 reps with rep 1 inside the video clip, no floor-deadlift praise, and `"No flags"` on rep cards.
2. **`:app:connectedDebugAndroidTest`** — not run. Manual command when Pixel 9 is connected and unlocked:
   ```bash
   ./gradlew :app:connectedDebugAndroidTest
   ```

---

## 6. Open PRD Section 19 items encountered

- **Section 19 #1 (real-gym calibration & eval growth):** `segGlitchMaxTorsoInvertSin = 0.55` was calibrated on 92 non-bench saved sets of one lifter (`max real sin = 0.48`, `glitch sin = 0.73–1.00`); verify on future recordings from steeper overhead/low camera angles.

---

## 7. Pixel 9 install & Dec 17 9:29 PM RDL repair (2026-12-18)

Owner approved installing `M_RDL2` and repairing Dec 17 9:29 PM RDL (`set 136`) on 2026-12-18 at 6:13 PM.

- **Install:** `adb install --no-streaming -r scratch/m_rdl2/app-debug-m_rdl2.apk` (SHA-256 `3d1070737fc893f20b61e5e9ed10e89d9b8521166c5226c36d83beaa82daeb79`) onto Pixel 9 (`4B080DLAQ001CS`, `lastUpdateTime=2026-12-18 18:39:15`). Pre-install backup `scratch/m_rdl2/phone_before_install` (0 diffs vs `scratch/m_cue2/phone_after_install`), cold launch for 8 s with 0 crashes (`scratch/m_rdl2/logcat_install.txt`), force-stopped cleanly, post-install backup `scratch/m_rdl2/phone_after_install`: **0 diffs** across all 15 SQLite tables (`134` sets, `279` reviews, integrity `ok`), **0 files added/removed** (`639` in `files/sets`), DataStore byte-identical (`52,765` bytes).
- **Dec 17 9:29 PM RDL (`set 136`) repair:** Restored the unmodified `REC-6` full recording (`live_set_1797571751464_deadlift.mp4`, `8,121,254` bytes, `24.53 s`) onto `live_set_1797571751464_deadlift_trimmed.mp4`, updated `sets` row `136` trim bounds (`6234..20501 -> 0..24568` ms), and ran **Re-measure from Barbell Plate** in the app UI (`PlateTrack(set=136, lift=DEADLIFT): usable=true reps=6 lock=1.0 scale=1.69 (standard_45cm)`, `FULL BT709`).
- **Post-repair diff (`scratch/m_rdl2/phone_after_repair` vs `phone_before_install`):**
  - Only `set 136` changed across all 15 tables (`134` sets, `279` reviews, `639` files, byte-identical Settings `52,765` bytes, integrity `ok`).
  - `reps`: old 5 reps (`5583..5587`) replaced by **6 `PLATE_TRACKED` reps** (`5702..5707`), all carrying `["DL:counted_from_top"]`; 2 old floor-deadlift faults (`11032, 11033`) removed.
  - Per-rep measurements: reps 1–5 ROM `36.3–38.5 cm`, mean `0.53–0.64 m/s`, peak `0.66–0.77 m/s`; rep 6 peak `0.82 m/s`, ROM `43.6 cm`, mean `0.17 m/s` (note: plate-wave peak ran to `21.13 s` where the bar was lifted slightly onto the rack J-cups after standing up at `19.0 s`, inflating rep 6's concentric duration and slowdown to `73%`; stored AI report `279` still holds its earlier 5-rep summary without spending an AI call).
  - App left force-stopped cleanly after verification. Live gym RDL recording check awaits the next workout.

