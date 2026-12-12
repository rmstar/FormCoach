# Milestone `M_PLT6` — measuring a set again keeps its form flags and cue marks, and looks for the plate afresh

Date: 2026-12-12
Requirements: `PLT-11`, `PLT-16`, `CUE-7`, `CUE-10`
Owner approval: 2026-12-12 (plan with requirement ids, files, tests and gates; the cue-mark fix in all three paths that rewrite a saved set's reps)

## Why
The `M_PLT5` phone step showed three faults in "Re-measure from Barbell Plate". All three are older than `M_PLT5`.

1. **It forgot the camera angle.** The form rules ran as if every set had been filmed from the side, and without the lifter's personal baseline. On a set filmed at an angle or from behind, checks that had been switched off ran, and the front/rear checks did not. Seen on the Nov 28 8:49 PM box squat (8 flags added) and the two Nov 30 squats (knee and hip-shift flags replaced by side-view ones). This goes against `CUE-7`.
2. **It dropped the "cue was spoken" marks.** The fault rows were written without the set's cue log. An AI re-analysis and a landmark repair did the same. Seen on the Nov 29 3:23 PM incline bench (10 rows).
3. **It reused a saved plate pick for ever.** A pick the phone had found by itself was never looked for again, and the button was not offered on such a set. Seen on the Nov 29 9:28 PM deadlift, which is measured from a box on the lifter's upper body (21 cm of travel, 0.18 m/s).

## What was built
- **`PLT-11`, `CUE-7` — one place for the form rules of a saved set.** `OfflinePosePass.analyseSavedSetBodyTracking` works out the body-tracking reps and the rules with the frames of the stored clip (`framesOfStoredClip`), the camera view, the personal baseline and the box depth. It is the code an AI re-analysis already ran, moved into one function; the re-measure now calls it too. A check that the camera view switched off stays off after a re-measure.
- **`CUE-10` — cue marks are kept.** `savedCueLogs` reads the set's stored cue log. It is passed wherever a saved set's fault rows are written again: the re-measure, an AI re-analysis (both where it rewrites the reps and where it measures from the plate again), and the landmark repair.
- **`PLT-16` — the plate is looked for afresh.** In a re-measure the lifter starts (`trackPlateForExistingSetInternal`, `tryPlateTrackAndPersist`):
  - a saved pick the phone found by itself is not reused as it is: the on-device search runs again;
  - that search looks at the moments of most movement first and at the AI review's first rep after them (`motionFramesFirst`);
  - when it finds nothing, the saved pick is used, with its ruler by `PLT-15`, and the cloud locator is not asked (`fallbackAnchorJson`);
  - a saved pick from the cloud locator, or one made by hand, is used again as stored;
  - when the new pick cannot be followed through the reps, the set keeps its numbers and its saved pick. The pick of a failed attempt is stored only on a set that had none.
- **`PLT-16`, `PLT-11` — the button.** "Re-measure from Barbell Plate" is offered on every plate-measured set whose saved pick the phone found by itself (`SetAnalysisNotices.offersPlateRemeasure`, `plateMeasuredFromPhonesOwnPick`), and as before when the AI review counted differently. `plateMeasuredWithStandingHeight` is gone; a set measured with the lifter's height is one of these sets. On the owner's phone today 35 of the 45 plate-measured sets have such a pick; 9 have a cloud pick and 1 a pick by hand.

No database change, no new threshold, no new AI request.

## What did not change, and a correction to the plan
- **The search at the end of a set and inside an AI re-analysis.** It starts at the AI review's first rep when the review's rep times are known, and at the moments of most movement otherwise. An AI re-analysis uses a saved pick again when it passes the checks.
- **Correction.** The approved plan said the re-measure would search "as at the end of a set", and `M_PLT4`/`M_PLT5` said the set-end search starts at the moments of most movement. That is so only when no AI review has run yet. In the usual case the review runs first and the set-end search starts at its first rep. So this milestone changes the order for a re-measure only. Replayed earlier on the 54 saved sets that have both, starting at the moments of most movement counts the reps right on 53 and starting at the AI's first rep on 51; it was never worse. Whether to use that order at set end too is the owner's decision (see Known gaps).

## Tests
- **`RemeasureFromPlateRobolectricTest`** (app, new, 13 tests). Each runs the real `OfflinePosePass`, Room, rules engine and `BarbellPlateTracker`. The video is drawn: a plate whose height follows the lifter's bar frame by frame, and a second plate stored on a rack that never moves. The plate finder is a stand-in that answers with a box the test chooses and records what it was asked.
  - Form flags (`PLT-11`, `CUE-7`): a squat filmed from behind keeps its knee flag on rep 2 and hip-shift flag on rep 3, and its four side-view checks stay off; a squat filmed at an angle keeps all five checks off and gets no flag; a deadlift judged against a stored baseline keeps the baseline's limit (72 degrees, not the fixed 15); a box squat keeps its one depth flag; form is judged over the stored clip's frames only.
  - Cue marks (`CUE-10`): a spoken cue stays on its fault rows through a re-measure, through an AI re-analysis of a plate-measured set, through an AI re-analysis that drops a rep, and through a landmark repair. A cue that was decided but not played stays unmarked.
  - Fresh search (`PLT-16`): the finder is asked again and its new pick is saved; the candidate list starts with the moment of most movement and has the AI's first rep after it; cloud and hand-made picks are kept byte for byte and the finder is not asked; when the finder finds nothing the saved pick is used, the numbers are unchanged, and the cloud locator (allowed by the settings and ready to answer) is not asked; a pick on the rack plate cannot be followed, the lifter is told, and reps, flags and saved pick are untouched; a set that had no pick keeps the pick of a failed attempt.
- **`PipelineIntegrationTest`** (app, 2 updated): a saved pick that is the lifter is still thrown away and found again, a good pick of the phone's own is now looked for afresh, a hand-made pick is kept; a set measured with the lifter's height is offered the re-measure and gets the plate's ruler, both when the fresh search finds the plate and when it finds nothing and the saved pick stands in.
- **`BenchBugsUiAndHistoryRobolectricTest`** (app, 2 rewritten): the button rule for each kind of pick, the button on the review screen of a healthy plate-measured set, and no button (but the hand picker) on a set whose plate was picked by hand. The second test now shows the set's tools on screen, so a missing button means "not offered"; the test it replaces passed no reps and would have passed whatever the rule.
- **Each change is held by a test.** Checked by breaking the code on purpose, one thing at a time, and restoring it (25 tests run each time; all 25 pass unbroken):

| Broken on purpose | Tests that fail |
|---|---|
| The re-measure runs the rules as before this milestone | 5 (rear view, angled view, baseline, box, stored clip) |
| Side view assumed | 3 (rear view, angled view, stored clip) |
| Baseline left out | 1 (baseline) |
| Box depth left out | 1 (box) |
| Whole landmark recording instead of the stored clip | 1 (stored clip) |
| Cue log dropped in the re-measure | 1 |
| Cue log dropped where an AI re-analysis measures from the plate | 1 |
| Cue log dropped where an AI re-analysis rewrites the reps | 1 |
| Cue log dropped in the landmark repair | 1 |
| Saved pick reused as it is | 6 |
| Search starts at the AI's first rep | 1 |
| A failed attempt replaces the saved pick | 1 |
| A failed attempt's pick never stored | 1 |
| Cloud locator asked when the fresh search finds nothing | 2 |
| Saved pick not used when the fresh search finds nothing | 2 |
| Button rule as before this milestone | 3 |

## Gate results (Section 15.2)
| Gate | Result |
|---|---|
| `:core:test` | PASS, 283/283 |
| `:core:jacocoTestCoverageVerification` | PASS. LINE 94.02% (14234/15140, threshold 90%), INSTRUCTION 90.49%, BRANCH 71.15%, METHOD 82.61%. No `:core` file was touched |
| `:core:evalSavedSets` (dataset v5) | PASS, 0 regressions; every figure unchanged from `M_PLT5` (rep count 42/51 right) |
| `:app:testDebugUnitTest` | PASS, 162/162 (149 before, 13 new) |
| `:app:assembleDebug` | PASS (265.4 MB debug APK) |
| `:app:verify16KbAlignment` | PASS, all 7 `arm64-v8a` libraries `p_align = 0x4000`, stored uncompressed |
| `:app:checkNoAgplDependencies` | PASS |
| `:app:checkNoRealMediaInRepo` | PASS |
| On the Pixel 9 | Done 2026-12-12, 1:47 to 2:18 PM. The install changed nothing in the database. Four sets measured again; all four came out as in the Mac replay. Details below |

No AI request is part of this milestone. Nothing was spent.

## Replay on the development Mac, before the phone step
The `M_PLT5` phone step went wrong on one set because the replay had used the Mac's own plate search instead of what the phone had saved. This time the replay runs the app's own function on a copy of the phone's database.

- **How.** `OfflinePosePass.trackPlateForExistingSet` was run under Robolectric on a copy of the phone's database taken on 2026-12-12 at 12:44 AM (after the pick by hand on the Dec 7 6:18 PM squat), with the phone's own settings file, each set's landmark file and stored clip as pulled from the phone, the real `BarbellPlateTracker` fed the clip's frames in the pass order of `AndroidVideoPlateTrackRunner`, and a replica of the on-device plate detector (same ONNX model) answering for the candidate frames the app asked for. The harness was a scratch test and is not in the repo.
- **Result: all four sets come out as the plan expected.**

| Set | Expected | Replay |
|---|---|---|
| Nov 28 8:49 PM box squat | The 8 added flags are gone; speed stays near 0.42 m/s | Flags and switched-off checks are identical to the set before its Dec 11 re-measure, on all 6 reps. Mean 0.43 m/s (0.42 on the phone now) |
| Nov 30 9:07 PM squat | Still 4 reps; side-view flags gone; knee and hip-shift flags back | 4 reps. The three reps the phone had before its first re-measure carry the same flags as then; the rep it had missed carries depth and hip shift. Mean 0.36 m/s (0.34 now) |
| Nov 30 9:18 PM squat | The same | 4 reps, flags identical to the set before its first re-measure. Mean 0.35 m/s (0.36 now) |
| Nov 29 9:28 PM deadlift | The plate, not the upper body: about 55 cm and about 0.6 m/s on reps 2 to 5; rep 1 still far too slow | The plate. 5 reps; travel 65, 58, 54, 53 and 55 cm; 0.07 m/s on rep 1 and 0.62 to 0.66 m/s on reps 2 to 5. Flags unchanged |

- **Where the search looked.** On three sets the app passed the three moments of most movement followed by the AI's first rep; on the Nov 30 9:18 PM squat the AI's first rep lies within 0.8 s of a moment of most movement and is not listed twice. The detector looks at the first three, so the AI's frame was not used on any of the four.
- **The picks were looked at.** Each new pick was drawn on its frame: all four are on a plate of the bar. The deadlift's old pick is on the lifter's upper body.
- **How far the Mac can be trusted.** With the finder told to find nothing, the saved pick stands in, and the Mac then gives the numbers stored on the phone for the three squats (52.5, 61.3 and 65.0 cm against 52.6, 61.3 and 65.1; the same mean speeds). From the deadlift's upper-body pick the Mac counts 3 reps where the phone stored 5, so the two trackers are not identical on a box that follows a body.
- **Limits.** The detector is a replica, not the phone's ONNX runtime. The frames are decoded on the Mac. For these four sets the stored clip covers the whole landmark recording, so the replay says nothing about a clip that was cut short.

## On the Pixel 9 (2026-12-12, 1:47 PM to 2:18 PM)
- **Install.** The database (with its two side files) and the settings file were copied off the phone first; the database was identical to the copy the Mac replay had used. The debug build of commit `faba27c` was installed over the `M_PLT5` build (versionCode 12, no schema change). After the first start every table matched the copy row for row: 104 sets, 549 reps, 246 reviews.
- **The phone's lock screen was up throughout.** The owner had the app in front; the debug build shows over the lock screen (`MainActivity.setShowWhenLocked`). The step used the app's own screens only. Nothing was unlocked.
- **The button is offered.** All four sets showed "Re-measure from Barbell Plate" under More options. By the `M_PLT5` rule none of them was offered it (plate-measured with the 45 cm ruler, and the AI review's count equal to the phone's).
- **Four sets measured again**, driven over adb with the owner's go-ahead. Each took 65 to 92 s.

| Set | Before | After, on the phone | Mac replay |
|---|---|---|---|
| Nov 28 8:49 PM box squat | 6 reps, 0.42 m/s. 12 flags, among them 2 "heels lifted" (`SQ-4`) and 6 "bar path swing" (`SQ-7`) | 6 reps, 0.44 m/s. 4 flags (soft lockout, `SQ-6`, on reps 2 to 5); the five side-view checks are switched off again on every rep. The same as before its Dec 11 re-measure | Same pick, same flags, 0.43 m/s |
| Nov 30 9:07 PM squat | 4 reps, 0.35 m/s. Side-view flags: `SQ-3` once, `SQ-4` on all four reps | 4 reps, 0.36 m/s. Hip shift (`SQ-11`) on all four reps, knees caving (`SQ-8`) on reps 3 and 4, depth (`SQ-1`) on reps 1 to 3; side-view checks off. On the three reps the phone had before its first re-measure, the same as then | Same pick, same flags, 0.36 m/s |
| Nov 30 9:18 PM squat | 4 reps, 0.36 m/s. Side-view flags: `SQ-2`, `SQ-3`, `SQ-4`, `SQ-7` | 4 reps, 0.35 m/s. Hip shift and depth on reps 1, 2 and 4, knees caving on rep 1; side-view checks off. The same as before its first re-measure | Same pick, same flags, 0.35 m/s |
| Nov 29 9:28 PM deadlift | 5 reps, 21 cm of travel, 0.18 m/s (box on the lifter's upper body) | 5 reps. Travel 62, 56, 53, 52 and 54 cm; 0.07 m/s on rep 1 and 0.61 to 0.65 m/s on reps 2 to 5. Flags unchanged | Same plate, picked half a second earlier. Travel 65, 58, 54, 53 and 55 cm; 0.07 and 0.62 to 0.66 m/s |

Speeds are the mean bar speed on the way up, averaged over the set's reps unless reps are named.

- **The picks were looked at.** Each pick the phone saved was drawn on its frame: all four are on a plate of the bar.
- **Where the phone and the replay differ.** On the deadlift the phone's scan for movement put the first moment at 1.5 s, the Mac's at 1.0 s. The detector then boxed the same plate (one frame, score 0.50). On the other three sets the pick is the same to the frame, and travel differs from the replay by at most 1.6 cm per rep.
- **Nothing else changed.** Against the copy taken before the install, only the rep rows, the fault rows and the saved pick of these four sets differ. Reviews, cue log, rep clips, sessions and the settings file are identical, so no AI request was made. The five sets fixed for `M_PLT5` and the hand-picked Dec 7 6:18 PM squat are untouched.
- **No crash.** The app ran in one process from the install to the end. The phone's log holds one fatal error from that half hour; it belongs to the system's screen-reading tool (two of the driver's screen reads overlapped), not to the app.
- **Left as found:** the app on its Record screen, History on All Lifts.
- **Not exercised:** a new recording with this build, and with it the plate search at the end of a set.

## Not run
- **`:app:connectedDebugAndroidTest`** — not run on the owner's Pixel 9 (it would replace the live app data). Manual steps: start an emulator, run `./gradlew :app:connectedDebugAndroidTest`.

## Known gaps
- **The set-end search still starts at the AI review's first rep** when a review has run, and so does the search inside an AI re-analysis for a set with no saved pick. A new set like the Nov 29 9:28 PM deadlift would be picked wrongly again at set end and then needs a re-measure. Using the re-measure's order there is a one-line change plus tests and a replay; it was not in the approved scope. The owner decided on 2026-12-12 to make that change; it is the follow-up `M_PLT6B`.
- **A re-measure whose new pick cannot be followed does not fall back to the saved pick.** The set keeps its numbers, which is safe, but the form flags of a set like the Nov 28 8:49 PM box squat would then stay as they are.
- **A saved pick that fails the lifter or size check** is thrown away as before, and the search then runs as for a set with no pick, cloud locator included when the settings allow it.
- **The landmark repair** still runs the rules without the personal baseline and with its own scale. Not in scope.
- **Body tracking is judged over the stored clip's frames** in a re-measure and an AI re-analysis, and over the whole recording at the end of a set. The two are the same whenever the clip covers the recording, as on the four replayed sets.
- **Rep 1 of the Nov 29 9:28 PM deadlift** will read 0.07 m/s: the phone counts the setup as part of that rep. A separate fault.
- **The tracker has no limit on how far or how fast a rep may go.** Found while writing the tests: in the drawn video a pick on the bare, perfectly uniform wall was expected to fail, and the set was measured from it instead. Reading the tracker, a box with nothing in it has no best position on a featureless surface and drifts, and the drift is taken for movement. Not seen on a real video, where no surface is that uniform. The tests use a plate stored on the rack as the pick that cannot be followed. A check of bar travel against the lifter's other sets is proposed as the next milestone.
- **Carried over from `M_PLT5`:** a plate that fills more than 34% of the frame width is never considered; the detector's box is about 8% bigger than the plate; a plate that really is smaller than 45 cm is read as 45 cm. These wait for the owner's recordings with a smaller plate.
- **No automatic real-video check for the plate path.** The replay above was done by hand for four sets.

## PRD Section 19 items encountered
- **Camera framing guidance (`FRG-9`).** The owner asked where to put the phone for each lift. The answer was worked out from the 104 saved sets (view, size of the lifter and of the plate in the picture, against whether body tracking and the plate counted the reps right). It is advice to the owner, not a change to the framing bands; camera height and distance in metres are still not known for any set.
- **Evaluation corpus.** Still no human fault labels (plan of record, step 1), and no speed references beyond three sets.
