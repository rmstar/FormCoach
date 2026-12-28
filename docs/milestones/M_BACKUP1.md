# Milestone `M_BACKUP1` — Settings → Workout data (CSV Export, Portable Backup & Non-Destructive Restore)

**Date:** 2026-12-28  
**Owner approval:** Approved in conversation (`"implementation plan for the Settings flow looks good"` / `"1. Implement M_BACKUP1 now"`).  
**Requirements:** `DATA-1`, `DATA-2`, `DATA-3`; preserves `SEC-1`, `SEC-2`, `PRIV-1`, `REC-4`, `REC-6`, `S2S-4`, `BASE-1`, `VAR-3`, `NFR-5`, `NFR-7`, `NFR-9`, `NFR-10`, `OSS-1`, `OSS-2`.  
**ADR impact:** Added [ADR 20](../adr/0020-user-controlled-workout-export-and-non-destructive-restore.md) (extends [ADR 4](../adr/0004-local-only-v1-storage-and-user-supplied-api-key.md) and [ADR 11](../adr/0011-non-destructive-room-migrations-locked-to-version-code.md); supersedes neither). Zero Room schema changes (`SCHEMA_VERSION = 13`, `versionCode = 13`).

## 1. What was built

- **Pure-Kotlin backup & CSV layer (`core/src/main/kotlin/com/example/formcoach/core/backup/`):**
  - `WorkoutBackupModels.kt` (`DATA-2`, `DATA-3`): versioned `@Serializable` manifest and payload DTOs (`format = "formcoach_workout_backup"`, `version = 1`, `maxSupportedSchemaVersion = 13`) covering all 13 Room entities (`lifter_profiles`, `baselines`, `sessions`, `sets`, `reps`, `faults`, `cue_logs`, `coach_reports`, `snippets`, `feedback`, `ground_truth_rep_labels`, `set_eval_ratings`, `issue_questions`) with nullable archive-relative media references instead of device paths, plus `BackupExportEstimate` and hard decompression caps (`2 MiB` manifest, `64 MiB` `data.json`, `10,000` media entries, `16 MiB` free-space headroom).
  - `WorkoutCsvCodec.kt` (`DATA-1`): UTF-8 BOM, RFC 4180 CRLF quoting, chronological ordering across all workout history (ignoring active UI filters), one row per set with ISO-8601 offset timestamp, `time_zone`, `epoch_ms`, lift/variant display names (preserving unknown raw strings verbatim), confirmation status (`confirmed` / `automatic` / `disputed` / `unknown`), suggested variant, original weight and unit, reps, reported RPE/RIR (RIR blank for warm-ups `≤ 5.0`), available best/mean/last rep mean concentric velocity and fastest-to-last velocity loss (blank on single-rep or unmeasured sets — no phantom `0%`), mean bar-path deviation, plain measurement status and analysis reason, review status, and notes. Neutralizes leading formula triggers (`=`, `+`, `-`, `@`, tab, CR, including after leading spaces) on text cells. Includes companion `parseRows` for round-trip verification.
  - `WorkoutBackupValidator.kt` (`DATA-2`, `DATA-3`, `SEC-1`): strict ZIP entry-path allowlist (`manifest.json`, `data.json`, flat `media/<safe>`), traversal/backslash/drive-letter/NUL/dotfile rejection, SHA-256 helpers, defense-in-depth `redactSecrets` (`AIza…` pattern + optional active key), manifest checks (format, version, schema compatibility, payload size, checksum syntax, media metadata), and full payload checks (manifest count parity, unique positive IDs, every Room foreign-key link, unique `(setId, repNumber)` ground-truth keys, media-kind alignment, and finite numeric fields).
  - `WorkoutRestorePlanner.kt` (`DATA-3`): deterministic non-destructive merge planner matching sets by natural recording identity (`createdAt`, `lift`, `videoDurationMs`, `trimmedStartMs`, `trimmedEndMs`, `recordingFps`) plus semantic content fingerprint across all child records, never assuming incoming integer IDs are free. Handles empty targets, primary-key collisions (inserted under new IDs), repeated restores (zero duplicates, including `queued` normalized to `rules_only`), conflicts (existing profile/set/baseline kept and reported in `skippedItems`), matching session reuse, and media scoping to newly inserted sets only.
- **Android repository, DAO & controller (`:app`):**
  - `app/src/main/java/com/example/formcoach/data/db/FormCoachDao.kt`: added 10 read-only `getAll*()` `suspend` queries covering all remaining tables (zero schema bump).
  - `app/src/main/java/com/example/formcoach/data/WorkoutBackupRepository.kt`: offline streaming CSV export, ZIP archive export (deduplicating media files by canonical path, omitting missing/expired files, upload proxies, and transient untrimmed recordings, using `STORED` for video and `DEFLATED` for JSON, scrubbing `rawJson` and `schemaFailedRawOutput` via `redactSecrets`), pre-commit inspection & staging into private `cacheDir/backup_staging_*` (outside `files/sets/`) with bounded reads, SHA-256/length checks, and free-space enforcement, and transactional `commitRestore` under the controller's `repairHistoryMutex` with explicit ID remapping (`profile`, `session`, `set`, `rep`, `report`, `compared_with_set_id`, `baseline.reference_rep_id`, and `feedback` including legacy `report_id = 0` rows). Moves/copies needed media into `files/sets/restored_*` (never `live_set_` or `set_`), normalizes restored `queued` sets to `rules_only` so no paid Gemini upload auto-triggers, stamps `HISTORY_REPAIR_LOGIC_VERSION` on inserted sets so startup repairs do not overwrite restored metrics, and deletes all staged and newly copied files on any error or cancellation.
  - `app/src/main/java/com/example/formcoach/ui/FormCoachViewModel.kt`: added `workoutDataUiState` and job-tracked export/inspect/restore/cancel/dismiss coordination with off-main-thread `NonCancellable` cleanup of partial SAF documents and discarded staging directories (and cleanup hook in `deleteAllUserData`).
