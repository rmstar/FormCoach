# M_PSZ2 — Broaden automatic plate sizing & audit detector bounds

Owner authorized `M_PLT9`, `M_PSZ2`, `M_FRM2`, and `M_FB1` in order on Dec 22, 2026, and supplied confirmed outer diameters for Rogue/PB Extreme (`45 cm`), Kensui (`10/5/2.5/1.25 lb` = `22.5/20.5/17.0/13.0 cm`), and TKO 803OR (`2.5–45 lb` = `6.30"`–`15.68"`). No database migration, phone install, or historical data rewrite in this build. No reference photos or media embedded in the app.

**Requirements:** PLT-14, PLT-15, PLT-23, CUE-7, Section 0 #3

## Root causes found on the missed sets

1. **Hardcoded `0.34` frame-width cap (`OfflinePlateSelector`):** Across `145` mapped videos (sets `97..158`), `21` of `22` moving detections with `w in (0.34, 0.45]` were genuine close-up `45 cm` bumpers (including Dec 7 6:18 PM `set 107` at `w = 0.357 / 0.359 / 0.383`, `set 102`, `108–110`, `114`, `117`, `124`, `126`, `155`). Only `1` of `22` was a false whole-bar box (`set 130 t=7500`, `w = 0.390`). Widening to `pltOfflineMaxBoxWidthFrac = 0.38` rescues all `10` affected close-up sets while keeping `set 130`'s `0.390` box rejected.
2. **Oblique plates & angled sleeves:** Visual inspection of `auto121` (bench, `aspect = 0.54`, `21×39 px`) and `auto147` (squat, `aspect = 0.64`, `21×33 px`) showed the circular matcher failed because angled plates project as ellipses (and `auto147` was `36.7 px < 40 px`). `auto130` (`t=7500`) failed because D-FINE wrapped the projecting steel sleeve (`82.7 px` box around a `56 px` plate, `+47.6%`).
3. **Sub-threshold small-plate detections:** D-FINE placed exact boxes on `set 123` (`sc = 0.22, mot = 46`), `set 130` (`t=4000 sc = 0.25`, `t=12000 sc = 0.21`), and `set 132` (`t=17500 sc = 0.20, mot = 43`; `t=22500 sc = 0.27, mot = 7.1`), just under the `0.25` score or `8.0` motion cutoffs.
4. **D-FINE box-height padding audit:** On `auto121, auto129, auto147, auto154, auto157`, raw D-FINE box height was `+8.4%` to `+13.7%` taller than the painted blue disc (`+47.6%` on sleeve-padded `auto130 t=7500`). Rather than applying an uncalibrated global shrink factor across all bumpers, we tighten the box around the verified painted blob only when `blobHeight < 0.85 * boxHeight` (severe sleeve padding).

## What was built

- **Named Settings thresholds (`core/.../config/Thresholds.kt`, under *Plate Tracking*):** `pltOfflineMaxBoxWidthFrac` (`0.38`; `0.0` falls back to `0.34`), `pltOfflineFaceRescueMinScore` (`0.18`; `0.0` disables), `pltOfflineFaceRescueMinMotion` (`6.0`), `pltOfflineFaceEllipseEnabled` (`1.0`; `>= 0.5` on), `pltOfflineKensui25DiameterCm` (`17.0`; `0.0` disables).
- **Matcher & 20-plate catalog (`core/.../pose/PlateFaceMatcher.kt`):**
  - `KNOWN_CATALOG`: all `20` owner-confirmed plates (no photos stored).
  - `identifyMovingFace` & `PlateFaceMatch`: keeps the strict `M_PSZ1` circular check first, then (when enabled) runs a pure-Kotlin BFS paint-blob ellipse fit (`blobHeight >= 30 px`, `blobHeight / boxHeight in 0.62..1.05` so an inner change plate never overrides a `45 cm` bumper, `aspect in 0.35..1.25`, hub/rim/lettering contrast, and displaced confirmation in a neighbor frame). Returns `refinedBox` when `blobHeight < 0.85 * boxHeight`.
  - Adds bright solid-green **Kensui 2.5 lb (`17.0 cm`)** (`LABEL_KENSUI_2_5`), separated from dark/teal black-marbled Fringe 25 lb bumpers (`g > 100`, `g - r > max(45, chroma - 5)`, `g - b > chroma`).
  - **Honest abstentions (`CUE-7`):** White **Kensui 10 lb (`22.5 cm`) vs 1.25 lb (`13.0 cm`)** share a solid white face with black text, and the barbell sleeve covers the center hole when mounted (`white@r0.14 = 0.00` on both mounted reference photos). The six **TKO 803OR** sizes (`16.0–39.8 cm`) share the same black-and-red-swoosh design and cannot be reliably separated across sizes without text reading (OCR). All 8 intentionally abstain (`visualLabel = null`) rather than guess.
- **Selector & detector (`OfflinePlateSelector.kt`, `OnDevicePlateDetector.kt`):** Wired `pltOfflineMaxBoxWidthFrac` into `isValidPlateGeometry`, `configuredDiameterForLabel` into `withCurrentRuler`, `selectFaceRescueCandidates` (requiring `heightFrac >= 0.65 * primaryBox.heightFrac` so an inner change plate never replaces an outer bumper), and visual-face-only rescue in `OnnxDfinePlateDetector`.

## Production-Kotlin real-media sweep (zero false positives)

Evaluated `PlateFaceMatcher.identifyMovingFace` directly from `PSZ2/after.jar` (all default thresholds):

