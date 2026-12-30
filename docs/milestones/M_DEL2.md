# Milestone `M_DEL2` — Prevent Duplicate Sets from Orphan-Recovery Race

**Date:** 2026-12-30  
**Owner approval:** Approved in conversation ("proceed with implementation" after plain-English summary; duplicate DB cleanup authorized separately and completed prior to commit).  
**Requirements:** `REC-2`, `REC-3`, `REC-6`, `GEM-8`, `NFR-8`.  
**ADR impact:** None — preserves existing architecture (concurrency bug fix preserving the `REC-2`/`REC-6` single-import invariant; no Room schema or migration change).

## 1. Evidence & what was built

Investigating the Dec 29, 2026 duplicate `set 175` (same `created_at` and file paths as `set 173`, `21:46:35`) and Nov 29 duplicate `set 90` (same as `set 89`, `15:06:16`) showed a timing race between live set saving and orphan-recording recovery:

- When a live set ended, `FramingAndActiveSetScreen` closed the camera (`LiveCaptureState.cameraStopped()`) and called `FormCoachController.startBackgroundLiveSetAnalysis`. While `beforeAnalyze` awaited CameraX MP4 finalization and `OfflinePosePass.processRecordedSet` wrote `_landmarks.json`, trimmed `_trimmed.mp4`, ran pose/localization, and evaluated rules, no `sets` row existed yet (`dao.insertSet` is at step 7 of `OfflinePosePass.processRecordedSet`).
- Revisiting Home or History during that window triggered `recoverOrphanedLiveSetVideosAsync()`, which did not share a lock or claim set with `startBackgroundLiveSetAnalysis`. It saw `live_set_<ts>_<lift>.mp4` on disk without a DB row, ran a second `OfflinePosePass`, overwrote the trimmed/landmark files, saved a duplicate row without load/RPE/cue logs, and billed Gemini a second time (`$0.0643` extra on `set 175`).

