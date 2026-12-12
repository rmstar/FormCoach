# Milestone `M_PLT4` — the plate finder no longer picks the lifter, and standing time no longer costs a rep

Date: 2026-12-11
Requirements: `PLT-9`, `PLT-14`, `PLT-15`, `PLT-16`, `REP-AI-2`, `REP-AI-3`, `DEV-12`, `FB-4`, `FB-9`
Owner approval: 2026-12-11 (plan with requirement ids, files, tests and gates; 6 reps confirmed for the two Nov 28 deadlift sets used in the eval)

## Why
On Nov 30 the owner did two back squat sets of 4 reps (9:07 PM and 9:18 PM, the second one filmed with Bench Press selected). The app showed 3 reps for both. The causes were found by replaying the phone's stored videos, landmark files and database on the development Mac with the app's own tracking code:

1. **The plate finder picked the lifter.** Both sets were filmed from behind and far back. The detector returned a box around the whole squatting lifter as well as the real plate at the end of the bar. The only size limits were fractions of the picture (26% of its height), which a distant lifter fits under, and the ranking favours bigger boxes. The lifter box worked out to 102 cm and 120 cm at the lifter's known size and was still accepted.
2. **A timing rule dropped the first rep (9:07 PM).** Tracking the lifter's body still showed four down-and-up cycles. `BarbellPlateTracker.segmentRepsFromYCm` rejected the first one because a rep may last at most 16 s and the length was taken turning point to turning point, which included the 10 s the lifter stood before the rep (18.2 s in total).
3. **The AI's count was hidden.** Body tracking and the AI review both counted 4 on the 9:07 PM set. The plate result replaced the body count, and the Set Review screen suppressed the "AI counted X" note on plate-measured sets.
4. **The saved pick was reused blindly.** On the 9:18 PM set the lifter box was saved while the set was still a bench press and handed to every later re-measure. The count stored after the lift was corrected came from body tracking, which lost the lifter for about 2 s at the bottom of rep 3. Which of the two paths produced the stored 3 on the phone could not be observed (the phone's log had rolled over); on the Mac both give 3.

## What was built
- **`PLT-14` — the lifter is not a plate.**
  - `OfflinePlateSelector.lifterJointsAt` takes the pose frame nearest a candidate frame and maps the lifter's shoulders, hips, knees and ankles into the stored video (the 4:3 analysis frame and the 9:16 recording share centre and height).
  - `isLifterBox`: a box that holds a shoulder, a hip, a knee and an ankle is the lifter. A real plate is centred on the bar and can cover part of the body, not all four.
  - `plateBoxRejection` adds a size limit for frames where no lifter is tracked: with a known standing size, a box that works out taller than `pltOfflineMaxPlateHeightCm` (95 cm) is rejected.
  - `selectMovingPlateInFrame` applies both and reports when they emptied a frame. `PlateCandidateFrameQueue` then schedules the frames 0.5 s and 1.0 s later, at most 4 extra frames per search. `OnnxDfinePlateDetector` uses the queue and receives the set's pose frames.
- **`PLT-15`, `PLT-16` — saved and cloud picks are checked.** `OfflinePosePass.tryPlateTrackAndPersist` runs `automaticAnchorRejection` on every pick that was found automatically (saved with the set, on-device, cloud locator). A failing pick is discarded and the search runs again. A hand-made pick (`PLT-17`, label prefix `manual `) is always kept. `PlateTrackRunner.videoAspectWOverH` supplies the video's shape for the mapping.
- **`PLT-16` — a disputed plate-measured set can be measured again.** "Re-measure from Barbell Plate" was hidden on every plate-measured set, which left the Nov 30 9:07 PM set with no way to be measured again short of a new paid AI review or a hand-made pick. The button now also appears on a plate-measured set when the AI review counted differently. This was not in the approved plan; it was added because the plan's on-phone step depends on it.
- **`PLT-9` — the 16 s limit applies to the movement.** The minimum (0.65 s) still applies turning point to turning point; the maximum now applies after the standing time before the rep and the pause after it are trimmed off. Both were inline numbers and are now `pltWaveMinRepDurationMs` and `pltWaveMaxRepDurationMs`.
- **`REP-AI-2`, `REP-AI-3` — the AI's differing count is shown.** `SetAnalysisNotices.aiRepCountNote` decides the line. When the counts differ it is "The AI review counted X reps; the phone measured Y. The phone's measurements are shown." for plate-measured sets too, without the "Rep count verified by AI video review" lead-in, which was wrong above a disputed count. When they agree on a plate-measured set nothing is shown, as before.
- **Thresholds (PRD Section 0 #3).** Seven new named thresholds, all listed under Plate Tracking in Settings → Advanced → Thresholds: `pltOfflineMaxPlateHeightCm`, `pltOfflineLifterJointMinVisibility`, `pltOfflineLifterPoseMaxGapMs`, `pltOfflineRetryStepMs`, `pltOfflineMaxExtraFrames`, `pltWaveMinRepDurationMs`, `pltWaveMaxRepDurationMs`. The section rule in `ThresholdConfig.DESCRIPTORS` now tests the `plt` prefix first, because a broader rule (`contains("Vis")`) would have filed one of them under another section.
- **`DEV-12`, `FB-4`, `FB-9` — two eval cases, dataset v5.**
  - Dataset v5 = v4 plus four sets: Nov 28 8:06 PM and 8:18 PM deadlifts (6 reps each), Nov 30 9:07 PM and 9:18 PM squats (4 reps each). Uploaded write-once to the owner's bucket; 53 landmark files, 53 videos, 53 report files.
  - Ground truth field `filmedAsLift` (Nov 30 9:18 PM: `BENCH_PRESS`; Nov 21 6:41 PM: `BACK_SQUAT`). The runner requires every stored AI review of such a set that names a lift to name the lift performed, and records it in the baseline (`aiNamedLiftWhenWrongLiftSelected`).
  - Ground truth field `expectsProgressNote` (Nov 28 8:18 PM). The runner requires the latest stored review to carry a non-empty `progress_vs_previous` (`aiComparedWithEarlierSets`).
  - A set that passed in the baseline and fails later is a regression. When the stored reviews are not on disk the run names the sets it could not check.
- **Docs.** `docs/PRD.md` (`PLT-9`, `PLT-14`, `PLT-15`, `PLT-16`, `REP-AI-3`, `DEV-12`, `FB-9`), `docs/REP_COUNT_RULE.md` (evidence only; the rule is unchanged), `eval/README.md`, `docs/TRACEABILITY.md`.

## Gate results (Section 15.2)
| Gate | Result |
|---|---|
| `:core:test` | PASS, 265/265 |
| `:core:jacocoTestCoverageVerification` | PASS. LINE 93.95% (14078/14985, threshold 90%), INSTRUCTION 90.37%, BRANCH 70.80%, METHOD 82.25%. Touched files: `OfflinePlateSelector.kt` 99.6%, `BarbellPlateTracker.kt` 96.4%, `SavedSetEval.kt` 95.2% |
| `:core:evalSavedSets` (dataset v5) | PASS, 0 regressions. Rep count 42/51 right (39 measured, 3 count-only), 9 wrong, 2 not scored; bench variation 13/15; stored AI rep count 27/31; stored AI lift 13/13; wrong lift selected 1/1; comparison with earlier sets 1/1 |
| `:app:testDebugUnitTest` | PASS, 135/135 |
| `:app:assembleDebug` | PASS (265.3 MB debug APK) |
| `:app:verify16KbAlignment` | PASS, all 7 `arm64-v8a` libraries `p_align = 0x4000`, stored uncompressed |
| `:app:checkNoAgplDependencies` | PASS |
| `:app:checkNoRealMediaInRepo` | PASS |
| On the Pixel 9: install and re-measure the two Nov 30 squat sets (2026-12-11) | PASS. Both sets went from 3 to 4 reps. Details below |

No Gemini request, sampling rate, pose fps or media resolution changed in this milestone, so there are no new token, latency or fps figures.

The new eval sets score as follows on the phone's body-tracking replay: Nov 28 8:06 PM and 8:18 PM deadlifts and the Nov 30 9:07 PM squat are right; the Nov 30 9:18 PM squat is wrong (3 counted, 1 logged as missed; the lifter did 4) and is in the baseline as a known wrong count.

### Checks beyond the gates
- **The new tests fail without the fix.**
  - With `BarbellPlateTracker.kt` reverted, `PLT-9 a long stand before the first rep and long pauses do not cost a rep` gives 3 instead of 4.
  - With the pick check switched off, `PLT-14 PLT-16 a saved pick that is the lifter is discarded and found again…` fails: the lifter pick is reused and the re-measure reports that it could not lock onto the plate.
  - With the old note rule, both `REP-AI-2 a plate-measured set…` tests fail.
- **Replay of every saved set with video (94 sets), on the development Mac.** The replay uses the app's `:core` tracker and a copy of the phone's plate finder. With today's rules it reproduces the box the phone stored on Nov 30 exactly and gives the phone's stored count on all 34 sets the phone measured from the plate.

  | Sets, replayed as the app handles a set when it ends | Right before | Right after |
  |---|---|---|
  | 51 whose count the owner confirmed | 45 | 48 |
  | 43 others, scored against the AI's count | 41 | 41 |

  - Fixed: Nov 30 9:07 PM squat (3 → 4), Nov 30 9:18 PM squat (3 → 4), Nov 14 8:38 PM deadlift (7 → 8, timing rule alone).
  - No set that was right changes its count or its chosen box.
  - The lifter check removed 10 boxes in 5 sets: the two Nov 30 sets, and three Nov 23 squat sets filmed from behind where the real plate had happened to win. The size limit removed nothing in the full run; with the lifter check switched off it alone also gives 4 and 4 on the Nov 30 sets.
  - Extra frames were needed in one set (Nov 30 9:18 PM, 5 frames instead of 3).
  - The replay scripts and their output are in the session scratch folder, outside the repository.
- **Baseline diff.** Writing the v5 baseline changed no existing entry; it added the four sets and the two new maps.

### On the Pixel 9 (2026-12-11, build `0f9b68f`)
- **Backup and install.** Database, write-ahead log and shared-memory file were copied off the phone together before the install (integrity check ok, version 11, 104 sets, 548 reps, 246 reports). The build's database schema is the phone's (version 11, same Room identity hash), so no migration ran. `adb install -r` kept the app data.
- **Before re-measuring.** Both sets showed 3 reps and the new line "The AI review counted 4 reps; the phone measured 3. The phone's measurements are shown." "Re-measure from Barbell Plate" was offered on the plate-measured 9:07 PM set.
- **Re-measure from Barbell Plate, both sets.**

  | Set | Frames looked at | Plate search | Tracking | Tap to result | Result |
  |---|---|---|---|---|---|
  | Nov 30 9:07 PM (46 s clip) | 1 | 1.5 s | 39 s | about 75 s | 4 reps, locked on the plate in 100% of rep frames, 0.42 / 0.37 / 0.30 / 0.29 m/s |
  | Nov 30 9:18 PM (54 s clip) | 3 | 4.3 s | 46 s | about 90 s | 4 reps, locked on the plate in 100% of rep frames, 0.42 / 0.35 / 0.34 / 0.32 m/s |

  - On the 9:07 PM set the search looked at a frame where the lifter box out-ranks the plate without the new checks (Mac replay of the same frame with the old rules: lifter box, 3 reps). On the phone it returned the plate, the same box as the Mac replay with the new rules.
  - On the 9:18 PM set the Mac replay picks the plate at these frames with the old rules as well. So this re-measure shows the path working on the phone, not the new check deciding the result; the old build's wrong pick for this set came from the search at set end.
  - The picked boxes match the Mac replay (identical for the 9:07 PM set, within 0.5% of the frame width for the 9:18 PM set), as do the rep counts and the speeds (within 0.01 m/s).
  - After the re-measure both sets show 4 reps in the review screen and in History, the AI-count line is gone, and the re-measure button is no longer offered on them.
- **Nothing else changed.** Comparing the database before the install with the database after both re-measures: only these two sets differ (their reps, their saved plate pick, and the 9:18 PM set's source, now measured from the plate). No set, report or cue log was added or removed, the stored AI reviews are unchanged, and the settings file that holds the usage ledger is byte-identical, so no AI request was made. No crash was logged.
- **Time on the phone.** The plate search cost about 1.5 s per frame looked at (1.5 s for 1 frame, 4.3 s for 3), so the worst case of this milestone, 3 starting frames plus 4 extra, is about 10 s. A whole re-measure took about 75 s and 90 s; roughly 30 to 35 s of that passed between the tap and the start of the plate search and 39 to 46 s went to tracking. Neither part was changed by this milestone, and the time before the search was not broken down further.
- **What these two re-measures did not exercise** is listed under Known gaps.
- The backup, the phone log and before/after screenshots are in the session scratch folder (`db_backup_pre_plt4_20261211_1731`, `live_pixel_check/dec11_plt4`), outside the repository.

## Not run
- **`:app:connectedDebugAndroidTest`** — not run on the owner's Pixel 9 (it would replace the live app data). Manual steps: start an emulator, run `./gradlew :app:connectedDebugAndroidTest`.
- **Live Gemini smoke test** — not run: no request changed. Manual steps if wanted: the manually triggered smoke test in `GeminiContractIntegrationTest` with an API key set.

## Known gaps
- **On the phone, only the re-measure path was exercised.** A re-measure starts its plate search from the AI review's rep times. The search that runs when a set ends (the one that failed on Nov 30; the picks it saved for these two sets sit on motion-scan frames, at 37.0 s and 12.5 s), the extra-frame retry, the discarding of a saved pick, and the changed timing rule were not what decided these two re-measures: the saved picks of both sets carried no plate size, which the re-measure path never reuses; neither search needed an extra frame; and with the right plate picked at these frames the old timing rule also gives 4. Only the 9:07 PM set shows the new lifter check deciding a result on the phone. Those parts are covered by the tests and the Mac replay. The first check of the set-end path on the phone is the next squat set filmed from behind. (Clarification 2026-12-12: the set-end search starts from the moments of most motion only when no AI rep times are known. Once the AI review has returned its rep times, it looks at the review's first rep first, as a re-measure did until `M_PLT6`.)
- **The comparison across all 94 sets is a Mac replay**, not the phone.
- **Three confirmed sets stay wrong when replayed through the plate path.** Nov 15 8:35 PM bench (the finder follows a stored plate on the rack: 3, the lifter did 7), Nov 16 12:35 PM squat (8, the lifter did 7), Nov 16 12:51 PM squat (neither method finds the single rep). Body tracking has the right count on the first two and the plate result would replace it. The counts stored on the phone for them are right, because they were recorded before plate tracking existed.
- **Re-measuring is slow.** About 75 to 90 s per set on the Pixel 9 (see above). Not changed by this milestone.
- **A third kind of wrong box, the lifter's upper body, is not caught.** Seen once (Nov 29 9:28 PM deadlift), only when the search starts from the AI's rep times; the stored count is right.
- **When the lifter check cannot run.** In 20 of the 210 frame checks of the replay, body tracking had no lifter (6) or a hidden joint (14). The size limit only helps when the standing size is known (56 of the 94 sets).
- **No automatic real-video check for the plate path.** The saved-set eval replays body tracking only. Against a later change, this fix is guarded by unit tests on made-up data, not by the owner's sets.
- **A discarded saved pick stays stored** until a re-measure succeeds; it is checked again each time it is about to be used.
- **The Nov 21 6:41 PM wrong-lift set cannot be scored**: its stored review predates the `detected_lift` field. Only the Nov 30 9:18 PM set is scored for now.
- **Stored reviews only.** The two AI checks score reviews that already exist. Sending a saved video to a model again (`FB-9`) is not built.
- **Older inline constants remain** in `OfflinePlateSelector` (frame-fraction size limits, aspect-ratio limits, ranking weights) and `OnnxDfinePlateDetector` (motion frame spacing). They were not touched and are not in Settings.
- **Found on 2026-12-12: the two re-measures changed the rule-based faults of both Nov 30 sets.** The phone check above compared rep counts, speeds and the saved pick, not the fault rows. A re-measure evaluates the form rules without the camera view angle (`OfflinePosePass.trackPlateForExistingSet`; the fault is older than this milestone). Both sets were filmed from behind. Their front/rear entries ("knees caved", "hips shifted") were replaced by side-view entries ("heels lifted", "bar drifted forward", "hips rose faster"), which are switched off for that view on a first analysis. This goes against `CUE-7`. Details in `docs/milestones/M_PLT5.md`.

## PRD Section 19 items encountered
- **Evaluation corpus.** Fault labels are still at 0 (plan of record step 1 not started), so fault-level accuracy cannot be measured for body tracking, the plate path or the AI review. Rep-count ground truth grew from 49 to 53 lifter-confirmed sets.
