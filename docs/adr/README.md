# FormCoach Architecture Decision Records (ADRs)

This directory records the significant architectural decisions made during the design and evolution of FormCoach. Each ADR captures a single decision that meaningfully affects system quality attributes (latency, accuracy, cost, reliability, privacy, testability, or evolvability), along with the competing forces and trade-offs behind it.

ADRs are immutable once accepted: when evidence or constraints change, a new ADR is added and the prior ADR's status is marked **Superseded** with a link to its replacement.

## Index

| ADR | Title | Status | Date |
|---:|---|---|---|
| [ADR 1](./0001-hybrid-on-device-live-and-cloud-post-set-architecture.md) | Hybrid on-device deterministic live coaching with post-set cloud multimodal review | Accepted | 2026-11-08 |
| [ADR 2](./0002-pure-kotlin-core-and-test-seam-abstractions.md) | Pure-Kotlin `:core` module with abstracted `FrameSource`, `Clock`, and `GeminiClient` | Accepted | 2026-11-08 |
| [ADR 3](./0003-canonical-raw-time-base-and-upload-format-recording.md) | Canonical raw-recording time base (`t_rec`), upload-format recording, and sync-frame trimming | Accepted | 2026-11-08 |
| [ADR 4](./0004-local-only-v1-storage-and-user-supplied-api-key.md) | Local-only v1 architecture with encrypted user-supplied API key (no backend) | Accepted | 2026-11-08 |
| [ADR 5](./0005-mediapipe-pose-landmarker-as-on-device-pose-backend.md) | MediaPipe Pose Landmarker (33-point BlazePose) as the on-device pose backend | Accepted | 2026-11-08 |
| [ADR 6](./0006-explicit-video-fps-and-exact-frame-phase-stills-via-rest.md) | Explicit video sampling rate (`8/5 fps`) and exact-frame phase stills via direct REST | Accepted | 2026-11-09 |
| [ADR 7](./0007-duplicated-static-coaching-prefix-for-implicit-caching.md) | Duplicated static coaching prefix for implicit context caching | Superseded by [ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md) | 2026-11-10 |
| [ADR 8](./0008-three-counter-rep-reconciliation-and-precision-over-recall-gate.md) | Three-counter rep reconciliation and precision-over-recall trust gate (`CUE-7`) | Accepted | 2026-11-22 |
| [ADR 9](./0009-cloud-anchored-barbell-plate-tracking-as-physical-sensor.md) | Cloud-anchored barbell plate tracking as the physical bar-speed sensor | Superseded by [ADR 10](./0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md) | 2026-11-23 |
| [ADR 10](./0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md) | Offline-first D-FINE ONNX plate tracking with visual sizing and edge-clipping guards | Accepted | 2026-11-25 |
| [ADR 11](./0011-non-destructive-room-migrations-locked-to-version-code.md) | Non-destructive Room schema migrations locked to `versionCode` | Accepted | 2026-12-11 |
| [ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md) | Single-copy system prompt and cache-write opt-out (`cacheControl: OFF`) | Accepted | 2026-12-12 |
| [ADR 13](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md) | Suppress unreliable on-device squat depth, heel-lift, and lockout checks (`"not measured"`) | Accepted | 2026-12-17 |
| [ADR 14](./0014-two-set-ai-confirmation-for-squat-variation-tagging.md) | Two-set AI confirmation for squat variation tagging | Accepted | 2026-12-18 |
| [ADR 15](./0015-four-stage-roadmap-to-distilled-on-device-form-review.md) | Four-stage roadmap from cloud flagship review to distilled on-device form review | Accepted | 2026-11-29 |
| [ADR 16](./0016-promote-gemini-helium-as-default-debrief-model.md) | Promote `gemini-helium` as the default post-set debrief model | Accepted | 2026-12-25 |
| [ADR 17](./0017-calibrated-hybrid-debrief-prompt-and-candidate-flags.md) | Calibrated hybrid debrief prompt and allowlisted candidate flags | Accepted | 2026-12-25 |
| [ADR 18](./0018-online-gemini-visual-plate-sizing-on-dfine-box.md) | Online Gemini visual plate sizing on on-device D-FINE boxes | Accepted | 2026-12-25 |
| [ADR 19](./0019-suppress-unreliable-on-device-squat-hip-shift-check.md) | Suppress unreliable on-device squat lateral hip-shift check (`SQ-11`) by default | Accepted | 2026-12-26 |
| [ADR 20](./0020-user-controlled-workout-export-and-non-destructive-restore.md) | User-controlled workout export and non-destructive restore | Accepted | 2026-12-28 |
| [ADR 21](./0021-editorial-minimal-light-shell-and-dark-capture-boundary.md) | Editorial Minimal light shell with dark live-capture boundary | Accepted | 2026-12-28 |
| [ADR 22](./0022-trends-eligibility-mass-bucketing-and-stable-benchmarks.md) | Variant-isolated Trends eligibility, physical-mass bucketing, and stable benchmarks | Accepted | 2026-12-28 |
| [ADR 23](./0023-clean-default-playback-and-side-by-side-phase-comparison.md) | Clean-playback-first Video tab with opt-in overlays and side-by-side phase comparison | Accepted | 2026-12-28 |
| [ADR 24](./0024-on-demand-gemini-fallback-for-pre-set-camera-check.md) | On-demand single-frame Gemini fallback for pre-set camera check (`"Coach, check camera"`) | Accepted | 2026-12-30 |

## Authoring New ADRs

Copy the template below into `docs/adr/NNNN-short-kebab-title.md` and add a row to the table above:

```markdown
# ADR N: Short Decision Summary

Date: YYYY-MM-DD

## Context
Value-neutral description of the forces, constraints, and quality-attribute trade-offs at play.

## Decision
Active-voice statement of the chosen architecture ("We will ...").

## Status
Proposed | Accepted | Deprecated | Superseded by [ADR M](./000M-....md)

## Consequences
Value-neutral list of positive, negative, and operational consequences.

## References
Links to PRD requirements, code modules, milestone records, or external documentation.
```
