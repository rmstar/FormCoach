# Milestone `M_UX4` — Set Review Redesign (`Coach` / `Video` / `Details`)

**Date:** 2026-12-28  
**Owner approval:** Approved as Option A (`M_UX1` → `M_UX2` → `M_UX3` → `M_UX4` sequentially; separate commits with tests; hold phone install until `M_UX4` completes). Side-by-side phase comparison approved using exact `OPTION_CLOSEST` stills via existing `VideoFrameBitmapCache`.  
**Requirements:** `UI-REVIEW`, `OVL-2`, `OVL-4`, `OVL-7`, `OVL-8` (opt-in), `OVL-1` (preserved), `OVL-3`, `REC-4`, `REC-5`, `GEM-5..11`, `S2S-3`, `SAFE-2`, `CUE-10`, `DPT-4`, `BASE-3`, `PLT-17`, `PLT-19`, `NFR-9`, `NFR-10`.  
**ADR impact:** Added [ADR 23](../adr/0023-clean-default-playback-and-side-by-side-phase-comparison.md) (updated [ADR index](../adr/README.md)) and updated `OVL-2`, `OVL-4`, `OVL-7`, and `UI-REVIEW` in [PRD.md](../PRD.md). No prior ADR superseded. Zero Room schema changes (`SCHEMA_VERSION = 13`, `versionCode = 13`). Zero new Gradle dependencies.

## 1. What was built

- **Theme boundary completion (`FormCoachApp.kt`):**
  - Updated `AppScreen.usesDarkTheme()` to return `this == AppScreen.FRAMING_AND_ACTIVE_SET` only, moving `PostSetReviewScreen` to the Editorial Minimal light shell ([ADR 21](../adr/0021-editorial-minimal-light-shell-and-dark-capture-boundary.md)).
  - Kept `PlatePickerDialog` wrapped in `FormCoachTheme(darkTheme = true, syncSystemBars = false)` over the dark video frame.
  - Raised `btn_review_back` to `heightIn(min = 48.dp)` (`NFR-9`) and moved `banner_safety_flag` above the header row when `safetyFlag == true` (`SAFE-2`, `GEM-9`).
  - Migrated `PostSetReviewScreen` (including `ReviewStatTile` and `AiVideoReviewBannerCard`) and supporting review components (`AskAiComponents.kt`, `BarPathComparisonTab.kt`, `CountOnlyComponents.kt`, `EffortComponents.kt`, `FallbackComponents.kt`, `FramingComponents.kt`, `SnippetVideoPlayer.kt`, `TrendsComponents.kt`, `overlay/FaultEvidenceOverlay.kt`, `overlay/SkeletonOverlay.kt`) to `LocalFormCoachColors`, keeping dark `#0A0F16` / `#0D131A` plot/frame canvases intact and keeping `BENCH_PRESS` bar-path drift goal `null`.
  - Fixed the remaining `defaultVariantFor` fallback in the Video tab to parse `LiftVariant` with `runCatching { ... }.getOrNull()`.
- **Pure-Kotlin phase-comparison selector (`core/src/main/kotlin/com/example/formcoach/core/overlay/RepPhaseComparisonSelector.kt`):**
  - Added `PhaseComparisonRepInput`, `RepPhasePair`, `RepPhaseComparisonPlan`, `RepPhaseComparisonSelector.select(...)`, and `defaultPhaseKey(faultId, pairs)`.
  - Returns `null` when fewer than 2 counted reps have valid `PhaseTimestamps`. Prefers `isReference`, else falls back to the fastest distinct rep. Maps `Setup`, `Bottom` (squat/bench/`bottomMs`) / `Knee` (deadlift) / `Mid` (OHP), and `Lockout`, converting canonical `t_rec` (`REC-4`) by subtracting `trimmedStartMs.coerceAtLeast(0L)` clamped to `>= 0L`.
- **`Coach` tab (`ui/review/NextSetHeroCard.kt`, `FormCoachApp.kt`, `EffortComponents.kt`):**
  - Added `NextSetFocusHeroSection`: elevates `focus_item_1` into a high-contrast cobalt **Next set** hero card with a direct `See rep N · m:ss.s` (`btn_focus_watch_1`) jump straight to the `Video` tab at the fault/rep moment, keeping secondary items, camera tip, and `Ask AI` below.
  - Added TTS `Listen` control (`btn_speak_summary`) on the Coach Summary card (muted in Mode C), contextual `ReviewE1rmSummaryCard` (`review_e1rm_card`) displaying the e1RM range or `StrengthEstimator.unlockGuidance`, `btn_tools_reanalyze` inside collapsed **More options**, and explicit visual-only `SQ-1` `"Visual check: appeared high (no cm depth or grade measured)."` note when `phoneMeasuresSquatDepth` is off (`DPT-4`).
  - Updated `RpeQuickPicker` header to `"How many more good reps could you have done?"` / `"Optional · RPE 10 = 0 reps left"` and removed the artificial `0.12f` minimum bar floor in `SlowdownMiniChart` (now `0f..1f`).
  - Preserved `"Correction cue:"` pills on `Coach` issue cards, `S2S-3` previous-set comparison, `GEM-11` thumbs feedback, `PLT-19` bar-travel mismatch notice, and plain-language analysis notices without `Plate tracked` / `Body tracked` badges.
