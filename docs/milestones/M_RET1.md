# Milestone M_RET1 — Cold-Start Persisted Settings Fix (Retention & Queued Uploads)

**Date:** 2026-12-13  
**Requirements implemented:** PRD Section 12 (Retention), `REC-6`, `NFR-5`, `PRIV-1`, `GEM-1`  
**Owner approval:** Approved on 2026-12-12 after the post-`M_PRICE1`/`M_COST1` DB diff caught `StorageRetentionManager` deleting >14-day-old Nov 28 clips despite persisted `rawVideoRetentionDays = 0` ("Keep forever").

---

## 1. What was built

- **Cold-start retention race fix (Section 12 Retention, `REC-6`, `NFR-5`):**
  - `app/src/main/java/com/example/formcoach/ui/FormCoachViewModel.kt` (`FormCoachController.init`): awaits `settingsRepository.getAppSettings()` and `settingsRepository.getThresholds()` before calling `StorageRetentionManager.enforceRetentionAndEvaluateStorage(...)`. Previously, `init`'s `Dispatchers.IO` block read `appSettingsState.value` and `thresholdsState.value` immediately—before `StateFlow.stateIn` delivered DataStore's persisted values—so cold starts executed with the defaults (`rawVideoRetentionDays = 14`, `retainUntrimmedRecordingHours = 24`, `nfr5MinFreeStorageGb = 2.0`).
- **Cold-start queued-upload policy fix (`PRIV-1`, `GEM-1`):**
  - `app/src/main/java/com/example/formcoach/ui/FormCoachViewModel.kt` (`FormCoachController.drainQueuedSetsIfEligible`): awaits `settingsRepository.getAppSettings()` instead of reading `appSettingsState.value`, ensuring startup network callbacks honor persisted `UploadPolicy` (e.g. `ASK_EVERY_TIME` / `NEVER`) rather than defaulting to `WIFI_ONLY`.
- **Off-main-thread DataStore collection (`SettingsRepository`):**
  - `app/src/main/java/com/example/formcoach/data/settings/SettingsRepository.kt`: added `.flowOn(Dispatchers.IO)` to `dataStore.data` in `appSettingsFlow`, `thresholdsFlow`, `usageSummaryFlow`, and `usageLedgerFlow`. Previously, collecting `dataStore.data` from `stateIn(viewModelScope, ...)` allowed `DataStoreImpl.RunOnce` to bind initialization completion onto `Dispatchers.Main.immediate`, which also deadlocked Robolectric `runBlocking` tests (`LivePipelineAndThermalTest`, `RobustnessAndStorageTest`) when a cold start overlapped with `getAppSettings()`.

---

## 2. Verification & tests

- **New unit/integration tests (`StartupSettingsRaceRobolectricTest`, 4 tests):**
  - All 4 tests failed on the unfixed code (reproducing every race deterministically on a fresh disk-backed DataStore with an un-pumped Main scope) and pass with the fix:
    1. `rawVideoRetentionDays = 0` ("Keep forever") + custom 30-day `REC-6` untrimmed window preserves 15-day-old trimmed & untrimmed videos.
    2. Persisted `rawVideoRetentionDays = 30` keeps a 20-day-old video and deletes a 35-day-old video.
    3. Persisted `nfr5MinFreeStorageGb = 1_000_000.0` triggers `isLowStorageWarning = true` on cold start.
    4. Persisted `UploadPolicy.ASK_EVERY_TIME` prevents `drainQueuedSetsIfEligible()` from uploading a queued set on Wi-Fi before `appSettingsState` emits.
- **Mutation check:** `3/3` deliberate regressions (`M1` retention reads `appSettingsState.value`, `M2` retention reads `thresholdsState.value`, `M3` drain reads `appSettingsState.value`) independently caught (`rc=1`).

---

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 297/297 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.02% (14,300/15,209), INSTRUCTION 90.49% (102,263/113,005), BRANCH 71.18%, METHOD 82.79%, CLASS 98.61% |
| `:core:evalSavedSets` | PASS | 0 regressions against baseline (dataset v5; 3/3 previous set; 27/31 AI rep count; 13/13 AI lift) |
| `:app:testDebugUnitTest` | PASS | 182/182 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,816,717 bytes (250.6 MiB), SHA-256 `663855069b69b1b5…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

---

## 4. Pixel 9 install & Nov 28 video recovery (2026-12-13, 00:14 PST) & Not run

- Installed gated debug APK of commit `7926709` (`262,816,717` bytes, SHA-256 `663855069b69b1b5…`) onto Pixel 9 (`4B080DLAQ001CS`) via `adb install --no-streaming -r` (`Success`).
- Force-stopped the app, backed up the quiescent DB (`scratch/m_ret1/phone_before_restore/`), restored all **8** Nov 28 videos that had been cleared by the pre-fix cold-start race during the Dec 12 workout (`sets 78..85`: `live_set_1795924200890_deadlift_trimmed.mp4` through `live_set_1795930374916_back_squat_trimmed.mp4`) from verified Mac backups (`scratch/eval_dataset/nov28_new/videos/set_78..85.mp4`), verified every restored file size on the device, updated only `sets.video_uri` on rows `78..85` (table-by-table diff across all 15 tables confirmed 0 other changes; `PRAGMA integrity_check = ok`, WAL checkpointed), and verified the pushed `formcoach.db` byte-for-byte (`SHA-256 f9c78fb36f9ef129…`, exact match).
- Left the app stopped because the phone screen was locked (`mDreamingLockscreen=true`); the owner's next launch runs `M_RET1` directly and keeps all 8 restored videos + all newer sets intact.
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 5. Known gaps & Section 19 items encountered

- Other user-triggered `FormCoachController` actions (e.g. starting a live set, saving notes, or pressing Ask AI after UI interaction) continue to read `appSettingsState.value` / `thresholdsState.value`, which are already populated once the user interacts with the UI.
- No Section 19 experimental items were modified in this milestone.
