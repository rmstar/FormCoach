# Milestone M_LIVE1 — Start Starts the Coach, and It Says So When It Cannot Coach

**Date:** 2026-12-15  
**Requirements implemented:** `SEG-1`, `SEG-5`, `SEG-6`, `FRM-9`, `TRK-4`, `TRK-5`, `TRK-6` (new), `TRK-7` (new), `CUE-4`, `CUE-7`, `CUE-8`, `CUE-10`, Section 0 #3  
**Owner approval:** Plan (`m_live1_plan.md`) approved on 2026-12-15 with the pause speed (question 3a: yes) and the wording of the notices (3c: as specified). The owner's decisions of 2026-12-14 that it carries out: Start must start the live coach; it counts aloud on every set; form cues are spoken only when the camera check passes; when it fails the coach says so and says how to move the phone.

**Owner's report (2026-12-13 and 2026-12-14):** rep counts and between-rep cues on two sets of eight on Dec 13, no between-rep cues on Dec 14, and no word about why. "As a user, I can't fix errors I don't know about."

---

## 1. What was built

- **Start starts the coach (`SEG-1`, `SEG-6`).**
  - `FormCoachApp.FramingAndActiveSetScreen` builds the coach with `LiveCoachingSession(requireGreenFramingForAutoArm = false)`. After Start or "Coach, start" the coach looks for the start position with the rule the post-set pass already used on the saved frames: the lifter in the lift's start posture and nearly still for a quarter of a second, or straight into the first rep.
  - Before, the app built the coach to wait for the whole camera checklist. Of the owner's 53 live sets since Nov 28 the phone holds a live cue record for 10, and the live count was right on 6. On the 48 sets to Dec 13 the distance item alone (lifter 45 to 85% of the picture's height) failed on 36.
  - The count is shown and, with "count reps aloud" on, spoken on every set the coach starts on. The checklist stays on screen and blocks nothing.
- **The form-cue gate (`FRM-9`, `CUE-7`).**
  - `core/.../live/FormCueGate.kt` (new): form cues run when the whole body is in the picture and the view is one the lift's checks can use (the side; the front or back for squat, press and bench; the pure side for bench). It also says why not: a needed part at the edge of the picture, a needed part hidden (named), or the view. The distance and camera-height items are not part of the gate.
  - `LiveCoachingSession.updateFormCueGate`: the gate is decided over the first `frmFormCueGateSettleSec` (0.5 s) of the setup by what most frames say. Decided open, it stays open. Decided closed, it opens again when the picture has been right for 0.5 s without a break, or for `frmFormCueGateReopenSec` (2 s) once the lifter has been told. From the first rep it stays as it is.
  - A cue is still held by itself when the frame it would be spoken on does not show what its check needs (the existing confidence gate).
- **"Counting only" notice (`TRK-6`, new).**
  - `LiveNotices` (in `core/.../live/LiveCheckNotes.kt`) holds the sentences the owner approved. `LiveCoachingSession.countingOnlyNoticeIfDue` gives one per set: in the start position once the gate is decided and while the picture is still wrong, or in the rest after a rep; 1.5 s after the last thing the coach said (`frmNoticeGapAfterSpeechSec`); never during a rep.
  - The next live set with the same notice, within `frmShortNoticeWindowMin` (30 minutes), hears "Counting only." and sees the whole sentence (`FormCoachController.rememberCountingOnlyNotice`, `countingOnlyNoticeOfPreviousSet`).
- **"Can't find you" notice (`TRK-7`, new).**
  - `LiveCoachingSession.startNotFoundNoticeIfDue`: `frmStartNotFoundNoticeSec` (6 s) after the first frame with no start position and no first rep, once, worded from the camera check over the last 2 s of frames: nobody in the picture, a hidden part (named), or "I can't find your start position. Check the lift selected."
