# Milestone M_CNT1 — Stored Rep Count (`PLT-20`, `PLT-21`, `REP-AI-4`)

**Date:** 2026-12-18
**Owner approval:** 2026-12-18, 12:19 AM ("approved" on build 1 plan in `dec17_gym_report.md` §6 and the six-build order).
**Requirement IDs:** `PLT-20`, `PLT-21`, `REP-AI-4` (new), `PLT-17`, `FB-9`, `DEV-12`, `CUE-7`, Section 0 #3.

---

## 1. What was built

Three targeted fixes for the three wrong stored counts from the Dec 17 gym test (9:32 PM deadlift 6→4, 9:38 PM squat 6→5, 9:42 PM squat 6→5) plus the Dec 13 10:45 PM press (3→2):

### `PLT-20` — Plate tracker reads frames using the video's declared colour range and matrix
- **Root cause:** `AndroidVideoPlateTrackRunner.yuvImageToUprightRgb` converted every decoded `YUV_420_888` frame with video-range BT.601 (`Y - 16`, `×298`), while Pixel 9 recordings declare full-range BT.709 (`yuvj420p`, `color_range=pc`, `color_space=bt709`). Dark luma samples `0..16` were crushed to `0`, causing black bumper plates on dark rubber mats to lose contrast and drop lock (Dec 17 9:32 PM deadlift: 4 reps instead of 6).
- **Pure-Kotlin core (`core/.../pose/YuvToRgb.kt`):** `YuvRange` (`LIMITED`, `FULL`), `YuvMatrix` (`BT601`, `BT709`, `BT2020`), `YuvColorFormat` (`UNDECLARED = (LIMITED, BT601)`, `fromAndroidKeys` mirroring `MediaFormat.COLOR_RANGE_*` and `COLOR_STANDARD_*`), and `YuvToRgb` (8-bit fixed-point Kr/Kb integer arithmetic; `UNDECLARED` reproduces the pre-M_CNT1 coefficients `16, 298, 409, -100, -208, 516` bit-for-bit).
- **App wiring (`app/.../pipeline/VideoPlateTrackRunner.kt`):** `VideoColorFormats.of(decoderOutput, track)` checks `codec.outputFormat` first and the container's track `MediaFormat` second per key (ignoring `0` / unspecified), re-querying on `INFO_OUTPUT_FORMAT_CHANGED`, and `VideoColorFormats.forPlateTracking` respects the named Settings switch `pltReadDeclaredVideoColours` (default `1.0`, under Plate Tracking in `Thresholds.kt`, Section 0 #3).

### `PLT-21` — Automatic plate rep count requires a second opinion when body tracking and the AI review agree
- **Root cause:** Whenever automatic plate tracking met its lock threshold, its count unconditionally replaced body tracking — even when body tracking and the AI review agreed against it (Dec 17 9:42 PM squat: edge-on plate 5 vs body 6 & AI 6; Dec 13 10:45 PM press: cloud far-plate 2 vs body 3 & AI 3; Dec 17 9:32 PM deadlift before `PLT-20`: 4 vs body 6 & AI 6).
- **Pure-Kotlin core (`core/.../gemini/PlateCountAgreement.kt`, `SetTrustCheck.kt`, `Thresholds.kt`):**
  - Named Settings switch `pltCountNeedsSecondCounter` (default `1.0`, on at `>= 0.5`).
  - `PlateCountAgreement.decide(plateRepCount, bodyRepCount, aiObservedRepCount, thresholds)`: returns `KEEP_BODY_REPS` only when the switch is on, `plateRepCount` equals neither `bodyRepCount` nor `aiObservedRepCount`, and `bodyRepCount > 0 && aiObservedRepCount != null && bodyRepCount == aiObservedRepCount`. Returns `USE_PLATE` in every other case (plate agrees with either counter, offline / no AI count, 0 measured body reps, or all three disagree).
  - `SetAnalysisReason.PLATE_COUNT_DIFFERS` paired with `SetAnalysisSource.MEASURED` in `SetTrustCheck.evaluate`.
