# Milestone `M_CUE4` — Directional `DL-1` / `OP-3` Cues & Canned Feedback Audit

**Date:** 2026-12-27  
**Owner approval:** Approved in conversation (all 3 audit tiers; `DL-1` Option A anchored to mid-foot/shoelaces; `SQ-1` `"hip crease to knee level"`).  
**Requirements:** `CUE-7`, `CUE-8`, `CUE-9`, `DL-1`, `OP-3`, `SQ-11`, `BP-8`, `OP-8`.  
**ADR impact:** None — preserves existing architecture (fixes directional routing and copy inside existing `CueLibrary`, `CueArbiter`, `FaultDisplayNames`, overlay, and UI boundaries; preserves `ADR 19`).

## 1. Root cause & what was built

On `set 166` (Dec 25, 2026, 9:42 PM conventional deadlift, rep 3), `DL-1` was stored with `measured_value = -5.0304 cm` (`threshold = 5.0 cm`; negative = behind mid-foot toward the ankle/heel in `Geometry.barToMidfootOffsetCm`). `RepAnnotationBuilder.build` displayed a direction-aware title (`"Bar started too close to your ankles"`), while `RepAnnotationBuilder.cueFor` called `CueLibrary.spokenBetweenRepCueFor`, whose `directionalBetweenRepCueFor` only handled `SQ-11`, `OP-8`, and `BP-8`. It therefore fell back to the single static `DL-1` entry (`"Start bar closer to your shins."`). The same dropped sign also affected `CueArbiter.onSetupEvaluated` (live setup cues, called from `LiveCoachingSession`), `CueArbiter.onRepCompleted` (between-rep and 3rd-rep escalation tip), and offline rules-only reports.

### Tier 1 — Contradictions & dropped direction/mode routing
1. **Directional `DL-1` (Option A) and `OP-3` in `core/.../cues/CueLibrary.kt`:**
   - Added `OP3_ELBOW_ANGLE_MIN_THRESHOLD = 60.0` and pre-cached directional constants (`DL1_TOO_FAR_FORWARD_*`, `DL1_TOO_FAR_BACK_*`, `OP3_BENT_ELBOWS_*`), all within `CUE-8` limits (live `≤ 6` words, between-rep `≤ 12` words, tips `≤ 25` words) and registered in `allCacheablePhrases()` (`CUE-9`).
   - Changed the base `DL-1` `CueEntry` (used when direction is unknown/mixed) to neutral `"Center bar over mid-foot."` / `"Center the bar over the middle of your foot."` so no caller without a sign can emit a wrong-direction cue.
   - Added `directionalLiveCueFor`, `spokenLiveCueFor`, `directionalTipFor`, and `spokenTipFor` (preserving directional asymmetry between-rep cues on 3rd-rep escalation).
2. **`core/.../cues/CueArbiter.kt`:**
   - Routed setup/eccentric cues (including muted-fault rep-card text) through `CueLibrary.spokenLiveCueFor` and 3rd-rep escalation through `CueLibrary.spokenTipFor`.
3. **`core/.../rules/FaultDisplayNames.kt`:**
   - Added `consensusMeasuredValueForFault(faultId, values)` so dual-unit `OP-3` (`< 60` cm horizontal offset vs. `≥ 60` deg elbow angle) returns `null` when both modes occur in one set.
   - Updated `DL-1` (`< 0` `"Bar started too far back (behind mid-foot)"` → `"Roll the bar slightly forward over your mid-foot (shoelaces)."`, `> 0` `"Bar started too far forward (over your toes)"` → `"Roll the bar slightly back over your mid-foot (shoelaces)."`, `null` neutral) and `OP-3` (`≥ 60` bent elbows, `0 < v < 60` forward bar, `null` neutral) across `directionalTitleFor`, `shortLabelForFaultId`, `directionalCueFor`, `plainEnglishObservation`, and `visualCoachingGuideFor`, preserving valid non-symptom AI `fallbackTitle` / `fallbackCue` when `measuredValue` is `null`.
   - Narrowed the generic `"midfoot"` fallback filter to `"bar over midfoot"` / `"bar over mid-foot"`, neutralized legacy `sanitizeUserText` `"Primary focus: Bar over midfoot."`, and added `"bar wasn't centered"` / `"overhead lockout"` to `SYMPTOM_ONLY_CUE_PREFIXES`.
   - Split merged `visualCoachingGuideFor` entries (`SQ-3` vs `SQ-7`, `BP-2` vs `BP-6`, `OP-4` vs `OP-6`) and made `greenHowToFix` directional for `SQ-11`, `BP-8`, and `OP-8`.
