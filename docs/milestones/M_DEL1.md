# Milestone M_DEL1 — A Deleted Set Stays Deleted

**Date:** 2026-12-15  
**Requirements implemented:** `REC-6`, `REC-2`, `REC-3`, `GEM-8`  
**Owner approval:** Plan approved on 2026-12-15 (`dec14_followup_and_plans.md`, section 4.1), after the owner's Dec 14 11:40 PM press set, deleted from History, came back by itself as a new set and was sent to the AI review a second time.

---

## 1. What was built

- **Delete removes every file stored for the set (`REC-6`):**
  - `app/src/main/java/com/example/formcoach/data/StorageRetentionManager.kt` (`deleteSetWithStoredFiles`, `storedFilesOf`): deleting a set deletes its trimmed clip, the copy made for upload, its tracking file, the untrimmed recording kept beside the clip for 24 hours, and the snippet clips of every review of the set. Before, Delete left the untrimmed recording on disk and removed only the snippet clips of the latest review.
  - `app/src/main/java/com/example/formcoach/data/db/FormCoachDao.kt` (`getSnippetFileUrisForSet`, `getSnippetFileUrisOfOtherSets`): the snippet clips of all reviews of a set, and those of every other set.
  - `app/src/main/java/com/example/formcoach/ui/FormCoachViewModel.kt` (`FormCoachController.deleteSet`, History's Delete): calls `deleteSetWithStoredFiles`.
- **A deleted set is not imported again and not reviewed again (`REC-2`, `REC-3`, `GEM-8`):**
  - The import of recordings that have no set (`FormCoachController.recoverOrphanedLiveSetVideosLocked`, run at launch and on every return to Home or History) took the left-over untrimmed recording for a set that had never been saved, imported it as a new set and sent it to the AI review. On the owner's phone: first review `$0.1531` at 11:40:53 PM, second review `$0.1555` at 11:44:18 PM.
  - With the recording deleted with its set, the import has nothing to find. The files are deleted before the database row. That import reads the sets first and the folder second, so there is no moment at which the recording of a deleted set is on disk without its set. The import itself is unchanged.
- **One addition to the approved plan: a file another set still uses is kept.**
  - The owner's phone holds one recording saved as two sets (the Nov 29 3:06 PM bench, sets 89 and 90: one clip, one tracking file, the same snippet clip names). Deleting either copy would have removed the other's video, before this change and after it. `deleteSetWithStoredFiles` now keeps any file another set also points at, until the last set using it is deleted.
- **`docs/PRD.md`:** `REC-6` states the rule.

---

## 2. Verification & tests

- **New tests (`DeleteSetRobolectricTest`, 5 tests):**
  1. The owner's case, end to end: a live set saved by the controller (clip, tracking file, untrimmed recording kept, one AI review), History's Delete, then the import of unsaved recordings. A second recording that really was never saved is planted beside it, so the test knows the import ran. Only that recording becomes a set and only it is sent to the AI review; no file of the deleted set is left.
  2. The snippet clips of every review of the set and the copy made for upload are deleted; an unrelated set keeps its clip and snippet.
  3. One recording saved as two sets: deleting one copy keeps the clip, tracking file, snippet clip and untrimmed recording, and the import makes no third set from the kept recording; deleting the last copy removes them all.
  4. Every file is deleted while the set's row is still in the database, each file once.
  5. A set whose video retention had already cleared, and a set that does not exist: nothing else is touched.
- **Mutation check:** `13/13` deliberate breaks caught (`scratch/m_del1/mutation_summary.txt`), each by a failing test, none by a compile error. `M01` puts History's Delete back as it was before the fix: tests 1, 2 and 3 fail, so test 1 reproduces the owner's bug. The others: untrimmed recording left behind; only the latest review's snippet clips; no guard for shared files; guard forgetting other sets' snippet clips; guard forgetting other sets' clip and recording; row deleted before the files; row never deleted; clip, tracking file or upload copy not deleted; the other-sets query returning the set's own clips; a shared snippet clip deleted twice.

---

## 3. Section 15.2 gate results

All eight gates run together with `--rerun-tasks` on the source and tests that were committed (`BUILD SUCCESSFUL in 3m 6s`, 61 tasks executed). The documents were written after the run.

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 302/302 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.03% (14,358/15,270), INSTRUCTION 90.52% (102,693/113,453), BRANCH 71.28%, METHOD 82.86%, CLASS 98.61% |
| `:core:evalSavedSets` | PASS | No regressions against the baseline (rep count 42/51; AI rep count 27/31; AI lift 13/13; previous set 3/3) |
| `:app:testDebugUnitTest` | PASS | 187/187 passed (0 failures, 0 skipped); 182 before, 5 new |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,816,717 bytes (250.6 MiB), SHA-256 `edcdfdc75ad2ad60…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, aligned at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

No code in `:core` changed; the core numbers are those of `166ba8d`.

---

## 4. Pixel 9 install (2026-12-15, 6:09 PM) & Not run

- The phone's database, settings and file list were copied off first (`scratch/m_del1/phone_before/`: 124 sets, 266 reviews, integrity check ok, no recording without a set).
- Installed the gated debug APK of `36c1228` (262,816,717 bytes, SHA-256 `edcdfdc75ad2ad60…`) on the Pixel 9 (`4B080DLAQ001CS`) with `adb install --no-streaming -r` (`Success`, `lastUpdateTime=2026-12-15 18:09:23`).
- The returned copy of the Dec 14 11:40 PM press (set 129) was still in History after that install: the phone had locked before the install finished.
- **Done on 2026-12-15 at 10:33 PM, phone unlocked.** The 11:40 PM press was deleted with History's Delete (copy before: `scratch/m_live1/phone_before_live/`, 124 sets; after: `scratch/m_live1/phone_after_delete/`, 123 sets). Its six files (`live_set_1797320405965_overhead_press*`) are gone from `files/sets/`, and no rep, cue or review row of set 129 is left. The app was then stopped and the build of `1e4c871` installed (10:36 PM). The set did not come back at the launch after that install, nor one minute later (the import of unsaved recordings runs at every launch). Not checked: going to Home and back to History with the old build still installed.
- At its next start the app will also remove the untrimmed recordings of the eight Dec 13 sets, which are past their 24 hours (`REC-6`, unchanged behaviour; copies are on the Mac).
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 5. Known gaps & Section 19 items encountered

- **Deleting a set whose AI review is still running** is not handled here; the review then finishes for a set that no longer exists. Not tested.
- **The same hole had two more ways in, both closed by `M_DEL1B` (`docs/milestones/M_DEL1B.md`).** Both were reproduced on this commit in throwaway tests. Each ends with the recording imported as a second set and sent to the AI review again:
  - **"Delete Video from Phone"** on the set review, used on a set whose untrimmed recording is still on disk (a set recorded in the last 24 hours). The button deletes the trimmed clip and leaves the untrimmed recording, so the video the lifter asked to delete stays on the phone and comes back as a new set.
  - **The retention sweep**, when it removes a set's clip while its untrimmed recording is still on disk (the app not opened between 24 hours and the retention time after a set). The owner's phone keeps videos forever, so this does not arise there.
- **Related, found by reading the code, also closed by `M_DEL1B`:** the copy made for upload (`<clip>_upload_proxy.mp4`, written for clips over 90 s or with the low-bitrate upload setting) matches the import's rule for a recording with no set. None of the owner's 124 sets has such a copy.
- **How the Nov 29 3:06 PM bench came to be saved twice** was not looked into.
- The second review of the Dec 14 press (`$0.1555`) was really paid and stays in the usage total.
- No Section 19 experimental items were modified in this milestone.