- **Where the notices go (`CUE-10`).** `LiveFrameOutcome.notice` carries the sentence. The app shows it where the camera check's answer is shown (8 s), speaks it through the cue player, and it is stored with the set's voice cues as event `TRK-6` or `TRK-7`. In silent mode it is shown and stored, not spoken.
- **The first-rep check (`TRK-4`)** is silent on a set that has been, or is about to be, told it is counting only (`countingOnlyNoticeGivenOrDue`), so the lifter is told once.
- **The pause between reps (`SEG-5`, `CUE-4`).** `pauseMaxVelocityCmPerS` goes from 2 to 8 cm/s; the 0.6 s stays.
  - The same pause also decided whether a last pull that ends in a walk to the rack is a rep (the RDL rule of 2026-11-16). That now uses its own limit, `segDeadStopMaxVelocityCmPerS` (2 cm/s), in `LiftStateMachine`, so the rep count did not move (`:core:evalSavedSets`: no change).
- **"Sit deeper" from the front or back (`CUE-7`).** `LiveCueViewHolds` (in `CueArbiter.kt`): the depth cue (`SQ-1`) is not spoken, not counted towards escalation and not answered with "Good." when the set is filmed from the front or back. The flag stays on the rep card and in the review.
- **Named settings (Section 0 #3, `TRK-5`),** all listed in Settings: `frmStartNotFoundNoticeSec` 6 s, `frmNoticeGapAfterSpeechSec` 1.5 s, `frmFormCueGateSettleSec` 0.5 s, `frmFormCueGateReopenSec` 2 s, `frmShortNoticeWindowMin` 30 min, `segDeadStopMaxVelocityCmPerS` 2 cm/s, and the new default of `pauseMaxVelocityCmPerS`.
- **`docs/PRD.md`:** `SEG-1`, `SEG-5`, `SEG-6`, `FRM-9`, `TRK-4`, `TRK-5`, `CUE-4`, `CUE-7` rewritten or extended; `TRK-6` and `TRK-7` added with the approved sentences.

### What the coach says

| When | Sentence |
|---|---|
| A needed part is at the edge of the picture | "Counting only. You're at the edge of the picture. Move the phone back." |
| A needed part is hidden | "Counting only. I can't see your knees. Something may be in the way." (parts named) |
| Deadlift not filmed from the side | "Counting only. For form cues, film deadlifts from the side." |
| Press filmed at an angle | "Counting only. For form cues, film the press from the side." |
| Squat filmed at an angle | "Counting only. For knee and hip cues, film from straight in front or behind." |
| Same notice as the previous set, within 30 minutes | "Counting only." |
| 6 s after Start, nobody in the picture | "I can't see you. Step into the picture." |
| 6 s after Start, a part the lift is counted from is hidden | "I can't see your knees. Something may be in the way." (parts named) |
| 6 s after Start, everything in view | "I can't find your start position. Check the lift selected." |

---

## 2. What changed from the approved plan while building

Three things were decided from the replay of the owner's sets. None changes what the owner approved to hear.

1. **How the gate is decided.** The plan said the existing rule (`FRM-9`) stays; that rule read one frame, the one in which the start position was found. Read over the whole setup instead, the gate followed the lifter's posture: a deadlifter bending to the bar reads as "filmed at an angle" and feet flicker in and out behind the plates. That version told 21 of the 53 sets they were counting only and then gave 8 of them form cues. The rule built is "decide once, an open gate stays open": 11 sets are told, and none of them gets a form cue afterwards.
2. **Getting form cues back after the notice takes 2 s of a right picture** (`frmFormCueGateReopenSec`, a new named setting), not 0.5 s. With 0.5 s, two sets (Dec 5 8:31 PM, Dec 12 8:59 PM) were told "counting only" and then got cues because the lifter looked right for about a second. A lifter who moves the phone and gets back into position leaves the picture right for longer than 2 s.
3. **The plan's replay figure for "Counting only" was 10 sets; the build gives 11.** The plan's figure came from the one-frame rule.

---

## 3. Verification & tests

- **Core, new: `LiveStartAndNoticesTest` (20 tests).** The sessions are built the way the app builds them.
  - `SEG-1`: with the distance item failing the coach starts, counts 3 of 3 aloud and keeps form cues on, with no notice; built the old way it never starts.
  - `TRK-6`: each sentence (edge; knees, head, feet hidden; deadlift, press and squat at an angle) is said once, shown, logged, in the start position, after "Recording."; the short form on the next set with the same problem, the whole sentence for a different one; silent mode shows and does not speak; never during a rep, in the rest after one, after the last rep on a touch-and-go set; the first-rep check is told a notice is due before it is said.
  - `FRM-9`: one bad stretch as the start is found does not close the gate; a set that goes into its first rep before the gate is decided is judged on most of its setup frames; an open gate stays open when the lifter looks different later in the setup; a start that looked wrong for a moment is not told; form cues come back when the picture is fixed before the first rep; once told, a moment of looking right does not bring them back, and the time is a setting; the gate stays as it was from the first rep.
  - `TRK-7`: six seconds after Start with nobody in the picture, once; a hidden part named; a whole lifter told to check the lift (also with bench selected for a squat); not said when the start was found; the delay is a setting.
  - `CUE-7`: the depth cue is spoken from the side and held from the front or back, where the rep is not called good either.
  - `SEG-5`: a rest with 5 cm/s of wobble is a pause and the cue is spoken in it; with the old 2 cm/s it was not; a lifter moving at 16 cm/s is not paused.
  - Section 0 #3: the seven limits are named settings with these defaults, sections and units.
- **Core, new: `FormCueGateAndViewHoldTest` (7 tests).** The gate per lift and view and the note it gives; the cause of a closed gate; the majority over several frames and the reason most frames give; the approved sentences word for word; which fault is held from which view; a held fault is never spoken, counted or praised, and the next fault in line is spoken.
- **Core, changed:** `RdlRepCountingTest` (1 new: a bar that is slow but not still between pulls is a pause for the cues and not a dead stop, so the last pull is still counted by the old rule); `LiveCoachingSessionTest` (the `FRM-9` oblique case: the lifter is now told once).
- **App, new: `LiveStartAndNoticesRobolectricTest` (3 tests),** through the camera screen, the coach it builds, the cue player and the database.
  1. "Coach, start" with the distance item unable to pass: "REPS: 3" on screen, "1", "2", "3" spoken, "Sit deeper" spoken for the high rep, no notice, nothing stored as `TRK-`.
  2. With the lifter inside the margin at the picture's edge: counts spoken, the notice spoken once before the first count and shown on screen, no form cue, no first-rep notice, the notice stored with the set's cues and marked as heard. The next set ten minutes later hears "Counting only." and sees the whole sentence. 29 minutes after it the short form still applies, 31 minutes after it does not, and the window is a setting.
  3. The first-rep check still speaks on a set that is not counting only (the fixture of test 2 without the edge problem).
- **App, changed:** `LivePipelineAndThermalTest` (`FRM-9` oblique case: the notice is the one thing spoken).
- **Mutation check:** `45/45` deliberate breaks caught (`scratch/m_live1/mutation_summary.txt`), each by a failing test, none by a compile error: 37 in core, 8 in the app. `A01` makes the app wait for the whole checklist again: both app tests that record a set with a failing checklist fail. `C02` lets an open gate follow the picture through the setup, as the first version did: the "stays open" test fails.
- **Replay of the owner's 53 live sets since Nov 28** (`scratch/m_live1/replay_m_live1_v3.json`; the saved body-tracking frames fed to the coach the way the app feeds it; no audio):

| | Before | With M_LIVE1 (replay) |
|---|---|---|
| Sets the coach starts on | 10 of 53 (sets with a live cue record on the phone) | 49 of 53 |
| Live count right | 6 (on the phone) | 39 of 53 |
| Rests of 0.6 s or more the coach recognises | 32 of 173 (replay at 2 cm/s) | 128 of 173 |
| Form cues spoken | | 90 (74 in rests, 16 in the start position) |
| "Counting only" notices | none | 11 sets; none gets a form cue afterwards |
| "Can't find" notices | none | 7 sets |
| Notices begun during a rep | | 0 |
| "Sit deeper" spoken from the front or back | | 0 (held 3 times) |

  - Plan's pass marks: at least 39 counted right (39); no set that counts right today goes wrong (the six that do on the phone, Nov 29 3:18 PM, Dec 7 5:43 and 6:01 PM, Dec 13 10:45 and 10:46 PM, Dec 14 11:42 PM, are all still right); at least 120 of 173 rests recognised (128).
  - Count right by lift: deadlift 14 of 15, squat 15 of 19, press 7 of 7, bench 3 of 8, RDL 0 of 4.
  - The 14 wrong: 4 RDL (Nov 30 9:34 and 9:41 PM, Dec 13 10:41 and 10:43 PM), 5 bench (Nov 29 3:06 PM twice, 3:11 and 3:23 PM, Nov 30 9:18 PM, which was a squat recorded as bench), 4 squat (Dec 7 5:51 PM, Dec 12 8:55 and 8:59 PM, Dec 14 11:45 PM), 1 deadlift (Nov 29 9:50 PM).
  - "Counting only": Nov 28 8:49 and 9:21 PM (squat at an angle), Nov 29 2:56 and 3:01 PM (press at an angle), Nov 30 9:41 PM (deadlift not from the side), Dec 5 8:31 PM (squat at an angle), Dec 7 6:18 PM (knees and feet hidden), Dec 12 8:59 PM (squat at an angle), Dec 12 9:47 and 9:54 PM (feet hidden), Dec 14 11:43 PM (edge of the picture). One more set has its cues off and is not told: Dec 13 10:43 PM, whose set ended before a still moment; it had been told "I can't see your knees" six seconds in.
  - "Can't find": Nov 29 3:11 PM (elbows and hands hidden), Nov 30 9:18 PM (squat with bench selected: "check the lift selected"), the four RDL sets (three "check the lift selected", one "can't see your knees"), Dec 12 8:59 PM ("I can't see you").
  - The first-rep check (`TRK-4`) would have spoken on 7 sets, 5 of them counted right. It is silent on the 12 sets whose cues are off.

---

## 4. Section 15.2 gate results

All eight gates run together with `--rerun-tasks` on the source and tests that were committed (`BUILD SUCCESSFUL in 2m 26s`, 61 tasks executed). The documents were written after the run.

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 330/330 passed (0 failures, 0 skipped); 302 before, 28 new |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.27% (14,622/15,511), INSTRUCTION 90.75% (104,625/115,288), BRANCH 72.26%, METHOD 83.24%, CLASS 98.65% |
| `:core:evalSavedSets` | PASS | No regressions against the baseline (rep count 42/51; AI rep count 27/31; AI lift 13/13; previous set 3/3) |
| `:app:testDebugUnitTest` | PASS | 195/195 passed (0 failures, 0 skipped); 192 before, 3 new |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,882,253 bytes (250.7 MiB), SHA-256 `b888e2a14d720a53…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, aligned at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

---

## 5. Pixel 9 install (2026-12-15, 10:36 PM) & Not run

- **Before the install** (10:31 PM, phone unlocked, the owner's answers of 10:20 PM):
  - The database, settings and file list were copied off (`scratch/m_live1/phone_before_live/`: 124 sets, 266 reviews, integrity check ok).
  - The depth standard was switched to Parallel in the squat camera's options, as the owner asked (the settings store shows `"squatDepthMode":"PARALLEL"`).
  - The returned copy of the Dec 14 11:40 PM press was deleted (`M_DEL1.md`, section 4).
  - The app was stopped and everything copied again (`scratch/m_live1/phone_before/`: 123 sets).
- **Install.** The gated debug APK of `1e4c871` (262,882,253 bytes, SHA-256 `b888e2a14d720a53…`; it also carries `M_DEL1B`) with `adb install --no-streaming -r`: `Success`, `lastUpdateTime=2026-12-15 22:36:35`. The phone locked itself during the copy.
- **After the install.** The app was launched behind the lock screen. Nine seconds later the log held no crash line. All 15 tables were compared with the copy from before the install, then and one minute later (`scratch/m_live1/phone_after_install/`, `phone_after_install_2/`):
  - No set, no review, no usage entry and no file was added or removed.
  - One set changed: the Dec 13 10:35 PM squat (set 120), the only recent set measured from body tracking. The app's own one-time re-check at start-up measured it again with the settings now in force. Same 3 reps, same numbers, same 9 flags. The depth limit stored with its depth flags went from 2 cm to 0 cm (Parallel), and the clip's stored length from 24,027 to 24,059 ms.
- **Not run on the phone:**
  1. The owner records one set of each lift with the phone where it usually stands. For each set, read its stored voice cues (`cue_logs`: events `TRK-6`, `TRK-7`, the form cues and their `spoken` marks) and replay its saved tracking frames, and compare the count heard with the count saved.
  2. On one of those sets the owner notes whether a count was heard on every rep and whether a notice was heard, so the stored record can be checked against what was audible.
- **The phone's audio.** The replay leaves it out. Not checked: that a notice (spoken by the phone's voice) and a count (played as a sound) do not mask each other, and how long a notice takes to say.
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 6. Known gaps & Section 19 items encountered

- **The count heard will be right on about 3 sets in 4** (39 of 53 in the replay). The count saved after the set comes from the plate and is right more often, so the two will sometimes differ.
- **RDLs are not started** (0 of 4): the coach waits for a pull from the floor. Every RDL set hears "I can't find your start position. Check the lift selected." until milestone `M_RDL1`.
- **45 of the 173 rests are still not recognised.** Judging stillness over the whole 0.6 s instead of picture to picture has not been tried.
- **A notice can overlap a count,** and on a touch-and-go set it comes after the last rep. When a set ends before a still moment the notice is not said at all (one set of 53); the review still shows why the cues were off.
- **"Can't find" can come while the lifter is lifting,** because the coach does not know what the lifter is doing. It came on 3 sets on which the coach then started late.
- **Nothing tells the lifter that form cues came back** after the picture was fixed. The notice on screen clears after 8 s whether or not they did. A sentence for it would need the owner's wording.
- **Music is ducked for 1.6 s per cue,** which is shorter than a notice. Existing behaviour of the cue player, also for the camera check's answers; not changed.
- **More cues are spoken, so a wrong cue is heard more often.** 90 form cues in the replay against almost none on the phone so far. The only check on the phone's form flags is the AI review, until the owner's labels exist.
- **The phone's depth flag from the front or back is still shown** on the rep card and in the review; only the spoken cue is held. The owner's judgement of four sets (2026-12-15), the first human fault labels in the project:

| Set | Filmed from | Owner | Phone | AI review |
|---|---|---|---|---|
| Dec 14, 11:46 PM | Side | "just above parallel, not deep enough" | all 3 reps too high | too high |
| Dec 14, 11:45 PM | Side | "barely at parallel. ok, but borderline" | reps 2 and 3 too high | deep enough |
| Dec 13, 10:35 PM | Behind | "barely at parallel. ok, but borderline" | all 3 reps too high | deep enough |
| Dec 12, 8:48 PM | Behind | "looks good" | all 4 reps too high | deep enough |

- **Not fixed, found on Dec 14 and outside this milestone:** live body tracking runs at about 18 results a second against `POSE-10`'s 25; the camera checklist passed on three press sets where the plate left the top of the picture.
- No Section 19 experimental items were modified in this milestone.