4. **Caller forwarding & offline rules-only reports:**
   - `core/.../rules/NextSetFocusBuilder.kt` & `app/.../ui/FormCoachApp.kt`: include `IssueSource.BOTH` alongside `IssueSource.MEASURED` when reading phone-measured direction.
   - `app/.../ui/FormCoachApp.kt`: pass `measuredValue = issueMeasuredValue` into `IssueBeforeAndFaultComparisonCard`; use `consensusMeasuredValueForFault` for grouped fault values; preserve valid non-symptom AI `correctionCue` on AI-only overlays for directional faults (`DL-1`, `OP-3`, `SQ-11`, `BP-8`, `OP-8`) instead of overwriting with `built.cue`.
   - `app/.../ui/VideoIssueTargets.kt`: switch to `consensusMeasuredValueForFault`.
   - `app/.../gemini/GeminiClient.kt` (`RulesOnlyReportBuilder`): use `consensusMeasuredValueForFault` instead of rep 1's `measuredValue`, populate `whyItMatters` via new `FaultDisplayNames.whyItMattersFor` (instead of duplicating `cueEntry.tip`), and use `pairs.maxOf { severity }`.

### Tier 2 — Accuracy, overlay & context alignment
- `core/.../overlay/RepAnnotationBuilder.kt`: updated `setupBackAngle` (`DL-4` / `DL-5`) to draw a horizontal dashed reference segment with `LEGEND_HORIZONTAL` matching `Geometry.backAngle` (`0°` flat, `90°` upright), and routed `cueFor` fallback through `CueLibrary.spokenTipFor`.
- `DL-2`: aligned tip, `directionalCueFor`, and visual guide on `"shoulder blades"` over the bar (removing the `"ahead"` vs. `"just in front"` contradiction).
- `SQ-1`: updated cue wording to `"Sit deeper — hip crease to knee level."` / `"Sit deeper until your hip crease reaches knee level."`.
- `BP-8`: changed title from `"Uneven press or elbow flare"` to `"Uneven press or tilted lockout"` (matching `OP-8` and what `RulesEngine` measures).
- `core/.../gemini/GeminiContract.kt`: updated `DL-1` prompt example and rule description to Option A (both forward and behind mid-foot).
- `FaultDisplayNames.positiveHighlightsForSet`, `GeminiClient.kt`, and `FormCoachApp.kt`: check `notMeasuredFaultIds` across all praised lift checks when a check is not evaluated on every counted rep.

### Tier 3 — Clarity, jargon & consistency polish
- `core/.../overlay/FaultEvidenceCalculator.kt`: replaced `"caudal"` labels on `BP-1` with `"below shoulder"` and normalized `DL-1` tag/label to `"Mid-foot"` / `"mid-foot"`.
- `core/.../overlay/CorrectedPoseGhostCalculator.kt`: `"midfoot"` → `"mid-foot"`, `"front delts"` → `"front shoulders"`.
- `CueLibrary.kt` & `FaultDisplayNames.kt`: replaced `"knurl"`/`"knurling"` with `"grip rings"`, `"sternum"` with `"chest"`/`"lower chest"`, `"front delts"` with `"front shoulders"`, `"out of the hole"` with `"out of the bottom"`, `"SSB pad"` with `"pad"`, `"Glutes lifted"` with `"Hips lifted"`, clarified `DL-11`'s ambiguous pronoun (`"wait until it clears your knees to bend them"`), and normalized `OP-3` tip `"midfoot"` → `"mid-foot"`.

## 2. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 496/496 passed in 66 classes (0 failures, 0 errors, 0 skipped; +6 new tests) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 95.68% (17,570/18,364), INSTRUCTION 92.02% (124,810/135,631), BRANCH 76.09% (10,519/13,824), COMPLEXITY 66.02% (6,351/9,620), METHOD 85.15% (2,872/3,373), CLASS 98.53% (335/340) |
| `:core:evalSavedSets` | PASS | 66/71 shown rep count; 0 regressions against baseline |
| `:app:testDebugUnitTest` | PASS | 265/265 passed in 35 classes (0 failures, 0 errors, 0 skipped; +1 new test) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 266,126,996 bytes (253.8 MiB), SHA-256 `3109fe5dda22c3dc…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries stored uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

## 3. Not run

- **`:app:connectedDebugAndroidTest` (full suite)** — not run (launches `MainActivity` against live Room DB/DataStore; skipped against the owner's personal Pixel 9). Manual emulator command:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```
- **On-device install & live check** — not yet installed on Pixel 9; `CueAudioEngine` will automatically synthesize the 8 newly added cached phrases into `.wav` files on next launch (`CUE-9`).

## 4. Known gaps & Section 19 items encountered

- `RulesEngine` `DL-1` (`±5.0 cm` threshold) was kept unchanged by design; evaluating whether negative (`< -5 cm`) `DL-1` detections are mostly pose noise (since the shin blocks the bar behind the ankle) is deferred to a separate threshold check if desired.
- Side-view `OP-3` in `RulesEngine` still applies `abs()` to `shoulderToBarOffsetCm`; preserving the sign for rare behind-the-shoulders lockouts is deferred as a minor follow-up.
- Existing stored `coach_reports` JSON rows on the phone retain their previously saved `title`/`correctionCue`/`whyItMatters` text for `VISUAL` issues, while live video-tab `Form Checks` cards, `MEASURED`/`BOTH` cards, `NextSetFocusBuilder`, and `IssueBeforeAndFaultComparisonCard` re-resolve from the updated `FaultDisplayNames` / `CueLibrary` immediately on display.