- **Settings → Workout data UI (`:app`):**
  - `app/src/main/java/com/example/formcoach/ui/WorkoutDataSection.kt` & `app/src/main/java/com/example/formcoach/ui/FormCoachApp.kt`: added the **Workout data** card (`Export CSV`, `Create backup`, `Restore backup`, `≥ 48 dp` targets, heading/TalkBack semantics) backed by Android SAF (`CreateDocument` / `OpenDocument`), pre-save CSV privacy dialog, pre-save backup dialog with included counts, **Include available videos and snippets** switch (off by default), live approximate size, and privacy notice, pre-restore preview/confirmation dialog (backup date, set date range, new/duplicate/conflict counts, media summary, warnings, skipped items), in-progress cancellation bar, and dismissible status banner with expandable skipped items.
- **Documentation:**
  - Updated `docs/PRD.md` (Section 11 `Settings` row + Section 12.1 `DATA-1`–`DATA-3`), `docs/adr/0020-user-controlled-workout-export-and-non-destructive-restore.md`, `docs/adr/README.md`, and `docs/TRACEABILITY.md`.

## 2. Tests added

- `core/src/test/kotlin/com/example/formcoach/core/WorkoutBackupAndCsvTest.kt` (4 tests): CSV round-trip (units, confirmation states, unknown variants, single-rep blank loss, warm-up blank RIR, `AI_ESTIMATE` / `NOT_ANALYZED`, UTF-8 BOM, RFC 4180 quoting/newlines, parser errors), formula-injection neutralization, path-safety/manifest/payload/FK/redaction validation, and restore planning (empty DB, shifted-ID duplicates, `queued`→`rules_only` normalization, conflicts, profile/baseline conflicts, ID collisions).
- `app/src/test/java/com/example/formcoach/WorkoutBackupAndRestoreRobolectricTest.kt` (5 tests): 13-table empty-DB restore with & without media (shared-video deduplication, expired media omitted, `compared_with_set_id` & `baseline.reference_rep_id` remapping, `LongitudinalTrendsCalculator` parity, repeated-restore idempotency, API-key & device-path exclusion), populated-DB ID collisions & conflict preservation, invalid/corrupt/traversal/missing-media/low-space archive rejection, transactional rollback & cancellation cleanup (DB + staged + `restored_*` files), and Settings UI confirmation, accessibility (`≥ 48 dp`, descriptions, switch default off), and zero network/Gemini side effects (including explicit `drainQueuedSetsIfEligible()` on Wi-Fi).

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 503/503 passed in 67 classes (0 failures, 0 errors, 0 skipped; +4 new tests) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.74% (18,524/19,349), INSTRUCTION 92.03% (132,861/144,373), BRANCH 76.50% (11,127/14,546), COMPLEXITY 66.56% (6,851/10,293), METHOD 84.50% (3,168/3,749), CLASS 98.40% (368/374); new `core/backup` package LINE 97.07% (861/887), BRANCH 84.63% (567/670) |
| `:app:testDebugUnitTest` | PASS | 271/271 passed in 36 classes (0 failures, 0 errors, 0 skipped; +5 new tests; includes pipeline integration, robustness & `GeminiContractIntegrationTest` golden requests) |
| `:app:lintDebug` | PASS | 0 errors, 0 warnings (`app/build/reports/lint-results-debug.html`) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,408,232 bytes (254.1 MiB), SHA-256 `ddfe9ece1aa00e71…` |
| `:app:assembleRelease` | PASS | `app-release-unsigned.apk` 187,675,009 bytes (179.0 MiB, R8 minified & resource shrunk) |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files outside `synthetic_fixtures` |

## 4. Not run

- **`:core:evalSavedSets` (`DEV-12`)** — not run because `M_BACKUP1` makes no changes to segmentation, rep counting, variant classification, or Gemini models. Manual command (requires external dataset configured via `formcoach.evalDatasetDir` in `local.properties`):
  ```bash
  ./gradlew :core:evalSavedSets
  ```
- **`:app:connectedDebugAndroidTest`** — not run (no separate emulator started; never executed against the owner's personal phone database). Manual command on an emulator:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```
- **`DEV-10` device self-test & physical Pixel hardware checks** — not run (no live capture/pipeline changes and no device install authorized by this milestone). Run from Settings → Developer → Device Self-Test on a test device before manual acceptance.
- **Manual live Gemini smoke test** — not run (no prompt/contract changes and no live API spend authorized; offline-only milestone).
- **Phone installation / live restore on real phone data** — not run (never test restores against the personal phone database without explicit authorization).

## 5. Known gaps & Section 19 items encountered

- No PRD Section 19 evaluation/ML items were encountered.
- Arbitrary CSV import is intentionally out of scope (`DATA-1` CSV is for spreadsheet analysis only; restore requires a `Create backup` archive).
- `Settings → Workout data` currently matches the existing dark Settings card styling and will adopt Editorial Minimal tokens in `M_UX1`.
- Duplicate/conflict matching uses natural recording identity plus a semantic content fingerprint because `sets` has no UUID column (preserving `SCHEMA_VERSION = 13`).
- In `FormCoachViewModel.kt`, `openOutputStream` / `openInputStream` runs in a preceding `withContext(Dispatchers.IO)` block immediately before `.use { }` (reported as 3 info-level `level=None` `Recycle` notes in SARIF, 0 errors/warnings); can be folded into a single `withContext(Dispatchers.IO)` block during a follow-up UI pass.
