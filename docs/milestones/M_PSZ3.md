# Milestone `M_PSZ3` — Online Gemini Visual Plate Sizing on On-Device D-FINE Boxes (`ADR 18`)

**Date:** 2026-12-25  
**Owner approval:** Approved in conversation ("proceed with implementation") following the 2026-12-24 decision to adopt online Gemini visual plate sizing in the short term while deferring 100% offline dual-plate span / weight OCR until broader plate recordings exist.  
**Requirements:** `PLT-13`, `PLT-15`, `PLT-16`, `PLT-23`, `GEM-19`, `CUE-7`, Section 0 #3.  
**ADR impact:** Adds [`ADR 18`](../adr/0018-online-gemini-visual-plate-sizing-on-dfine-box.md) (*Online Gemini Visual Plate Sizing on On-Device D-FINE Boxes*); extends [`ADR 10`](../adr/0010-offline-first-dfine-plate-tracking-with-visual-sizing-and-edge-guards.md) and complements [`ADR 12`](../adr/0012-single-copy-system-prompt-and-cache-write-opt-out.md) and [`ADR 16`](../adr/0016-promote-gemini-helium-as-default-debrief-model.md) without superseding any accepted ADR.

## 1. Evidence & what was built

Before implementation, a live probe across 15 real mounted-plate images (`$0.2208`, 45 calls) and a brand-free 8-plate follow-up probe (`$0.0871`, 16 calls; `$0.3079` total) at `MEDIA_RESOLUTION_HIGH` and `ThinkingLevel.LOW` compared `gemini-4-hydrogen`, `gemini-helium`, and `gemini-3.8-flash`:

| Model | 15-plate OK | Within 10% | Mean abs. err | Median latency | Avg cost / call | Brand-free 8-plate within 10% |
|---|---:|---:|---:|---:|---:|---:|
| `gemini-4-hydrogen` | 15/15 | 15/15 | 0.43% | 2,501 ms | $0.0056 | 7/8 (0.0–2.4%; 1 compact 39.8 cm 45 lb grip read as 45.0 cm, 13.1%) |
| `gemini-helium` | 15/15 | 15/15 | 0.48% | 4,364 ms | $0.0056 | 7/8 (identical estimates; 1 compact 39.8 cm 45 lb grip read as 45.0 cm, 13.1%) |
| `gemini-3.8-flash` | 14/15 | 12/15 | 5.01% | 6,638 ms | $0.0037 | Excluded (misread 45.0 cm 25 lb bumper as 31.0 cm and 15 lb bumper as 35.0 cm; 1 failure) |

Because single-frame cloud re-localization cannot observe motion and risks jumping to a rack or far-side plate, `M_PSZ3` preserves on-device D-FINE's motion-verified bounding box and asks Gemini only for the diameter of the highlighted plate.

**Code & doc changes:**

- **`core/.../config/Thresholds.kt`:**
  - Added named Settings threshold `pltCloudVisualSizingEnabled = 1.0` (`cloudVisualPlateSizingEnabled`, surfaced under **Plate Tracking**; `0.0` disables).
- **`core/.../gemini/PlateAnchorContract.kt`:**
  - Added `PlateSizeRequest`, `PlateSizeResult`, `PlateSizeResponse`, `MIN_SIZING_DIAMETER_CM = 10.0`, `MAX_SIZING_DIAMETER_CM = 48.0`, `sizingCandidateModels(plateLocatorModelId, debriefModelId)` (`gemini-4-hydrogen` → `gemini-helium`, intentionally skipping `gemini-3.8-flash`), `effectiveDiameterCm`, `buildSizingResponseSchema` (omitting `box_2d`), `buildSizingRequestPayload` (brand-free prompt referencing cyan rectangle, `[ymin, xmin, ymax, xmax]` 0..1000 coordinates, and 5.0 cm Olympic sleeve ratio; `MEDIA_RESOLUTION_HIGH`; `ThinkingLevel.LOW`; `cacheControl.mode = OFF`), shared `extractEnvelopeTextAndUsage`, `parseSizingEnvelopeReply`, and `parseSizingCandidateJson` (rejects malformed, out-of-range, and `LOW` confidence replies; snaps `is_standard_45cm` to `45.0 cm`).
