# Milestone M_VAR1 — Reliable Squat Variation Tags (`VAR-1`, `VAR-2`, `VAR-3`, `VAR-4`, `SQV-1..3`, `GEM-2`, `CUE-7`)

**Date:** 2026-12-18  
**Owner approval:** 2026-12-18, 6:13 PM ("2. Yes, I approve the plan. Yes, update set 1 from that same workout so both sets stay grouped together" on Option A).  
**Requirement IDs:** `VAR-1`, `VAR-2`, `VAR-3`, `VAR-4`, `SQV-1`, `SQV-2`, `SQV-3`, `GEM-2`, `CUE-7`, Section 0 #3.

---

## 1. What was built

Four coordinated changes prevent the phone and single-set AI hallucinations from mis-tagging squats (such as Dec 7 `set 106` false `BOX_BARBELL`, Dec 17 `sets 141/142` false `SSB`, and Dec 17 `set 138` false `BOX_BARBELL` from a rack attachment):

### 1. Named Settings thresholds (`Section 0 #3`, `Thresholds.kt`)
- `sqPhoneVariantAutoDetectEnabled = 0.0` (`Back Squat`, `phoneAutoDetectsSquatVariant = >= 0.5`): turns off on-device kinematic `SSB` and `BOX_*` auto-guessing by default (`1.0` re-enables the legacy detector).
- `sqAiVariantConfirmSets = 2.0` (`Back Squat`, unit `sets`, `aiSquatVariantConfirmSets`): consecutive matching AI squat reviews required in the same workout before auto-switching (`1.0` switches immediately).
- `sqAiVariantSameWorkoutMaxGapMin = 60.0` (`Back Squat`, unit `min`): max gap between adjacent squat sets in the same workout (covers real multi-set breaks up to 32 min like Nov 28 `sets 83 -> 84` while separating distinct workouts/days).

### 2. Turn off phone squat bar/box auto-guessing by default (`VAR-1`, `SQV-1`, `SquatVariantClassifier.kt`)
- When `!thresholds.phoneAutoDetectsSquatVariant`, `SquatVariantClassifier.classify` keeps the lifter's fallback/picked variation without inferring `SSB` or `BOX_*` from landmarks, while still computing `dominantViewAngle` and `estimatedBoxDepthBelowKneeCm` when the fallback itself is a box squat.
- Added `SquatVariantClassifier.normalizeAiSquatVariant(raw)` so `LOW_BAR` stays lifter-pick-only (`LOW_BAR -> HIGH_BAR`).

### 3. Withhold unpicked squat guesses from Gemini & tighten prompt (`VAR-4`, `GEM-2`, `KinematicJsonBuilder.kt`, `GeminiContract.kt`, `OfflinePosePass.kt`, `GeminiClient.kt`)
- When `liftType == BACK_SQUAT && !variantUserSelected`, `KinematicJsonBuilder.buildPayload` emits `"variant": "UNSPECIFIED"` (`UNSPECIFIED_VARIANT_JSON`) and `GeminiDynamicPromptBuilder.buildUserContextText` renders `Lift: Back Squat (not specified — judge from video)` (`UNSPECIFIED_VARIANT_PROMPT`) in both the live API request and Developer Request Inspector. Explicitly picked squats and all other lifts continue sending their variation.
- Tightened the Back Squat section of `GeminiContract.buildStaticCoachingPrefix()` so `BOX_BARBELL`/`BOX_SSB` requires visible glute/hamstring contact on a box/bench directly underneath the lifter (never rack attachments or spotter arms behind them), and `SSB` is never guessed when plates or the rack hide the shoulders and hands.

### 4. Two-consecutive-set confirmation, set-1 backfill, Room v13 & one-tap Review suggestion (`VAR-3`, `VariantReconciler.kt`, `Entities.kt`, `FormCoachDatabase.kt`, `FormCoachDao.kt`, `OfflinePosePass.kt`, `FallbackComponents.kt`, `FormCoachViewModel.kt`, `FormCoachApp.kt`, `app/build.gradle.kts`)
- **Pure-Kotlin policy (`SquatVariantPolicy.decide`):**
  - Pinned variations (`userPinnedVariant = true`, including dismissing a suggestion) are never overwritten or re-suggested.
  - `LOW_BAR` is normalized to `HIGH_BAR` and never auto-switched or suggested.
  - On an unpinned squat set whose AI review returns a different normalized variation (`SSB`, `BOX_BARBELL`, `BOX_SSB`, `HIGH_BAR`), walks contiguous same-workout squat sets (`<= 60 min` gap, excluding duplicate recordings): if `>= sqAiVariantConfirmSets` (2) consecutive sets agree, auto-switches AND returns unpinned matching set(s) in that consecutive run via `backfillSetIds` so set 1 and set 2 stay grouped together; otherwise keeps the stored variation and returns `suggestedVariant`.
