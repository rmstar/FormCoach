# ADR 11: Non-Destructive Room Schema Migrations Locked to `versionCode`

Date: 2026-12-11

## Context

FormCoach stores all workout history, rep kinematics, cue logs, AI reports, thumbs feedback, and ground-truth labels exclusively in an on-device SQLite database via Room (`formcoach.db`, [ADR 4](./0004-local-only-v1-storage-and-user-supplied-api-key.md)). Over 13 schema revisions (`v1` → `v13`, 13 entities), the phone accumulated 149+ real workout sets that serve both as the lifter's training log and as the evaluation/training corpus for future on-device ML ([ADR 15](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md)).

Early builds configured Room with `fallbackToDestructiveMigration()` (or downgrade fallback) and kept `versionCode = 1`. Under that setup, sideloading an older APK over a newer database—or forgetting to register a migration—silently dropped every table and erased the entire workout history with no recovery path.

## Decision

We will enforce strict non-destructive database evolution (`S2S-4`) across all builds:

1. **Zero destructive fallback:** We will construct `FormCoachDatabase` strictly with explicit, idempotent migrations (`MIGRATION_1_2` through `MIGRATION_12_13`) and **no** `fallbackToDestructiveMigration` or `fallbackToDestructiveMigrationOnDowngrade`. If a build encounters an unreadable or newer schema version, opening the database will fail loudly rather than dropping user tables.
2. **Monotonic `versionCode` lock:** We will keep `android.defaultConfig.versionCode` in `app/build.gradle.kts` at least equal to `FormCoachDatabase.SCHEMA_VERSION` (`13`), so Android's package installer refuses accidental `adb install -r` downgrades to older builds over newer data.
3. **Prefer migration-free joins when possible:** When new features can derive state from existing tables and DataStore preferences without altering SQLite tables (e.g., adaptive cue muting joining `feedback` + `coach_reports` + `sets` in `M_FB1`), we will avoid unnecessary schema bumps.
4. **Pre-install migration dry runs:** Any schema bump must be tested on an idempotent migration test and dry-run against a backup copy of the production Pixel database before sideloading.

## Status

Accepted

## Consequences

- **Positive:** Real workout history, AI reports, and human feedback labels are protected against silent erasure from accidental build downgrades or missing migrations.
- **Positive:** Every schema upgrade path from `v1` to `v13` is explicit, reviewable, and verified by automated migration tests.
- **Negative:** Every schema change requires writing and maintaining a manual SQL `Migration` object (including `PRAGMA table_info` existence checks for idempotency) and bumping `versionCode` in lockstep.
- **Negative:** Developers cannot freely downgrade sideloaded builds over a newer database without explicitly uninstalling or restoring a pre-upgrade DB backup.

## References

- [PRD Section 9.8 (`S2S-4`), Section 12](../PRD.md)
- [FormCoachDatabase.kt](../../app/src/main/java/com/example/formcoach/data/db/FormCoachDatabase.kt)
- [app/build.gradle.kts](../../app/build.gradle.kts)
- Milestones [M_S2S1](../milestones/M_S2S1.md), [M_VAR1](../milestones/M_VAR1.md), [M_FB1](../milestones/M_FB1.md)
