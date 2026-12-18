# Milestone M_CUE2 — Honest Squat Heels & Stand-Tall Checks + Per-Rep Visibility Gate (`SQ-4`, `SQ-6`, `CUE-6`, `CUE-7`, `FRM-9`, `GEM-2`, `OVL-1`, `OVL-7`)

**Date:** 2026-12-18  
**Owner approval:** 2026-12-18, 11:43 AM ("let's go with option 1" + follow-up 47-squat relative-`SQ-6` study on the Build 3 plan posted at 11:27 AM and clarified at 11:38 AM).  
**Requirement IDs:** `SQ-4`, `SQ-6`, `CUE-6`, `CUE-7`, `FRM-9`, `GEM-2`, `OVL-1`, `OVL-7`, Section 7.2.2, Section 0 #3.

---

## 1. What was built

Three coordinated changes mirror `M_DEPTH2` cleanly across `:core` and `:app` so the phone stops speaking or flagging unreliable squat heel-lift (`SQ-4`) and fixed-165° lockout (`SQ-6`) readings and stays silent on live form cues whenever pose tracking drops out mid-rep:

### 1. Named Settings switches for phone `SQ-4`, `SQ-6`, and per-rep pose visibility (`Section 0 #3`, `Thresholds.kt`)
- `sq4PhoneHeelsEnabled = 0.0` (Back Squat, `phoneMeasuresSquatHeels = >= 0.5`) — off by default.
- `sq6PhoneLockoutEnabled = 0.0` (Back Squat, `phoneMeasuresSquatLockout = >= 0.5`) — off by default.
- `liveCueMinRepPoseSeenFraction = 0.80` (Cue Engine; `0.0` disables the per-rep visibility gate) — matches `FRG-2`'s poor tracking line (`80%`).
- All three are exposed in Settings → Threshold Editor and reset cleanly via **Reset to Defaults**.

### 2. `SQ-4` (heels) and `SQ-6` (stand tall) as "not measured" by default (`SQ-4`, `SQ-6`, `CUE-6`, `GEM-2`, `OVL-1`, `OVL-7`)
- **Rules (`RulesEngine.kt`):** Added `SquatHeelsNotMeasured` (`SQ-4:heels_not_measured`) and `SquatLockoutNotMeasured` (`SQ-6:lockout_not_measured`). When the switches are off, every squat rep from `SIDE`, `FRONT_REAR`, and `OBLIQUE` views records those entries with no `SQ-4`/`SQ-6` flag and no duplicate `SQ-4:front_rear_view`/`oblique_view`, while preserving `SQ-4:occlusion` / `SQ-6:occlusion` for `CUE-7`.
- **Spoken cues (`LiveCoachingSession.kt`, `CueArbiter.kt`):** Mode B live eccentric heel check requires `thresholds.phoneMeasuresSquatHeels && activeCameraViewAngle == CameraViewAngle.SIDE`. `CueArbiter.cleanRepUnknownReason` checks `SquatDepthNotMeasured`, `SquatHeelsNotMeasured`, and `SquatLockoutNotMeasured` so `"Good."` is suppressed when any squat check is unmeasured while `"Better."` still fires when a checked fault improves.
- **UI, drawings, and praise (`FallbackComponents.kt`, `FormCoachApp.kt`, `TrendsComponents.kt`, `FaultDisplayNames.kt`, `TrendsCoachingSummaryCalculator.kt`, `GeminiClient.kt`, `RepAnnotationBuilder.kt`, `FaultEvidenceCalculator.kt`):**
  - `RepCardDepthTexts.heelsAndLockoutLine` renders `"Heels & stand tall: not measured"` (testTag `rep_checks_not_measured_<repIndex>`) alongside `"Depth: not measured"` and shows `"No flags"` in place of `"✓ Clean rep"`.
  - `RepAnnotationBuilder` and `FaultEvidenceCalculator` (`drawingHiddenReason`, `presentable`, `compute`) suppress pose-derived `SQ-4`/`SQ-6` drawings on both the Video tab and Coach issue cards, showing plain-English reasons instead.
  - Rules-only positives, Set Review fallback positives, and Trends summaries omit heel praise whenever `SQ-4` is not measured.
- **Gemini request & Room sync (`GeminiContract.kt`, `OfflinePosePass.kt`):**
  - `SquatDepthContext` carries `heelsMeasuredOnPhone` and `lockoutMeasuredOnPhone`; `GeminiDynamicPromptBuilder.squatDepthSection` appends `SQUAT_HEELS_NOT_MEASURED_LINE` and `SQUAT_LOCKOUT_NOT_MEASURED_LINE` so Gemini judges heels and lockout visually rather than inferring them from JSON hip/knee angles.
  - `OfflinePosePass.storedNotEvaluated` writes `SQ-1`/`SQ-4`/`SQ-6` not-measured entries onto every counted squat rep (including plate-tracked reps without body tracking); `squatRuleChanged` re-syncs saved non-plate squat reps when re-analysed under the current switches without rewriting history on install.

