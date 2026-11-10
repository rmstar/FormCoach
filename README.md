# FormCoach — Barbell Technique Coach

FormCoach is an Android barbell lifting coach (Deadlift, Back Squat, Bench Press, Overhead Press) combining **on-device deterministic 2D/3D pose biomechanics** with **post-set multimodal video + keyframe + kinematic JSON debriefs** powered by Gemini (`gemini-4-argon` and `gemini-3.8-flash`).

> **Coaching Disclaimer (`SAFE-1`):** FormCoach is a training aid, not a substitute for a qualified strength coach or medical advice. Stop immediately if you experience pain or dizziness.

---

## Quick Start (`OSS-1`: Zero-Secret Clone & Run)

FormCoach builds, runs, and executes its full unit, pipeline-integration, and emulator UI suites **out of the box with zero secrets**:

```bash
./gradlew :core:test :core:jacocoTestCoverageVerification
./gradlew :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:checkNoAgplDependencies :app:checkNoRealMediaInRepo
```

- **Without a Gemini API key:** The app defaults cleanly to **local rules-only / offline coaching mode** (`GEM-8`) and synthetic/recorded landmark replay (`DEV-2`, `DEV-9`).
- **With a Gemini API key (`SEC-1`):** Enter your Gemini API key in **Settings → Gemini API Key**. Keys are stored exclusively in `EncryptedSharedPreferences`, never in `BuildConfig` or `local.properties`, never logged, and explicitly redacted from `DEV-11` diagnostics bundles.
- **Production Deployment Path (`SEC-1`):** This open-source repository uses user-entered developer API keys for personal/prototype use. A production Play Store distribution **must** migrate client authentication to **Firebase AI Logic + Firebase App Check** (or a backend token-brokering proxy) so raw Gemini API keys are never shipped to or entered on end-user devices.

---

## Architecture Overview

- **`:core` (Pure Kotlin, `TEST-4`, ≥ 90% JaCoCo line coverage):**
  - Landmark smoothing (`OneEuroFilter`, `POSE-2`), near-side selection (`POSE-3`), visibility gating (`POSE-4`), bar proxy & midfoot estimation (`POSE-5/6`), calibrated `px/cm` scale (`POSE-7`), velocity (`POSE-8`).
  - Framing check (`FramingEvaluator`, `POSE-11`), lift state machine (`LiftStateMachine`, `SEG-1..7`), offline set localizer (`SetLocalizer`, `REC-2`, `REC-7`), canonical raw recording time `t_rec` & sync-frame remap (`TimeBase`, `REC-3..5`).
  - Biomechanical `RulesEngine` (Deadlift `DL-1..12`, Squat `SQ-1..10`, Bench `BP-1..9`, OHP `OP-1..7`), `CueLibrary`, `CueArbiter` (`CUE-1..12`), `KinematicJsonBuilder` (`Section 9.4`), `GeminiContract` schema + `StreamingSummaryExtractor` (`GEM-4`, `GEM-17`), `CostEstimator` (`Appendix E`), and `SyntheticLiftGenerator` (`DEV-9`).
- **`:app` (Android UI, CameraX, Media3, MediaPipe, Room, OkHttp Gemini REST):**
  - `FrameSource` (`TEST-1`): `CameraXFrameSource` (`Preview` + `ImageAnalysis` + `VideoCapture` at 720p30 @ 2.5 Mbps `CAM-3` with `CAM-6` 2-stream fallback) and `FileFrameSource` (`DEV-1/2`).
  - `VideoProcessor` (`REC-3`, `REC-5`, `GEM-3`): Media3 `Transformer` sync-frame clipping without re-encoding, exact-frame `MediaMetadataRetriever.OPTION_CLOSEST` phase-still extraction (`≤ 768 px`), and 3–6 s issue snippet cutting.
  - `GeminiClient` (`TEST-3`): `RealGeminiClient` (explicit `videoMetadata.fps`, `mediaResolution`, `thinkingConfig.thinkingLevel`, `GEM-15` `mediaProcessing = "AGENTIC"`, `GEM-19` static coaching prefix for implicit context caching), `RecordingGeminiClient`, and `FakeGeminiClient`.
  - Room 10-table persistence (`Section 12`, all timestamps in `t_rec`), Settings & `DEV-4` live `ThresholdEditor`, `DEV-10` 8-point `DeviceSelfTest`, and `DEV-11` `DiagnosticsBundleExporter`.

---

## Repository Hygiene (`OSS-2`)

No lifter videos, photos, or audio are stored in git. Install the pre-commit check locally:

```bash
cp scripts/pre-commit-media-check.sh .git/hooks/pre-commit
chmod +x .git/hooks/pre-commit
```

---

## Known Biomechanical & Single-Camera Limitations (`Section 17`)

1. **Lumbar Flexion vs. Pelvic Tilt:** 2D/3D surface hip-shoulder-knee landmarks approximate trunk inclination (`DL-3`, `SQ-2`) and cannot directly measure intervertebral lumbar flexion; visual rounding (`DL-12`) is surfaced as a visual assessment rather than a hard geometric measurement.
2. **Plate Occlusion:** Standard 45 cm Olympic plates can transiently occlude ankle, knee, or hip landmarks from a pure 90° side angle (`POSE-4`). FormCoach suppresses low-confidence cues (`CUE-7`) rather than guessing.
3. **Single-View Plane Projection:** Pure sagittal views cannot observe bilateral asymmetry or frontal-plane knee valgus (`SQ-3` requires an oblique ~45° setup); oblique views introduce perspective foreshortening unless scaled carefully (`POSE-7`).
4. **Clothing & Lighting:** Loose clothing, dark gym lighting, or background lifters (`POSE-13` multi-person warning) reduce landmark stability.