- **Room schema v12 → v13 (`MIGRATION_12_13`, `versionCode = 13`):** adds nullable `sets.ai_suggested_variant` (`PRAGMA table_info` idempotent guard).
- **Pipeline wiring (`OfflinePosePass.reconcileSquatVariantWithWorkoutHistory`):** runs in `processRecordedSet`, `reanalyzeExistingSetUnguarded`, and `repairSetSegmentationFromLandmarks`, persisting `aiSuggestedVariant` and backfilling earlier unpinned matching set(s) in Room and landmark JSON.
- **One-tap Review UI (`SetAnalysisNotices.variantSuggestionNotice`, `VariantSuggestionCard`):** renders `"The AI review saw <Variation>."` with **`Switch to <Variation>`** (updates & pins `variantUserSelected = true`, clears suggestion) and **`Keep <Current>`** (`dismissCurrentSetVariantSuggestion`, pins `variantUserSelected = true`, clears suggestion so re-analysis never re-suggests or overrides it).

---

## 2. Verification, 47-Squat Replay, Pixel 9 DB Migration Dry-Run & Mutation Check

- **Chronological 47-squat Mac replay using compiled `core.jar` (`scratch/m_var1/Replay47Squats.java`, `scratch/m_var1/replay_47_squats.txt`):**
  - **0 false auto-switches** across all 47 saved squats: Dec 7 `set 106` stays `HIGH_BAR` (old phone Box eliminated); Dec 12 `sets 111 & 112` (2x consecutive AI `LOW_BAR`) stay `HIGH_BAR` with `0` suggestions; Dec 17 `sets 141 & 142` stay `HIGH_BAR` (`0` false SSB); with Dec 17 `set 138`'s original false AI `BOX_BARBELL`, `set 138` stays `HIGH_BAR` with one-tap suggestion instead of mis-tagging.
  - **8/8 multi-set `BOX_SSB` sets** (Nov 21 `44, 45, 46`; Nov 28 `83, 84, 85` across 32 min gap; Dec 5 `101, 102`) auto-switch cleanly and backfill set 1 (`44`, `83`, `101`) so every block stays grouped.
  - **1/1 standalone `BOX_SSB` set** (Nov 14 `set 11`) stays `HIGH_BAR` with one-tap suggestion `"Switch to SSB Box Squat"`.
- **Real Pixel 9 v12 → v13 DB migration dry-run (`scratch/m_var1/pixel9_v12_to_v13.db`):** upgraded a copy of the phone's 134-set v12 database idempotently (applied twice): `v12 -> v13`, `sets = 134 -> 134`, `0` non-null suggestions, `PRAGMA integrity_check = ok`.
- **Core tests (`SquatVariantPolicyTest`, 4 new + 4 updated legacy files):** Settings defaults/descriptors, default phone classifier non-guessing + picked fallbacks, 1st-set suggestion vs 2nd-set auto-switch + backfill, all policy edge cases (non-consecutive, >60 min gap, `LOW_BAR`, user pin, pinned-earlier non-backfill, duplicate recording, out-of-order, custom thresholds), `VAR-4` JSON/prompt hiding + tightened prompt wording.
- **App Robolectric tests (`SquatVariantPolicyRobolectricTest`, 4 new + 4 updated):** `MIGRATION_12_13` SQL + end-to-end Room `builderFor` v12→v13 schema check, `OfflinePosePass` unpicked request hiding + set-1 suggestion + set-2 auto-switch & set-1 DB/landmark backfill + `LOW_BAR` + picked pin, Compose Review UI `Switch` and `Keep` buttons + re-analysis non-override, DataStore persist & reset.
- **Mutation check (`scratch/m_var1/mutate.py`, `scratch/m_var1/mutation_summary.txt`):** **`16/16`** non-equivalent breaks caught across `Thresholds.kt` (M1–M2), `SquatVariantClassifier.kt` (M3–M4), `VariantReconciler.kt` (M5–M9), `KinematicJsonBuilder.kt` (M10), `GeminiContract.kt` (M11), `FormCoachDatabase.kt` (M12), `OfflinePosePass.kt` (M13–M14), `FallbackComponents.kt` (M15), and `FormCoachViewModel.kt` (M16), with SHA-256 byte-identical restore verified.

---

## 3. Section 15.2 Gate Results

