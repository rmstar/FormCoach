# ADR 18: Online Gemini Visual Plate Sizing on On-Device D-FINE Boxes

Date: 2026-12-25

## Context

Barbell plate tracking (introduced in [ADR 9](./0009-cloud-anchored-barbell-plate-tracking-as-physical-sensor.md) and moved offline-first in [ADR 10](./0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md)) converts vertical pixel displacement into physical bar travel (cm) and concentric speed (m/s) using the tracked plate's outer diameter as a ruler. While full-size Olympic bumpers are consistently 45.0 cm across weights (10–55 lb), compact cast-iron, rubber-grip, and fractional/change plates span roughly 13–40 cm (e.g., 13.0, 17.0, 20.5, 22.5, 24.0, 31.8, 35.6, and 39.8 cm).

Real-gym studies documented under `M_PSZ1` and `M_PSZ2` established three limits of pure single-camera offline sizing:

1. **Monocular scale ambiguity:** Inferring plate diameter from the lifter's estimated standing height produced severe scatter (21–30 cm for 20.5 cm plates; 34–84 cm for 45.0 cm plates) due to perspective depth offset and camera angle. Generic sleeve-to-plate ellipse estimation succeeded on only 2/13 plates within 10%.
2. **Narrow offline matcher coverage:** `PlateFaceMatcher` intentionally restricts itself to uniquely colored, single-size painted plates with zero false positives (currently the blue 20.5 cm 5 lb and red 17.0 cm 2.5 lb Kensui change plates). Identically styled plate families (such as solid white 10 lb vs. 1.25 lb change plates and multi-weight black/red rubber-grip lines) cannot be separated offline without optical character recognition or a second calibrated reference.
3. **Cloud re-localization risk vs. box-guided sizing:** Asking a vision model to locate `box_2d` from scratch on a single still frame cannot observe motion, allowing it to jump to a stationary plate stored on a rack or a plate on the far end of the barbell. By contrast, the on-device D-FINE detector already filters by motion energy and selects the moving near-side barbell plate.

Before selecting a design, we evaluated three Gemini models on 15 real mounted-plate images (`$0.2208` spend, 45 calls) and ran a brand-free 8-plate follow-up probe (`$0.0871` spend, 16 calls; `$0.3079` total) at `MEDIA_RESOLUTION_HIGH` and `ThinkingLevel.LOW` (without storing any brand-specific catalog or examples in the production prompt):

| Model | 15-plate OK | Within 10% | Mean abs. err | Median latency | Avg cost / call | Brand-free 8-plate within 10% |
|---|---:|---:|---:|---:|---:|---:|
| `gemini-4-hydrogen` | 15/15 | 15/15 | 0.43% | 2,501 ms | $0.0056 | 7/8 (0.0–2.4%; 1 compact 39.8 cm 45 lb grip read as 45.0 cm, 13.1%) |
| `gemini-helium` | 15/15 | 15/15 | 0.48% | 4,364 ms | $0.0056 | 7/8 (identical estimates; 1 compact 39.8 cm 45 lb grip read as 45.0 cm, 13.1%) |
| `gemini-3.8-flash` | 14/15 | 12/15 | 5.01% | 6,638 ms | $0.0037 | Excluded (misread 45.0 cm 25 lb bumper as 31.0 cm and 15 lb bumper as 35.0 cm; 1 failure) |

Competing quality attributes are calibration accuracy across arbitrary plate brands/sizes, offline resilience, latency (never blocking the pre-debrief stage), cloud cost, and avoiding false regressions on already-verified 45 cm or `PlateFaceMatcher` sets (`CUE-7`). The owner decided (2026-12-24) to adopt online Gemini visual sizing as the short-term solution and pursue 100% offline vision (220 cm dual-plate barbell span and/or on-device weight OCR) once broader plate recordings are collected.

## Decision

We will extend (without superseding) [ADR 10](./0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md) with **box-guided online Gemini visual plate sizing**, governed by a named Settings threshold `pltCloudVisualSizingEnabled` (default `1.0`, surfaced under **Plate Tracking**; `0.0` disables):

