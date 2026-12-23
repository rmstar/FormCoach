# M_PLT9 — Keep rep count and drop speed/travel when the tracked plate leaves the frame

Owner authorized `M_PLT9`, `M_PSZ2`, `M_FRM2`, and `M_FB1` in order on Dec 22, 2026 (combined test budget `≤ $10.00`). No database migration, phone install, or historical data rewrite in this build.

**Requirements:** PLT-22, CUE-7, OPS-5, Section 0 #3

## What was built

- **Named Settings thresholds (`core/.../config/Thresholds.kt`):** Added `pltEdgeClipMarginPx` (default `1.5` px in tracking-frame coordinates; `0.0` disables) and `pltEdgeClipMinFrames` (default `3.0`; `0.0` disables) in `ReviewOverlayThresholds` with `toMap()`, `fromMap()`, and Settings metadata.
- **Core tracker check (`core/.../pose/BarbellPlateTracker.kt`):** Extended `PlateTrackedSetResult` with `edgeClipped` and `edgeClippedRepFrames` and `extractReps` with optional `frameWidthPx`, `frameHeightPx`, and `plateWidthPx`. Counts locked samples inside accepted rep windows whose box comes within `pltEdgeClipMarginPx` of any of the four frame edges (ignoring walk-in, rest, and re-rack frames). When at least `pltEdgeClipMinFrames` rep frames clip, marks `edgeClipped = true`, `usable = false`, and `rejectionReason = "plate_edge_clipped(n)"` while keeping `reps` intact so the count survives.
- **Track-frame dimensions (`app/.../pipeline/VideoPlateTrackRunner.kt`):** Passes `finalSession.frameWidth`, `finalSession.frameHeight`, and `finalSession.boxWidthPx` in both `trackViaMediaCodec` and `trackViaRetrieverFallback`.
- **Trust verdict (`core/.../gemini/SetTrustCheck.kt`):** Added `SetAnalysisReason.PLATE_EDGE_CLIPPED` and `plateEdgeClipped` parameter, mapping clipped sets to `SetAnalysisSource.NOT_ANALYZED` even after a completed AI review so they are not labelled `AI_ESTIMATE`.
- **Pipeline, fallback report, and UI (`OfflinePosePass.kt`, `GeminiClient.kt`, `FallbackComponents.kt`, `FormCoachApp.kt`):** Wired across set-end processing, AI re-analysis, and manual/automatic re-measurement (after `PlateCountAgreement`). Clipped sets drop unreliable `RepEntity` rows, store `countOnlyReps`, update the local fallback via `RulesOnlyReportBuilder.withPlateCountOnly`, and display `SetAnalysisNotices.PLATE_EDGE_CLIPPED_WHY` inside `CountOnlyRepsCard`.

## 36-set real-video replay

Replayed all 36 saved sets (`119..158`) with a stored video and plate anchor using production `BarbellPlateTracker` (`CNT2/after.jar` vs `PLT9/after.jar`, `33` usable):

- **Default ON (`1.5 px`, `3` frames):** **3** sets changed — `set 125` (Dec 13 10:45 PM OHP, `9` clipped frames, `2` reps kept), `set 126` (Dec 13 10:46 PM OHP, `60` clipped frames, `3` reps kept), and `set 133` (Dec 17 9:20 PM OHP, `141` clipped frames, `6` reps kept). All other **30** usable sets (tightest clean margin `4.7 px` on `set 155`, `0` frames `≤ 2.5 px`) and all `3` unusable sets (`135, 138, 153`) were identical.
- **Switch OFF (`pltEdgeClipMarginPx = 0.0`):** **0/36** diffs vs baseline.

## Verification

- **Unit & Robolectric tests:** `PlateEdgeClippingTest` (all four edges, clean/pre-set clip ignored, minimum frames & zero-disable Settings round-trip, `SetTrustCheck` with AI review) and `RemeasureFromPlateRobolectricTest` (`PLT-22` across offline set end, manual re-measure, AI re-analysis, and switch-off restore).
- **Mutation checks:** **6/6** caught by assertions, `byte-identical restore=True`.
- **All eight local Section 15.2 gates (`--rerun-tasks --no-daemon`, `4m 11s`):**

| Gate | Result |
|---|---|
| `:core:test` | 440/440 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 16098/16925 (95.11%) |
| `:core:evalSavedSets` | v6 65/71 shown counts right, zero regressions |
| `:app:testDebugUnitTest` | 255/255, including Robolectric |
| `:app:assembleDebug` | 263,226,317 bytes, SHA-256 `1a1731bc4ff98e737a35ccc58f04b55cb3d37f66408103e28a6b593bbf33feb4` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

- **Synthetic live-service smoke test:** Synthetic 5 s clip, `gemini-4-carbon` at `8 fps`, single request capped at `4,096` output tokens; `valid=True`. Tokens: `18,298` in, `635` out, `0` thinking, `0` cached. Latency: `11,060 ms`. Estimated cost: **`$0.085892`**. No personal media sent.

## Not run / Section 19

- **Not run:** Physical phone install and live overhead press test where a plate exits the top edge (deferred until the owner approves installing the combined build). Manual step after install: open a clipped overhead press set (e.g., Dec 17 9:20 PM) or record a close overhead press, run *Re-measure from Barbell Plate*, and verify it displays count-only reps with the edge-clipping notice and no inflated speed/travel tiles.
- **Section 19 / limits:** Uses the tracked box center and size in track-frame pixels; if D-FINE's box is slightly padded (~8–14%), a plate within ~1–2 px of the edge can trigger conservatively. Existing stored sets are not modified until re-measured or re-analyzed.
