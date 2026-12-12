# Milestone `M_PLT5` — plate tracking uses the plate as its ruler

Date: 2026-12-11
Requirements: `PLT-15`, `PLT-16`, `PLT-11`, PRD Section 0 #3 (named thresholds), `CUE-7`
Owner approval: 2026-12-11 (plan with requirement ids, files, tests and gates; the biggest plate on the owner's bar is always a 45 cm plate; OK to drive the re-measures on the phone over adb)

## Why
The bar-speed check of 2026-12-11 followed the plate in the saved videos and compared it with the speeds stored on the phone. Six plate-measured sets (Nov 28 to Dec 7) read 16 to 70% too fast. The cause:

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
- **Speeds agree with the video.** With the 45 cm ruler the app's tracker is within 10% of the independent detector measurement on 336 of 354 reps (bar-speed check).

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
| On the Pixel 9 | Pending at the time of this commit; recorded in the follow-up commit |

No AI request is part of this milestone.

## On the Pixel 9
Pending at the time of this commit: install, then re-measure the six sets that were measured with the lifter's height and compare them with the video.

## Not run
- **`:app:connectedDebugAndroidTest`** — not run on the owner's Pixel 9 (it would replace the live app data). Manual steps: start an emulator, run `./gradlew :app:connectedDebugAndroidTest`.

## Known gaps
- **A plate that really is smaller than 45 cm is read as 45 cm** unless it works out under 30 cm, and its speeds then read too high. Size cannot settle this from one box: a small plate close to the camera looks like a big one further away. The owner's plates are all 45 cm. The owner wants this generalised and will record sets with a smaller plate; until then a pick made by hand with its size covers a smaller plate.
- **The ruler comes from one box.** The plate's size in the picture is read from a single detection, which makes the ruler about 5 to 10% uncertain from set to set. Not changed.
- **The Nov 29 9:28 PM deadlift** was measured from a box on the lifter's upper body, a different fault (listed under `M_PLT4`). See the phone section for what a re-measure did.
- **No automatic real-video check for the plate path.** The saved-set eval replays body tracking only; this fix is guarded by unit tests with the sizes measured on the owner's sets, not by the videos themselves.
- **Body-tracked speeds are untouched.** The bar-speed check found them unreliable (set averages 30% slow to 61% fast against the video).

## PRD Section 19 items encountered
- **Evaluation corpus.** There are still no speed references in the eval beyond three sets; the bar-speed check produced video measurements for 42 eval sets that could be added.
