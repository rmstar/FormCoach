# ADR 10: Offline-First D-FINE ONNX Plate Tracking with Visual Sizing and Edge-Clipping Guards

Date: 2026-11-25 (extended through 2026-12-23)

## Context

Cloud-anchored plate tracking ([ADR 9](./0009-cloud-anchored-barbell-plate-tracking-as-physical-sensor.md)) proved that the barbell plate is far more reliable than MediaPipe wrists for bar speed and occluded rep counting, but real gym use uncovered six operational and geometric challenges:

1. **Offline parity and review ordering (`G5`, `PLT-16`, `M_PLT8`):** Plate measurement must work completely offline (`UploadPolicy.NEVER` or airplane mode) and run *before* the first Gemini review so that plate-timed bottom stills can be attached to the initial review when body tracking misses reps.
2. **False candidates (`PLT-14`, `M_PLT4`, `M_PLT6B`):** Stationary plates stored on the rack, distant whole-lifter silhouettes, and upper-body boxes can look round or high-scoring when sampled at static moments instead of peak motion.
3. **Perspective breaks body-height sizing (`PLT-15`, `M_PLT5`, `M_PSZ1`, `M_PSZ2`):** Because the near plate is closer to the camera than the lifter, a 45 cm bumper measures anywhere from 34 to 84 cm against body height, while a 20.5 cm 5 lb Kensui plate measures 21–30 cm—overlapping across camera angles. Requiring the lifter to enter plate diameter manually at setup was rejected as unacceptable UX friction, and fitting the 5 cm Olympic bar sleeve proved unreliable (only 2 of 13 diameters within 10%).
4. **Full-range color decoding (`PLT-20`, `M_CNT1`):** Pixel 9 recordings use full-range BT.709 video; decoding frames as limited-range BT.601 crushed dark pixels (luma 0–16) to black and caused black bumpers to lose lock against dark gym mats.
5. **Frame-edge clipping (`PLT-22`, `M_PLT9`):** When an overhead press plate exits the top of the frame at lockout, the tracker still reported 99% lock while cutting measured ROM in half (e.g., 25 cm vs. ~60 cm).
6. **Sanity checking bad picks (`PLT-19`, `M_PLT7`):** Asking Gemini to cross-check bar travel failed because Gemini echoed the phone's own numbers on 3 of 10 sets.

## Decision

We will replace cloud-first plate anchoring with an **offline-first on-device plate detection, visual sizing, and guard pipeline** (`PLT-14`..`PLT-23`), superseding [ADR 9](./0009-cloud-anchored-barbell-plate-tracking-as-physical-sensor.md):

1. **On-device D-FINE ONNX detector (`PLT-14`, `PLT-16`, `M_PLT8`):** We will run the Apache-2.0 `D-FINE-Small` weight-plate detector via MIT-licensed ONNX Runtime Android (16 KB ELF aligned; weights staged outside git with SHA-256 verification) on peak-motion frames first, rejecting stationary rack plates (frame-difference motion gate), lifter-body boxes (pose-overlap and 95 cm height checks), and boxes wider than `pltOfflineMaxBoxWidthFrac` (default `0.38`). Under `OFFLINE_FIRST` (default) and `pltTrackBeforeDebrief`, local plate tracking runs before the first Gemini debrief with zero cloud calls; the 3-model cloud locator remains an online-only fallback when on-device detection misses, and a 1-tap offline manual `PlatePickerDialog` (`PLT-17`) handles any non-standard edge case.
2. **Plate-as-ruler + positive-only visual face sizing (`PLT-15`, `PLT-23`, `M_PSZ1`, `M_PSZ2`):** We will use the plate's own diameter as the physical ruler (`45.0 cm` default) rather than overriding large near plates with standing height. Before falling back to body estimation, `PlateFaceMatcher` tests moving faces (including oblique ellipse fits and sleeve-trimmed boxes) against calibrated positive-only signatures (`20.5 cm` blue Kensui 5 lb and `17.0 cm` green Kensui 2.5 lb, requiring displaced 2-frame confirmation), while storing the owner-verified 20-plate catalog and deliberately abstaining on visually indistinguishable mounted plates (white Kensui `10`/`1.25 lb` and 6 black/red TKO 803OR sizes).
3. **Declared video color space (`PLT-20`):** `AndroidVideoPlateTrackRunner` will read the declared color range and matrix from the decoder/container `MediaFormat` and convert `YUV_420_888` via pure-Kotlin `YuvToRgb` (supporting BT.601/BT.709/BT.2020 full and limited range).
4. **Edge-clipping and bar-travel safety guards (`PLT-19`, `PLT-22`):** If a tracked plate touches within `pltEdgeClipMarginPx` of any frame edge for ≥ `pltEdgeClipMinFrames` counted-rep frames, we will drop speeds/travel and retain count-only reps (`PLATE_EDGE_CLIPPED`). On the Review screen, `PlateTravelCheck` will warn locally (zero AI) whenever a plate-measured set's median travel deviates > 25% from ≥ 3 other plate-measured sets of the same lift and variation, linking directly to manual plate picking.

