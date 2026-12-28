# ADR 20: User-Controlled Workout Export and Non-Destructive Restore

Date: 2026-12-28

## Context

Under [ADR 4](./0004-local-only-v1-storage-and-user-supplied-api-key.md), FormCoach keeps all workout history locally on a single device with no backend server, accounts, or cloud sync. While [ADR 11](./0011-non-destructive-room-migrations-locked-to-version-code.md) protects that database against accidental schema downgrades and `StorageRetentionManager` retains metrics, reps, faults, snippets, and coaching reports indefinitely after raw videos expire, losing the phone or moving to a new device still lacked a user-controlled export and restore path.

Two competing user needs must be served without introducing cloud infrastructure, broad storage permissions, or lossy round-trips:

1. **Spreadsheet analysis (`DATA-1`):** Lifters want a flat, one-row-per-set CSV file they can inspect in spreadsheets without risking formula injection or silent truncation to an active UI filter.
2. **Faithful portable restore (`DATA-2`, `DATA-3`):** A single CSV row cannot preserve per-rep trajectories, fault moments/annotations, cue logs, follow-up threads, stored coaching reports, `compared_with_set_id` links (`S2S-4`), feedback, ground-truth labels, or personal baselines (`BASE-1`). Restoring across installations also cannot assume integer primary keys (`id`) are unused, and must never overwrite existing records, leak API keys or device-specific paths (`SEC-1`, `PRIV-1`), alter current settings, or auto-trigger paid Gemini analyses.

## Decision

We will add offline, user-initiated **Settings → Workout data** actions backed by Android's Storage Access Framework (SAF) (`CreateDocument` / `OpenDocument`) with zero new backend services, sync jobs, runtime storage permissions, or Room schema changes (`SCHEMA_VERSION = 13`):

1. **Separate CSV export from portable backup (`DATA-1` vs. `DATA-2`):**
   - **Export CSV** writes all recorded sets (ignoring active UI filters) as UTF-8 with BOM, RFC 4180 CRLF quoting, ISO-8601 timestamps with time-zone offset, original units, blank missing values (including blank velocity loss on single-rep or unmeasured sets), and leading-character neutralization (`=`, `+`, `-`, `@`, `\t`, `\r`) on text cells. Arbitrary CSV import is not supported.
   - **Create backup** writes a versioned ZIP archive (`format = "formcoach_workout_backup"`, `version = 1`, `schemaVersion = 13`) containing `manifest.json` (format/version/schema, record counts, SHA-256 and byte length of `data.json`, and an entry list for any media), `data.json` (all 13 Room entities with zero device paths, settings, diagnostics, upload proxies, or transient untrimmed recordings), and an optional `media/` folder gated by **Include available videos and snippets** (off by default). Stored video, snippet, and landmark files are deduplicated by canonical path and stored as flat `media/m_<seq>_<kind>.<ext>` entries (`STORED` for video, `DEFLATED` for JSON). Before saving, the user sees record counts, media counts, approximate size, and a privacy notice.
2. **Secret exclusion & path hygiene (`SEC-1`, `PRIV-1`):** Credentials, DataStore settings, and diagnostics are never exported. `rawJson` and `schemaFailedRawOutput` pass through defense-in-depth API-key redaction matching `CorpusBundleExporter`. Every filesystem path is replaced with a nullable archive-relative media reference (missing/expired files export as `null`).
3. **Strict pre-commit validation & staging (`DATA-3`):** **Restore backup** streams incoming archives into a private cache staging directory outside `files/sets/`, rejecting unsafe/traversal/unexpected/duplicate ZIP entries, oversized payloads, incompatible format/version/schema versions, SHA-256 or byte-length mismatches, count mismatches, duplicate primary keys, broken Room foreign-key links, non-finite floats, and insufficient free storage space before touching the database.
4. **Non-destructive merge restore with explicit ID remapping (`DATA-3`):** After showing a preview (date range, new sets, duplicates, conflicts, media, warnings, and skipped items) and receiving explicit confirmation, restore acquires the controller's history mutex, re-plans against the latest database state, moves/copies only media needed by newly added sets into `files/sets/` under a `restored_` prefix (never `live_set_` or `set_`, avoiding orphan re-import and synthetic-placeholder cleanup), and commits inside a single Room transaction. Every inserted record receives a fresh auto-generated ID via explicit ID maps (`profile`, `session`, `set`, `rep`, `report`), remapping `coach_reports.compared_with_set_id` and `baselines.reference_rep_id` across both new and matched existing sets. Existing records are never deleted or overwritten on conflict; identical records (matched by natural recording identity and semantic content fingerprint) are skipped so repeated restores create zero duplicates. Restored sets whose stored status was `"queued"` are normalized to `"rules_only"` so restore never auto-triggers a paid Gemini upload, and newly inserted set IDs are stamped at `HISTORY_REPAIR_LOGIC_VERSION` so startup repairs do not rewrite restored metrics. On any failure or cancellation, the Room transaction rolls back and all staged and newly copied files are deleted.

## Status

Accepted

## Consequences

- **Positive:** Users can export full training history for spreadsheets and back up/restore all 13 tables (and optional media) offline across devices with zero cloud dependency or broad storage permissions.
- **Positive:** Extends [ADR 4](./0004-local-only-v1-storage-and-user-supplied-api-key.md) and [ADR 11](./0011-non-destructive-room-migrations-locked-to-version-code.md) cleanly without superseding either or bumping Room `SCHEMA_VERSION` / `versionCode`.
- **Positive:** Repeated restores are idempotent, primary-key collisions across devices never overwrite data, and corrupt/tampered archives are rejected before commit with full rollback and cleanup on error.
- **Negative:** Without a dedicated UUID column on `sets`, duplicate/conflict matching relies on natural recording identity (`created_at`, `lift`, `video_duration`, `trimmed_start`, `trimmed_end`, `recording_fps`) plus a semantic content fingerprint.
- **Negative:** Restored `"queued"` sets revert to `"rules_only"` and must be manually submitted if the user wants AI analysis after restoring their video.
- **Negative:** Backups with media enabled require sufficient local free space for staging plus headroom during inspection and restore.

## References

- [PRD Section 11 (Settings), Section 12 (`DATA-1`–`DATA-3`), Section 13 (`SEC-1`, `SEC-2`, `PRIV-1`)](../PRD.md)
- [ADR 4](./0004-local-only-v1-storage-and-user-supplied-api-key.md), [ADR 11](./0011-non-destructive-room-migrations-locked-to-version-code.md)
- `core/src/main/kotlin/com/example/formcoach/core/backup/` (`WorkoutBackupModels`, `WorkoutCsvCodec`, `WorkoutBackupValidator`, `WorkoutRestorePlanner`)
- [WorkoutBackupRepository.kt](../../app/src/main/java/com/example/formcoach/data/WorkoutBackupRepository.kt), [WorkoutDataSection.kt](../../app/src/main/java/com/example/formcoach/ui/WorkoutDataSection.kt)
- Milestone [M_BACKUP1](../milestones/M_BACKUP1.md)