*(Before implementing `M_DEL2`, the two existing duplicate rows `set 90` and `set 175` were removed from the owner's Pixel 9 against a force-stopped backup with `PRAGMA foreign_keys = ON`, `foreign_key_check = []`, `integrity_check = ok`, 16/16 post-launch table parity, and all 6 shared video/landmark/snippet files verified byte-identical. Also confirmed `StorageRetentionManager.deleteUnlessUsedByAnotherSet` from `M_DEL1` already preserves shared files when deleting a duplicate.)*

**Code & doc changes:**

- **`app/.../pipeline/PoseModelBuffers.kt` (`REC-2`, `REC-6`, `NFR-8`):**
  - Added process-wide, reference-counted `LiveRecordingClaims` alongside `LiveCaptureState`, exposing synchronous non-blocking `tryClaim(recordingName)`, `isClaimed(recordingName)`, `release(recordingName)`, and suspending `withClaim(recordingName) { ... }` (backed by per-key `Mutex` entries cleaned up once `refs == 0 && !isLocked`, with zero memory growth and zero disk state so crashed saves remain recoverable).
- **`app/.../ui/FormCoachViewModel.kt` (`REC-2`, `REC-3`, `REC-6`, `GEM-8`, `NFR-8`):**
  - `startBackgroundLiveSetAnalysis`: returns early when `scope.coroutineContext[Job]?.isActive == false`; otherwise acquires `LiveRecordingClaims.tryClaim(recordingName)` synchronously *before* `scope.launch` (skipping duplicate launches for the same recording) and releases via `job.invokeOnCompletion` so completed, failed, cancelled, or crashed saves always release the claim. Does not acquire `repairHistoryMutex`, so live saves never block behind unrelated history repair or backup/restore.
  - `executeSetAnalysisFromFrames` and `executeSetAnalysisFromLiveSummary`: wrap execution with `tryClaim` / `finally { release }`.
  - `recoverOrphanedLiveSetVideosLocked` (opened to `internal` for concurrency testing): filters out `LiveRecordingClaims.isClaimed` recordings, atomically calls `tryClaim(orphanName)` after `awaitCameraIdle()` (releasing in `finally`), and re-checks both DB ownership (`videoUri` via `recordingNameOf` and `landmarkFileUri` via `recordingNameOfLandmark`) and file existence (`isRecordingWithNoSet`) while holding the claim.
- **`app/.../data/StorageRetentionManager.kt` (`REC-2`, `REC-6`):**
  - Added `recordingNameOfLandmark(storedLandmarkPath)` (strips `_landmarks` suffix).
  - Wrapped `deleteSetWithStoredFiles` and `deleteSetVideoKeepMetrics` in `LiveRecordingClaims.withClaim(...)`, re-reading the `SetEntity` inside the claim while preserving `deleteUnlessUsedByAnotherSet` and files-first/row-last ordering.
- **Docs:** Updated [docs/PRD.md](../PRD.md) (`REC-6`), [docs/TRACEABILITY.md](../TRACEABILITY.md), and added this milestone record.

## 2. Tests added

- **`OrphanRecoveryRaceRobolectricTest.kt` (6 app tests):**
  1. Orphan recovery triggered while `startBackgroundLiveSetAnalysis` is suspended inside `beforeAnalyze` (with a second genuine orphan planted to prove recovery ran) skips the in-flight recording; duplicate `startBackgroundLiveSetAnalysis` is ignored; once released, exactly 1 set row and 1 Gemini call exist, with load (`225.0 lb`) and `SET_END_VOICE` cue log preserved.
  2. Repeated orphan recovery calls while `executeSetAnalysisFromFrames` runs import only 1 set.
  3. Failed `startBackgroundLiveSetAnalysis` releases its claim so a subsequent orphan recovery imports the recording (`REC-2` crash recovery preserved).
  4. Two separate `FormCoachController` instances invoking `recoverOrphanedLiveSetVideosLocked` concurrently import only 1 set and make 1 Gemini call.
  5. `deleteSetWithStoredFiles` waits for an active `LiveRecordingClaims` claim, removes only the duplicate row, preserves the surviving set's shared untrimmed `.mp4`, `_trimmed.mp4`, and `_landmarks.json`, blocks subsequent re-import, and keeps blocking re-import via `recordingNameOfLandmark` even after `videoUri` is cleared.
  6. Calling `startBackgroundLiveSetAnalysis` on an already-cancelled controller scope leaves no dangling claim.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS (`UP-TO-DATE`, `:core` untouched) | 522/522 passed across 70 classes (0 failures, 0 errors, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS (`UP-TO-DATE`, `:core` untouched) | LINE 95.51% (19,522/20,439), INSTRUCTION 91.79%, BRANCH 76.03% (from `7b475ce`) |
| `:app:testDebugUnitTest` | PASS | 299/299 passed across 41 classes (0 failures, 0 errors, 0 skipped; includes 6/6 `OrphanRecoveryRaceRobolectricTest` and existing `DeleteSetRobolectricTest`) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 267,317,634 bytes (254.9 MiB), SHA-256 `6d98966133843b7075341054248be71a90542328a03e17371dc2a6abaa633ad4` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed (`stored=true`) at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:core:evalSavedSets`** — not re-run (`:core` was untouched; last run on `7b475ce` passed 66/71 with 0 regressions). Manual command: `./gradlew :core:evalSavedSets`.
- **`:app:connectedDebugAndroidTest`** — not run (launches `MainActivity` against live DB/DataStore on the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```
- **Pixel 9 install & live smoke verification** — pending owner confirmation to install the new APK.

## 5. Known gaps & Section 19 items encountered

- `LiveRecordingClaims` is in-memory (per Android process). If the Android OS kills the process mid-save after CameraX finalizes the MP4, the claim naturally vanishes and `REC-2` recovery imports the recording on the next launch. Two separate OS processes running FormCoach simultaneously cannot occur on Android's single-process app configuration.
- No unique DB index was added on `sets.created_at` or `sets.video_uri`, so Room stays at schema version `13` (no migration needed).
