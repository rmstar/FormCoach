# Milestone M_DEPTH1 — The Spoken Depth Cue Is Held From Every View

**Date:** 2026-12-16  
**Requirements implemented:** `CUE-7` (the squat depth cue of `SQ-1`)  
**Owner approval:** 2026-12-16, 3:31 PM. Asked "Stop the spoken 'Sit deeper' from the side too, until the reading is fixed?", the owner answered: "Agree with your recommendation to stop 'Sit deeper' if it's incorrect feedback." The plan was stated before the code: requirement `CUE-7`, the hold rule in `CueArbiter.kt`, tests in core and app, mutation check, all eight Section 15.2 gates.

---

## 1. What was built

- **"Sit deeper" is not spoken from any camera view (`CUE-7`).**
  - `LiveCueViewHolds.SQUAT_DEPTH_CUE_HELD_FROM` (new named constant in `core/.../cues/CueArbiter.kt`): every camera view. `LiveCueViewHolds.heldFaultIds` returns `SQ-1` for a back squat from any of them. Until now it did so from the front or back only (`M_LIVE1`).
  - Nothing else changed in the code. The rest follows from the hold the cue arbiter already had:
    - The depth cue ("Sit deeper — hips below knees.") is never spoken and never counted towards the third-time tip.
    - A rep whose only flag is depth is not called "Good." or "Better.": the phone does not know it was clean.
    - The cue is stored with the set's voice cues as held (`held_for_camera_view`), not as spoken.
    - The depth flag stays on the rep card and in the review, as the owner asked on 2026-12-15.
    - The squat's other cues are spoken as before. When a rep has depth and another flag, the other cue is spoken.
  - The hold covers every squat variation. A box squat's missed-touch flag is the same `SQ-1`.

---

## 2. Why

- **The owner's judgement of four sets (2026-12-15), against the phone's reading at the bottom:**

| Set | Camera | Owner | Phone reads the hip above the knee by | Phone's flag |
|---|---|---|---|---|
| Dec 14, 11:46 PM | side | just above parallel, not deep enough | 15 to 19 cm | right |
| Dec 14, 11:45 PM | side | barely at parallel, OK | 14 to 16 cm on reps 2 and 3 | wrong on reps 2 and 3 |
| Dec 13, 10:35 PM | behind | barely at parallel, OK | 7 to 13 cm | wrong |
| Dec 12, 8:48 PM | behind | looks good | 7 to 19 cm | wrong |

