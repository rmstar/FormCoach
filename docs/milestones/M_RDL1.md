# Milestone M_RDL1 — An RDL Starts at the Top and Is Counted Live

**Date:** 2026-12-16  
**Requirements implemented:** `SEG-8` (new), `SEG-1`, `SEG-2`, `SEG-3`, `SEG-6`, `TRK-4`, `TRK-6`, `TRK-7`, `FRM-9`, `CUE-7`, `DEV-9`, `TEST-1`, Section 0 #3  
**Owner approval:** Plan (`m_rdl1_plan.md`) approved on 2026-12-15 at 10:20 PM, with three answers that changed it:
- On an RDL set the coach says nothing but the count (choice C).
- "The bar is either in my hand to start or picked up off J-cups on my rack at around knee height."
- "The important thing to distinguish RDL vs conventional deadlift is that on RDL the lifter doesn't drop the weight on the floor at the end of the rep."

**Owner's report (2026-12-13 and 2026-12-14):** no counts on the RDL sets. "RDLs typically start at the top and end at the bottom (opposite of regular deadlifts)." Start at the top, and count live like the other lifts.

---

## 1. What was built

- **Standing with the bar is a start position (`SEG-8`, `SEG-1`).**
  - `LiftStateMachine(deadliftFromTopEnabled)`. Only the live coach turns it on (`LiveCoachingSession(countDeadliftFromTop = true)`, the default the app uses). The pass after the set segments as before.
  - The top (`isDeadliftTopPosture`): trunk at least 55° from the horizontal, hips and knees at least 120° open where they can be measured, hands between 14 cm above and 25 cm below the hip joint, shoulders, hips and hands inside the picture, for 3 pictures. The legs need not be in view: at the top of an RDL the plates hide the knees.
  - Before, the coach waited for a pull from the floor. In the replay it counted 2 of the 9 RDL sets right and told all 10 it could not find the start position.
- **A descent from the top, and what it turns out to be (`SEG-8`, `SEG-2`, `SEG-3`).**
  - A descent begins when the hands are 9 cm further under the hip joint than they hung in the last 1.5 s at the top (`updateDeadliftTop`). It is judged against the hip, so walking back from the rack with the bar is not one.
  - **Back at the top: a rep,** counted there (`SegmentedRep.startedFromTop`; lowering first, then the bottom, ending at the top). Not a rep: a dip of under 25 cm; a descent that is over in under 0.6 s (the tracking putting the hands far too low for a picture or two); one more than 12 cm deeper than the set's reps, once there are two to compare with (the bar put down, the lifter standing up without it).
  - **Staying down in the floor start position: the bar rests on the floor.** The hands stay within 8 cm of their lowest point for 1.7 s, at least 25 cm down, with the lifter in the position a pull from the floor starts from in at least half of those pictures. The coach cannot see the floor or the bar; this is what it can see of "the weight is put down". From there the set is a deadlift from the floor and the code that has always handled it takes over: straight into the setup when no rep has been counted, into the rest between reps (count kept) when some have.
  - **Staying down above the floor on the first descent of the set: the bar taken from a rack.** Not a rep. Later in the set a lifter who stays down above the floor is waited for: a rep with a pause in it.
  - When the set ends, a descent still under way is not a rep. After reps from the top followed by a rest on the floor, standing up from the bar is not a pull.
- **Counting only, and nothing said (`SEG-6`, `TRK-4`, `TRK-6`, `TRK-7`, `CUE-7`).**
  - A set counted from the top gets the count. No form cue, no praise, no "Counting only" notice, no review note, no first-rep check, and no "can't find your start position" once the lifter has been seen at the top.
  - The deadlift's form checks are not run on a rep from the top (`RulesEngine`: `NotEvaluatedReason("DL", "counted_from_top")`), and the set gets no slowdown note.
  - One silent entry in the set's cue record (`SEG-8`, `counted_from_top_no_form_checks`) says how the set was counted.
- **Form cues when the set turns out to be a deadlift from the floor (`FRM-9`).**
  - The picture is judged on the first 0.5 s after the deadlift's own start rule would have found the lifter at the bar (`LiftStateMachine.deadliftFloorSetupSinceMs`, `LiveCoachingSession.gateSeenAtTheBar`), as for a lifter found at the bar. Not on the pictures 1.7 s later, when he is bent over the bar with the plates in front of his feet.