### 3. Per-rep body-visibility gate on live form cues (`CUE-7`, `FRM-9`)
- **`FormCueGate.poseSeenFractionInWindow(frames, startMs, endMs)`:** computes the share of raw camera frames (`recordedFrames`, never `rep.frames` which drops `numPosesDetected == 0` frames) in which a pose was detected.
- **`LiveCoachingSession.kt`:** gates both between-rep pause cues (`repStartMs..repEndMs`) and Mode B eccentric cues (`minOf(eccFirst, now - 1000ms)..now`) on `repPoseSeenFraction >= thresholds.liveCueMinRepPoseSeenFraction` (and skips `numPosesDetected == 0` frames when accumulating `currentEccentricFrames`). When below threshold, live form cues are suppressed and logged as `low_rep_pose_visibility` (`delivered = false`, `lowConfidence = true`) while rep counting continues normally.

---

## 2. Verification, 47-Squat Live Replay & Mutation Check

- **Core tests (`SquatHeelsAndLockoutNotMeasuredTest`, 6 tests + 8 updated core test files):** Settings defaults & descriptors, `SQ-4`/`SQ-6` across all camera views + occlusion preservation + switch-on parity, Mode A & Mode B silence, per-rep visibility gate on between-rep & Mode B eccentric cues preserving rep count, drawings/praise/Trends/Gemini prompt & kinematic JSON.
- **App Robolectric tests (`HeelsAndLockoutNotMeasuredRobolectricTest`, 3 tests + 4 updated app test files):** `OfflinePosePass` Room storage + rules-only no-heel-praise + Gemini request lines + independent heels-only & all-on legacy re-analysis sync; Review screen rep card UI showing `"Heels & stand tall: not measured"` & `"No flags"`; occluded live squat persisting `low_rep_pose_visibility` in Room `cue_logs` while counting reps aloud.
- **Mutation check (`scratch/m_cue2/mutate.py`, `scratch/m_cue2/mutation_summary.txt`):** **`22/22`** non-equivalent deliberate breaks caught across `Thresholds.kt` (M1–M3), `RulesEngine.kt` (M4–M7), `FormCueGate.kt` (M8), `LiveCoachingSession.kt` (M9–M11), `CueArbiter.kt` (M12–M13), `FaultDisplayNames.kt` (M14), `TrendsCoachingSummaryCalculator.kt` (M15), `RepAnnotationBuilder.kt` (M16), `FaultEvidenceCalculator.kt` (M17), `GeminiContract.kt` (M18), `OfflinePosePass.kt` (M19–M20), `GeminiClient.kt` (M21), and `FallbackComponents.kt` (M22), with SHA-256 byte-identical restore verified.
- **Mac live replay across all 47 saved squats (`scratch/m_cue2/sq6_study_raw.jsonl`):**
  - Pre-`M_CUE2` spoken form cues: **72** (`SQ-4 = 10`, `SQ-6 = 8`, other = `54`).
  - Post-`M_CUE2` spoken form cues: **47** (`SQ-4 = 0`, `SQ-6 = 0`, other = `47`), with **20** per-rep low-visibility suppressions across 9 sets (`sets 3, 56, 85, 112, 119, 120, 131, 141, 142`).
  - Dec 17 problem sets: `9:46 PM` (`set 140`, bogus `SQ-6` + `"Better."`) → silent; `9:55 PM` (`set 142`, bogus `SQ-6` ×2 + `SQ-4` ×2) → silent (`4` occluded reps caught); `9:51 PM` (`set 141`, bogus `SQ-4`) → `SQ-4` removed, `1` occluded rep suppressed, clean rep's `SQ-3` kept; `9:38 PM` (`set 138`) → bogus `SQ-6` ×2 removed, real hip shift (`SQ-11`) + `"Better."` kept.
- **Read-only 47-squat relative-`SQ-6` follow-up study (`sq6_relative_study.md`):** Comparing the full between-rep standing peak against each set's settled pre-rep-1 median drops false flags from `43/171` reps (`17` sets) to `0/128` well-tracked inter-rep transitions at `≥ 8°` (`1/128` at `≥ 5°`). However, all 47 saved squats contain zero real short-lockout reps (all 11 past AI lockout mentions echoed the phone's `SQ-6` flag as `source = "both"`/`"measured"`), so `SQ-6` stays `"not measured"` until 1 short deliberate test set verifies the catch threshold.

---

## 3. Section 15.2 Gate Results