## Status

Accepted (supersedes [ADR 9](./0009-cloud-anchored-barbell-plate-tracking-as-physical-sensor.md)).

## Consequences

- **Positive:** Bar speed, bar path, and rep counting run 100% offline in ~55–165 ms detection time, stage plate-timed bottom stills ahead of the first AI review, and handle full-range dark plates (fixing Dec 17 deadlift 4→6 reps at 100% lock), close-up 45 cm plates (width cap `0.38`), and blue Kensui 5 lb plates (`8/10` matched, `0` false positives across 1,000+ negative boxes).
- **Positive:** Edge-clipped overhead presses no longer publish halved bar speeds, and outlier plate picks surface an immediate local warning without spending API tokens.
- **Negative:** Bundling `onnxruntime-android` and the 41 MB `plate_detector_dfine.onnx` asset increases APK size and requires staging the model via Gradle (`:app:downloadPlateDetectorModel`).
- **Negative:** Automatic visual sizing is intentionally narrow—unfamiliar plate brands and visually indistinguishable sizes (white Kensui 10 vs. 1.25 lb, TKO 803OR sizes) abstain and fall back to the default ruler or manual plate picking (`PLT-17`).
- **Negative:** D-FINE bounding boxes still run ~8–14% taller than painted plate discs on some angles, causing automatic plate speeds to read ~5–6% lower than hand-picked rim measurements.

## References

- [PRD Section 9.7 (`PLT-14`..`PLT-23`)](../PRD.md)
- [OnDevicePlateDetector.kt](../../app/src/main/java/com/example/formcoach/pipeline/OnDevicePlateDetector.kt)
- [OfflinePlateSelector.kt](../../core/src/main/kotlin/com/example/formcoach/core/pose/OfflinePlateSelector.kt)
- [PlateFaceMatcher.kt](../../core/src/main/kotlin/com/example/formcoach/core/pose/PlateFaceMatcher.kt)
- [PlateTravelCheck.kt](../../core/src/main/kotlin/com/example/formcoach/core/pose/PlateTravelCheck.kt)
- [YuvToRgb.kt](../../core/src/main/kotlin/com/example/formcoach/core/pose/YuvToRgb.kt)
- [VideoPlateTrackRunner.kt](../../app/src/main/java/com/example/formcoach/pipeline/VideoPlateTrackRunner.kt)
- Milestones [M_PLT4](../milestones/M_PLT4.md), [M_PLT5](../milestones/M_PLT5.md), [M_PLT6](../milestones/M_PLT6.md), [M_PLT7](../milestones/M_PLT7.md), [M_PLT8](../milestones/M_PLT8.md), [M_PLT9](../milestones/M_PLT9.md), [M_PSZ1](../milestones/M_PSZ1.md), [M_PSZ2](../milestones/M_PSZ2.md)
