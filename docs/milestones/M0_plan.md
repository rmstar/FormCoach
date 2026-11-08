# Milestone 0 Plan - Project Skeleton

This milestone sets up the core infrastructure of FormCoach, laying the foundation for all future milestones. It focuses on the pure-Kotlin core, frame source abstraction, offline pose pass, rendering, developer tooling, and testing scaffolding.

## Requirement IDs Implemented

*   **TEST-1:** Frame-source abstraction (CameraX and file implementations).
*   **TEST-2:** Injectable clocks and schedulers.
*   **TEST-3:** Gemini client behind an interface (real, recording, fake).
*   **TEST-4:** Pure-Kotlin core for rules, state, geometry, and validation.
*   **CAM-1, CAM-2, CAM-3 (partial), CAM-4, CAM-5:** Basic camera setup, recording with `VideoCapture`, and timestamp alignment.
*   **REC-1..7:** Set trimming, localization, and time-base management.
*   **POSE-12:** Offline pose pass using MediaPipe over recordings.
*   **OVL-1, OVL-2:** Skeleton rendering on playback.
*   **DEV-1:** Landmark recorder (saves JSON alongside video).
*   **DEV-2:** Replayer (loads landmark file, runs pipeline).
*   **DEV-3:** Debug overlay (angles, coordinates, state).
*   **DEV-4:** Threshold editor (live effect in replayer).
*   **DEV-9:** Synthetic lift generator (Kotlin).
*   **DEV-10:** Device self-test.
*   **DEV-11:** Diagnostics bundle.
*   **Section 12:** Room database schema definition.
*   **Section 0 (#3, #6):** Settings for thresholds, model IDs, etc.

## Files/Modules to Create

### `:core` (Pure Kotlin Module - TEST-4)
*   `Geometry.kt`, `Angles.kt`
*   `LiftStateMachine.kt` (Interfaces and base classes)
*   `RulesEngine.kt`
*   `CueArbiter.kt`
*   `KinematicJsonBuilder.kt`
*   `CostEstimator.kt`
*   `TimeRemap.kt`
*   `SchemaValidation.kt`
*   `Thresholds.kt` (Data classes for constants)
*   `SyntheticGenerator.kt` (DEV-9)

### `:app` (Android Module)
*   **DI/Injection:** Setup Dagger Hilt for dependency injection (TEST-2 clocks, etc.).
*   **Camera/Frame Source:**
    *   `FrameSource.kt` (Interface - TEST-1)
    *   `CameraXFrameSource.kt` (Implementation)
    *   `FileFrameSource.kt` (Implementation)
    *   `Recorder.kt` (Handles VideoCapture)
*   **Pose:**
    *   `MediaPipePosePass.kt` (Offline pass - POSE-12)
*   **Data:**
    *   `FormCoachDatabase.kt` (Room schema - Section 12)
    *   `SettingsDataStore.kt` (Thresholds, keys, model IDs)
*   **Gemini:**
    *   `GeminiClient.kt` (Interface - TEST-3)
    *   `RealGeminiClient.kt`
    *   `FakeGeminiClient.kt`
*   **UI/Overlays:**
    *   `PlaybackScreen.kt`
    *   `SkeletonOverlay.kt` (OVL-1, OVL-2)
*   **Developer Tools:**
    *   `DevSettingsScreen.kt` (DEV-4)
    *   `LandmarkRecorder.kt` (DEV-1)
    *   `Replayer.kt` (DEV-2)
    *   `DebugOverlay.kt` (DEV-3)
    *   `SelfTest.kt` (DEV-10)
    *   `Diagnostics.kt` (DEV-11)

## Tests to Write

*   **JVM Unit Tests (`:core`):**
    *   Geometry and angle calculations.
    *   Threshold serialization/deserialization.
    *   Cost estimator logic.
    *   Time-remap logic.
    *   Synthetic generator output validation.
    *   Coverage > 90% enforced for `:core`.
*   **Pipeline Integration Tests (Robolectric/Instrumented):**
    *   End-to-end flow using `FileFrameSource` and `FakeGeminiClient`.
    *   Verify offline pose pass -> segmentation -> Room persistence.
*   **UI Tests (Compose):**
    *   Settings screen persistence.
    *   Developer tools navigation.
*   **Robustness Tests:**
    *   Database migrations.

## Section 15.2 Gates to Run

1.  **Unit and pipeline-integration suites green; coverage threshold met.**
2.  **UI suite green on the emulator using the file frame source:** Includes scripted end-to-end run (first launch -> settings -> import fixture -> analyze with fake Gemini).
3.  **Gemini golden-request test green.**
4.  **Robustness suite green.**
5.  **Device suite green on a physical Pixel (Self-Test):** *Not run on emulator.* Will provide exact manual steps for verifying camera open, triple use-case binding, pose model load, and TTS on a real device.

## Expected "Not Run" in Emulator Environment (AI Studio)

*   Physical camera hardware tests (triple binding, fps metrics).
*   Live `CameraXFrameSource` end-to-end execution.
*   Hardware-accelerated MediaPipe GPU delegate testing.
*   Bluetooth audio latency checks.
