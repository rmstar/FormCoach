# ADR 9: Cloud-Anchored Barbell Plate Tracking as the Physical Bar-Speed Sensor

Date: 2026-11-23

## Context

Validation of FormCoach's first 44 recorded gym sets revealed two severe limitations in MediaPipe body-tracked bar kinematics (`POSE-6`, `POSE-8`):

1. **Occlusion and top-down lifts:** Rack uprights and 45 cm bumper plates routinely hide wrists, elbows, and knees on bench press, side-view squats, and Romanian deadlifts, resulting in count-only or zero-rep sets with no bar speed or bar path.
2. **Inaccurate bar speed and travel from wrists + body height:** Against video-measured barbell travel, body-tracked mean concentric speeds ranged from 30% too slow to 61% too fast (23 of 38 body-tracked sets were more than 15% off), because wrist landmarks lag the bar and standing-height scaling is distorted by perspective when the lifter's body is farther from the camera than the near barbell sleeve.

In contrast, an IWF-standard barbell bumper plate has a rigid, known physical diameter (`45.0 cm`), moves rigidly with the bar, and remains visible from almost every gym camera angle.

## Decision

We will add post-set barbell plate tracking (`PLT-1`..`PLT-13`) as the primary physical sensor for bar speed, bar travel, bar path, and rep segmentation:

1. **Single-frame cloud plate localization (`PLT-1`, `PLT-10`):** After the post-set AI review completes, we will extract one exact-frame (`OPTION_CLOSEST`) JPEG near rep 1 (or peak motion) and query a fast Gemini model (`gemini-4-hydrogen`, with fallback chain) for the closest moving barbell plate's 2D bounding box and diameter/standard-45 cm classification, caching the anchor box in Room (`sets.ai_plate_box_json`).
2. **Pure-Kotlin rotation-invariant tracker (`PLT-2`, `PLT-3`, `PLT-9`):** We will track the anchored plate at 30 fps in bounded memory (< 35 MB, zero OpenCV dependency) using a 3D CIE-Lab foreground-vs-ring likelihood model combined with an adaptive 70% interior RGB NCC template, calibrate `px/cm` directly from the plate diameter, and segment reps directly from the 1D vertical plate trajectory with hysteresis peak/valley gating (`BarbellPlateTracker`).
3. **Primary measurement persistence (`PLT-4`, `PLT-5`):** When tracking achieves ≥ `pltMinLockedRepFraction`, we will persist plate-tracked kinematics as `SetAnalysisSource.PLATE_TRACKED` while preserving overlapping MediaPipe joint angles and form faults.

## Status

Superseded by [ADR 10](./0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md) (2026-11-25, extended through 2026-12-23).

*Rationale for supersession:* Requiring a cloud Gemini call to anchor the plate broke offline bar-speed measurement (`G5`), added network latency/cost before plate tracking could start, prevented staging plate-timed bottom stills ahead of the first AI review (`M_PLT8`), and suffered from perspective-ruler failures and edge-clipping errors on close-up and small-plate sets. Moving plate detection on-device with D-FINE ONNX while keeping the same pure-Kotlin tracker resolved the offline dependency and enabled local visual sizing and safety guards.

## Consequences

- **Positive:** Plate-tracked rep speeds agreed within ≤ 0.04 m/s of video reference measurements across lifts and plate colors (yellow, red, black, blue, green), recovering bar speed and counts on heavily occluded sets where MediaPipe failed.
- **Positive:** Pure-Kotlin CIE-Lab + NCC tracking avoided adding native OpenCV dependencies while running comfortably within mobile memory limits.
- **Negative:** Depended on network connectivity and a Gemini API call to locate the anchor plate before any plate measurement could run, leaving offline sets without plate kinematics.
- **Negative:** Could not run ahead of the post-set AI review to supply accurate plate-timed bottom stills for the initial review.

## References

- [PRD Section 9.7 (`PLT-1`..`PLT-13`)](../PRD.md)
- [BarbellPlateTracker.kt](../../core/src/main/kotlin/com/example/formcoach/core/pose/BarbellPlateTracker.kt)
- [PlateAnchorContract.kt](../../core/src/main/kotlin/com/example/formcoach/core/gemini/PlateAnchorContract.kt)
- [ADR 10: Offline-First D-FINE ONNX Plate Tracking](./0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md)
- Milestones [M_PLT](../milestones/M_PLT.md), [M_PLT2](../milestones/M_PLT2.md), [M_PLT3](../milestones/M_PLT3.md)
