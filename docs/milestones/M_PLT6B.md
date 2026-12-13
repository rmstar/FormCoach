# Milestone `M_PLT6B` — every plate search on the phone starts at the moments of most movement

Date: 2026-12-12
Requirement: `PLT-16`
Owner approval: 2026-12-12. The question was put in plain words (which moments of the video the search should look at first), the owner answered yes, and the plan (requirement, file, tests, checks) was posted before the code.

## Why
To measure bar speed the phone first has to find the plate in the video. It looks at up to three moments and stops at the first one that shows a clear, moving plate.

- Until `M_PLT6` every search looked first at a moment inside the first rep as the AI review had timed it, whenever a review had run, and only then at the moments when most of the picture is moving.
- On the Nov 29 9:28 PM deadlift the AI's moment shows the lifter standing still with the bar at the top. The search boxed the lifter's upper body, and the set read 21 cm of travel and 0.18 m/s until it was measured again on 2026-12-12.
- `M_PLT6` turned the order round for a re-measure the lifter starts. The search at the end of a set, which decides what a new set shows first, still had the old order.

## What was built
- **`PLT-16` — one order for every search on the phone.** `OfflinePosePass.tryPlateTrackAndPersist` lists the moments of most movement first (each at least 0.8 s from those before it) and the AI review's first-rep moment after them, when it is at least 0.8 s from all of them. With neither, the middle of the clip, as before. The detector still looks at the first three.
- **The switch is gone.** `M_PLT6` had added `motionFramesFirst` for the re-measure; there is no other order left to switch to.
- **Scope.** The owner's question named the search at the end of a set. The search inside an AI re-analysis (it runs when the set has no saved pick, or the saved pick fails the checks) is the same code and has the same order now, so that no path keeps the old one.

Not changed: the frame sent to the cloud locator (the AI review's first rep when known); an AI re-analysis uses a saved pick again when it passes the checks. No threshold, no database change, no AI request.

## Tests
- **`RemeasureFromPlateRobolectricTest`** (app, 2 new; real `OfflinePosePass`, Room and `BarbellPlateTracker`, a stand-in AI review that returns rep times and a stand-in plate finder that records what it is asked):
  - at the end of a set with an AI review, the finder is given the moment of most movement first and the AI's first rep after it, and the pick comes from that search;
  - in an AI re-analysis of a set that has no saved pick, the same.
  - The `M_PLT6` test of the re-measure's order still holds.
- **The tests fail without the change.** Checked by breaking the code on purpose and restoring it (18 tests run each time; all pass unbroken):

| Broken on purpose | Tests that fail |
|---|---|
| The AI review's first rep listed first (the old order) | 3 (set end, AI re-analysis, re-measure) |
| The AI review's first rep not listed at all | 3 (the same) |

## Replay on the development Mac
The plate search was replayed with exactly the new list on every saved set that has an AI review's rep times and a video on the Mac: 54 sets (18 squat, 17 deadlift, 12 bench, 7 overhead press).

- **44 sets have three moments of most movement.** The three frames the detector looks at are those three, so the result is the earlier movement-only replay and was not run again.
- **10 sets have two.** There the AI's moment is the third frame. These were run in full (detector replica and the production tracker); all 10 count the reps right.
- **Result.** The new order counts the reps right on 53 of the 54 sets, the old order on 51.

| Set | Old order (AI's moment first) | New order |
|---|---|---|
| Nov 29 9:28 PM deadlift | Box on the lifter's upper body; 3 reps counted, where the AI review counted 5 | The plate; 5 reps |
| Dec 5 8:38 PM box squat | No plate found by the on-device search | The near plate (looked at in the frame); 4 reps |
| Nov 29 3:06 PM close-grip bench | 5 reps counted, the AI review counted 6 | The same |

No set is counted right by the old order and wrong by the new one.

- **What "right" means.** The count equals the known count. That count is the lifter's for 2 of the 54 sets and the AI review's for the other 52.
- **Limits.** The detector is a replica, not the phone's. The phone's scan for movement can land half a second from the Mac's (seen on the Nov 29 9:28 PM deadlift in the `M_PLT6` phone step; the same plate was picked). The replay scores rep counts, not speeds. One lifter, one gym.

## Gate results (Section 15.2)
| Gate | Result |
|---|---|
| `:core:test` | PASS, 283/283 |
| `:core:jacocoTestCoverageVerification` | PASS. LINE 94.02% (14234/15140, threshold 90%), INSTRUCTION 90.49%, BRANCH 71.15%, METHOD 82.61%. No `:core` file was touched |
| `:core:evalSavedSets` (dataset v5) | PASS, 0 regressions; every figure unchanged (rep count 42/51 right) |
| `:app:testDebugUnitTest` | PASS, 164/164 (162 before, 2 new), in 98 s. A run before it stalled; see Known gaps |
| `:app:assembleDebug` | PASS (265.4 MB debug APK) |
| `:app:verify16KbAlignment` | PASS, all 7 `arm64-v8a` libraries `p_align = 0x4000`, stored uncompressed |
| `:app:checkNoAgplDependencies` | PASS |
| `:app:checkNoRealMediaInRepo` | PASS |
| On the Pixel 9 | Installed on 2026-12-12 with the `M_PLT7` build; see below |

No AI request is part of this milestone. Nothing was spent.

## On the Pixel 9 (2026-12-12, 4:27 PM to 4:38 PM)
Installed as part of the `M_PLT7` build (commit `bcf86b3`); the full record is in `docs/milestones/M_PLT7.md`. The database and the settings file were copied off the phone first. After the first start every table matched the copy (104 sets), three saved sets opened as before, and the app did not crash.

Not exercised: the change itself. It shows only on a new recording: the first set filmed with this build is the first check of the search at the end of a set.

## Not run
- **`:app:connectedDebugAndroidTest`** — not run on the owner's Pixel 9 (it would replace the live app data). Manual steps: start an emulator, run `./gradlew :app:connectedDebugAndroidTest`.
- **A new recording with this build** (above).

## Known gaps
- **A re-measure is no longer a second try.** It now searches the same way as the first measurement, so on a set recorded with this build it will usually pick the same box. A set that is still wrong needs "Pick Barbell Plate Manually". The re-measure still helps for sets that an older build measured.
- **The evidence is a replay, not the phone,** and for 52 of the 54 sets the count it is scored against is the AI review's.
- **The app tests stalled a second time.** The first full run of `:app:testDebugUnitTest` stopped making progress after 62 tests, inside `FormCoachUiFlowRobolectricTest` (the Back Squat screen flow, a test this change does not touch). The first stall, on 2026-12-11, was put down to a heavily loaded Mac; this time the load average was 2 to 3. As then, the test process did not answer a thread-dump request; a sample shows Robolectric's main thread parked. The run was stopped after six minutes and the gate run again, which passed. The cause is not known and nothing was changed for it. (A likely cause was found and fixed on 2026-12-12; see the last section of `docs/milestones/M_PLT7.md`.)
- **Carried over:** the 34% width limit, the detector's box being about 8% bigger than the plate, and plates smaller than 45 cm wait for the owner's recordings with a smaller plate.

## PRD Section 19 items encountered
- **Evaluation corpus.** The replay above shows again how thin the lifter-confirmed counts are for the sets recorded since Nov 23: 2 of 54.