- **`Video` tab & side-by-side phase compare (`SnippetVideoPlayer.kt`, `VideoIssueTargets.kt`, `ui/review/RepPhaseCompareSheet.kt`, `FormCoachApp.kt`):**
  - Defaulted both `showSkeletonOverlay` and `showIssueOverlays` to `false` for clean unobstructed playback ([ADR 23](../adr/0023-clean-default-playback-and-side-by-side-phase-comparison.md)). Gated `RepAnnotationOverlay` and `issueDrawingShown` behind `showIssueOverlays`.
  - Collapsed the **Overlays** card behind `btn_toggle_overlays` exposing `chip_toggle_skeleton`, `chip_toggle_issue_overlays`, `chip_toggle_reference_ghost` (`OVL-4`), and `btn_toggle_overlay_legend` (preserving camera-angle and `DPT-4` squat-depth gates).
  - Replaced the duplicated green `"Correction cue:"` pill in the Video tab's `Form checks` card with a concise scannable evidence index (`momentLabel` clip time or phase title for visual-only issues + `viewingPrompt` from `VideoIssueTargets.chip(trimmedStartMs)`). Tapping a row jumps playback without forcing overlays on.
  - Added `RepPhaseCompareSheet` (`sheet_rep_phase_compare`, opened via `btn_compare_reps` only when `phaseComparePlan != null && hasLocalVideo`): reuses `EditorialSegmentedControl` (`seg_compare_phase_<key>`) and `VideoFrameBitmapCache.getCached`/`decodeAsync` with `MediaMetadataRetriever.OPTION_CLOSEST` (`maxDimPx = 640`, zero extra `ExoPlayer` decoders), displaying two equal uncropped `ContentScale.Fit` `3:4` frames with captions strictly outside/below both frames (`compare_caption_target`, `compare_caption_reference`).
  - Added `VideoUnavailableCard` (`video_unavailable_card`) when local video is removed/expired/missing (`!hasLocalVideo && preCutSnippetFile == null`), omitting `btn_compare_reps`.
- **`Details` tab (`ui/review/RepSpeedColumnChart.kt`, `TrendsComponents.kt`, `FormCoachApp.kt`):**
  - Added `RepSpeedColumnChart` (`details_rep_speed_chart`): shared zero-baseline vertical bars (`maxBarHeightDp * (v / maxVel)`, no artificial floor or inline bar text), cobalt fastest rep, tappable `>= 48 dp` columns (`rep_speed_col_N`, `rep_speed_bar_N`) with TalkBack descriptions, and `"Single rep"` (omitting speed loss via `velocityLossPctOrNull`) on singles.
  - Added `RepDepthOffsetStrip` (`details_squat_depth_strip`), rendered strictly when `thresholds.phoneMeasuresSquatDepth && liftType == BACK_SQUAT` (`DPT-4`).
  - Updated `SetReviewVbtSummaryAndTable` (`TrendsComponents.kt`) to omit slowdown text/loss on single-rep sets and use `LocalFormCoachColors`. Replaced header `tile_review_slowdown` with `tile_review_effort` on single-rep sets.

## 2. Tests added / updated

