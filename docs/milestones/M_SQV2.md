# Milestone M_SQV2 — Prevent Occluded Side-View False SSB & Honor AI Straight-Bar Verdict

**Date:** 2026-12-13  
**Requirements implemented:** `VAR-1`, `VAR-2`, Section 0 #3, `CUE-7`  
**Owner approval:** Approved Plan B on 2026-12-13 after Dec 12's 8:59 PM side-view High Bar squat (`set 114`) was mis-tagged as `SSB` on-device (foreground rack + 45 cm bumper plate occluded the upper body to `23%` pose coverage and `49.5%` near-side wrist visibility) and `reconcileWithModelVariant`'s `||` discarded Gemini's explicit straight-bar correction (`LOW_BAR`, *"straight-bar low-bar squat, not an SSB"*).

---

## 1. What was built

- **Named thresholds surfaced in Settings (Section 0 #3):**
  - `core/src/main/kotlin/com/example/formcoach/core/config/Thresholds.kt` (`SegmentationRefinementThresholds`, `ThresholdConfig`): added `sqSsbMinPoseCoverage` (default `0.50`), `sqSsbMinNearWristVisibleFraction` (default `0.60`), and `sqSsbMinElbowForwardOffsetCm` (default `-15.0 cm`), wired through `toMap()`, `fromMap()`, and `DESCRIPTORS` (section `Back Squat`; moved `key.startsWith("sq")` above `key.contains("Vis")` so `sqSsbMinNearWristVisibleFraction` appears under `Back Squat` rather than `Pose`).
- **Occlusion- & posture-gated side-view SSB detection (`VAR-1`, `CUE-7`):**
  - `core/src/main/kotlin/com/example/formcoach/core/state/SquatVariantClassifier.kt` (`classify`): only infers on-device side-view `SSB` when `poseCoverage >= sqSsbMinPoseCoverage`, `nearWristVisibleFraction >= sqSsbMinNearWristVisibleFraction`, and `medianElbowForwardCm >= sqSsbMinElbowForwardOffsetCm` (when elbows are visible). When occluded, `medianForwardHandOffsetCm` stays `null` and unpicked squats default silently to `HIGH_BAR` while explicit user-picked `SSB` (`fallbackVariant = LiftVariant.SSB`) is preserved.
- **Visual bar-type reconciliation (`VAR-2`, `CUE-7`):**
  - `core/src/main/kotlin/com/example/formcoach/core/state/SquatVariantClassifier.kt` (`reconcileWithModelVariant`, `modelSpecifiesSquatBarType`): when Gemini's `detected_variant` explicitly specifies a squat bar type (`HIGH_BAR`, `LOW_BAR`, `BOX_BARBELL`, `SSB`, `BOX_SSB`, `BARBELL`, `STRAIGHT`, `SAFETY_SQUAT`, `SAFETY_BAR`), trusts Gemini's visual verdict (`finalSsb = modelVariant.isSsb`) over an unpinned on-device kinematic guess so a false on-device `SSB` tag is cleared. Generic `"box squat"` without a bar-type token still preserves kinematic `SSB` (`BOX_SSB`), offline (`null`) keeps kinematic `SSB`, user pins stay protected, and the owner's 2026-11-15 Low Bar rule (Low Bar only when picked by the lifter) remains unchanged.

---

## 2. Verification & tests

- **Unit & integration tests:**
  - `SquatVariantAndRulesTest` (core, 2 new tests):
    1. Occluded side-view pose coverage (`25% < 0.50`), hidden near-side wrist with visible far-side wrist (`45% < 0.60`), and straight-bar behind-torso elbows (`-22 cm < -15 cm`) do not trigger false `SSB`; real side-view SSB (`75%` near-wrist visibility, `-5 cm` elbows) and user-picked `SSB` stay intact; all three thresholds round-trip, appear under `Back Squat` in `ThresholdConfig.DESCRIPTORS`, and control classification when overridden.
    2. `reconcileWithModelVariant` and `VariantReconciler.reconcile` clear false kinematic `SSB` on explicit `"LOW_BAR"` / `"HIGH_BAR"` / `"BOX_BARBELL"` / `"straight box squat"` (preserving kinematic box -> `BOX_BARBELL` and keeping Low Bar user-pick-only), set `SSB`/`BOX_SSB` on explicit AI SSB verdicts, keep kinematic `SSB` on generic `"box squat"` and offline `null`, and never override a user-pinned `SSB`.
  - `PipelineIntegrationTest` (app, updated `M3 Squat ...` end-to-end test): verifies generic `"box squat"` + kinematic `SSB` → `BOX_SSB`, explicit `"LOW_BAR"` + kinematic `SSB` → `HIGH_BAR`, explicit `"BOX_BARBELL"` + kinematic `SSB` → `BOX_BARBELL`, and locked user pin through real `OfflinePosePass` + Room.
- **Real-data replay (production `core.jar` across all 34 saved squat sets with landmark streams, including Dec 12 `set 114`):**
  - `set 114` (`SIDE`, `poseCov = 0.23`, `nearWrVis = 0.50`, AI `LOW_BAR`): on-device **`HIGH_BAR`** (`isSsbDetected = false`), reconciled **`HIGH_BAR`** (previously false `SSB` both on-device and after AI review).
  - Straight-bar squats: **0 false `SSB` across 25/25 sets** (both on-device and after AI reconciliation; `set 106` retains `BOX_BARBELL`).
  - Real `SSB` squats: **9/9 (`100%`) preserved** (`sets 11, 44, 45, 46, 83, 84, 85, 101, 102`); both `SIDE`-view real SSB sets (`set 45`: `poseCov = 1.00`, `nearWrVis = 1.00`, `handFwd = +29.4 cm`; `set 85`: `poseCov = 0.91`, `nearWrVis = 0.73`, `handFwd = +24.9 cm`) are detected on-device and reconciled to `BOX_SSB`; all 7 `OBLIQUE`-view SSB sets reconcile to `BOX_SSB` from AI review.
- **Mutation check:** `10/10` deliberate breaks across `SquatVariantClassifier.kt` (`M1..M9`) and `Thresholds.kt` (`M10`) caught by `SquatVariantAndRulesTest` (`0` survivors).

---

## 3. Section 15.2 gate results

| Gate | Result | Numbers |
|---|---|---|
| `:core:test` | PASS | 302/302 passed (0 failures, 0 skipped) |
| `:core:jacocoTestCoverageVerification` + report | PASS | LINE 94.03% (14,358/15,270), INSTRUCTION 90.52% (102,693/113,453), BRANCH 71.28% (7,856/11,022), COMPLEXITY 60.49%, METHOD 82.86%, CLASS 98.61% |
| `:core:evalSavedSets` | PASS | 0 regressions against baseline (dataset v5; 3/3 previous set; 27/31 AI rep count; 13/13 AI lift) |
| `:app:testDebugUnitTest` | PASS | 182/182 passed (0 failures, 0 skipped) |
| `:app:assembleDebug` | PASS | `app-debug.apk` 262,816,717 bytes (250.6 MiB), SHA-256 `674b22e7878bd2fd…` |
| `:app:verify16KbAlignment` | PASS | 7/7 `arm64-v8a` `.so` libraries uncompressed at `0x4000` |
| `:app:checkNoAgplDependencies` | PASS | 0 AGPL dependencies |
| `:app:checkNoRealMediaInRepo` | PASS | 0 real media files in git |

---

## 4. Pixel 9 install & live verification (2026-12-13, 12:48 PST) & Not run

- Installed gated debug APK of commit `24d48a8` (`262,816,717` bytes, SHA-256 `674b22e7878bd2fd…`) onto Pixel 9 (`4B080DLAQ001CS`) via `adb install --no-streaming -r` (`Success`, `lastUpdateTime=2026-12-13 12:48:08`).
- Verified live launch (`PID 28554`, `0` crashes in `logcat`), `PRAGMA integrity_check = ok`, and an exact table-by-table diff across all 16 SQLite tables (`0` diffs vs pre-install backup): all `8/8` restored Nov 28 videos (`sets 78..85`), `set 114` (`HIGH_BAR`, 4 reps), and `set 117` (`CONVENTIONAL`, 3 reps) remain intact.
- **`:app:connectedDebugAndroidTest`** — not run. Manual command when connected:
  ```bash
  ./gradlew :app:connectedDebugAndroidTest
  ```

---

## 5. Known gaps & Section 19 items encountered

- On a side-view SSB squat performed completely offline (no AI review) where the rack or bumper plates block more than half of the frames (`poseCoverage < 0.50`) or hide the near-side wrist on more than `40%` of frames (`nearWristVisibleFraction < 0.60`), the phone will now stay conservative (`HIGH_BAR`) rather than guessing `SSB`; the lifter can pick `SSB` at setup or in History, or let the AI review tag it when online (`CUE-7`).
- No Section 19 experimental items were modified in this milestone.
