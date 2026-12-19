# Milestone M_DEPTH3 — Depth Step 2, Files API Sharp Bottom Keyframes & Missed-Attempt JSON Fix

- **Date:** 2026-12-18
- **Owner approval:** 2026-12-18 7:32 PM (Build 6 of the Dec 18 six-build sequence, including ~$1.00–$1.20 inside the remaining `$1.41` of the `$8.00` depth cap to test sharp bottom stills on the three Dec 17 side-view planned-depth squats)
- **Requirements implemented:** `DPT-6` (new), `GEM-3`, `REC-4`, `REC-5`, Section 9.4, Section 0 #3, `CUE-7`

---

## 1. What Was Built (by Requirement ID)

### Section 0 #3 — Named Settings Constant
- **`core/.../config/Thresholds.kt`**: Added `gemMaxPhaseStills: Double = 24.0` (`maxPhaseStills: Int`, surfaced in Settings → Threshold Editor under `"Gemini & Storage"`, wired through `ReviewOverlayThresholds`, `toMap`, getter, and `fromMap`).

### `GEM-3`, `REC-4`, `REC-5` — Files API Sharp Bottom Keyframes & Trimmed-Clip Seek Offset
- **`core/.../gemini/GeminiContract.kt` (`PhaseStillSelector`)**:
  - On Gemini Files API uploads (`usesFilesApi = true`), the JSON request body carries no inline base64 video bytes, so the legacy 6 MB / 12 MB inline byte-size cutoffs no longer drop or truncate keyframes. `selectIndices(...)` attaches up to `maxPhaseStills` (default `24`), prioritizing every rep's `RepKeyframe.MID_POINT_OR_BOTTOM` still first and filling remaining slots evenly across the set in chronological order.
  - On inline base64 uploads (`usesFilesApi = false`), preserves payload safety: clips `> 12 MiB` omit stills, and clips `> 6 MiB` cap at `12` stills (again prioritizing every rep's bottom still first).
- **`app/.../gemini/GeminiClient.kt`**:
  - Added `maxPhaseStills: Int = ThresholdConfig.DEFAULTS.maxPhaseStills` to `DebriefRequest`.
  - Wired `PhaseStillSelector.selectIndices` into both `GeminiRequestPayloadBuilder.buildGenerateContentJson` (using `cleanUploadedUri != null`) and `buildRedactedInspectorPreview` (using `previewVideoLen >= filesApiMinFileMb * 1 MiB`) so `keyframesCount` reflects the real sent count.
- **`app/.../pipeline/VideoProcessor.kt`**:
  - Added `clipOriginRawMs: Long = 0L` to `extractPhaseStillsForReps(...)` so re-analysis of trimmed clips decodes `OPTION_CLOSEST` at `(rawTsMs - clipOriginRawMs).coerceAtLeast(0L) * 1000L` (`REC-5`) while keeping `ExtractedPhaseStill.rawTimestampMs = rawTsMs` in raw recording time (`REC-4`).
- **`app/.../pipeline/OfflinePosePass.kt`**:
  - Forwarded `maxPhaseStills` into `DebriefRequest` at both `processRecordedSet` and `reanalyzeExistingSetUnguarded`.
  - In `reanalyzeExistingSetUnguarded`, passes `clipOriginRawMs = setEntity.trimmedStartMs.coerceAtLeast(0L)` and, on `SetAnalysisSource.PLATE_TRACKED` sets, uses stored counted plate reps' `phaseTimestampsJson` whenever `storedPlateTimestamps.size > bodyRepTimestamps.size` so occluded side-view squats (where body tracking missed reps) get sharp `OPTION_CLOSEST` bottom stills for every plate-tracked rep.

### Section 9.4 — Missed-Attempt Rep-Number Non-Overwrite
- **`core/.../gemini/KinematicJsonBuilder.kt`**:
  - Changed `evalByRep` to `ruleEvaluation.repEvaluations.filter { it.counted && !it.isFailedRep }.associateBy { it.repNumber }` so a missed/failed attempt sharing a `repNumber` never overwrites the real counted rep's `fault_flags` or `not_evaluated` list in the Kinematic JSON.

### `DPT-6`, `CUE-7` — Depth Step 2 UI (AI Depth Call on Side Squat Rep Cards + Rear-View Note)
- **`app/.../ui/FallbackComponents.kt` (`RepCardDepthTexts`)**:
  - Added `DEPTH_HIGH_AI_REVIEW = "Depth: high (AI review)"` and `REAR_VIEW_DEPTH_NOTE = "Depth can't be judged from this camera angle — film from the side for a depth check."`.
  - Added `aiHighDepthRepIndices(reportMode, issues)` (ignores `rules_only` reports and legacy `IssueSource.MEASURED` echoes of old phone depth numbers), `depthLineForRep(...)` (shows `DEPTH_HIGH_AI_REVIEW` only on side/oblique reps flagged by the AI review; unflagged reps stay `DEPTH_NOT_MEASURED`, never praising depth), and `rearViewDepthNote(...)`.
- **`app/.../ui/FormCoachApp.kt` (`PostSetReviewScreen`)**:
  - Computes `reviewCameraViewAngle` (via `SquatVariantClassifier.dominantViewAngle`) and `aiDepthHighRepIndices`.
  - Renders `review_rear_view_depth_note` on front/rear Back Squat reviews while `phoneMeasuresSquatDepth` is off.
  - Renders `"Depth: high (AI review)"` (amber, `rep_depth_ai_high_<n>`) on AI-flagged side/oblique squat reps and `"Depth: not measured"` (`rep_depth_not_measured_<n>`) on all other unmeasured squat reps.

---

## 2. Paid Sharp-Bottom-Stills Verification (Dec 17 Side-View Planned-Depth Squats)

Run through the exact production `M_DEPTH3` code path (`OfflinePosePass.reanalyzeExistingSet` -> `GeminiRequestPayloadBuilder` -> `RealGeminiClient`, `gemini-4-carbon`, `fps = 8`, `MEDIA_RESOLUTION_LOW` video + `MEDIA_RESOLUTION_MEDIUM` stills, `thinkingLevel = NONE` default, `cacheControl = OFF`, `SquatDepthMode.PARALLEL`, `previousSet = null`, real 768 px exact-frame JPEGs extracted at stored plate-tracked `phaseTimestamps`).

| Set (Dec 17, side view) | Owner label | Clip size | `M_DEPTH2` baseline (3 runs, **0 stills**) | `M_DEPTH3` Pass 1 (**20–24 stills**, exact plate bottoms) | Input / Output tokens (vs `M_DEPTH2`) | Latency & Cost |
|---|---|---|---|---|---|---|
| **Set 141** (9:51 PM, 5 reps) | Clearly high | 10.42 MiB | `obs=5` x3; `SQ-1`: `[1..5]` x3 (**15/15**) | **20 stills / 5 bottoms**; `obs=5`; `SQ-1 (VISUAL)`: **`[1, 2, 3, 4, 5]` (5/5)**; `HIGH_BAR` | `42,879 / 836` (vs `31,486 / 807`) | `96.1 s`, **`$0.1882`** |
| **Set 142** (9:55 PM, 6 reps) | Slightly above parallel | 13.05 MiB | `obs=6` x3; `SQ-1`: `[1]`, `[1,2,3]`, `[1,2,3]` (**7/18**) | **24 stills / 6 bottoms**; `obs=6`; `SQ-1 (VISUAL)`: **`[1]` (1/6)**; Pass 2 timed out (`250.9 s`, 2x 120 s read timeout -> `rules-only`, `$0.00` confirmed + `$0.50` timeout allowance) | `50,428 / 1,138` (vs `36,798 / 825`) | `34.3 s`, **`$0.2245`** |
| **Set 143** (9:59 PM, 6 reps) | Parallel | 12.89 MiB | **`obs=5` x3 (miscount!)**; `SQ-1`: `none` x3 (**0/18**) | **24 stills / 6 bottoms**; **`obs=6` (fixed!)**; `SQ-1`: **`none` (0/6 false alarms, no depth praise)** | `50,279 / 920` (vs `36,645 / 609`) | `70.1 s`, **`$0.2195`** |

- **Spend & cumulative depth-test ledger:** **`$0.6322`** confirmed billed across the 3 Pass 1 calls + **`$0.5000`** conservative timeout allowance on Pass 2 `set 142` -> cumulative depth-test ledger **`$7.7223 / $8.00`** (`$0.2777` below cap; safety cap halted Pass 2 before `set 143`).
- **Key findings:**
  - Every rep of `sets 141..143` now delivers a sharp 768 px bottom still via Files API (`+568` tokens/still = `+$0.046–$0.055`/review uncached at 20–24 stills, matching `CostEstimator` `560` tokens/image + caption).
  - Kept **5/5** catches on clearly-high `set 141`, kept **0/6** false alarms (and zero depth praise) on parallel `set 143`, and fixed `set 143`'s rep count (`5 -> 6`).
  - Did **not** make borderline slightly-above-parallel `set 142` jump to 6/6 at 0 thinking tokens (`1/6` in Pass 1 vs `6/6` observed earlier under `Detailed Re-Analysis` `MEDIUM` thinking with 7,254 thought tokens). Because `PhaseStillSelector` prioritizes `MID_POINT_OR_BOTTOM` stills first, lowering `gemMaxPhaseStills` in Settings (e.g. `6`–`8`) can keep every rep's bottom still at ~1/4 the extra still token cost if desired.

---

## 3. Mutation Check & Section 15.2 Gate Results

### Mutation Check (`scratch/m_depth3/mutate.py`)
- **15 / 15 non-equivalent breaks caught; byte-identical restore = `True`** across all 8 modified production files (`Thresholds.kt`, `KinematicJsonBuilder.kt`, `GeminiContract.kt`, `GeminiClient.kt`, `VideoProcessor.kt`, `OfflinePosePass.kt`, `FallbackComponents.kt`, `FormCoachApp.kt`).

### All 8 Section 15.2 Gates (`--rerun-tasks --no-daemon`, `3m 10s`, `61 actionable tasks: 61 executed`)
| Gate | Command / Metric | Result |
|---|---|---|
| 1. Core unit tests | `:core:test` | **PASS — 420/420** across 55 test classes (`+3` new in `PhaseStillsAndMissedRepJsonTest`; 0 failures, 0 skipped) |
| 2. Core coverage | `:core:jacocoTestReport` + `:core:jacocoTestCoverageVerification` | **PASS — LINE 94.97%** (`15,811 / 16,648`), INSTRUCTION **91.45%** (`112,416 / 122,932`), BRANCH **74.14%** (`9,004 / 12,145`), METHOD **84.87%** (`2,592 / 3,054`), CLASS **99.06%** (`316 / 319`) |
| 3. Saved-set eval | `:core:evalSavedSets` | **PASS — 0 regressions** against `eval/baseline.json` (`v6`, `65/71` shown count right) |
| 4. App unit / Robolectric tests | `:app:testDebugUnitTest` | **PASS — 232/232** across 32 test classes (`+4` new in `DepthStep2AndStillsRobolectricTest`; 0 failures, 0 skipped) |
| 5. Debug APK assembly | `:app:assembleDebug` | **PASS** — `263,144,397` bytes (`251.0 MiB`), SHA-256 `9fe9a31981839b7dce36a49feca3efa215359675dccd21ff7003768e26c0b90b` |
| 6. 16 KB ELF alignment | `:app:verify16KbAlignment` | **PASS** (all 7 `arm64-v8a` `.so` stored uncompressed, `PT_LOAD p_align=0x4000`) |
| 7. No AGPL dependencies | `:app:checkNoAgplDependencies` | **PASS** |
| 8. No real media in repo | `:app:checkNoRealMediaInRepo` | **PASS** |

---

## 4. Pixel 9 Install & Not Run

### Pixel 9 Install (2026-12-18 11:39 PM, owner-approved)
- **Device:** Pixel 9 (`adb-4B080DLAQ001CS-iLCVOc._adb-tls-connect._tcp`), APK `scratch/m_depth3/app-debug-m_depth3.apk` (`263,144,397` bytes, `versionCode = 13`, SHA-256 `9fe9a31981839b7dce36a49feca3efa215359675dccd21ff7003768e26c0b90b`).
- **Backups:** `scratch/m_depth3/phone_before_install` (force-stopped before pull; `integrity: ok`, `15` tables, `136` sets, `281` reviews, `max set id = 145`, `636` files) and `scratch/m_depth3/phone_after_install` (force-stopped after launch & pull).
- **Install & cold launch:** `adb install --no-streaming -r` -> `Success` (`lastUpdateTime=2026-12-18 23:39:43`, no DB migration). Cold launch `am start -W -n com.example.formcoach/.MainActivity` -> `Status: ok`, `TotalTime: 1564 ms`, PID `18983` alive after 5 s; `0` crashes/ANRs in `logcat -d -t "12-18 23:39:15.000"` (`scratch/m_depth3/logcat_install.txt`).
- **Post-install DB & Settings diff:** `settings` byte-identical (`52,765 -> 52,765` bytes); `integrity: ok`; `135` of `136` sets completely unchanged. On newly recorded `set 144` (2026-12-18 22:55:35), the routine first-launch offline landmark-only history repair (`repair_logic_version_set_144 = 25`, `PLT-7`, `$0.00`, zero Gemini calls) ran automatically, producing identical reps (`[(1, 1, 68.32), (2, 1, 55.57), (3, 1, 63.7), (4, 1, 52.19), (4, 0, 39.77)]`), identical `rules-only` summary and carried-over `UnknownHostException` notice (`coach_reports` row `292`, `281 -> 282`), `video_duration`/`trimmed_end` `35357 -> 35367` ms, and 2 refreshed snippet files (`636 -> 638`). App left force-stopped cleanly.

### Not Run
1. **On-device visual spot-check of `DPT-6` screens** — the Pixel 9 was asleep/locked (`mDreamingLockscreen=true`, `trusted=false`) during install. Manual steps once unlocked:
   - Open Dec 17 9:51 PM (`set 141`, side view) -> Details tab -> confirm `"Depth: high (AI review)"` (amber) on reps 1–5.
   - Open Dec 17 9:59 PM (`set 143`, side view) -> Details tab -> confirm `"Depth: not measured"` on all reps with no false high flags.
   - Open Dec 17 9:46 PM (`set 140`, behind view) -> confirm `"Depth can't be judged from this camera angle — film from the side for a depth check."` and `"Depth: not measured"` on all reps.
2. **`:app:connectedDebugAndroidTest`** — not run on the owner's personal Pixel 9 to preserve live user data; UI and pipeline integration verified via Robolectric (`232/232`).

---

## 5. Known Gaps & PRD Section 19 Items

- **Initial set-end AI review order on brand-new occluded side squats (`OfflinePosePass.processRecordedSet`):** Automatic plate tracking still runs after the initial set-end Gemini debrief, so on a brand-new occluded side squat where body tracking finds 0 reps, the first set-end review still sends 0 plate stills until the lifter runs **Re-analyze** (where `reanalyzeExistingSetUnguarded` now extracts all stored plate-tracked stills). Reordering plate search before the initial set-end AI review is a future follow-up if desired.
- **Borderline slightly-above-parallel depth sensitivity without thinking:** Sharp bottom stills at 0 thinking tokens caught `1/6` on `set 142` (same range as `M_DEPTH2` without stills, vs `6/6` under `MEDIUM` thinking), and Pass 2 only got 1 run per set before the conservative `$8.00` cap halted after a transient 2x 120 s Gemini API timeout.
- **Section 19 items encountered:** None new; `v1beta` `Part.mediaResolution` (`MEDIA_RESOLUTION_LOW` video + `MEDIA_RESOLUTION_MEDIUM` stills) and Files API URI + inline image parts worked cleanly live against `gemini-4-carbon`.