- **`core/.../pose/OfflinePlateSelector.kt`:**
  - Added `CLOUD_SIZED_LABEL_PREFIX = "cloud-sized "`, `CLOUD_SIZE_FAST_PATH_REL_TOLERANCE = 0.02`, `isCloudSizedAnchor`, `isUnverifiedOnDeviceAnchor` (excludes manual picks, cloud-located picks, already cloud-sized picks, and verified offline `PlateFaceMatcher` matches), `applyCloudVisualSize` (preserves D-FINE's exact box and timestamp; snaps `isStandard45cm || |d - 45.0| <= 1.0 || d > 44.9` to `45.0 cm`; rounds non-45 cm to `0.1 cm`; writes `"cloud-sized <N>cm plate (<desc>)"`), and `matchesDiameterWithinTolerance`. `withCurrentRuler` already leaves `!isOnDeviceAnchor` untouched so persisted cloud-sized picks are never overwritten or re-queried.
- **`app/.../pipeline/VideoPlateTrackRunner.kt`:**
  - Added default `PlateTrackRunner.extractAnnotatedAnchorJpegBytes` (delegating to `extractAnchorJpegBytes` for minimal test-stub friction) and implemented `AndroidVideoPlateTrackRunner.drawPlateBoxOverlay` + `extractAnnotatedAnchorJpegBytes` decoding `anchorBox.timestampMs` with `OPTION_CLOSEST` (`<= 1024 px` long edge, JPEG quality 90) and drawing a dark contrast halo + bright cyan rectangle slightly outside the box so the interior plate face stays unmodified.
- **`app/.../gemini/GeminiClient.kt`:**
  - Added `GeminiClient.sizeBarbellPlate`, implemented in `RealGeminiClient` (35 s read timeout, up to 3 attempts retrying HTTP 429/5xx/exceptions, `x-goog-api-key` header, immediate `no_api_key` when blank, `no_valid_plate_size` when rejected), delegated in `RecordingGeminiClient`, and added simulation hooks to `FakeGeminiClient` (including `simulatedPlateSizeFailureByModel`, returning `usedGemini = false` by default so existing test ledgers stay unchanged).
- **`app/.../pipeline/OfflinePosePass.kt`:**
  - Wired `tryCloudSize` inside `measurePlate`, gated to `allowCloudLocator && thresholds.cloudVisualPlateSizingEnabled && settings.plateDetectionMode != PlateDetectionMode.OFFLINE_ONLY` (never runs during pre-debrief `earlyPlate`).
  - Added the `2%` fast path on non-`edgeClipped` `earlyPlate` results: confirmed diameters return `earlier.copy(anchorJson = ...)` with zero re-tracking; discovered non-45 cm diameters re-track once with the calibrated ruler. Logs token usage to `UsageLedgerEntry` under `mode = "plate_sizer"` and `trigger = "plate_sizer"`. Stops immediately on `"no_api_key"` and degrades silently to D-FINE's offline anchor on error or `LOW` confidence.
- **ADR & Docs:** Added `docs/adr/0018-online-gemini-visual-plate-sizing-on-dfine-box.md`, updated `docs/adr/README.md` and `docs/TRACEABILITY.md`.

## 2. Tests & mutation checks

- **Core unit tests (`CloudVisualPlateSizingTest.kt`, 7 tests):**
  - Verified `pltCloudVisualSizingEnabled` default `1.0`, map round-trip, and `Plate Tracking` Settings descriptor; verified `sizingCandidateModels` ordering, deduplication, and exclusion of Flash; verified `buildSizingRequestPayload` (`MEDIA_RESOLUTION_HIGH`, `ThinkingLevel.LOW`, `cacheControl.mode = OFF`, 0..1000 coords, no `box_2d`, zero brand names); verified `parseSizingEnvelopeReply` / `parseSizingCandidateJson` (`HIGH`/`MEDIUM`, `thought: true` filtering, `45.0 cm` snap, exact `10.0`/`48.0` bounds, rejection of `LOW`/out-of-range/`NaN`/malformed); verified `isUnverifiedOnDeviceAnchor` gating; verified `applyCloudVisualSize` box preservation, rounding, snapping, and `withCurrentRuler` invariance; verified `matchesDiameterWithinTolerance`.
- **App contract & Robolectric tests (`GeminiContractIntegrationTest.kt`, `RemeasureFromPlateRobolectricTest.kt`):**
  - Verified `RealGeminiClient` & `RecordingGeminiClient` wire contract (`cacheControl: OFF`, `MEDIA_RESOLUTION_HIGH`, `x-goog-api-key` header), HTTP 503 retry, `LOW` confidence `no_valid_plate_size`, and blank-key `no_api_key` (0 HTTP calls).
  - Verified full `OfflinePosePass` pipeline with real Room and `BarbellPlateTracker`: 45 cm confirmation reuses `earlyPlate` reps (`trackCalls == 1`) and preserves exact box; `22.5 cm` `HIGH` re-tracks once (`trackCalls == 2`), halves ROM and concentric velocity, logs `plate_sizer` usage ledger entry, and makes 0 extra sizing calls on subsequent `trackPlateForExistingSet`; Hydrogen `http_503` falls back to Helium skipping Flash; enforces `OFFLINE_ONLY`, `pltCloudVisualSizingEnabled = 0.0`, `PlateFaceMatcher` Kensui 5 lb, `LOW` confidence, and `no_api_key` guards.
  - Verified `AndroidVideoPlateTrackRunner.drawPlateBoxOverlay` under Robolectric native Skia graphics (`GraphicsMode.Mode.NATIVE`): renders bright cyan stroke outside the anchor box while leaving interior center pixels and the source bitmap unmodified.
- **Mutation checks:** **9/9 caught** (`M1_default_off`, `M2_include_flash`, `M3_invert_model_order`, `M4_drop_cache_control`, `M5_accept_low_confidence`, `M6_accept_oversize_cm`, `M7_skip_face_matcher_guard`, `M8_drop_std45_snap`, `M9_invert_tolerance`), byte-identical source restore verified via SHA-256 across all 3 mutated files.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 459/459 passed in 63 classes (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.10% (16,813/17,680), INSTRUCTION 91.61% (120,299/131,312), BRANCH 74.85% (9,821/13,121), COMPLEXITY 64.78%, METHOD 84.82%, CLASS 98.51% |
| `:core:evalSavedSets` | PASS | 65/71 shown rep count (1 kept against false-rep flag, 4 plate stood alone); 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 260/260 passed in 34 classes (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,108,728 bytes (253.8 MiB), SHA-256 `29568d9bde1aa707…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed (`stored=true`) at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

## 5. Known gaps & Section 19 items encountered

- **Compact ~40 cm 45 lb grip plates:** Under the brand-free prompt, a 39.8 cm compact 45 lb rubber-grip plate was estimated as 45.0 cm (`13.1%` error) on both Hydrogen and Helium; it remains editable via the 1-tap manual plate picker (`PLT-17`).
- **`MEDIUM` confidence 35% pose-scale override preserved:** `BarbellPlateTracker.resolveScalePxPerCm` was intentionally left untouched; when Gemini returns `MEDIUM` confidence and the implied scale diverges by `> 35%` from a reliable standing-height pose scale, the existing `standing_height_override` guard still applies.
- **On-device smoke check deferred:** Not yet installed on the Pixel 9; live verification with an actual non-45 cm gym recording (e.g., white 10 lb / 1.25 lb change plate or rubber-grip plate) remains pending installation.
