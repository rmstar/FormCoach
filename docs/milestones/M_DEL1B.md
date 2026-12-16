# Milestone M_DEL1B — Deleting Only the Video Also Deletes the Untrimmed Recording

**Date:** 2026-12-15  
**Requirements implemented:** PRD Section 12 (Retention), `REC-6`, `REC-2`, `GEM-8`  
**Owner approval:** Approved on 2026-12-15, after two more ways into the hole closed by `M_DEL1` were reproduced in tests (recorded in `docs/milestones/M_DEL1.md`).

---

## 1. What was built

- **"Delete Video from Phone" and the retention sweep delete the video in every copy (`REC-6`, Section 12):**
  - `app/src/main/java/com/example/formcoach/data/StorageRetentionManager.kt` (`deleteSetVideoKeepMetrics`, `videoFilesOf`): the stored clip, the copy made for upload and the untrimmed recording kept beside the clip are deleted, the files before the set's row is cleared. The tracking file, the snippet clips, the numbers and the reviews stay, as before. A file another set also uses is kept.
  - `FormCoachController.deleteCurrentSetVideoKeepMetrics` ("Delete Video from Phone") and the retention sweep (`enforceRetentionAndEvaluateStorage`) both call it.
  - Before, both deleted the clip and left the untrimmed recording. The video the lifter had asked to delete stayed on the phone. Once the set no longer pointed at its clip, the recording had no set, and the import of unsaved recordings saved it as a second set and sent it to the AI review again (`REC-2`, `GEM-8`).
- **The import never takes a set's own files for a recording (`REC-2`):**
  - `StorageRetentionManager.isRecordingWithNoSet` is now the import's rule, used by `FormCoachController.recoverOrphanedLiveSetVideosLocked`. A trimmed clip, a snippet clip and a copy made for upload (`VideoProcessor.UPLOAD_PROXY_SUFFIX`) are never recordings.
  - Before, a copy made for upload matched the rule and was imported as a set (test 3 fails with the old rule). Such a copy is written for clips over 90 s and with the high-quality recording preset. None of the owner's 124 sets has one, so this was not seen on the phone.
- **Kept from the old code:** a set saved by an older install points at the recording itself and has a trimmed clip beside it. Deleting its video still deletes both (`trimmedClipBesideRecording`).
- **`docs/PRD.md`:** `REC-6` and the Section 12 retention line state the rule.

---

## 2. Verification & tests

- **New tests (`DeleteSetRobolectricTest`, 5 new, 10 in all):**
  1. "Delete Video from Phone" on a live set just saved by the controller: the clip and the untrimmed recording are gone, the tracking file and the reps stay, the open review shows the video as deleted. The import, run with a really unsaved recording planted beside it, saves only that one and sends only it to the AI review.
  2. The retention sweep with three sets: 20 days old (clip and untrimmed recording deleted, snippet and tracking file kept), 2 days old (clip kept, recording removed by the 24-hour rule), 2 hours old (both kept). The import then saves nothing a second time.
  3. A copy made for upload, with its set and without, is not imported. The rule is also checked file by file: unsaved recording, saved recording, trimmed clip, snippet clips, upload copy, placeholder size on both sides of the limit, tracking file, a name that is not a live recording.
  4. Deleting only the video: every file is deleted while the set's row still points at the video; a file two sets share is kept until the second set's video is deleted; a set that is not there and a set with no video are no-ops.
  5. A set whose stored video is the recording itself loses the trimmed clip beside it and its upload copy.
- **Mutation check:** `28/28` deliberate breaks caught (`scratch/m_del1b/mutation_summary.txt`), each by a failing test, none by a compile error. 13 are the breaks of `M_DEL1`, run again because its code was reshaped. 15 are new. `B01` puts "Delete Video from Phone" back as it was: only test 1 fails. `B02` puts the sweep back as it was: only test 2 fails. `B03` lets an upload copy count as a recording: only test 3 fails.
- **A flaky test, found by the mutation check and fixed before the count above.** Test 1 first opened the set with `openSetReviewFast` and then deleted the video. The review's loader was still running and wrote the set, as it was before the delete, back into the review state; the test then waited for a state that never came. It failed under three breaks that had nothing to do with it. The test now deletes from the review a new set opens with, which is fully loaded. Three runs in a row passed before the mutation check was run again. The app has the same race; see section 5.

---

## 3. Section 15.2 gate results

All eight gates run together with `--rerun-tasks` on the source and tests that were committed (`BUILD SUCCESSFUL in 2m 20s`, 61 tasks executed). The documents were written after the run.

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 302/302 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.03% (14,358/15,270), INSTRUCTION 90.52% (102,693/113,453), BRANCH 71.28%, METHOD 82.86%, CLASS 98.61% |
| `:core:evalSavedSets` | PASS | No regressions against the baseline (rep count 42/51; AI rep count 27/31; AI lift 13/13; previous set 3/3) |
| `:app:testDebugUnitTest` | PASS | 192/192 passed (0 failures, 0 skipped); 187 before, 5 new |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,833,101 bytes (250.7 MiB), SHA-256 `0aef5f4c6e282a57…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, aligned at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

No code in `:core` changed; the core numbers are those of `166ba8d`.

---

## 4. Not run

- **On the Pixel 9.** Not installed. The phone carries the `M_DEL1` build (`36c1228`). Steps once the owner says the phone is free:
  1. Copy the database and settings off the phone.
  2. `adb install --no-streaming -r app/build/outputs/apk/debug/app-debug.apk`.
  3. Launch the app and check that no set and no usage entry are added.
  4. On a set recorded in the last 24 hours that the owner is willing to lose the video of: "Delete Video from Phone", then check that `files/sets/` holds neither its clip nor its untrimmed recording, and that no second set appears after going to Home and back and after a relaunch. Skipped if the owner has no such set.
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 5. Known gaps & Section 19 items encountered

- **"Delete Video from Phone" pressed while the review is still loading** can leave the screen showing the video as present. The loader writes the set as it read it before the delete over the refreshed state. The files and the database are right; only the screen is stale until the set is opened again. Found through the flaky test of section 2; not fixed.
- **A recording that already has no set is still imported.** That is the import's purpose, and it cannot tell a recording whose set was lost from one left by a bug. `M_DEL1` and `M_DEL1B` stop the app from leaving such recordings behind; they do not clean up any left by an older build. The owner's phone had none on 2026-12-15 (checked on a copy of its file list and database).
- **Deleting a set whose AI review is still running** is still not handled (see `M_DEL1`).
- No Section 19 experimental items were modified in this milestone.