- **Added `core/src/test/kotlin/com/example/formcoach/core/RepPhaseComparisonSelectorTest.kt` (+3 tests):** returns `null` for single-rep/missing/invalid phases; prefers reference rep vs. fastest fallback and converts/clamps `trimmedStartMs` offsets for deadlift (`Knee`) and squat (`Bottom`); verifies `defaultPhaseKey` routing and OHP `Mid` label.
- **Added `app/src/test/java/com/example/formcoach/SetReviewRedesignRobolectricTest.kt` (+4 tests):** (1) `Next set` hero `See rep N · m:ss.s` jump to clean-default Video playback, no duplicated `"Correction cue:"` on Video (kept on Coach), and collapsed opt-in overlays restoring `skeleton_overlay` and `rep_annotation_canvas`; (2) `Compare with rep K` sheet active phase toggle, captions strictly below both frames, and omission on single-rep and missing-video sets (`video_unavailable_card`); (3) `Details` zero-baseline rep-speed chart (`0.80` vs `0.40 m/s` → `2.0` height ratio), `>= 48 dp` height & TalkBack labels, `Single rep` omitting speed loss and `tile_review_slowdown`, and `DPT-4` squat-depth strip + Video legend gate; (4) `banner_safety_flag` above `btn_review_back` (`>= 48 dp`), visual-only `SQ-1` `"appeared high"` wording, zero `"Plate tracked"`/`"Body tracked"` strings, and `2.0f` font-scale layout stability.
- **Updated existing tests for `ADR 21` / `ADR 23` changes:**
  - `RecordHomeAndThemeRobolectricTest.kt`: added `assertFalse(AppScreen.POST_SET_REVIEW.usesDarkTheme())`.
  - `VideoIssuesRobolectricTest.kt`: asserted clean default playback and absence of `"Correction cue:"` on Video; expanded `btn_toggle_overlays` before toggling `chip_toggle_issue_overlays` and `btn_toggle_overlay_legend`.
  - `FormCoachUiFlowRobolectricTest.kt`: expanded `btn_toggle_overlays` before toggling skeleton/ghost/legend chips; added `performScrollToNode` for `rep_row_1` and `btn_why_cue_log` below the new `RepSpeedColumnChart`.
  - `VoiceCuesSpokenRobolectricTest.kt`: added `qualifiers = "w412dp-h915dp-xhdpi"` matching the other 21 Compose UI Robolectric tests (without it, Robolectric's legacy `320×470 dp` viewport squeezed `reps_lazy_list` after the `48 dp` back button & chart, causing `performScrollToNode` to spin in Compose's `Recomposer`).
  - `FormCoachEmulatorEndToEndTest.kt`: expanded `btn_toggle_overlays` before `chip_toggle_reference_ghost`.

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` + JaCoCo | PASS | 511/511 passed in 69 classes (0 failures, 0 errors, 0 skipped; +3 new tests). Overall LINE **19,182/20,081 (95.52%)**; `core/overlay` LINE **1,937/2,009 (96.42%)**; `RepPhaseComparisonSelector` LINE **53/54 (98.15%)** |
| `:core:evalSavedSets` (`DEV-12`) | PASS | Missed reps: **49/49**; Previous set: **3/3**; Shown rep count: **66/71** sets right (1 kept against false-rep flag, 4 plate stood alone); **0 regressions** against `eval/baseline.json` |
| `:app:testDebugUnitTest` | PASS | 285/285 passed in 39 classes (0 failures, 0 errors, 0 skipped; +4 new tests) |
| `:app:compileDebugAndroidTestKotlin` | PASS | 0 errors, 0 warnings (`-Werror`) |
| `:app:lintDebug` | PASS | **0 errors**, 53 warnings, 1 hint (54 SARIF entries; includes 2 new `ModifierParameter` style warnings in `NextSetHeroCard.kt:50` and `RepSpeedColumnChart.kt:65`, alongside 51 pre-existing warnings and 1 hint; `warningsAsErrors = false`, `abortOnError = true`) |
| `:app:assembleDebug` | PASS | `app-debug.apk` **266,140,790** bytes (253.8 MiB), SHA-256 `3e95a02bd637b158ab0e8ef85bdfcb9e41e099b033ff5e2376ef5eabbdf4f636` |
| `:app:assembleRelease` | PASS | `app-release-unsigned.apk` **188,002,809** bytes (179.3 MiB), R8 minified & shrunk |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files outside `synthetic_fixtures` |
| `DEV-10` Device Self-Test (Pixel 9) | PASS | Run on physical Pixel 9 (`tokay`, `adb install -r` of `app-debug.apk`, SHA-256 `3e95a02bd637b158ab0e8ef85bdfcb9e41e099b033ff5e2376ef5eabbdf4f636`); owner reported **PASS** on 2026-12-28 |

## 4. Not run

- **`:app:connectedDebugAndroidTest`** — not run (no emulator started; never run against the personal phone database). Manual: `./gradlew :app:connectedDebugAndroidTest`.
- **Extended physical Pixel hardware soak checks** — not run (e.g., 60-minute battery/thermal soak; no live capture pipeline changes were made in `M_UX4`).
- **Manual live Gemini smoke test** — not run (no Gemini prompt/schema/transport changes and not separately authorized).

## 5. Known gaps & Section 19 items encountered

- No PRD Section 19 evaluation/ML items encountered.
- Two minor Compose lint `ModifierParameter` warnings (`NextSetHeroCard.kt:50`, `RepSpeedColumnChart.kt:65`) remain alongside pre-existing `ModifierParameter` warnings; zero lint errors.
- On extremely short viewports (such as Robolectric's legacy `320×470 dp` default), `PostSetReviewScreen`'s fixed header leaves limited vertical height for `reps_lazy_list`; on standard phone dimensions (`412×915 dp`, including `2.0f` font scale on `Coach`), layout and scroll remain functional.