- **App wiring (`OfflinePosePass.kt`, `FallbackComponents.kt`, `FormCoachApp.kt`):**
  - Applied at set end, during AI re-analysis, and during "Re-measure from Barbell Plate" (switching an older standalone plate-tracked set back to body reps while keeping cue-spoken marks via `savedCueLogs`, and preserving `PLATE_COUNT_DIFFERS` across `repairSetSegmentationFromLandmarks`).
  - Exempt on hand-made picks (`PLT-17`, `trackPlateWithManualAnchor` passes `plateWasPickedByHand = true`).
  - Review screen displays `PlateCountAgreement.SET_NOTE` (`review_plate_count_note`) via `SetAnalysisNotices.plateCountNote` when `MEASURED` + `PLATE_COUNT_DIFFERS` + counted reps > 0.

### `REP-AI-4` — The AI review cannot remove a phone rep that its own `rep_times` cover
- **Root cause:** On the Dec 17 9:38 PM squat (6 reps), body tracking measured all 6 reps, while the AI review counted 5 and put rep 4 in `false_rep_indices` even though one of its own `rep_times` sat directly on rep 4.
- **Pure-Kotlin core (`RepCountReconciler.kt`, `Thresholds.kt`):**
  - Named Settings switch `gemAiKeepRepsItTimed` (default `1.0`, on at `>= 0.5`).
  - `RepCountReconciler.phoneRepsTimedByAi(countedMeasuredReps, aiRepTimesRawMs)` assigns each valid AI rep time to the single phone rep it overlaps most (overlap > 0 ms). Any phone rep claimed by an AI rep time is filtered out of `false_rep_indices` before Case 2 drops reps, recording it in `keptAlthoughNamedFalse`. Giving each AI rep time to only one phone rep preserves legitimate removals of trailing re-racks (Nov 22 9:18 PM press) and untimed extra reps (Nov 21 7:24 PM and Dec 17 9:32 PM deadlifts).
- **App wiring (`OfflinePosePass.kt`):** passes `aiUsableRepTimesRawMs` (`GeminiContract.validateAndParseReport(...).usableRepTimes`) as `aiTimedRepsRawMs` at all four reconciliation call sites (set end, AI re-analysis, landmark repair, plate re-measure), while keeping Case 3's strict `repTimes` requirement intact.

