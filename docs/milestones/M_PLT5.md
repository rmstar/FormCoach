# Milestone `M_PLT5` — plate tracking uses the plate as its ruler

Date: 2026-12-11
Requirements: `PLT-15`, `PLT-16`, `PLT-11`, PRD Section 0 #3 (named thresholds), `CUE-7`
Owner approval: 2026-12-11 (plan with requirement ids, files, tests and gates; the biggest plate on the owner's bar is always a 45 cm plate; OK to drive the re-measures on the phone over adb)

## Why
The bar-speed check of 2026-12-11 followed the plate in the saved videos and compared it with the speeds stored on the phone. Six plate-measured sets (Nov 28 to Dec 7) read 16 to 70% too fast. The cause:

> Correction, 2026-12-12: this is the cause on five of the six. The sixth, the Dec 7 6:18 PM squat, did not read too fast at all: its stored 0.39 m/s was right, and the bar-speed check's video figure for it (0.34) was too low. See "On the Pixel 9" and "The video figures read low".

1. **The app checked the plate's size against the lifter's standing size.** A plate that came out between 35 and 55 cm was measured with its own 45 cm diameter. One that came out bigger was measured with the lifter's height instead; one between 12 and 34.9 cm was taken as a small plate of that size.
2. **That check assumes the plate is as far from the camera as the lifter.** It is not. The plate on the near end of the bar is about 0.8 m closer and looks bigger; a plate on the far end looks smaller. On 56 saved sets where the picked object was checked in the video to be a full-size bumper plate, the plates came out at 34 to 84 cm.
3. **So the rule misfired on more than a third of those plates.** Replaying the plate search with the old rule, 20 of the 56 would be measured with the lifter's height and 1 as a 34 cm plate. The lifter's height is the wrong ruler at the plate's distance: every distance and speed is stretched by how much nearer the plate is.

## What was built
- **`PLT-15` — the plate is the ruler.** `OfflinePlateSelector.buildOfflineAnchorBox`: a plate found on the phone is a standard 45 cm plate. The lifter's standing size is used only to catch a box that is clearly too small:
  - at or above `pltOfflineSmallPlateBelowCm` (30 cm): a standard plate, whatever it works out at;
  - from `pltOfflineMinPlateCm` (12 cm) up to that: a small plate of that size, as before;
  - below that: no ruler, as before.
  The old upper limit of 55 cm is gone. With the lifter's size not known, the Settings default (45 cm) applies as before. The M_PLT4 limit that rejects a box around the whole lifter (95 cm) is unchanged.
- **`PLT-15` — a saved pick is judged by the current rule.** `OfflinePlateSelector.withCurrentRuler` works the ruler of a saved pick out again each time the pick is used, when the phone had found that pick by itself. Picks from the cloud locator and picks made by hand are kept as stored. A set that was measured with the lifter's height therefore keeps its plate when it is measured again and gets the plate's ruler (`OfflinePosePass.trackPlateForExistingSet`, `tryPlateTrackAndPersist`).
- **`PLT-16`, `PLT-11` — such a set can be measured again.** "Re-measure from Barbell Plate" is also offered on a plate-measured set that was measured with the lifter's height (`SetAnalysisNotices.offersPlateRemeasure`).
- **Thresholds (PRD Section 0 #3).** `pltOfflineSmallPlateBelowCm` (30) and `pltOfflineMinPlateCm` (12) replace the numbers 35, 55 and 12 in the code and are listed in Settings.

No database change.

## Tests
- **`OfflinePlateSelectorTest`** (core; 3 new, 1 updated)
  - Each of the 56 sizes measured on the owner's sets gets the 45 cm ruler, and the tracker's scale then comes from the plate.
  - The small-plate limit and the floor, on either side; both come from Settings.
  - A saved pick with the lifter's height as ruler, and one the old rule called a 34 cm plate, get the 45 cm ruler; a healthy pick is unchanged; cloud and hand-made picks are returned untouched.
- **`PipelineIntegrationTest`** (app, 1 new; real `OfflinePosePass`, Room and `BarbellPlateTracker`, stand-in plate finder): a set whose plate works out at more than 60 cm next to the lifter is measured at its true 54 cm of travel and 0.545 m/s at set end. Stored the way such sets were stored before (lifter's height, stretched numbers), it is offered a re-measure; the re-measure keeps the plate without asking the finder again and brings the numbers back to the true values.
- **`BenchBugsUiAndHistoryRobolectricTest`** (app, 2 new): the rule for the button in each case, the button on the review screen of a set measured with the lifter's height, and no button on a healthy plate-measured set.
- **The new tests fail without the change.** Checked by breaking the code on purpose and restoring it:
  - old size rule restored: 4 of 13 `OfflinePlateSelectorTest` tests and the new pipeline test fail;
  - button rule and saved-pick rule switched off: 1 core test, the new pipeline test and the new screen test fail.

## Replay on the development Mac
- **Every saved pick gets the plate's ruler.** The rebuilt core library was run over the 137 plate picks of the 94 replayed sets. Old rule: 35 with the 45 cm ruler, 60 with the 45 cm default because the lifter's size was not known, 41 with the lifter's height, 1 small plate. New rule: 137 with the 45 cm ruler.
- **Rep counts do not change.** On the 22 sets whose pick the old rule measured with the lifter's height or as a small plate, the tracker counts the same reps with the 45 cm ruler as before.
- **Speeds agree with the bar-speed check.** With the 45 cm ruler the app's tracker is within 10% of the independent detector measurement on 336 of 354 reps. Both take the detector's box as the plate, so this agreement does not show that either is right in absolute terms (see "The video figures read low").
- **What this replay did not cover.** It used the picks the plate search makes on the Mac, not the picks saved on the phone. A set that is measured again on the phone keeps its saved pick, so the replay said nothing about a saved pick that is not on the plate. One of the six sets has such a pick (see "On the Pixel 9").

## Gate results (Section 15.2)
| Gate | Result |
|---|---|
| `:core:test` | PASS, 283/283 |
| `:core:jacocoTestCoverageVerification` | PASS. LINE 94.02% (14234/15140, threshold 90%), INSTRUCTION 90.49%, BRANCH 71.15%, METHOD 82.61%. Touched files: `OfflinePlateSelector.kt` 99.6%, `Thresholds.kt` 99.2% |
| `:core:evalSavedSets` (dataset v5) | PASS, 0 regressions; every figure unchanged from `M_S2S1` (rep count 42/51 right, previous set 3/3) |
| `:app:testDebugUnitTest` | PASS, 149/149 |
| `:app:assembleDebug` | PASS (265.4 MB debug APK) |
| `:app:verify16KbAlignment` | PASS, all 7 `arm64-v8a` libraries `p_align = 0x4000`, stored uncompressed |
| `:app:checkNoAgplDependencies` | PASS |
| `:app:checkNoRealMediaInRepo` | PASS |
| On the Pixel 9 | Installed 2026-12-11 11:22 PM; the install changed nothing in the database. Six sets measured again: five moved from 16 to 70% above the video to within 9% of it. The sixth (Dec 7 6:18 PM squat) had been right and became wrong; a pick by hand on 2026-12-12 put it right again. Details below |

No AI request is part of this milestone.

## On the Pixel 9 (2026-12-11 11:21 PM to 2026-12-12 12:47 AM)
- **Install.** The database (with its two side files) and the settings file were copied off the phone first. The debug build of commit `2095db0` was installed over the `M_S2S1` build (versionCode 12, no schema change). After the first start every table matched the copy row for row: 104 sets, 549 reps, 246 reviews.
- **Six sets measured again** with "Re-measure from Barbell Plate" on each set's review screen, driven over adb with the owner's approval. Each took 18 to 65 s. Every set kept its saved plate box and its rep count. The saved pick now carries the 45 cm ruler, and no set on the phone is left with the lifter's-height ruler.

| Set | Stored before | After the re-measure | Video, bar-speed check | Video, plate itself as the ruler |
|---|---|---|---|---|
| Nov 28 8:49 PM box squat | 0.54 | 0.42 | 0.43 | not measured |
| Nov 28 9:32 PM box squat | 0.77 | 0.49 | 0.45 | 0.51 |
| Nov 29 3:01 PM overhead press | 0.43 | 0.34 | 0.34 | not measured |
| Nov 29 3:18 PM incline bench | 0.64 | 0.45 | 0.46 | not measured |
| Nov 29 3:23 PM incline bench | 0.47 | 0.33 | 0.33 | 0.36 |
| Dec 7 6:18 PM squat | 0.39 | 0.25; 0.40 after a pick by hand | 0.34 | 0.39 |

Mean bar speed on the way up in m/s, averaged over the set's reps. The last column is explained under "The video figures read low".

- **The Dec 7 6:18 PM squat was right before this milestone and wrong after the re-measure.**
  - Its saved pick is not the plate. The box sits on the lifter's back and the far plate, which are about as far from the camera as the lifter.
  - For a box at the lifter's distance the lifter's height is the right ruler, so the old rule measured this set correctly (0.39 m/s, 73 and 70 cm of travel). The new rule gave the box the plate's ruler and the set dropped to 0.25 m/s.
  - The plate search discards the near plate in that video. The plate is unusually big in that picture (23% of the picture's height, where 14% is typical of the saved sets; the distance in metres is not known), so it fills 36 to 38% of the frame width, and a box wider than 34% is thrown out before anything else is looked at (`OfflinePlateSelector.MAX_BOX_WIDTH_FRAC`, `PLT-14`). The only box left was the one on the lifter's back.
  - Measuring again cannot repair it, because a fresh search picks the same box.
  - **Put right by hand, 2026-12-12 12:43 AM** (owner's request, over adb): "Pick Barbell Plate Manually", ring on the near plate's rim in the picture the picker shows (1.0 s into the clip), 45 cm. The set now reads 0.38 and 0.42 m/s (70.9 and 59.5 cm). With the plate itself as the ruler the video gives 0.37 and 0.41 m/s (70 and 71 cm). The second rep's travel is short because the tracker lost the plate near the bottom of that rep (90% of frames locked overall). Only this set's two rep rows and its saved pick changed.
  - It was not caught before the phone step because the bar-speed check measured this set from its own search for the plate, not from the box saved on the phone, and because its video figure for this set was too low (next section). The other five saved boxes are on the plate (checked afterwards against the video).
- **What else a re-measure changed on these sets.** It writes the set's reps and rule-based faults again with today's rules:
  - Nov 28 9:32 PM box squat: "stopped above target depth" (`SQ-1`) is now on rep 5 only. It was on all six, from when the set was still labelled a high-bar squat.
  - Nov 28 8:49 PM box squat: two "heels lifted" (`SQ-4`) and six informational "bar path swing" (`SQ-7`) entries are new. Those checks had been switched off for this set because it was filmed at an angle. This is a fault in the re-measure path, listed under known gaps.
  - Nov 29 3:23 PM incline bench: the ten "straight wrists" fault rows lost their "cue was spoken" mark. The cue log is unchanged.
  - Nov 29 3:01 PM overhead press: the reference rep moved from rep 2 to rep 1.
- **Nothing else changed.** Reviews, cue log, rep clips, sessions and the settings file are identical to the copy. No AI request was made. No crash.
- **Not exercised:** a new recording with this build, and the plate search at the end of a set.

## The video figures read low (found 2026-12-12)
The bar-speed check, and the "video" figures quoted in this document, take the plate detector's box as the 45 cm plate. That is the same assumption the app makes for a plate it finds by itself. Measured by hand on four sets (Dec 7 6:18 PM squat, Nov 28 9:32 PM box squat, Nov 29 3:23 PM incline bench, Dec 7 9:19 PM deadlift), the box is about 8% taller than the plate's own outline (4 to 11% on the eight frames measured): it has a margin on every side and takes in the rim and the plates behind when the plate is seen at an angle. Two consequences:

- **The bar-speed check's video figures are too low**: by 7% on the Nov 29 3:23 PM incline bench, 12% on the Nov 28 9:32 PM box squat and 14% on the Dec 7 6:18 PM squat. On the two squats the plate is about one and a half times its usual size in the picture (20 and 23% of the picture's height, where 14% is typical), and it also shrinks by 11 to 14% in the picture between the top and the bottom of each rep, which a single ruler cannot follow. (Corrected 2026-12-12: this said the phone stood about a metre from the plate. The distance was never measured.) The other sets were not re-measured this way.
- **A plate the phone finds by itself is measured with a ruler that is too long by the same amount**, so those speeds read low: 5 and 6% below the plate-as-ruler figure on the two sets above that have an automatic pick. A pick by hand does not have this fault (the ring is put on the rim).

Against the plate itself, on the three re-measured sets where it was checked: Nov 28 9:32 PM 0.49 against 0.51 (5% low), Nov 29 3:23 PM 0.33 against 0.36 (6% low), Dec 7 6:18 PM 0.40 against 0.39 (2% high, pick by hand).

## Not run
- **`:app:connectedDebugAndroidTest`** — not run on the owner's Pixel 9 (it would replace the live app data). Manual steps: start an emulator, run `./gradlew :app:connectedDebugAndroidTest`.

## Known gaps
- **A plate that really is smaller than 45 cm is read as 45 cm** unless it works out under 30 cm, and its speeds then read too high. Size cannot settle this from one box: a small plate close to the camera looks like a big one further away. The owner's plates are all 45 cm. The owner wants this generalised and will record sets with a smaller plate; until then a pick made by hand with its size covers a smaller plate.
- **The ruler comes from one box.** The plate's size in the picture is read from a single detection, which makes the ruler about 5 to 10% uncertain from set to set. Not changed. Seen on the phone: on the Nov 28 9:32 PM box squat and the Dec 7 5:51 PM and 6:01 PM squats the saved box is 8 to 10% smaller than the detector's box over the rest of the set.
- **The detector's box is bigger than the plate** (found 2026-12-12, see "The video figures read low"). A plate the phone finds by itself is measured about 5 to 8% slow for that reason. Not changed in this milestone; it belongs with the work on plate size.
- **The Nov 29 9:28 PM deadlift** was measured from a box on the lifter's upper body, a different fault (listed under `M_PLT4`). It was not measured again: the screen does not offer it, because the set counts as plate-measured with a 45 cm ruler, and a re-measure would keep the saved box anyway.
- **A saved pick is trusted as it is** (found during the phone step). A pick the phone found by itself is used again unless it holds the whole lifter or works out above 95 cm. A pick that an older build got wrong therefore stays wrong. Once the pick has the 45 cm ruler, the screen offers a re-measure only when the AI review counted the reps differently. On the phone this still holds the Nov 29 9:28 PM deadlift at a wrong speed. On the Mac replay the search picks the right plate on that deadlift when it starts at the moments of most movement, and the upper body again when it starts at the AI review's first rep, as a re-measure did. (Corrected 2026-12-12: this said "the search that runs when a set ends" picks the right plate. At the end of a set the search also starts at the AI review's first rep once the review has returned its rep times; it starts at the moments of most movement only when there are none. `M_PLT6` changes the order for a re-measure.)
- **A plate that fills more than 34% of the frame width is never considered** (found during the phone step; `PLT-14`). Raising the limit by itself is not safe: on the Dec 7 9:15 PM and 9:19 PM deadlifts the lifter's bent-over back is detected as a wide box that the limit keeps out. Replayed on 104 saved sets, a rule that lets a wider box through only when no regular-size moving box in the same frame scores higher picks the near plate on the Dec 7 6:18 PM squat and leaves both deadlifts alone, but on the Nov 13 11:56 PM squat the tracker then holds the plate less well (82% of frames locked instead of all) and the first rep drops from 0.34 to 0.23 m/s. Not solved.
- **A re-measure applies the side-view checks whatever the camera angle** (found during the phone step; the fault is older than this milestone). `OfflinePosePass.trackPlateForExistingSet` calls `RulesEngine.evaluateSet` without the camera view angle. The checks that are switched off for an angled or a front/rear view then run, and the front/rear checks do not. Seen on the Nov 28 8:49 PM box squat here and, looking back, on the two Nov 30 squats measured again for `M_PLT4` (their knee and hip-shift entries were replaced by side-view entries). This goes against `CUE-7`. Not fixed in this milestone.
- **A re-measure drops the "cue was spoken" mark on fault rows.** The same function passes an empty cue log. The cue log itself keeps the record. Not fixed in this milestone.
- **No automatic real-video check for the plate path.** The saved-set eval replays body tracking only; this fix is guarded by unit tests with the sizes measured on the owner's sets, not by the videos themselves.
- **Body-tracked speeds are untouched.** The bar-speed check found set averages 30% slow to 61% fast against its video figures. Those figures read low (see "The video figures read low"), so how far off body tracking really is has to be worked out again.

## PRD Section 19 items encountered
- **Evaluation corpus.** There are still no speed references in the eval beyond three sets. The bar-speed check produced video measurements for 42 eval sets, but they read low by an amount that depends on the camera position (see "The video figures read low") and should be redone with the plate itself as the ruler before any of them is added.