- **Named settings (Section 0 #3).** 13, in Settings under Segmentation: `segTopStartMinBackAngleDeg` 55°, `segTopStartMinJointAngleDeg` 120°, `segTopLockoutMinJointAngleDeg` 136°, `segTopHandBelowHipMaxCm` 25 cm, `segTopHandAboveHipMaxCm` 14 cm, `segTopStartFrames` 3, `segTopDepartDropCm` 9 cm, `segTopDepartWindowSec` 1.5 s, `segTopMinDescentCm` 25 cm, `segTopMinRepSec` 0.6 s, `segTopNearBottomBandCm` 8 cm, `segTopFloorRestSec` 1.7 s, `segTopPutDownDeeperCm` 12 cm.
- **Test data (`DEV-9`, `TEST-1`).**
  - `SyntheticLiftGenerator.generateDeadliftMoves`: the lifter moves between named depths (standing with the bar, hands at the knees, the floor start position), holds included. `generateRdlFromTop` is the RDL built from it.
  - With no live camera, the camera screen plays that RDL for Deadlift with the Straight-Leg / RDL variation (`FormCoachApp.previewFrames`).

---

## 2. What changed from the approved plan while building

1. **Nothing is said (the owner's choice C).** The plan's sentence and review note were not built, and `FormCueGate.kt` and `LiveCheckNotes.kt` did not change. The first-rep check had to be silenced too: in the replay it would have said "I lost sight of your hands" or "knees" on 4 of the 10 RDL sets. That took one line in the app (`FormCoachApp.maybeSpeakFirstRepTrackingCheck` reads `firstRepCheckSilent`), where the plan expected no app change.
2. **"Stays near the bottom" became two rules.** The plan had one: 1.8 s near the bottom makes the set a deadlift from the floor. The owner's answers named two different things that stay down: the weight put down on the floor, and the bar being taken from J-cups. So: down in the floor start position is the floor; down above the floor on the first descent is the rack; down above the floor later is a paused rep and is counted.
3. **The two numbers moved from 10 cm and 1.8 s to 8 cm and 1.7 s.** Measured with the real code, the first rep of Nov 30 9:34 PM stayed 1.77 s within 10 cm of its lowest point: one picture short of being dropped. On 8 of the 10 sets the first rep is the one that stays longest near the bottom. Section 3 has the measurements.
4. **A descent is judged against the hip, and "stayed down" needs the depth of a rep.** On Nov 23 9:21 PM the bar is carried out with the hands 12 cm above the hip joint, the arms then hang, and the lifter stands about a second before the first rep. Without the depth condition that hold was taken for the bar on a rack, and the first rep lost, as soon as the rest time was 0.1 s shorter.
5. **A rep takes at least 0.6 s.** A made-up picture with the hands 80 cm too low was counted as a rep. The quickest of the owner's 66 reps took 1.5 s.
6. **The hand-over to the floor code.** Every saved deadlift from the floor was replayed from the lockout of its first rep, so that the coach sees the lifter standing first (section 3). Two faults showed. With no rep counted the coach went back to looking for the start position and could miss a pull that began at once (the paused deadlift of Dec 12 9:54 PM): it now enters the setup directly. And 5 of the 24 sets were told "Counting only" where the coach found at the bar gives form cues: the picture is now judged as in section 1.
7. **The top is found without the legs in view.** On Nov 16 5:36 PM the knees were hidden at the top and the coach did not count from there.
8. **The made-up RDL on the camera screen** (item under `TEST-1` in section 1), so that the app's own test can play an RDL through the screen.
9. **Two limits in the plan no longer hold as written.** A pause at the bottom of an RDL makes the set a deadlift from the floor only in the floor start position. And a lifter bent forward at the start is found sooner: the start accepts a lean to 55°, so Nov 16 5:36 PM is found after 0.8 s, not 8.8 s.

---

## 3. Verification & tests

- **Core, new: `DeadliftFromTopTest` (25 tests).** The coach is built the way the app builds it; the sets come from `generateDeadliftMoves`.
  - Found at the top, each rep counted when the lifter stands again; the coach of M_LIVE1 counts none and says "can't find". Touch-and-go reps and deep reps that turn in the floor start position.
  - An RDL filmed at an angle: the count and nothing else, the first-rep check silent, one silent record entry and no other. The same picture on a deadlift from the floor still gets its notice.
  - The form checks are not run on a rep from the top; no slowdown note.
  - Not reps, and no rep lost to them: a dip; the bar put down (left on the floor, or dropped and the lifter up at once); the bar taken from a low rack, also after a dip; a descent under way at the end; a tracking jump while standing and while resting; walking back from the rack; letting the arms hang and standing before the first rep.
  - The top with the knees hidden; held for a moment when the lifter stops looking like standing, then looked for again.
  - The state machine on its own: one stray picture does not set the bottom; an open descent is closed.
  - A lifter seen standing first who sets up at the bar: the same counts and cues as before, straight into the setup, the set's start where he came to rest. The picture judged on his first moments at the bar, also when reps had been counted at the top, and on the descent that ended on the floor, not an earlier one.
  - Found at the bar first: state, count, speech and cue record identical frame by frame with the top start on and off.
  - A set that turns into a deadlift from the floor keeps its count; filmed at an angle it is told "Counting only" then, not before.
  - `TRK-7` is not said to a lifter standing at the top; it is still said to nobody in the picture and to a lifter with the hands at the chest.
  - The pass after the set does not count from the top.
  - Every number is read from the settings and is a named setting.
- **App, new in `LiveStartAndNoticesRobolectricTest` (1 test):** an RDL through the camera screen, the coach the screen builds, the cue player and the database. "REPS: 3" on screen, "1", "2", "3" spoken, nothing else said or shown with the first-rep check set to speak on every set, and the stored cue record holds the one silent entry.
- **Mutation check:** `77/78` deliberate breaks caught (`scratch/m_rdl1/mutation_summary.txt`), each by a failing test, none by a compile error: 73 of 74 in core, 4 of 4 in the app. The first full run caught 73: the tests for a stray picture, a rep handed to the cue arbiter, a notice marked as given before there was one, and the made-up conventional deadlift on the camera screen were added or widened after it. The one not caught (`C29`) removes the lines that close a descent still open when the set ends. The general end-of-set code, run on that descent, drops it as well, so state, count and record come out the same; the lines stay so that the result does not rest on the floor code's handling of a movement it did not start.
- **Replay of saved sets** (Mac; `scratch/m_rdl1/replay_final_on.json`, `replay_final_off.json`, `compare_final.txt`). The saved body-tracking frames are fed to the coach the way the app feeds it. No audio. 68 sets: the 53 live sets from Nov 28 to Dec 14, and 15 older deadlift sets.

| The 53 live sets | M_LIVE1 | M_RDL1 |
|---|---|---|
| Sets the coach starts on | 49 | 51 |
| Live count right | 39 | 43 |
| "Can't find" notices | 7 | 3 |
| "Counting only" notices | 11 | 10 |
| Form cues spoken | 90 | 91 |
| Notices begun during a rep | 0 | 0 |

| RDL set | Reps | M_LIVE1 | M_RDL1 | Found at the top after |
|---|---|---|---|---|
| Nov 16, 5:31 PM | 8 (owner) | 8, each said half a rep late | 8 | 0.1 s |
| Nov 16, 5:36 PM | 8 (owner) | 8, each said half a rep late | 8 | 0.8 s |
| Nov 16, 5:42 PM | not known | 8 | 8 | 1.7 s |
| Nov 23, 9:08 PM | 8 (AI review) | 0 | 8 | 2.4 s |
| Nov 23, 9:15 PM | 8 (AI review) | 0 | 8 | 0.2 s |
| Nov 23, 9:21 PM | 8 (AI review) | 0 | 8 | 0.1 s |
| Nov 30, 9:34 PM | 6 (AI review) | 0 | 6 | 0.1 s |
| Nov 30, 9:41 PM | 6 (AI review) | 1 | 6 | 0.1 s |
| Dec 13, 10:41 PM | 3 (owner) | 0 | 3 | 0.2 s |
| Dec 13, 10:43 PM | 3 (owner) | 2 | 3 | 0.1 s |

  - RDL sets: 9 of the 9 known counts right (2 before). All 66 reps counted at the top. No notice, no cue, no first-rep message on any of the 10; before, all 10 got "can't find" and one got "Counting only".
  - The plan's pass marks. All 10 found at the top, at least 8 of 9 counted right: met (10, 9). No other set changes its count, cues or notices: **met on 56 of 58, not on Dec 7 9:15 PM.**
  - The two deadlifts from the floor on which the coach sees the lifter standing before he goes to the bar (Nov 14 8:30 PM, Dec 7 9:15 PM): both are handed to the floor code 1.7 s after he reaches the bar, with the same count. Nov 14: the same cues. Dec 7 9:15 PM: one more cue is spoken, "Bring bar closer to shins." 10 s in, and one of its two rests is no longer recognised. The coach now holds a steady setup there; before, it flickered between rep and rest while the lifter adjusted his grip.
  - The 10 live sets still counted wrong are those of M_LIVE1 without the four RDL sets: 5 bench, 4 squat, 1 deadlift (Nov 29 9:50 PM, 4 for 3).
  - Of the 66 reps: the quickest took 1.5 s, the shallowest went down 32 cm, the longest stay within 8 cm of the bottom was 1.3 s (first rep, Nov 30 9:34 PM).
- **Stress test: every saved deadlift from the floor, joined at the lockout of its first rep** (`scratch/m_rdl1/join_compare_final.txt`). The coach then sees the lifter standing with the bar first, and every later rep begins with the bar lowered to the floor. 24 sets, the coach with the top start against the coach without it, on the same pictures.
  - Count: the same on 24 of 24. Right on 22 with both; the two wrong are wrong with both (Nov 21 7:19 PM, one short; Nov 21 7:24 PM, a set of one, where putting the bar down and standing up is counted).
  - Form checks on or off at the end: the same on 20. Off on 3 sets with each coach, not the same 3. Form cues spoken: 33 with the top start, 27 without.
  - The two coaches cannot agree on every set here. Neither is given the lifter's first setup; each judges the picture at a different moment of a rest between reps.
- **Where the two rest numbers can sit** (`scratch/m_rdl1/grid_scan.txt`; the 10 RDL sets as recorded and the 24 floor sets joined as above, 33 pairs of band and rest time).

| Band | RDL counts all right for a rest time of | Floor sets handed over at their first rest for a rest time of |
|---|---|---|
| 6 cm | 1.2 to 2.2 s | up to 1.7 s |
| 8 cm | 1.4 to 2.2 s | up to 1.9 s |
| 10 cm | 1.8 to 2.2 s | up to 2.1 s |

  - Chosen: 8 cm and 1.7 s, 0.3 s above the lower limit and 0.2 s below the upper. Too short loses a rep of an RDL. Too long only delays the form cues on a deadlift from the floor; the count stays right.
  - "Handed over at their first rest" counts 23 of the 24 sets; the 24th is the set of one rep.
- **How firm the 13 numbers are** (`scratch/m_rdl1/sensitivity_real_code.txt`). Each moved down and up by a fifth, on the 34 saved deadlift sets with body tracking. 21 of the 26 runs: every known RDL count right, nothing said, no floor set changed. The other 5:
  - `segTopStartMinBackAngleDeg` 66°: Nov 16 5:36 PM is found too late and told "can't find".
  - `segTopStartMinJointAngleDeg` 144°: the same on Nov 16 5:36 PM and Nov 23 9:08 PM.
  - `segTopLockoutMinJointAngleDeg` 163°: 3 RDL sets counted wrong.
  - `segTopNearBottomBandCm` 9.6 cm: the first rep of Nov 30 9:34 PM lost; the cues of Dec 7 9:15 PM change.
  - `segTopFloorRestSec` 2.04 s: the cues of Dec 7 9:15 PM change.

---

## 4. Section 15.2 gate results

All eight gates run together with `--rerun-tasks` on the source and tests that were committed (`BUILD SUCCESSFUL in 2m 28s`, 61 tasks executed). The mutation check ran before them on the same source and left every file byte-identical. The documents were written after the run.

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 355/355 passed (0 failures, 0 skipped); 330 before, 25 new |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.48% (15,001/15,878), INSTRUCTION 90.94% (107,122/117,799), BRANCH 72.70%, METHOD 83.70%, CLASS 98.66% |
| `:core:evalSavedSets` | PASS | No regressions against the baseline (rep count 42/51; AI rep count 27/31; AI lift 13/13; previous set 3/3). Expected: the pass after the set is untouched |
| `:app:testDebugUnitTest` | PASS | 196/196 passed (0 failures, 0 skipped); 195 before, 1 new |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,915,021 bytes (250.7 MiB), SHA-256 `473487107d9f7f24…`; copy in `scratch/m_rdl1/app-debug-m_rdl1.apk` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, aligned at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

---

## 5. Pixel 9 install (2026-12-16, 3:35 PM) & Not run

- **Owner's go-ahead:** 2026-12-16, 3:31 PM ("phone is unlocked, install the build").
- **Before the install.** The app was on Home with 123 sets: no set had been recorded since the `M_LIVE1` install of the night before. The app was stopped and the database, settings and file list copied off (`scratch/m_rdl1/phone_before/`: 123 sets, 265 reviews, integrity check ok).
- **Install.** The gated debug APK of `1c93285` (262,915,021 bytes, SHA-256 `473487107d9f7f24…`) with `adb install --no-streaming -r`: `Success`, `lastUpdateTime=2026-12-16 15:35:52`.
- **After the install.** The app was launched. Nine seconds later the log held no crash line, and all 15 tables, the file list and the settings were identical to the copy from before (`scratch/m_rdl1/phone_after_install/`). The same 21 minutes later, with the app left running (`scratch/m_depth1/phone_live_check/`).
- **Not run on the phone:**
  1. The owner records an RDL set, taking the bar from the rack after Start, and a deadlift from the floor. For each: read its stored voice cues (`cue_logs`: the `SEG-8` entry, any `TRK-` event, the form cues and their `spoken` marks), replay its saved tracking frames, and compare the count heard with the count saved.
  2. The owner notes what was heard on the RDL set: a number at the top of every rep, and nothing else.
- **The phone's audio.** The replay leaves it out.
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 6. Known gaps & Section 19 items encountered

- **The evidence is a replay on the Mac, on one lifter.** 10 RDL sets and 24 deadlifts from the floor. Five of the RDL counts are the AI review's, not the owner's. Nothing has been heard on the phone.
- **No saved set shows the bar taken from a rack at knee height, or put down inside the recording.** Those rules were tested with made-up frames only. On Nov 30 the rack held the bar at mid-thigh, and taking it out lowered the hands 8 cm.
- **The made-up RDL is not a hinge.** The generator's deadlift poses keep the trunk near upright down to the knees (82° at the knees). What the rule does with a level back is shown by the replay, not by the unit tests.
- **Limits of the rule as built:**
  - A first rep with 1.7 s or more near the bottom is taken for the bar being taken from the rack: one rep short.
  - A bar taken from a rack at knee height in under 1.7 s, after the coach has seen the lifter standing, is counted: one too many.
  - A bar put down no deeper than the set's reps, or after fewer than two reps, and let go within 1.7 s is counted when the lifter stands up: one too many.
  - A deadlift from the floor on which the lifter is seen standing first and then grips and pulls within 1.7 s is counted from the top, without form cues, until the bar rests.
  - A deep touch-and-go RDL and a touch-and-go deadlift cannot be told apart.
  - With the ankles hidden, a bar parked on a knee-high rack can pass for the floor.
  - Once the bar has rested on the floor the top is not looked for again in that set. A bar picked up from the floor after Start makes the set a deadlift from the floor, counted as before M_RDL1.
  - On a lifter seen standing first, the setup checks begin when the rest is known, 1.7 s later than for one found at the bar (Dec 7 9:15 PM, section 3).
  - A rest of 8 s at the top ends the set when auto-end is on (`SEG-4`).
  - A bend-and-stand of 25 cm or more without the bar is counted.
  - The count is said when the trunk is upright again, which can be a little before the hands stop rising.
- **The review after the set is unchanged.** From body tracking it can still measure no reps on an RDL; the plate tracking and the AI review supply the saved count. History's RDL label still comes from the AI review.
- **No RDL form cues.** Which checks fit an RDL is the owner's call, and a later milestone.
- **Mutation check:** one break of 78 is not caught, because it changes nothing a test can see (`C29`, section 3).
- No Section 19 experimental items were modified in this milestone.