1. **Preserve D-FINE's moving-plate box:** We will decode the exact frame at `anchor.timestampMs` using `MediaMetadataRetriever.OPTION_CLOSEST` (scaled up to `<= 1024 px` long edge, JPEG quality 90), render a dark contrast halo and bright cyan rectangle slightly outside the anchor box (leaving the interior plate face unmodified), and omit `box_2d` from the response schema so Gemini only estimates diameter and can never jump to a rack or far-side plate.
2. **Gate strictly to unverified on-device anchors after debrief permission is granted:** We will call the sizer only when `pltCloudVisualSizingEnabled >= 0.5`, `plateDetectionMode != OFFLINE_ONLY`, `allowCloudLocator == true` (never during the pre-debrief `earlyPlate` stage), and `OfflinePlateSelector.isUnverifiedOnDeviceAnchor(anchor)` is true. Manual picks, cloud-located picks, already cloud-sized picks (`cloud-sized ` prefix), and verified offline `PlateFaceMatcher` matches are skipped.
3. **Use a brand-free, high-resolution, cache-write-opted-out contract:** `PlateAnchorContract.buildSizingRequestPayload` sends the annotated JPEG at `MEDIA_RESOLUTION_HIGH`, `ThinkingLevel.LOW`, `cacheControl.mode = OFF` (`GEM-19`, [ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md)), and the 0..1000 `[ymin, xmin, ymax, xmax]` coordinates alongside generic sleeve-ratio guidance (5.0 cm Olympic sleeve) with no brand names.
4. **Fallback chain excluding Flash:** `PlateAnchorContract.sizingCandidateModels` queries `plateLocatorModelId` (default `gemini-4-hydrogen`) first and falls back to `debriefModelId` (default `gemini-helium`), intentionally skipping `gemini-3.8-flash`.
5. **Conservative acceptance and zero-retrack fast path (`CUE-7`):** We will accept only `HIGH` or `MEDIUM` confidence verdicts within `10.0..48.0 cm`, snapping `is_standard_45cm == true`, `|d - 45.0| <= 1.0`, or `d > 44.9` to `45.0 cm` (matching `BarbellPlateTracker.resolveScalePxPerCm`), and persist `cloud-sized <N>cm plate (<desc>)` in `sets.ai_plate_box_json` so `withCurrentRuler` preserves the calibrated ruler without re-querying. When `earlyPlate` already produced usable reps (and is not `edgeClipped`) and the confirmed diameter agrees within `2%` (`CLOUD_SIZE_FAST_PATH_REL_TOLERANCE`), we reuse those reps without re-tracking; when a non-45 cm diameter is discovered, we re-track once with the calibrated diameter. On `OFFLINE_ONLY`, missing API key, `LOW` confidence, out-of-range output, or HTTP/network failure, we silently keep D-FINE's offline anchor.
6. **Transparent cost accounting:** Every sizer call returning token usage is logged to `UsageLedgerEntry` under `mode = "plate_sizer"` and `trigger = "plate_sizer"`.

## Status

Accepted

## Consequences

- **Positive — brand-agnostic non-45 cm accuracy:** Arbitrary cast-iron, rubber-grip, and change plates (including visually indistinguishable white 10 lb vs. 1.25 lb change plates) are calibrated within ~0–2.4% on most tested plates without hardcoding brand catalogs or prompting the lifter for plate size.
- **Positive — no box-jump regressions:** Keeping D-FINE's motion-verified bounding box prevents single-frame cloud models from switching onto stationary rack plates or the far end of the barbell.
- **Positive — zero re-track on standard bumpers and zero pre-debrief latency impact:** `earlyPlate` remains strictly offline, and confirmed 45 cm sets reuse existing tracked reps immediately after the single ~2.5 s sizing call (and skip sizing on subsequent re-measures/re-analyses).
- **Positive — graceful offline degradation:** Offline workouts, `OFFLINE_ONLY` mode, missing API keys, and ambiguous `LOW`-confidence replies continue to use D-FINE's offline ruler or `PlateFaceMatcher` with zero blocking errors.
- **Negative — incremental cloud cost and post-debrief latency:** Sets with unverified on-device plates incur roughly `$0.0056` and `~2.5 s` (Hydrogen) to `~4.4 s` (Helium fallback) when online; if Hydrogen returns a valid `LOW`-confidence reply, the fallback call to Helium adds a second `~$0.0056` request. (No extra cost is incurred on `PlateFaceMatcher` matches, manual picks, or already cloud-sized anchors.)
- **Negative — compact ~40 cm 45 lb grip plates:** Under the brand-free prompt, a 39.8 cm compact 45 lb rubber-grip plate was read as 45.0 cm (`13.1%` error) on both Hydrogen and Helium; it remains correctable via the 1-tap manual plate picker (`PLT-17`) and is a target for future offline dual-plate span calibration.
- **Negative — `MEDIUM` confidence pose-scale override preserved:** `BarbellPlateTracker.resolveScalePxPerCm` was intentionally left unchanged; when Gemini returns `MEDIUM` confidence and the implied scale diverges by `> 35%` from a reliable standing-height pose scale, the tracker's existing `standing_height_override` guard still applies.
- **Operational — future 100% offline replacement:** Once sufficient multi-plate recordings accumulate, offline dual-plate barbell span or on-device weight OCR can supersede or narrow this step without changing persisted `sets.ai_plate_box_json` schemas or `PlateAnchorBox`.

## References

- PRD requirements: `PLT-13`, `PLT-15`, `PLT-16`, `PLT-23`, `GEM-19`, `CUE-7`, Section 0 #3 (`docs/PRD.md`)
- Related ADRs: [ADR 10](./0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md), [ADR 12](./0012-single-copy-system-prompt-and-cache-write-opt-out.md), [ADR 16](./0016-promote-gemini-helium-as-default-debrief-model.md)
- Implementation: `core/.../config/Thresholds.kt`, `core/.../gemini/PlateAnchorContract.kt`, `core/.../pose/OfflinePlateSelector.kt`, `app/.../pipeline/VideoPlateTrackRunner.kt`, `app/.../gemini/GeminiClient.kt`, `app/.../pipeline/OfflinePosePass.kt`
- Milestone record: [M_PSZ3](../milestones/M_PSZ3.md)
