# ADR 4: Local-Only v1 Architecture with Encrypted User-Supplied API Key (No Backend)

Date: 2026-11-08

## Context

FormCoach v1 is a personal prototype sideloaded via USB/ADB onto the owner's Pixel phone (`Section 0 #9`, `Section 1.3`). Several forces shaped how data, authentication, and network access are handled:

- **Privacy and zero telemetry (`SEC-2`, `PRIV-1`):** Workout videos are recorded in public and private gyms and should never leave the device unless explicitly allowed by the user's upload policy (`WIFI_ONLY` default, `ASK_EVERY_TIME`, or `NEVER`).
- **Offline-first reliability (`G5`, `NFR-7`):** The app must record, coach, store history, and view trends with zero network dependency.
- **Prototype velocity and build constraints (`Section 3`):** Adding user accounts, cloud databases, Firebase projects, or backend token brokers adds significant operational overhead and was unsupported in native Android AI Studio prototype builds.
- **Data retention for future on-device ML (`Section 18`):** Keeping raw videos, landmark streams, AI reports, and human feedback locally ensures complete ownership of the evaluation and future training corpus.
- **Repository hygiene (`OSS-1`, `OSS-2`):** The repository must build and pass all automated tests with zero embedded secrets or real workout media.

## Decision

We will build FormCoach v1 as a strictly local-only Android application with no backend server, no accounts, no cloud sync, and no third-party analytics:

1. **Local storage:** We will persist all structured workout history in Room (`formcoach.db`), preferences and thresholds in Jetpack DataStore, and videos/landmarks/snippets in app-private storage with configurable retention (`StorageRetentionManager`).
2. **User-supplied Gemini API key (`SEC-1`):** We will accept the Gemini API key at runtime in Settings (or via git-ignored `local.properties` during local sideloads), store it exclusively in Android Keystore-backed `EncryptedSharedPreferences`, transmit it only via the `x-goog-api-key` HTTP header (never in URLs), and redact it from logs, diagnostics (`DEV-11`), and corpus exports (`DEV-7`).
3. **Documented production upgrade path:** We will keep all cloud calls behind `GeminiClient` and document the multi-user production path (Firebase AI Logic + Firebase App Check with Play Integrity) in `README.md` without implementing it in v1.

## Status

Accepted

## Consequences

- **Positive:** Zero backend infrastructure to operate or secure; the app builds and passes all tests out of the box with no secrets (`OSS-1`) and runs offline in local rules-only mode.
- **Positive:** Complete privacy control—network traffic goes exclusively to the Gemini API, audio is stripped before upload, and uploads strictly obey `UploadPolicy`.
- **Positive:** All workout videos, landmarks, and per-issue thumbs feedback remain directly accessible on-device for evaluation and future model distillation.
- **Negative:** Shipping raw client-supplied API keys is unsuitable for public Play Store or multi-user distribution; public distribution requires migrating `RealGeminiClient` to Firebase AI Logic + App Check.
- **Negative:** All workout data lives on a single device; losing the phone or uninstalling the app without an external backup risks losing workout history, making non-destructive DB migrations ([ADR 11](./0011-non-destructive-room-migrations-locked-to-version-code.md)) and careful retention cold-start handling (`M_RET1`) critical.

## References

- [PRD Section 0 #9, Section 12, Section 13 (`SEC-1`, `SEC-2`, `PRIV-1`..`PRIV-4`, `OSS-1`..`OSS-3`)](../PRD.md)
- [README.md — Production Deployment Path](../../README.md)
- [SettingsRepository.kt](../../app/src/main/java/com/example/formcoach/data/settings/SettingsRepository.kt)
- [StorageRetentionManager.kt](../../app/src/main/java/com/example/formcoach/data/StorageRetentionManager.kt)
- Milestone [M_RET1](../milestones/M_RET1.md)