All eight gates run together with `--rerun-tasks` (`BUILD SUCCESSFUL in 3m 1s`, `61 actionable tasks: 61 executed`; log `scratch/m_cue2/gates.log`):

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | **PASS** | **410/410** passed in 53 classes (0 failures, 0 errors, 0 skipped; +6 new vs `M_START1`'s 404) |
| `:core:jacocoTestCoverageVerification` + report | **PASS** | **LINE 94.97%** (15,638/16,467), INSTRUCTION 91.41% (111,414/121,881), BRANCH 74.03% (8,896/12,017), COMPLEXITY 63.81% (5,392/8,450), METHOD 84.49% (2,549/3,017), CLASS 99.05% (312/315) |
| `:core:evalSavedSets` | **PASS** | **No regressions** against `v6` baseline (`74` sets / `71` scored; shown rep count **65/71**) |
| `:app:testDebugUnitTest` | **PASS** | **222/222** passed in 29 classes (0 failures, 0 errors, 0 skipped; +3 new vs `M_START1`'s 219) |
| `:app:assembleDebug` | **PASS** | `app-debug.apk` **263,046,093 bytes (250.9 MiB)**, SHA-256 `3971d817dcf5c7eeee807fb107e771ccd333edac53411d9b2636e1b75fa65b0a` (copied to `scratch/m_cue2/app-debug-m_cue2.apk`) |
| `:app:verify16KbAlignment` | **PASS** | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, `PT_LOAD p_align=0x4000` |
| `:app:checkNoAgplDependencies` | **PASS** | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | **PASS** | 0 real media files in git |

---

## 4. Known gaps & Not run

### Known gaps
1. **Saved sets keep their stored `SQ-4`/`SQ-6` flags until re-analysed or re-measured.** Installing `M_CUE2` rewrites nothing in the database; any old squat set keeps its stored flags until the user triggers **Re-analyze** or **Re-measure from Barbell Plate**.
2. **`SQ-4` and `SQ-6` remain unmeasured on the phone.** Re-enabling a personal-start `SQ-6` rule awaits 1 short deliberate test squat set (2 tall reps + 2 intentionally soft-lockout reps) to verify the catch threshold on real video (`sq6_relative_study.md`).
3. **Per-rep visibility gate counts raw frames with `numPosesDetected > 0`**, not per-joint visibility for individual checks (which remains handled by `RulesEngine`'s `POSE-5` per-joint visibility gating and `CUE-7` occlusion check).

### Not run (manual steps)
1. **Live gym recording check on Pixel 9 (`M_CUE2` is installed; awaits next recorded gym squat):**
   - Open an existing squat set in History → Reps & Speed (stored flags untouched); open Settings → Threshold Editor → confirm `sq4PhoneHeelsEnabled = 0`, `sq6PhoneLockoutEnabled = 0`, `liveCueMinRepPoseSeenFraction = 0.80`.
   - Record one new squat set from the side (partially occluded by the 45 cm plate) and one from behind; verify neither speaks `"Heels lifted"` or `"Stand all the way up"`, verify rep cards show `"Depth: not measured"` and `"Heels & stand tall: not measured"`, and verify occluded reps stay silent on form cues while counting reps aloud.
2. **`:app:connectedDebugAndroidTest`** — not run. Manual command when the Pixel 9 is connected and unlocked:
   ```bash
   ./gradlew :app:connectedDebugAndroidTest
   ```

---

## 5. Open PRD Section 19 items encountered

- **Section 19 #1 (real-gym calibration & eval growth):** tuning a personal-start `SQ-6` catch threshold requires at least one real squat set containing deliberate short lockouts, as none of the 47 saved squat sets had a verified short lockout (`sq6_relative_study.md`).

---

## 6. Pixel 9 install (2026-12-18)

Owner approved installing `M_CUE2` on 2026-12-18 at 3:49 PM.

- **Install:** `adb install --no-streaming -r scratch/m_cue2/app-debug-m_cue2.apk` (SHA-256 `3971d817dcf5c7eeee807fb107e771ccd333edac53411d9b2636e1b75fa65b0a`) onto Pixel 9 (`4B080DLAQ001CS`, `lastUpdateTime=2026-12-18 15:50:52`). Pre-install backup `scratch/m_cue2/phone_before_install` (0 diffs vs `scratch/m_start1/phone_after_install`), cold launch for 8 s with 0 crash lines (`scratch/m_cue2/logcat_install.txt`), force-stopped cleanly, post-install backup `scratch/m_cue2/phone_after_install`.
- **Post-install diff:** **0 diffs** across all 15 SQLite tables (`134` sets, `279` reviews, integrity `ok`), **0 files added/removed** (`639` files in `files/sets`), DataStore settings **byte-identical** (`52,765` bytes). Live gym check awaits the next recorded squat workout.
