# Milestone `M_S2S1` — each set's AI review is compared with the set right before it

Date: 2026-12-11
Requirements: `S2S-1`, `S2S-2`, `S2S-3`, `S2S-4` (new, PRD Section 9.8), `GEM-2`, `UI-REVIEW`, `DEV-12`, `FB-9`
Owner approval: 2026-12-11 (plan with requirement ids, files, tests and gates; the owner's rule for "the previous set"; answers: show the comparison under the Coach Summary, a 30-minute limit, a different variation is a different lift, a load that was not entered counts as the same)

## Why
On the Nov 28 8:18 PM deadlift set the AI review said how the set compared with the sets before it, and the owner found that helpful. Looking at how that sentence came about:

1. **Every AI review already returned such a sentence** (`progress_vs_previous`). The app stored it and never showed it; the owner saw it only because the model had repeated it in the summary. 97 of the 102 reviewed sets on the phone have one.
2. **The model was not comparing with the previous set.** It was given the last three AI reviews of the same lift from any day, variation or load, as summaries and issue ids, and the same text was in the request twice.
3. **Re-reviewing an older set compared it with later sets**: the three reviews were the three most recent ones, whenever they were recorded.

## What was built
- **`S2S-1` — the rule.** `PreviousSetRule.pick` in the pure-Kotlin core.
  - The previous set of a set is the set recorded right before it with the same lift and the same variation, provided it was recorded on the same calendar day in the phone's time zone, started at most `gemPreviousSetMaxGapMin` minutes earlier (30) and has the same load.
  - A load that was not entered on either set counts as the same. Loads entered in different units are not converted and count as different.
  - When the set right before it fails a condition there is no previous set; an older set is not looked for.
  - A set recorded later is never the previous set, and neither is a second stored copy of the same recording (same video file or same start time; the Nov 29 3:06 PM set is stored twice).
  - After the app corrects a wrongly selected lift (`FB-4`), the rule works on the corrected lift and variation.
- **`S2S-2`, `GEM-2` — the request.**
  - `GeminiDynamicPromptBuilder.previousSetSection` writes one section after the clip line: how many minutes before this set the previous one was recorded, its load, its rep count as the app shows it, and its AI review's summary, issues with rep numbers and next-set focus.
  - With no previous set, or one that has no AI review, the section says there is no earlier set to compare with, and the instruction tells the model to leave the comparison empty. A sentence returned anyway is dropped before the review is stored (`PreviousSetComparison.keepOnlyWhenGrounded`), so from this build on a stored comparison always comes with the set it was compared with.
  - The second copy of the earlier-set text is gone from `RealGeminiClient`, and so is the "last three reviews" query (`FormCoachDao.getPreviousReportsForLift`, replaced by `getSetsForLift`).
  - Both review paths use it: the review at set end and a re-review (`OfflinePosePass.previousSetContextFor`).
- **`S2S-3`, `UI-REVIEW` — the screen.** Under the Coach Summary the review shows the label "Compared with your 8:06 PM set" and the sentence (`SetAnalysisNotices.comparisonLine`). A review stored before this build names no set and shows "Compared with earlier sets". If the named set has been deleted since, the label is "Compared with the set before this one". Without a sentence nothing is shown. The spoken summary is unchanged.
- **`S2S-4` — the stored link, and keeping the history safe.**
  - `CoachReportEntity.comparedWithSetId` (`coach_reports.compared_with_set_id`), Room version 12, `MIGRATION_11_12`. The migration adds the column only when it is missing, so running it twice is harmless. It is deliberately not a foreign key: deleting the earlier set must not delete or alter this review.
  - `FormCoachDatabase.builderFor` builds the app's database without a destructive fallback. A format the build cannot read (written by a newer build, or missing a migration) now makes opening fail and leaves the file as it is. Until this build every table was dropped in that case.
- **Thresholds (PRD Section 0 #3).** One new named threshold, `gemPreviousSetMaxGapMin` (30 minutes), listed in Settings with the others.
- **`DEV-12`, `FB-9` — the eval.** Ground truth can name the previous set of a set (`previousSetId`) or state that it has none (`noPreviousSet`), and names the time zone the sets were recorded in (`timeZoneId`). The runner applies the rule to the recording times in the dataset's `manifest.jsonl`, records the result in the baseline (`previousSetPicked`), fails when a set that was right becomes wrong, and says so when the manifest is not on disk. Three sets are marked: Nov 28 8:18 PM deadlift (previous: 8:06 PM), Nov 30 9:18 PM squat filmed with Bench Press selected (previous: 9:07 PM), Nov 30 9:07 PM squat (none).

### Not in the approved plan
- **The app's version code went from 1 to 12, and a test keeps it at least equal to the database version.** Removing the destructive fallback protects the history only from this build on: every build made before today still erases the database when it meets format 12. Android refuses to install a build with a lower version code over one with a higher code unless the downgrade is forced, which keeps those older builds off the new data. This is standard Android behaviour; it was not tried on the phone.
- **The unit label "min"** is now shown in Settings for thresholds whose name ends in `Min`. That also labels the existing `frgLastSetMaxAgeMin`.
- **Three existing tests that pin the list of database migrations** were updated for the new step (`AskAiRobolectricTest`, `SquatRepairRobolectricTest`, `VoiceCuesSpokenRobolectricTest`).

## Tests
- **`PreviousSetRuleTest`** (core, 12 tests): each condition of the rule, no skipping back, later sets, the duplicate recording, the inclusive limit and the threshold, the defaults, the request section with and without a previous set, the dropped comparison, reading the sentence from a stored review, the threshold's entry in Settings.
- **`SetToSetComparisonRobolectricTest`** (app, 10 tests), over the real `OfflinePosePass`, Room and review screen with the fake Gemini client:
  - three sets, two of one variation twelve minutes apart and one of another: the second is compared with the first, the third and a re-review of the first with nothing;
  - no comparison when the previous set has no AI review, is 35 minutes back, or has another load; a set without a load is compared; the limit follows the threshold;
  - a set filmed with the wrong lift selected is compared with the corrected lift's previous set;
  - the set-end path, and the screen naming the earlier set by its time;
  - the three labels, and no line without a sentence;
  - a version 11 database opens as version 12 through the app's own builder with every row kept;
  - a newer format is not erased: opening fails and the file keeps its rows;
  - the version code is at least the database version;
  - an opt-in dry run on a copy of a real database (below).
- **`GeminiContractIntegrationTest`**: the request body describes the previous set exactly once, or says there is none.
- **`SavedSetEvalTest`** (3 new tests): the rule held to the lifter's answer on recording times, the time zone and the stored variation, and the runner's baseline, regression and missing-manifest message.
- **The new tests fail without the change.** Checked by breaking the code on purpose and restoring it:
  - time limit removed and the section written twice: 7 of 22 core tests fail (`PreviousSetRuleTest` 5, `SavedSetEvalTest` 2);
  - ungrounded sentence kept on both review paths, destructive fallback restored, comparison line hidden, section written twice: 6 of 22 app tests fail (`SetToSetComparisonRobolectricTest` 5, `GeminiContractIntegrationTest` 1);
  - link not stored on either path: 4 of 10 fail.

## Gate results (Section 15.2)
| Gate | Result |
|---|---|
| `:core:test` | PASS, 280/280 |
| `:core:jacocoTestCoverageVerification` | PASS. LINE 94.00% (14213/15121, threshold 90%), INSTRUCTION 90.47%, BRANCH 71.16%, METHOD 82.52%. Touched files: `PreviousSetRule.kt` 100%, `Thresholds.kt` 99.2%, `SavedSetEval.kt` 95.5%, `GeminiContract.kt` 95.3% |
| `:core:evalSavedSets` (dataset v5) | PASS, 0 regressions. Previous set picked 3/3. Unchanged from `M_PLT4`: rep count 42/51 right (39 measured, 3 count-only), 9 wrong, 2 not scored; bench variation 13/15; stored AI rep count 27/31; stored AI lift 13/13; wrong lift selected 1/1; comparison with earlier sets 1/1 |
| `:app:testDebugUnitTest` | PASS, 146/146, three runs in a row of about 80 s each. A run before them stalled; see Known gaps |
| `:app:assembleDebug` | PASS (262.7 MB debug APK, version code 12) |
| `:app:verify16KbAlignment` | PASS, all 7 `arm64-v8a` libraries `p_align = 0x4000`, stored uncompressed |
| `:app:checkNoAgplDependencies` | PASS |
| `:app:checkNoRealMediaInRepo` | PASS |
| Dry run of the upgrade on a copy of the phone's database | PASS. Version 11 to 12, integrity ok, every row count unchanged (104 sets, 549 reps, 1062 faults, 350 cue logs, 246 reviews, 365 snippets, 110 sessions), stored review text byte-identical, no review names a compared set. The copy was made; the backup file itself was not opened (same checksum before and after) |
| On the Pixel 9: install and upgrade (2026-12-11, 10:07 PM) | PASS. Version 12, every row kept, the old review shows its comparison. Details below |

No API request was made for this milestone; spend $0.

## On the Pixel 9
Installed on 2026-12-11 at 10:07 PM over the `M_PLT4` build, after the commit. The phone had dropped off wireless debugging between 7:42 PM and 8:17 PM and was reachable again at 10:05 PM.

- **Backup first.** The three database files and the settings file were copied together and the copy verified: version 11, integrity ok, 104 sets, 549 reps, 1062 faults, 350 cue logs, 246 reviews, 365 snippets, 110 sessions. It was byte-identical to the copy taken at 7:42 PM, on which the dry run had been made.
- **The upgrade.** `adb install -r` (version code 1 to 12), then the app was started. The database on the phone is now version 12 and passes the integrity check.
- **Nothing was lost.** Every table was compared with the backup, row by row. Twelve of the thirteen tables are identical; `coach_reports` is identical in its old columns and has the new column, empty on all 246 reviews. No review names a compared set.
- **Four sets changed, and not because of the upgrade.** The Nov 27 sets (two bench press, two overhead press) lost their stored video. The app deletes a set's video 14 days after it was recorded (PRD Section 12, `rawVideoRetentionDays`) and checks this every time it starts; those four had turned 14 days old about an hour earlier. Their reps, landmark files, rep clips and reviews are still there, and copies of the four videos are on the development Mac. The Nov 28 videos would have been next, from 7:50 PM on Dec 12; at the owner's request auto-delete was switched to Keep Forever on the phone at 10:33 PM, so no further videos are removed.
- **No AI request was made.** The settings file, which holds the usage ledger, is byte-identical before and after.
- **The review screen.** The Nov 28 8:18 PM deadlift shows, under the Coach Summary, "Compared with earlier sets" and "Clear improvement: early hip rise dropped from a recurring issue to just a minor blip on rep 2, and your arms stayed straight throughout."
- **No crash was logged.**
- **Not exercised on the phone:** a new AI review. The new request, the stored link and the "Compared with your <time> set" label have only run on the development Mac; see Not run for what the first real reviews should show.
- The backups and the screenshot are in the session scratch folder (`db_backup_pre_s2s1_20261211_2206`, `live_pixel_check/dec11_s2s1`), outside the repository.

## Not run
- **`:app:connectedDebugAndroidTest`** — not run on the owner's Pixel 9 (it would replace the live app data). Manual steps: start an emulator, run `./gradlew :app:connectedDebugAndroidTest`.
- **Live Gemini smoke test** — not run: there is no API key on the development Mac. The request text changed, so the first real review on the phone is the check. Manual steps: set `FORMCOACH_GEMINI_API_KEY` and run the manually triggered smoke test in `GeminiContractIntegrationTest`; it costs a few cents. What to look at after the next workout: the first set of a lift shows no comparison line; the second set of the same lift, with the same load and within 30 minutes, shows "Compared with your <time> set" and a sentence about that set.

## Known gaps
- **On the phone, only the upgrade and an old review were checked.** No AI review has been made with this build yet.
- **One run of the app tests stalled.** While the Mac was under heavy load from another job (load average about 38), a full run of `:app:testDebugUnitTest` stopped making progress for 25 minutes inside `BenchBugsUiAndHistoryRobolectricTest` (a review-screen test that passes on its own and is not new). The test process did not answer a thread-dump request, so the cause is not known. The same run also had one real failure, the migration-list pin in `AskAiRobolectricTest`, which was then updated. Three full runs on the idle Mac afterwards passed, 146/146. Whether the stall can happen without the load was not established.
- **Whether the comparison is right is not measured.** The eval checks which set is picked and, on one set, that a comparison is present. Judging the sentence needs the owner's fault labels (plan of record step 1, not started).
- **The model's behaviour with the new request is untested** (see Not run). The fake client returns whatever sentence it is told to; a real model could still write a comparison that leans on the summary rather than the issues, or ignore the instruction to leave it empty. The second case is handled: the sentence is dropped.
- **Older builds still erase a newer database** if one is forced over this build (`adb install -r -d`). The version code makes Android refuse a plain install.
- **A build from this one on that meets a still newer database does not start**: opening the database fails with Room's error and there is no screen explaining it. The data stays. This only happens after a forced downgrade.
- **A previous set without an AI review gives no comparison** (rules-only sets, upload policy "never", a failed review).
- **Sets on either side of midnight are different days**, so the first set after midnight has no previous set.
- **Loads in different units are different loads**; they are not converted.
- **"The same day" uses the phone's time zone at the time of the review**, not where the set was recorded.
- **The stored link is not recomputed.** If a set's lift is corrected or a set is deleted after a later set was reviewed, that later review keeps the comparison it was made with. A deleted set is shown as "the set before this one".
- **Reviews from before this build** keep their old comparison (against up to three earlier reviews of the lift from any day) under "Compared with earlier sets".
- **The eval's rule check has no loads** (they are not in the dataset) and only sees sets that are in the dataset; the load condition is covered by unit tests.
- **Differences the phone measures itself** (bar speed, which checks fired) are not part of the comparison. The bar-speed check of the same day found the stored speeds of body-tracked sets unreliable, which would have to be dealt with first.

## PRD Section 19 items encountered
- **Evaluation corpus.** Fault labels are still at 0, so neither the reviews nor the new comparison can be scored for correctness.
