# Milestone `M_PLT7` — a warning on a plate-measured set whose bar travel is far from the lifter's other sets

Date: 2026-12-12
Requirements: `PLT-19` (new), Section 0 #3, `CUE-7`
Owner approval: 2026-12-12. The plan (requirement, files, tests, checks, what could go wrong) was posted before the code. The owner approved it with the limits of 25% and three other sets, and with the set's numbers staying visible next to the warning.

## Why
- **A wrong plate measurement looks plausible by itself.** The Nov 29 9:28 PM deadlift was measured from a box on the lifter's upper body. It read 21 cm of bar travel and 0.18 m/s until it was measured again on 2026-12-12, and nothing on its screen said so.
- **The AI review cannot be the check.** On 2026-12-11 the owner asked whether the AI review could cross-check the phone's bar speed. In the test of that idea the review gave back the phone's own bar travel, rep for rep, on 3 of 10 sets (the request contains those numbers). A check built on it would partly be the phone checking itself. It was not built.
- **The lifter's own sets can be.** Bar travel for one lift and variation hardly changes from set to set. Of the owner's plate-measured sets as they stand, the 40 that have at least three others of the same lift and variation are all within 15% of the usual travel.

## What was built
- **`PLT-19` — the rule** (`PlateTravelCheck`, a pure function in `:core`). A set's typical travel is the median over its counted reps. The lifter's usual travel is the median over the typical travel of the lifter's other plate-measured sets of the same lift and variation. The set is flagged when the two differ by more than 25%, short or long. With fewer than three other sets nothing is said.
- **Which sets count as the other sets.** Plate-measured sets of the same lift and the same variation, whenever they were recorded, the set itself left out. Reps that were not counted are left out. Sets measured from the body are neither judged nor counted, because they use another ruler (`FormCoachDao.getPlateMeasuredRepTravels`, `FormCoachController.loadSetReview`).
- **What the lifter sees.** One line on the set's review screen, under the speed tiles and above the tabs: "Bar travel reads 21 cm here. Your other Conventional Deadlift sets read about 54 cm. The plate may have been picked wrongly." Under it is a button, **Pick Barbell Plate Manually**, which opens the plate picker of `PLT-17`. The button is left out when the set has no video or plate tracking is switched off, and it is off while a measurement runs.
- **What it does not do (`CUE-7`).** It changes no stored number, hides none, and does nothing by itself. It makes no AI request and needs no network. Nothing is stored for it: the check is worked out when a set's review is loaded, so a set that is measured again keeps or loses its warning by its new numbers.
- **Settings (Section 0 #3).** `pltTravelCheckMaxDeviationPct` (25%) and `pltTravelCheckMinOtherSets` (3 sets) are named thresholds, listed in Settings under Plate Tracking.
- **A change of variation.** When the lifter changes a set's variation on the review screen, the comparison is dropped until the set has loaded again, so the old variation's travel is never shown under the new name.
- **Opened from History.** The set appears first and the line a moment later, once the review has loaded, like the other details that are loaded then.

Not changed: how a set is measured, any stored number, the History list, the AI request. No database change.

## Tests
- **`PlateTravelCheckTest`** (core, 6):
  - a set is far from the usual travel only beyond the limit, on either side (48 and 80 cm against 64 cm are not far; 47.9 and 80.1 cm are);
  - the set's travel and the usual travel are medians, so one odd rep or one odd set does not decide;
  - with too little history nothing is said;
  - both numbers are named thresholds listed in Settings;
  - the owner's 45 plate-measured sets as stored on the phone on 2026-12-12 at 2:16 PM: 40 are judged and none is flagged; 5 have too little history; the furthest is the Nov 27 9:06 PM close-grip bench, 14.7% short;
  - the seven wrong measurements the owner has had, each against the other sets as they stand now: the five that were more than a quarter off are flagged, the two that were 20% and 24% off are not.
- **`PlateTravelNoticeRobolectricTest`** (app, 8; real Room, `FormCoachController.loadSetReview` and `PostSetReviewScreen`; the deadlift numbers are the owner's own):
  - the Nov 29 9:28 PM deadlift as it was stored while wrong, among the owner's eleven other conventional deadlift sets, gets the sentence with 21 cm and 54 cm. Other variations, other lifts, a set measured from the body, a set counted by the AI review and reps that were not counted have no part in it. The set and its reps are stored afterwards as before;
  - the same set as measured from the plate gets no warning, and neither does any of the other eleven;
  - nothing is said with two other sets; with a third the warning appears; a set measured from the body is neither judged nor counted;
  - the limit and the number of other sets needed are the ones in Settings (changed through the settings store);
  - a set whose variation is changed is compared with the sets of the new variation only;
  - a set opened from History gets the warning once its review has loaded;
  - the review screen shows the line under the speed tiles and above the tabs, the tiles still show the stored reps and speed, and the button opens the plate picker and hands the pick on for this set;
  - the button is off while a measurement runs and left out when the set has no video or plate tracking is off; without other sets there is no line.
- **The tests fail without the change.** Checked by breaking the code on purpose and restoring it. The 14 tests pass unbroken; each of the 24 breaks makes at least one fail:

| Broken on purpose | Tests that fail |
|---|---|
| No set is ever far from the usual travel | 11 (4 core, 7 app) |
| A set exactly at the limit is flagged | 1 (core) |
| Only a travel that reads long is flagged | 11 (4 core, 7 app) |
| The limit is 25% whatever Settings say | 2 (1 core, 1 app) |
| Three other sets are needed whatever Settings say | 2 (1 core, 1 app) |
| One other set is enough to judge by | 5 (3 core, 2 app) |
| The typical travel is the mean, not the median | 12 (4 core, 8 app) |
| Sets measured from the body count among the other sets | 2 (app) |
| Reps that were not counted are part of the other sets' travel | 1 (app) |
| Other variations of the lift count among the other sets | 3 (app) |
| The set is compared with itself too | 6 (app) |
| The other sets are loaded for a set measured from the body too | 1 (app) |
| Every rep of the other sets counts as a set | 7 (app) |
| The loaded review never carries the other sets | 7 (app) |
| A set whose variation was just changed is still compared with the old variation's sets | 1 (app) |
| A set measured from the body can get the warning | 1 (app) |
| The two figures in the sentence are swapped | 6 (app) |
| Reps that were not counted are part of the set's own travel | 1 (app) |
| The card's button ignores that it was switched off | 1 (app) |
| The review screen never shows the warning | 2 (app) |
| The button does not open the plate picker | 1 (app) |
| The button is offered on a set without a video | 1 (app) |
| The button is offered with plate tracking switched off | 1 (app) |
| The button stays on while a measurement runs | 1 (app) |

## What the check says on the phone's own data
Four copies of the phone's database were opened on the development Mac with the app's own code: Room with the app's migrations, the phone's settings file, `FormCoachController.loadSetReview` for every one of the 104 sets, and the sentence the review screen would show. This was a scratch test and is not in the repository.

| Copy of the phone's database | Plate-measured sets | Judged | Flagged |
|---|---|---|---|
| Dec 12 2:16 PM, after the `M_PLT6` re-measures (the latest copy) | 45 | 40 | None |
| Dec 12 1:47 PM, before the `M_PLT6` re-measures | 45 | 40 | 1 |
| Dec 11 11:22 PM, before the ruler fix of `M_PLT5` was installed | 45 | 40 | 6 |
| Dec 11 5:31 PM, before `M_PLT4` was installed | 44 | 39 | 7 |

- **The latest copy:** no set is flagged. The furthest from its usual travel is the Nov 27 9:06 PM close-grip bench, 14.7% short.
- **Before the `M_PLT6` re-measures:** one flag, the Nov 29 9:28 PM deadlift (21.3 cm against 54.3 cm, 60.9% short). This is the check the plan asked for in place of the one on the phone.
- **Before the ruler fix:** seven sets are known to have been wrong at that time.
  - Four are flagged: the Nov 29 9:28 PM deadlift (60.9% short), the Nov 28 9:32 PM box squat (50.0% long), the Nov 29 3:18 PM and 3:23 PM incline bench sets (48.8% and 47.6% long).
  - Three are not: the Nov 29 3:01 PM overhead press (24.1% long), the Nov 28 8:49 PM box squat (17.1% long) and the Dec 7 6:18 PM squat (9.6% long).
  - Two right sets are flagged: the Nov 24 7:41 PM and 9:12 PM incline bench sets (32.2% and 35.3% short). Two of the three sets each is compared with were the wrong ones.
- **Before `M_PLT4`:** the same six, and the Nov 30 9:07 PM squat (50.1 cm against 69.9 cm, 28.4% short), which at that time was measured from a box around the lifter and counted 3 reps instead of 4. The Nov 30 9:18 PM squat was measured from the body then and is not judged.
- **In every copy:** no set that is not measured from the plate is given other sets or flagged. Five plate-measured sets are not judged because their variation has fewer than three other sets: the Nov 23 9:21 PM, Nov 30 9:34 PM and Nov 30 9:41 PM straight-leg deadlifts, the Nov 27 9:11 PM bench press and the Dec 7 6:12 PM box squat.
- **The settings file** of the phone was written before the two thresholds existed. It reads as 3 sets and 25%.
- **Not in any copy:** the Dec 7 6:18 PM squat as it read after its first re-measure of `M_PLT5` (45.1 cm, a box on the lifter's back). It is one of the seven wrong measurements of the core test and is flagged there (30.9% short).

## Gate results (Section 15.2)
| Gate | Result |
|---|---|
| `:core:test` | PASS, 289/289 (283 before, 6 new) |
| `:core:jacocoTestCoverageVerification` | PASS. LINE 94.02% (14266/15173, threshold 90%), INSTRUCTION 90.50%, BRANCH 71.18%, METHOD 82.71% |
| `:core:evalSavedSets` (dataset v5) | PASS, no regressions against the baseline; every figure unchanged (rep count 42/51 right) |
| `:app:testDebugUnitTest` | PASS, 172/172 (164 before, 8 new), in 113 s. Run twice in full, the second time after the last change to the new test class; neither run stalled |
| `:app:assembleDebug` | PASS (265.4 MB debug APK) |
| `:app:verify16KbAlignment` | PASS, all 7 `arm64-v8a` libraries `p_align = 0x4000`, stored uncompressed |
| `:app:checkNoAgplDependencies` | PASS |
| `:app:checkNoRealMediaInRepo` | PASS |
| On the Pixel 9 | Installed and checked on 2026-12-12; see below |

No AI request is part of this milestone. Nothing was spent.

## On the Pixel 9 (2026-12-12, 4:27 PM to 4:38 PM)
With the owner's go-ahead ("the phone is unlocked, proceed with install").

- **Install.** The database (with its two side files) and the settings file were copied off the phone first. They were identical to the copy of 2:16 PM: nothing had been recorded since. The debug build of commit `bcf86b3` was installed over the `M_PLT6` build (versionCode 12, no schema change). It carries `M_PLT6B` too. It is the file the gates above built at 3:35 PM (SHA-256 `4ce6a4c4…`).
- **After the first start** every table matched the copy row for row: 104 sets, 549 reps, 246 reviews. The settings file was unchanged.
- **Three sets opened**, driven over adb:

| Set | On its review screen |
|---|---|
| Nov 29 9:28 PM deadlift | 5 reps, 0.52 m/s. No warning line |
| Nov 28 8:49 PM box squat | 6 reps, 0.44 m/s. No warning line |
| Dec 7 6:01 PM squat (11.4% from its usual travel, the fourth furthest of the 40 judged sets) | 5 reps, 0.43 m/s. No warning line |

- **As the database copies had it.** On each set the tabs follow directly under the speed tiles. "Re-measure from Barbell Plate" and "Pick Barbell Plate Manually" are offered under More options on all three.
- **Nothing changed on the phone.** After the three sets had been opened, the database and the settings file still matched the copy taken before the install. No AI request was made.
- **No crash.** The app ran in one process from the install to the end, and the phone's log holds no fatal error from that time.
- **The lock screen.** At the start the phone reported its lock screen as up with the app shown over it, as in the `M_PLT6` step; after the install it reported none. The step used the app's own screens only and sent nothing to the lock screen.
- **Left as found:** the app on its Record screen, History on All Lifts.
- **Not seen on the phone:**
  - The warning line itself: no set on the phone is far from its usual travel. It has been seen in the screen test above and in the IDE's preview of the review screen with the deadlift's old numbers.
  - The two thresholds in Settings.
  - A new recording with this build. The first one is the first check of the plate search at the end of a set (`M_PLT6B`).

## Not run
- **`:app:connectedDebugAndroidTest`** — not run on the owner's Pixel 9 (it would replace the live app data). Manual steps: start an emulator, run `./gradlew :app:connectedDebugAndroidTest`.

## Differences from the plan
- **"As stored today gives exactly one flag."** The plan's test was worded while the Nov 29 9:28 PM deadlift was still wrong. It was measured again in the `M_PLT6` phone step before these tests were written. The core test now says that no set is flagged as stored; the deadlift's wrong state is one of the seven wrong measurements; and the database copy from before the re-measure gives exactly that one flag.
- **One figure of the plan's table.** The Nov 28 9:32 PM box squat was given as 58% long. Against the other sets as they stand now it is 55.5% long, and on the Dec 11 copy 50.0%: the other sets of its group have been measured again since.
- **The exercise name in the sentence** is written as the app writes it elsewhere ("Conventional Deadlift"); the plan's example had it in lower case.
- **One file beyond the plan's list:** `Entities.kt`, for the result of the new query (not a table).
- **One behaviour beyond the plan:** the change of variation (above). Without it the line could, for about a second, compare the set with the old variation's sets under the new name.
- **The phone check** was replaced by the database copies, as the plan allowed, because the deadlift is right on the phone now.

## Known gaps
- **A real change in how the lift is done is flagged too.** A deficit deadlift, a rack pull or another box height changes the travel without changing the variation's name. The line says "may", and nothing is hidden. There is no way to tell the app that such a set is right, so it keeps its line.
- **When half of a group is wrong, both halves are flagged.** Seen on the Dec 11 copy: the two right incline bench sets were flagged along with the two wrong ones.
- **Errors under the limit are not caught.** On the Dec 11 copy three of the seven wrong sets were 10 to 24% off and got no line.
- **It needs history.** 5 of the 45 plate-measured sets are not judged, and the first three plate-measured sets of any variation never are.
- **25% is a judgment.** Right sets reach 15% from the usual travel; wrong ones have been as little as 10% off.
- **Every other set counts, wrong ones included.** One wrong set among many hardly moves the usual travel; several do.
- **Nothing in the History list.** The line is seen only when the set is opened.
- **Sets measured from the body are not checked.**
- **The evidence is one lifter, one gym, 45 sets,** and the line has not been seen on the phone itself.
- **Test stalls.**
  - The app tests did not stall in this milestone's two full runs.
  - A likely cause of the two earlier stalls was found in the clean-up of `FormCoachUiFlowRobolectricTest`. It was fixed after the milestone; see the last section.
  - The scratch test for the database copies stalled twice for reasons of its own: it read the settings with `runBlocking` on the main thread, and later held four database copies in one process and ran out of memory. Neither is in the repository.
- **Carried over:** the 34% width limit, the detector's box being about 8% bigger than the plate, and plates smaller than 45 cm wait for the owner's recordings with a smaller plate.

## PRD Section 19 items encountered
- **Evaluation corpus.** The 25% limit, and the finding that right sets stay within 15%, rest on 45 plate-measured sets of one lifter in one gym. Both are to be looked at again as sets are added, in particular the owner's planned recordings with a smaller plate.

## After the milestone: the clean-up of `FormCoachUiFlowRobolectricTest` (2026-12-12)
Section 15.2, the app's unit-test gate. Test code only; the app is unchanged. The owner was asked on 2026-12-12 whether this may be fixed; the answer "continue" was read as yes, and the owner was told so.

- **What was wrong.** After each test the clean-up waited, on the test's main thread, for the controller's jobs to end (`runBlocking { cancelAndJoin() }`). A job that is working on another thread at that moment can only end on the main thread, which was parked in that wait. The Back Squat flow test ends by tapping "clear baseline", which starts such a job, and returns at once.
- **What changed.** The clean-up cancels the jobs and then keeps the main looper turning until they have ended, for at most 30 s. If they have not ended by then, the test fails and says so. Nothing else in the class changed, and no other test class waits this way.
- **Shown with a probe in the class.** A job of the controller's scope, three seconds long, was left working on another thread when a test ended.
  - Old clean-up: the wait had not ended after 20 s, with the main thread parked in `runBlocking` in `tearDown`. The test process was stopped.
  - New clean-up: the test passed, and the job ended as its work finished.
  - A first version of the probe put nothing on the screen and hung with neither. Without a screen the clean-up's first step (`composeRule.waitForIdle()`) waits two seconds and then turns the main looper, which let the job end before the wait began. Every real test of the class shows a screen. The stand-alone reproduction first recorded in this document had left that first step out.
- **Shown with the real test.** The Back Squat flow test was run with the database work of its last step slowed down off the main thread (150 ms per call).
  - Old clean-up: not ended after 20 s, with the main thread parked in the same wait and no other thread running the app's code. That is the picture seen in the two stalls (main thread parked, the other threads idle).
  - New clean-up: the test passed; the wait took 475 ms.
- **How often it happens by itself.** The class was run with a clean-up that writes down, for every test, whether the controller's jobs ended without the main looper, which is all the old clean-up gave them.
  - The class alone, 20 runs: the Back Squat test returned with a controller job still running in 20 of 20 runs; no other test did in any run. The job had always ended by the time the wait began.
  - The whole suite, 5 runs: in one run the job had not ended by then. Three seconds passed without the main looper and the jobs did not end; one turn of the looper ended them. The old clean-up would have hung there.
- **Gates with the new clean-up.** `:core:test` 289/289; core LINE coverage 94.02% (14266/15173); `:core:evalSavedSets` no regressions; `:app:testDebugUnitTest` 172/172 in 113 s; `:app:assembleDebug`, `:app:verify16KbAlignment` (7 libraries), `:app:checkNoAgplDependencies` and `:app:checkNoRealMediaInRepo` PASS. The comment above the new function was reworded after that run, and the class was run once more (8/8).
- **Limits.** No thread dump of the two original stalls exists. That this was their cause rests on the same test, the same picture and the one run in five. Whether the gate stalls again can only be seen over further runs.