All eight gates run together with `--rerun-tasks --no-daemon` (`BUILD SUCCESSFUL in 2m 58s`, `61 actionable tasks: 61 executed`; log `scratch/m_var1/gates.log`):

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | **PASS** | **417/417** passed in 54 classes (0 failures, 0 errors, 0 skipped; +5 vs `M_RDL2`'s 412) |
| `:core:jacocoTestCoverageVerification` + report | **PASS** | **LINE 94.98%** (15,783/16,617), INSTRUCTION 91.43% (112,207/122,720), BRANCH 74.10% (8,976/12,113), COMPLEXITY 64.02% (5,442/8,501), METHOD 84.65% (2,581/3,049), CLASS 99.06% (315/318) |
| `:core:evalSavedSets` | **PASS** | **No regressions** against `v6` baseline (`74` sets / `71` scored; body-tracked **56/71**, shown **65/71**, `0` false phone box labels) |
| `:app:testDebugUnitTest` | **PASS** | **228/228** passed in 31 classes (0 failures, 0 errors, 0 skipped; +4 new vs `M_RDL2`'s 224) |
| `:app:assembleDebug` | **PASS** | `app-debug.apk` **263,111,629 bytes (250.9 MiB)**, SHA-256 `a17f6500c08b6c8da7a7b4854d656cd4353a284ee7c327ed5c7f1cfb758f52e8` (copied to `scratch/m_var1/app-debug-m_var1.apk`) |
| `:app:verify16KbAlignment` | **PASS** | 7/7 `arm64-v8a` `.so` libraries stored uncompressed, `PT_LOAD p_align=0x4000` |
| `:app:checkNoAgplDependencies` | **PASS** | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | **PASS** | 0 real media files in git |

---

## 4. Known gaps & Not run

### Known gaps
1. **Saved Dec 7 `set 106` on the phone still carries its earlier `BOX_BARBELL` label until re-checked or changed via Change variation.** Installing `M_VAR1` runs `MIGRATION_12_13` cleanly without rewriting existing set labels.
2. **Tightened box/SSB prompt wording (`GeminiContract.kt`) has not been live-tested against Gemini yet** (verified offline in unit tests; live gym squats will confirm on the next workout).
3. **Standalone 1-set SSB/Box workouts** stay `HIGH_BAR` with a one-tap suggestion by design (Option A).

### Not run (manual steps)
1. **Pixel 9 install & live check (awaits owner approval):**
   - Pull pre-install backup, install `scratch/m_var1/app-debug-m_var1.apk` (`versionCode = 13`, `MIGRATION_12_13`) via `adb install --no-streaming -r`, cold-launch and verify 0 crashes, `PRAGMA user_version = 13`, `134` sets preserved, `PRAGMA integrity_check = ok`.
   - Next gym squat session: record two sets of Straight-Bar or SSB/Box Squat without pinning variation; inspect Request Inspector to confirm `"not specified — judge from video"` / `"UNSPECIFIED"`, verify single odd AI answer shows one-tap suggestion card and 2 consecutive matching sets auto-switch & backfill set 1.
2. **`:app:connectedDebugAndroidTest`** — not run. Manual command when Pixel 9 is connected and unlocked:
   ```bash
   ./gradlew :app:connectedDebugAndroidTest
   ```

---

## 5. Open PRD Section 19 items encountered

- None new (uses existing workout timestamps and AI `detected_variant` schema).

---

## 6. Pixel 9 install & Dec 7 6:12 PM squat fix (2026-12-18)

Owner approved installing `M_VAR1` and switching Dec 7 6:12 PM squat (`set 106`) from `BOX_BARBELL` to `HIGH_BAR` on 2026-12-18 at 7:32 PM.

- **Install:** `adb install --no-streaming -r scratch/m_var1/app-debug-m_var1.apk` (`versionCode = 13`, SHA-256 `a17f6500c08b6c8da7a7b4854d656cd4353a284ee7c327ed5c7f1cfb758f52e8`) onto Pixel 9 (`4B080DLAQ001CS`, `lastUpdateTime=2026-12-18 19:33:36`). Pre-install backup `scratch/m_var1/phone_before_install` (0 diffs vs `scratch/m_rdl2/phone_after_repair`), cold launch for 8 s with 0 crashes (`scratch/m_var1/logcat_install.txt`), force-stopped cleanly, post-install backup `scratch/m_var1/phone_after_install`:
  - **`MIGRATION_12_13` live verification:** schema upgraded `12 -> 13`, `PRAGMA integrity_check = ok`, added nullable `sets.ai_suggested_variant` (`0` non-null across all `134` sets), **0 user-data diffs** across all 14 user tables (only `room_master_table` updated), **0 files added/removed** (`639` in `files/sets`), DataStore byte-identical (`52,765` bytes).
- **Dec 7 6:12 PM squat (`set 106`) fix:** Switched via the app's own **Change variation** sheet from `Box Squat` (`BOX_BARBELL`) to `High Bar Squat` (`HIGH_BAR`). Post-fix backup `scratch/m_var1/phone_after_set106` vs `phone_after_install`: only `sets` row `106` changed (`variant: BOX_BARBELL -> HIGH_BAR`, `variant_user_selected: 0 -> 1`), 0 other table/file/settings changes, app left force-stopped cleanly.

