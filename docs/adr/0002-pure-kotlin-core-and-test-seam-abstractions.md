# ADR 2: Pure-Kotlin `:core` Module with Abstracted `FrameSource`, `Clock`, and `GeminiClient`

Date: 2026-11-08

## Context

FormCoach's correctness depends on subtle biomechanical geometry, temporal hysteresis state machines, cue cooldowns, time-base conversions, and Gemini JSON contract handling. Android camera hardware, real-time wall clocks, and live cloud APIs make those subsystems slow, flaky, and expensive to test if coupled directly to Android framework classes:

- In-browser and standard Android emulators cannot exercise real gym camera optics or physical barbell lifts.
- Wall-clock `System.currentTimeMillis()` calls make pause detection (0.6 s), auto-arm (0.75 s), auto-end (8 s), and cooldown tests slow and non-deterministic.
- Live Gemini calls cost real money, fluctuate in latency, and cannot deterministically inject malformed JSON, mid-field SSE stream splits, or HTTP 429/503 failures.
- Thresholds and segmentation rules must be replayed quickly across dozens of recorded gym landmark streams to prevent regressions whenever a rule changes (`DEV-2`, `DEV-12`).

At the same time, introducing module boundaries and test doubles adds boilerplate and requires discipline to avoid duplicating logic between `:core` and `:app` or mocking away the real pipeline.

## Decision

We will partition the project into two Gradle modules and isolate all nondeterministic I/O behind explicit interfaces:

1. **Pure-Kotlin `:core` module (`TEST-4`):** We will place all pose geometry, smoothing, glitch filtering, framing evaluation, state machines, set localization, plate tracking math, biomechanical rules, cue arbitration, overlay geometry calculators, VBT/effort analytics, Gemini prompt/schema/reconciliation contracts, synthetic lift generation (`DEV-9`), and the saved-set regression evaluator (`DEV-12`) in `:core` with zero Android dependencies, enforcing ≥ 90% JaCoCo line coverage and `-Werror` in Gradle.
2. **`FrameSource` abstraction (`TEST-1`):** We will feed both `LiveCoachingSession` and `OfflinePosePass` through a `FrameSource` interface implemented by `CameraXFrameSource` (production) and `FileFrameSource` (replayer, Robolectric, emulator E2E).
3. **Injectable `Clock` (`TEST-2`):** We will pass a `Clock` abstraction (`SystemClock` / `FakeClock`) into all timing-sensitive logic (audio latency, retention sweeps, frame replay, Gemini client timing).
4. **`GeminiClient` interface (`TEST-3`):** We will route all Gemini calls behind a single `GeminiClient` interface with `RealGeminiClient`, `RecordingGeminiClient`, and `FakeGeminiClient` implementations.

## Status

Accepted

## Consequences

- **Positive:** Hundreds of unit tests (`447` tests in `:core` at `95.12%` line coverage as of Dec 2026) execute on the host JVM in seconds without an Android device or emulator.
- **Positive:** Real recorded gym landmark streams replay identically through `:core` via `./gradlew :core:evalSavedSets` (`DEV-12`), gating segmentation, reconciliation, and variant changes against lifter-confirmed ground truth (`71` scored sets in dataset `v6`).
- **Positive:** The full Compose UI and Room persistence flow run end-to-end on Robolectric and the Android emulator using `FileFrameSource` + `FakeGeminiClient`, without mocking away the rules, state machine, or DB layers.
- **Positive:** Keeping Gemini behind a single interface allows swapping direct API-key REST calls to Firebase AI Logic + App Check later in one file ([ADR 4](./0004-local-only-v1-storage-and-user-supplied-api-key.md)).
- **Negative:** Android-specific components (MediaCodec decoding, CameraX triple binding, MediaPipe GPU delegates, ONNX Runtime sessions, TTS/Bluetooth routing) still live in `:app` and require physical Pixel hardware tests (`DEV-10`) to verify.
- **Negative:** Every new core algorithm that reads pixel buffers (e.g., `BarbellPlateTracker`, `PlateFaceMatcher`, `YuvToRgb`) must accept plain Kotlin primitive arrays (`ByteArray` / `IntArray`) rather than Android `Bitmap` / `ImageProxy` types, adding thin conversion adapters in `:app`.

## References

- [PRD Section 15.2](../PRD.md) (`TEST-1`..`TEST-4`, `DEV-2`, `DEV-9`, `DEV-12`)
- [core/build.gradle.kts](../../core/build.gradle.kts)
- [FrameSource.kt](../../app/src/main/java/com/example/formcoach/pipeline/FrameSource.kt)
- [Clock.kt](../../core/src/main/kotlin/com/example/formcoach/core/time/Clock.kt)
- [GeminiClient.kt](../../app/src/main/java/com/example/formcoach/gemini/GeminiClient.kt)
- [Saved-Set Regression Eval README](../../eval/README.md)