- Since Nov 30 the phone flagged depth on 39 of the owner's 43 straight-bar squat reps.
- **Cause, found on 2026-12-16** from the picture at the bottom of each of the 13 reps of those sets, with the tracking's points drawn on it (`scratch/depth_study/stills/`):
  - The tracking's hip point sits at the waistband on all four sets. In a deep squat the waistband is well above the hip joint, so the hip reads high against the knee on nearly every rep.
  - On Dec 14 11:45 PM the 45 cm plate on the bar, filmed from close at the side, covers the trunk and hips. The tracking finds nobody for 0.6 to 0.8 s at the bottom of every rep (208 of the set's 541 pictures have nobody found). Its reading is taken on the way down.
  - Moving the hip point down along the line of the trunk does not separate the too-high set from the three the owner passed (`scratch/depth_study/pelvis_offset.py`).
- A plan for the reading itself is with the owner (`depth_fix_plan.md` in the brain directory). Nothing of it is built.

---

## 3. Verification & tests

- **Core, changed: `FormCueGateAndViewHoldTest`** (1 test): depth is held from every view; nothing else is held; nothing is held for another lift.
- **Core, changed and new: `LiveStartAndNoticesTest`** (21 tests, 20 before).
  - Changed: a squat that is high on every rep, filmed from the side and from behind. Form cues are on, the depth cue is not spoken, no rep is called good, the cue is stored as held and never as given, every rep card keeps the flag, no notice.
  - New: with depth held, the squat's hips-first cue is still spoken from the side.
  - Re-based: the pause-speed test (`SEG-5`) used the depth cue as its spoken cue; it now uses the hips-first cue.
- **App, changed: `LiveStartAndNoticesRobolectricTest`** (1 test): through the camera screen, a side-view squat with a high second rep. The counts and "Good." for the clean first rep are spoken, "Sit deeper" is not, the stored cue is marked held and not spoken, and the depth flag is still stored with the set.
- **Mutation check:** `12/12` deliberate breaks caught (`scratch/m_depth1/mutation_summary.txt`), each by a failing test, none by a compile error: 9 in core, 3 run through the app's test. Among them: the hold as it was (front or back only), the side only, no view, every lift, another cue held instead, the coach not passing the hold on, a held rep called good.
- **Replay of saved sets** (Mac; the saved body-tracking frames fed to the coach as the app feeds it; no audio; `scratch/m_depth1/replay_with_hold.json` against `scratch/m_rdl1/replay_final_on.json`):
  - On the 53 live sets from Nov 28 to Dec 14 the depth cue was spoken 5 times, on 3 side-view sets (Nov 28 9:32 PM, Dec 14 11:45 PM, Dec 14 11:46 PM). Now 0.
  - Form cues and praise spoken: 91 before, 89 now. On those three sets the next cue in line is spoken instead: "Keep your weight centered over mid-foot." on both Dec 14 sets, "Heels down — whole foot." on Nov 28 9:32 PM.
  - Counts, counts spoken, notices, form checks on or off and rests seen: unchanged on all 68 sets.

---

## 4. Section 15.2 gate results

All eight gates run together with `--rerun-tasks` on the source and tests that were committed (`BUILD SUCCESSFUL in 2m 38s`, 61 tasks executed). The mutation check ran before them on the same source and left every file byte-identical. The documents were written after the run.

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 356/356 passed (0 failures, 0 skipped); 355 before, 1 new |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.48% (15,002/15,879), INSTRUCTION 90.94% (107,130/117,807), BRANCH 72.69%, METHOD 83.71%, CLASS 98.66% |
| `:core:evalSavedSets` | PASS | No regressions against the baseline (rep count 42/51; AI rep count 27/31; AI lift 13/13; previous set 3/3) |
| `:app:testDebugUnitTest` | PASS | 196/196 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,915,021 bytes (250.7 MiB), SHA-256 `9bf62b5e94013bda…`; copy in `scratch/m_depth1/app-debug-m_depth1.apk` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, aligned at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

---

## 5. Pixel 9 install (2026-12-16, 3:57 PM) & Not run

- **Why it was installed without a second question:** the owner had said the phone was free at 3:31 PM, asked for the `M_RDL1` install, and in the same message agreed to stop the cue. The `M_RDL1` build went on at 3:35 PM (`M_RDL1.md`, section 5); this build 22 minutes later.
- **Before the install.** The phone was locked and nobody was using the app (keyguard showing; the app idle on the screen it was launched to). The app was stopped and the database, settings and file list copied off (`scratch/m_depth1/phone_before/`: 123 sets, 265 reviews, integrity check ok).
- **Install.** The gated debug APK of the source committed as `de537b9` (262,915,021 bytes, SHA-256 `9bf62b5e94013bda…`) with `adb install --no-streaming -r`: `Success`, `lastUpdateTime=2026-12-16 15:57:18`.
- **After the install.** The app was launched. Ten seconds later the log held no crash line, and all 15 tables, the file list and the settings were identical to the copy from before (`scratch/m_depth1/phone_after_install/`).
- **Not run on the phone:** a squat set with this build. On the owner's next squat set, read the set's stored voice cues: no `SQ-1` entry may be marked as spoken; a depth entry, if any, carries `held_for_camera_view`.
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 6. Known gaps & Section 19 items encountered

- **The depth flag on the rep card and in the review is as wrong as the cue was.** It is shown because the owner asked for it to stay. The plan with the owner asks whether to keep showing it until the reading is fixed.
- **The AI review repeats the phone's depth numbers when it agrees with them.** On Dec 14 11:46 PM it wrote "your hips stopped about 15 to 19 cm above knee height"; that is the phone's reading. On Nov 30 9:07 PM and 9:18 PM its depth issue is marked as coming from the phone's measurement. Not changed here; part of the plan.
- **The next cue in line is spoken instead, and no flag but depth has a human label.** On the two Dec 14 sets the cue that takes its place is the mid-foot cue, which the AI review raised on both sets too. On Nov 28 9:32 PM it is the heel cue. The AI review disputed the phone's heel flag on Dec 14 11:45 PM.
- **Praise is rarer on squats.** A rep with a depth flag and nothing else is not called "Good.", and the phone flags depth on most reps.
- **Nothing tells the lifter that the depth cue is off.** It is the owner's decision; no notice was added.
- No Section 19 experimental items were modified in this milestone.