### `FB-9` / `DEV-12` — Saved-set eval dataset `v6` and shown-count regression gate
- Extended `SavedSetEval` (`SavedSetEval.kt`) with `evaluateShownCount`, `formatShownCountTable`, and baseline map `shownCountCorrect` (replaying body tracking → `RepCountReconciler.reconcile` with `REP-AI-4` → `PlateCountAgreement.decide` with `PLT-21`).
- Built and uploaded write-once dataset **`v6`** to GCS (`74` sets: `v5`'s 53 sets + 21 lifter-confirmed sets from Dec 13, Dec 14, and Dec 17: sets `119..126`, `131..132`, `133..143`; `74` landmarks, `74` reports, `74` videos). Updated `eval/ground_truth.json`, `eval/baseline.json`, `eval/README.md`.

---

## 2. Verification & Replays

### Before-and-after colour replay (`PLT-20`) across all 70 plate-measured sets with a video on the Mac
Harness: `scratch/m_cnt1/colour_replay.py` + `exact_bin2.py` (exact phone decode & downsampling + production `BarbellPlateTracker` jar). 2 of 72 plate-measured sets (`115`, `116`) have no video on the Mac and were skipped.
- **Harness fidelity:** Under `legacy` (limited BT.601), rep count matched the phone DB on **70/70** sets (after updating set `117` to its restored untrimmed clip `set_117_untrimmed.mp4`), and matched stored bar travel within 0.15 cm and mean speed within 0.01 m/s on **62/70** sets (the remaining 8 are older Nov 23–28 sets tracked on earlier builds).
- **Before (`legacy`) vs After (`declared`, full BT.709 on Pixel 9 recordings):**
  - **68/70** sets kept the exact same rep count; median max per-rep ROM difference **1.24%**, median max per-rep mean speed difference **2.33%**; tracker confidence improved on **13/13** dark-plate deadlifts (`78..82, 94..96, 108..110, 117, 123, 137`).
  - **Improved count (1 set):**
    - `set 137` (Dec 17 9:32 PM deadlift, 6 reps, near black 45 cm bumper plate): **4 reps (lock 0.88, median conf 0.507) → 6 reps (lock 1.00, median conf 0.703)**, ROM 56.5–61.8 cm, mean speed 0.78–1.21 m/s.
  - **Dropped count (1 set):**
    - `set 114` (Dec 12 8:59 PM squat, 4 reps, side view): **4 reps → 2 reps** (lock 1.00, conf 0.709 → 0.677). Frame inspection (`scratch/m_cnt1/set114_full.jpg`) shows the near 45 cm plate was cropped at the top-left corner so the stored pick (`48×59 px`) sat on the **far plate behind the lifter's maroon shirt**; under `legacy` it stayed on his back by luck (inflated 83–88 cm ROM), whereas under `declared` it slid from his back onto his shorts/knee on rep 3.
  - **Sets with >5% per-rep ROM or speed change (same rep count):**
    - `set 119` (Dec 13 10:33 PM squat from behind, 10×25 px edge-on 5 lb Kensui sliver): 3 reps both ways, lock 0.97 → 1.00, rep 2 ROM drifted 72.7 → 32.0 cm (max ROM Δ 56.0%, speed Δ 58.3%).
    - `set 125` (Dec 13 10:45 PM press, wrong far-plate pick, overruled by `PLT-21`): 2 reps both ways, max ROM Δ 12.5%, speed Δ 45.9%.
    - `set 140` (Dec 17 9:46 PM squat from behind, 10×39 px edge-on sliver): 6 reps both ways, ROM tightened slightly closer to true (76.1–82.3 → 73.5–80.2 cm; max ROM Δ 8.1%, speed Δ 35.4%).
    - `set 126` (Dec 13 10:46 PM press, plate leaves top of frame): 3 reps, max ROM Δ 6.7%, speed Δ 6.3%.
    - `set 139` (Dec 17 9:42 PM squat from behind, 10×39 px edge-on sliver, overruled by `PLT-21`): 5 reps, max ROM Δ 5.6%, speed Δ 15.1%.
    - `set 109` (Dec 7 9:19 PM deadlift) and `set 134` (Dec 17 9:24 PM bench): 1-rep speed rounding/boundary shifts of 5.6%–5.9% (ROM within 2%).

### Saved-set eval `v6` (`PLT-21` + `REP-AI-4`) before vs after
- **Switches off (`pltCountNeedsSecondCounter = 0.0`, `gemAiKeepRepsItTimed = 0.0`):** `60/71` shown counts right (`scratch/m_cnt1/eval_v6_before.txt`, exit 1 against `v6` baseline).
- **Switches on (default):** **`65/71`** shown counts right (**+5 improved, 0 worse**; `scratch/m_cnt1/eval_v6_after.txt`):
  - Fixed by `PLT-21`: `set 97` (3→4), `set 125` (2→3), `set 137` (4→6; also fixed by `PLT-20`), `set 139` (5→6).
  - Fixed by `REP-AI-4`: `set 138` (5→6, `kept=4`).
  - Preserved legitimate false-rep drops: `set 43` (2→1), `set 53` (9→8), `set 137` (7→6).
  - Preserved plate-wins-over-disagreeing-body/AI: `set 143` (body 0, AI 5, plate 6 → 6).
  - Remaining 6 wrong in `v6`: `set 3, 38, 42, 50` (older), `set 98` (captured as `MEASURED` before `M_PLT4`), `set 136` (RDL trim, planned in `M_RDL2`).

### Mutation check
- **`17/17`** non-equivalent deliberate breaks caught across `YuvToRgb.kt`, `PlateCountAgreement.kt`, `RepCountReconciler.kt`, `SetTrustCheck.kt`, `VideoPlateTrackRunner.kt`, `OfflinePosePass.kt`, and `FallbackComponents.kt` (`scratch/m_cnt1/mutation_summary.txt`); all files restored byte-for-byte (SHA-256 verified).

---

## 3. Section 15.2 Gate Results

All eight gates run together with `--rerun-tasks` (`BUILD SUCCESSFUL in 2m 51s`, `61 actionable tasks: 61 executed`; log `scratch/m_cnt1/gates.log`):

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | **PASS** | **398/398** passed in 51 classes (0 failures, 0 skipped; +21 new vs M_DEPTH2's 377) |
| `:core:jacocoTestCoverageVerification` + report | **PASS** | **LINE 94.88%** (15,406/16,238), INSTRUCTION 91.29% (109,923/120,409), BRANCH 73.52% (8,692/11,823), COMPLEXITY 63.16%, METHOD 84.25%, CLASS 99.04% |
| `:core:evalSavedSets` | **PASS** | **No regressions** against `v6` baseline (`74` sets / `71` scored: body rep count 53/71, AI rep count 45/51, AI lift 34/34, previous set 3/3, **shown rep count 65/71**) |
| `:app:testDebugUnitTest` | **PASS** | **216/216** passed in 27 classes (0 failures, 0 skipped; +8 new vs M_DEPTH2's 208) |
| `:app:assembleDebug` | **PASS** | `app-debug.apk` **263,013,325 bytes (250.8 MiB)**, SHA-256 `d31678f7ad8d20af13369a3a8fee672080336dae5c298bb531e3dd4de857a6dc` (copied to `scratch/m_cnt1/app-debug-m_cnt1.apk`) |
| `:app:verify16KbAlignment` | **PASS** | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, `PT_LOAD p_align=0x4000` |
| `:app:checkNoAgplDependencies` | **PASS** | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | **PASS** | 0 real media files in git |

---

## 4. Known gaps & Not run

### Known gaps
1. **Stored AI reviews on existing sets are unchanged.** Fixing rep counts on `set 137`, `138`, or `139` via free re-measure or landmark repair does not rewrite their stored Coach tab prose (which still mentions 4/5 reps or Box/SSB until an AI re-analysis is requested).
2. **Pre-existing re-analysis source label edge case:** if a previously `PLATE_TRACKED` set keeps its stored plate reps during `reanalyzeExistingSet` because plate tracking failed or stood alone with the same rep count as body tracking, `recordAnalysisOutcome` still marks `analysisSource = MEASURED`. Untouched in this milestone.
3. **`set 136` (Dec 17 9:29 PM RDL, 6→5)** is caused by the after-set floor-pull trim cutting rep 1 away; scheduled for build 4 (`M_RDL2`).
4. **Far-plate / edge-on-sliver picks** (`set 114`, `set 119`) remain sensitive to tiny or occluded anchor boxes until plate-size/anchor filtering (`M_PSZ1`) lands.

### Not run (manual steps)
1. **`:app:connectedDebugAndroidTest`** — not run. Manual command when the Pixel 9 is connected and unlocked:
   ```bash
   ./gradlew :app:connectedDebugAndroidTest
   ```

---

## 5. Open PRD Section 19 items encountered

- **Section 19 #1 (real-gym calibration & eval growth):** dataset grew from `v5` (53 sets) to `v6` (74 sets / 71 scored) and added a regression gate on combined shown rep count; rules were tuned on these same sets (in-sample), so out-of-sample workouts remain the real test.
- **Section 19 #5 (plate size / non-standard plates & edge-on views):** `set 119` and `set 139` reinforce that edge-on slivers from behind and cropped near plates (`set 114`) need `M_PSZ1` / anchor-quality rejection rather than relying on tracker lock alone.

---

## 6. Pixel 9 install & live verification (2026-12-18)

Owner approved installing `M_CNT1` and running the Dec 17 repairs plus AI re-analyses on 2026-12-18 at 10:23 AM.

- **Install:** `adb install --no-streaming -r scratch/m_cnt1/app-debug-m_cnt1.apk` (SHA-256 `d31678f7ad8d20af13369a3a8fee672080336dae5c298bb531e3dd4de857a6dc`) onto Pixel 9 (`4B080DLAQ001CS`, `lastUpdateTime=2026-12-18 10:24:16`). Pre-install backup `scratch/m_cnt1/phone_before_install`, post-install launch backup `scratch/m_cnt1/phone_after_install` (0 unintended diffs across all 15 SQLite tables and DataStore settings; 0 crashes).
- **Live on-phone repairs & AI re-analyses** (chronological order; final backup `scratch/m_cnt1/phone_after_repairs`, app force-stopped cleanly, 0 crashes):
  1. **Dec 17 9:32 PM deadlift (`set 137`) — Re-measure from Barbell Plate (`PLT-20`, free):** logcat confirmed `PlateTrack colours of live_set_1797571957102_deadlift_trimmed.mp4: read as FULL BT709; the video declares FULL BT709` and `PlateTrack(set=137, lift=DEADLIFT): usable=true reps=6 lock=1.0 scale=1.51 (standard_45cm) reason=null`. Rep count updated **4 → 6** (`PLATE_TRACKED`, mean speeds `0.78–1.21 m/s`, ROM `56.5–61.8 cm`; AI-count-differs notice gone).
  2. **Dec 17 9:38 PM squat (`set 138`) — Detailed Re-Analysis (report `287`, `mode=deep`, `$0.5945`):** updated **5 → 6 reps** (`MEASURED`, `HIGH_BAR`, AI `observed_rep_count = 6`, `false_rep_indices = []`, 115,532 input / 1,053 output / 5,566 thoughts tokens), clean coaching summary with zero Box Squat mention.
  3. **Dec 17 9:42 PM squat (`set 139`) — Re-measure from Barbell Plate (`PLT-21`, free):** logcat confirmed `FULL BT709` and `PlateTrack(set=139): plate counted 5, body tracking and the AI review both 6; the body's reps are kept`. Updated **5 → 6 reps** (`PLATE_TRACKED` → `MEASURED`, `analysis_reason = PLATE_COUNT_DIFFERS`, body ROM `50.3–54.8 cm`, mean speeds `0.35–0.46 m/s`), displayed `review_plate_count_note` banner, and cleared the bogus bar-travel warning and count-differs notice.
  4. **Dec 17 9:51 PM squat (`set 141`) — Detailed Re-Analysis (report `288`, `mode=deep`, `$0.4233`):** `5 reps` (`PLATE_TRACKED`, `HIGH_BAR`, 84,895 input / 866 output / 3,322 thoughts tokens), clean coaching summary (`compared_with_set_id = 140`, `SQ-1` visual on all 5 reps, zero SSB mention).
  5. **Dec 17 9:55 PM squat (`set 142`) — Detailed Re-Analysis (report `289`, `mode=deep`, `$0.5750`):** `6 reps` (`PLATE_TRACKED`, `HIGH_BAR`, 103,833 input / 730 output / 7,254 thoughts tokens), clean coaching summary (`compared_with_set_id = 141`, `SQ-1` visual on all 6 reps, zero SSB mention).
- **Database diff (`phone_after_repairs` vs `phone_before_install`):** only sets `137, 138, 139, 141, 142` were modified (`sets` 134→134, `reps` 663→667, `coach_reports` 276→279, `snippets` 427→431, `cue_logs` 570 unchanged; total AI re-analysis cost `$1.5929`).
