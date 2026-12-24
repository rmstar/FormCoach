# ADR 5: MediaPipe Pose Landmarker (33-Point BlazePose) as the On-Device Pose Backend

Date: 2026-11-08

## Context

FormCoach's live coaching rules and offline kinematic summaries require an on-device pose estimator capable of running concurrently with CameraX preview and video recording on Pixel 8/9/10 hardware (`POSE-10`, `NFR-2`), while providing enough anatomical landmarks for barbell biomechanics:

- **Foot landmarks are required:** Midfoot balance (`DL-1`, `DL-8`, `SQ-3`, `OP-2`) and heel-rise (`SQ-4`) rules require heel and foot-index landmarks, not just ankles.
- **Both 2D image and 3D world coordinates are useful:** Image coordinates align with video overlays and pixel-plane offsets, while world coordinates help with perspective-invariant angle checks (`POSE-2`).
- **Dual execution modes & thermal fallback:** Live coaching needs asynchronous `LIVE_STREAM` GPU execution with a lighter model fallback under thermal pressure (`CAM-8`), while post-set analysis benefits from deterministic `VIDEO` mode without dropped frames (`POSE-12`).
- **Permissive licensing (`OSS-3`, Section 15.2):** AGPL-licensed dependencies are barred from the build (`:app:checkNoAgplDependencies`).

Alternative pose backends evaluated in PRD Appendix F had clear gaps:

- **YOLO11-pose:** 17 keypoints (no heels/toes), 2D only, and AGPL-3.0 licensed.
- **MoveNet (Lightning/Thunder):** 17 keypoints (no heels/toes), 2D only, requires manual tracking pipeline.
- **RTMPose:** Higher benchmark 2D accuracy, but two-stage custom ONNX/NCNN integration with no first-party Android SDK and no native 3D world landmarks.
- **ML Kit Pose Detection:** Same 33-point BlazePose model family, but fewer runtime configuration options than MediaPipe Tasks Vision.
- **ViTPose / Sapiens:** Server-side only (0.3B–5B parameters).

## Decision

We will use **MediaPipe Tasks Vision (`Pose Landmarker`, BlazePose GHUM 33-landmark topology)** as FormCoach's on-device pose backend:

1. We will bundle `pose_landmarker_full.task` for live GPU (`LIVE_STREAM`) and offline (`VIDEO`) passes, with `pose_landmarker_lite.task` as the automatic `SEVERE` thermal fallback (`CAM-8`, `POSE-10`), staging models outside git via Gradle download tasks.
2. We will load pose model bytes once per process (`PoseModelBuffers`) and serialize offline re-checks away from live camera sessions to prevent native library concurrency crashes (`NFR-8`).
3. We will design all downstream rules around MediaPipe's documented markerless accuracy limits (knee 2–5°, hip 3–7°, occlusion spikes) using One-Euro smoothing, rolling-median glitch filters (`PoseGlitchFilter`), visibility gating (`POSE-5`), and phase-window evaluation (`POSE-13`).

## Status

Accepted

## Consequences

- **Positive:** First-party Apache-2.0 Android SDK with GPU delegate, clean CPU fallback, built-in detector→tracker pipeline, 33 landmarks including heels/toes, and 16 KB ELF page-size alignment verified in CI (`:app:verify16KbAlignment`).
- **Positive:** Supports both `LIVE_STREAM` real-time inference and `VIDEO` offline passes over recorded clips through one unified landmark schema (`PoseFrame`).
- **Negative:** Real gym testing revealed persistent single-camera BlazePose limitations: plate and rack-upright occlusion causes joint dropouts and inverted-torso or wrist-jump glitches (`M_RDL2`, `M_OHP1`), live throughput on Pixel 9 averaged ~18 fps under full triple-stream load (below `POSE-10`'s 25 fps target), body-tracked bar speeds proved unreliable vs. the barbell plate ([ADR 9](./0009-cloud-anchored-barbell-plate-tracking-as-physical-sensor.md)), and BlazePose's hip landmark sits on the waistband rather than the hip joint ([ADR 13](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md)).
- **Negative:** Bundling full and lite `.task` assets (plus ONNX plate weights) increases APK size (~251 MiB debug APK for 64-bit ABIs).

## References

- [PRD Section 5.3 (`POSE-1`..`POSE-13`), Appendix F](../PRD.md)
- [MediaPipePoseDetector.kt](../../app/src/main/java/com/example/formcoach/pipeline/MediaPipePoseDetector.kt)
- [PoseModelBuffers.kt](../../app/src/main/java/com/example/formcoach/pipeline/PoseModelBuffers.kt)
- [PoseGlitchFilter.kt](../../core/src/main/kotlin/com/example/formcoach/core/pose/PoseGlitchFilter.kt)
- [ADR 10: Offline-First D-FINE ONNX Plate Tracking](./0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md)
- [ADR 13: Suppress Unreliable On-Device Squat Checks](./0013-suppress-unreliable-on-device-squat-depth-heels-and-lockout-checks.md)