| Dataset | Boxes tested | True hits | False positives | Notes |
|---|---:|---:|---:|---|
| `picks.tsv` (61 ref photos / 20 types + 39 videos) | 397 | **12** | **0** | `ref50/51` Kensui 5 lb (`4`), `ref57/58` Kensui 2.5 lb (`2`), sets `121, 123, 132, 147, 154, 157` (`6`) |
| `auto.tsv` (39 videos, primary `sc ≥ 0.25`) | 28 | **5** | **0** | `121, 129, 147, 154, 157` (up from `2` in `M_PSZ1`) |
| `rescue.tsv` (24 videos, `121..158`, `sc ≥ 0.18`) | 283 | **15** | **0** | **8/10** Kensui 5 lb sets (`121, 123, 129, 130, 132, 147, 154, 157`); empty bars `146, 153, 156`, stacked `149–152` (incl. `151` green 25 + green 2.5), and white `148` all clean negatives |
| `neg_extra.tsv` (27 older `45 cm` videos, `97..118, 133..145`, `sc ≥ 0.18`) | 357 | **0** | **0** | Zero false triggers |

The only `2` unrecovered Kensui 5 lb sets are `set 119` (filmed dead-on behind; plate is an edge-on 10 px sliver with no visible face) and `set 125` (plate `~30 px` tall and clipped off the top edge).

**End-to-end `BarbellPlateTracker` replay on newly matched/rescued sets:**

- `set 107` (Dec 7 squat, `45 cm`, `w=0.357`): `2` reps, `97%` lock, ROM `[65.1, 65.1] cm` (DB manual pick: `[70.9, 59.5] cm`).
- `set 121` (Dec 13 bench, `20.5 cm`): `3` reps, `100%` lock, ROM `[36.5, 36.4, 37.5] cm` (DB manual: `[40.3, 40.3, 41.9] cm`; ~9% shorter due to `+11.3%` D-FINE box padding).
- `set 123` (Dec 13 RDL, `20.5 cm`, `sc=0.21` rescue): `3` reps, `100%` lock, ROM `[40.9, 42.0, 39.6] cm` (DB manual: `[45.7, 46.6, 43.7] cm`; previously failed auto at 1 rep / 74 cm).
- `set 129` (Dec 14 OHP, `20.5 cm`): `3` reps, `100%` lock, ROM `[60.4, 58.4, 59.5] cm` (previously ~128 cm; `PLT-22` also flagged `plate_edge_clipped(4)`).
- `set 130` (Dec 14 OHP, `20.5 cm`, `t=4000`): `3` reps, `100%` lock, ROM `[55.8, 54.3, 53.5] cm` (DB previously `[93.8, 93.3, 87.6] cm`).
- `set 132` (Dec 14 squat, `20.5 cm`, `sc=0.23` rescue): `3` reps, `100%` lock, ROM `[55.6, 55.6, 57.4] cm` (DB cloud `22 cm`: `[67.8, 68.2, 70.9] cm`).
- `set 147` (Dec 22 squat, `20.5 cm`): `5` reps, `100%` lock, ROM `[65.2, 63.3, 65.2, 60.7, 64.8] cm` (DB body-est `19.6 cm`: `[62.5..62.1] cm`).

## Verification

- **Unit tests:** `PlateFaceMatcherTest` (all existing `M_PSZ1` tests plus oblique ellipse, stationary + second-disc rejection, sleeve refinement, green Kensui 2.5 lb vs teal bumper, `0.38` width cap, rescue inner-plate guard, 20-plate catalog, Settings round-trip).
- **Mutation checks:** **6/6** caught by assertions, `byte-identical restore=True`.
- **All eight local Section 15.2 gates (`--rerun-tasks --no-daemon`, `4m 4s`):**

| Gate | Result |
|---|---|
| `:core:test` | 442/442 |
| `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | LINE 16343/17174 (95.16%) |
| `:core:evalSavedSets` | v6 65/71 shown counts right, zero regressions |
| `:app:testDebugUnitTest` | 255/255, including Robolectric |
| `:app:assembleDebug` | 263,242,701 bytes, SHA-256 `dda4ac6c631265e0434ad700a6811d1c9dc8322119a7bb3bc1c4fd964289f00b` |
| `:app:verify16KbAlignment` | Pass, 7 arm64 libraries |
| `:app:checkNoAgplDependencies` | Pass |
| `:app:checkNoRealMediaInRepo` | Pass |

- **Synthetic live-service smoke test:** One attempt returned a transient non-Gemini failure in `1,189 ms` (`valid=False`, `0` in, `0` out, `0` thinking, `0` cached, measured cost `$0.00`; conservatively reserved as `$1.00` against the `$10` budget; `smoke.py` disables transient retries). `M_PSZ2` made zero changes to `GeminiClient`, `GeminiContract`, or `OfflinePosePass`; the live-service contract passed immediately prior on `M_PLT9` and is re-tested on `M_FRM2` / `M_FB1`.

## Not run / Section 19

- **Not run:** On-device ONNX Runtime run with a standalone **Kensui 2.5 lb green** plate on a bar (only tested on the 3 Dec 22 reference photos plus stacked `set 151`, because no standalone 2.5 lb workout video exists yet), and on-device *Re-measure* of `set 130` (deferred until the owner approves installing the combined build).
- **Section 19 / limits:** Automatic recognition covers `Kensui 5 lb` (blue) and `Kensui 2.5 lb` (green) only; white `Kensui 10 / 1.25 lb` and `TKO 803OR` sizes still fall back to `PLT-15` (and *Pick Plate Manually* remains available). D-FINE's `+8–14%` box padding leaves automatic travel ~8–11% shorter than tight manual picks on small plates.
