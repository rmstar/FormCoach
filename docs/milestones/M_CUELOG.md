# Milestone `M_CUELOG` — Voice Cues shown only when a cue was actually spoken

Date: 2026-11-28
Requirements: `CUE-10`, `UI-REVIEW`, `CUE-7`
Owner approval: 2026-11-28 (plan including the database migration v10 to v11)

## Why
Every set in workout history showed a "Voice Cues" button listing per-rep cues marked "Spoken aloud", although the lifter never heard them. Two causes were found:

1. `OfflinePosePass.processRecordedSet` fabricated cue logs after the set whenever the live session supplied none. It ran a `CueArbiter` with hard-coded green framing, a detected pause, 30 fps and valid landmarks (bypassing every `CUE-7` gate) and stored the result with `delivered = true`.
2. `delivered` only ever meant "the arbiter decided to speak". Nothing recorded whether audio playback started. For example, "Ready." is logged as delivered during recording on the live camera path, where the app deliberately does not play it.

## What was built
- **`CUE-10` / `CUE-7` — no simulated cue logs.** `OfflinePosePass` stores only the cue logs handed over by the live session. A set processed without a live session (orphan import, repair, upload) stores none.
- **`CUE-10` — real playback is recorded.**
  - `CueLatencySample.audioStarted`: true when a SoundPool stream started or the TTS engine accepted the utterance, and neither the cue volume nor the device volume was zero.
  - `LiveCoachingSession.markUtteranceSpoken(utterance)`: called by the UI only when `audioStarted` is true. `buildCompletedSetSummary` marks the matching cue log (same event id and frame timestamp, `delivered = true`) as `spoken`.
  - `CueLogEntry.spoken` (core) and `CueLogEntity.spoken` (Room). `faults.cue_spoken` / `cue_text` now follow `spoken`.
- **Database v11.** `MIGRATION_10_11` adds `cue_logs.spoken INTEGER NOT NULL DEFAULT 0`, idempotent, registered in `ALL_MIGRATIONS`. Existing rows become "not spoken" because old data cannot separate real playback from simulated cues.
- **`UI-REVIEW`.** The Voice Cues button (with a count of spoken cues), its dialog and the per-rep "Coach cue" line appear only for cue logs with `spoken = true`. In developer mode the dialog lists every logged cue with its real status ("Spoken aloud" / "Not spoken").
- **Docs.** `docs/PRD.md` `CUE-10`, the Set review row (`UI-REVIEW`) and the `CueLog` data model were amended. `docs/milestones/M_PLT3.md` and `docs/TRACEABILITY.md` now state that the 55–164 ms plate-detection latency was measured on the development Mac, not on the Pixel 9.

## Gate results (Section 15.2)
| Gate | Result |
|---|---|
| `:core:test` | PASS, 254/254 |
| `:core:jacocoTestCoverageVerification` | PASS. LINE 93.86% (13903/14812, threshold 90%), INSTRUCTION 90.26%, BRANCH 70.44%, METHOD 81.89% |
| `:core:evalSavedSets` | PASS, 0 regressions (rep count 39/47, bench variation 13/15, stored AI rep count 23/27) |
| `:app:testDebugUnitTest` | PASS, 131/131 |
| `:app:assembleDebug` | PASS (265.3 MB debug APK) |
| `:app:verify16KbAlignment` | PASS, all 7 `arm64-v8a` libraries `p_align = 0x4000`, stored uncompressed |
| `:app:checkNoAgplDependencies` | PASS |
| `:app:checkNoRealMediaInRepo` | PASS |

No Gemini request, sampling rate, pose fps or pipeline timing changed in this milestone, so there are no new token, latency or fps figures.

### Checks beyond the gates
- **Migration test is real.** With `MIGRATION_10_11` temporarily unregistered, `VoiceCuesSpokenRobolectricTest` failed with Room's "A migration from 10 to 11 was required but not found". The test opens the file without a destructive fallback.
- **Dry run on real data.** The migration statement was applied to a copy of the phone's database: 257 cue logs kept, 0 spoken.
- **Pixel 9 after install.** `user_version` 10 to 11, integrity check ok, row counts unchanged (71 sets, 387 reps, 809 faults, 257 cue logs, 207 reports), 0 cue logs spoken. The Nov 27 9:19 PM overhead press set (4 cue rows previously shown as "Spoken aloud") shows no Voice Cues button and no "Coach cue" line under Details.
- **Backup.** The pre-install database is saved outside the repo in the session scratch folder `db_backup_pre_v11_20261128_1530`.

## Not run
- **`:app:connectedDebugAndroidTest`** — not run on the owner's Pixel 9 (it would replace the live app data). `FormCoachEmulatorEndToEndTest` was updated to tap the Voice Cues button only when it exists. Manual steps: start an emulator, run `./gradlew :app:connectedDebugAndroidTest`.
- **A real spoken cue on the phone.** `AndroidCueAudioEngine`'s `audioStarted` logic (SoundPool, TTS, device volume) is not covered by unit tests, because under Robolectric the engine returns a stub sample. Manual steps: record a set with voice on and the media volume up; if a form cue is heard, the set's Details tab must show "Voice Cues (n)" listing it. Repeat with the media volume at zero; the button must not appear.

## Known gaps
- **Old history.** Sets recorded before this build show no Voice Cues even where "Ready." or "Set." was genuinely spoken; the old rows are kept in the database with `spoken = 0`.
- **"Spoken" is not "heard".** `audioStarted` confirms playback began at a non-zero volume. It cannot detect, for example, Bluetooth headphones that are not being worn.
- **Downgrade wipes history.** The database builder still uses `fallbackToDestructiveMigration(dropAllTables = true)` (unchanged). Installing a build older than v11 over this one would drop all tables.
- **One test-suite hang.** The first full `:app:testDebugUnitTest` run of this milestone hung with the test worker idle while `CountOnlyBenchRobolectricTest` was running. It did not reproduce when that class was run on its own or in the second (final) full run, and no thread dump could be captured. That class documents a known main-looper race in its own setup; the cause of this hang is not established.
- **Rep counting aloud** (`SEG-6`) has no cue log entry, so it never appears under Voice Cues.

## PRD Section 19 items encountered
- **Evaluation corpus.** The phone has 0 ground-truth rep labels, 0 per-issue thumbs and 0 evaluation ratings, so no fault-level accuracy can be measured for MediaPipe, the plate model or Gemini. The replay study of live cue candidates is parked until labels exist (owner decision 2026-11-28).
